package io.github.invayt61.zapretcontrol.core

import okhttp3.*
import okio.ByteString
import okio.ByteString.Companion.toByteString
import org.flowseal.tgwsproxy.proxy.*
import java.io.Closeable
import java.net.*
import java.util.concurrent.*
import java.util.concurrent.atomic.*
import kotlin.concurrent.thread

/** Private Telegram MTProxy. No arbitrary destinations, no public proxy pool and no VPN dependency. */
internal class TgWsProxy(
    private val secret: ByteArray,
    port: Int = PORT,
    private val wsFactory: WebSocket.Factory? = null,
    private val mobile: () -> TelegramMobile? = { null },
    private val tcpAddress: (Int) -> InetSocketAddress = { InetSocketAddress(MtConst.DC_DEFAULT_IPS.getValue(it), 443) }
) : Closeable {
    companion object {
        const val PORT = 1443
        // Direct Telegram DC endpoint from tg-ws-proxy-android's ProxySettings.
        private val edge = InetAddress.getByAddress(byteArrayOf(149.toByte(),154.toByte(),167.toByte(),220.toByte()))
        fun hosts(dc: Int, media: Boolean) = if (dc in MtConst.DC_DEFAULT_IPS) wsDomains(dc, media) else emptyList()
        fun proxyLink(secret: ByteArray): String {
            require(secret.size == 16)
            return "tg://proxy?server=127.0.0.1&port=$PORT&secret=dd" + Bytes.toHex(secret)
        }
    }

    private val http = OkHttpClient.Builder()
        .proxy(Proxy.NO_PROXY).followRedirects(false).followSslRedirects(false)
        .connectTimeout(3300, TimeUnit.MILLISECONDS).readTimeout(5, TimeUnit.SECONDS)
        .writeTimeout(8, TimeUnit.SECONDS).retryOnConnectionFailure(false)
        .dns(object : Dns {
            override fun lookup(hostname: String): List<InetAddress> {
                if (hostname in hosts(2, true) || hostname in hosts(4, true)) return listOf(edge)
                return Dns.SYSTEM.lookup(hostname)
            }
        }).build()
    private val workers = ThreadPoolExecutor(0, 24, 15, TimeUnit.SECONDS, SynchronousQueue(),
        ThreadFactory { r -> Thread(r, "tg-local").apply { isDaemon = true } })
    private val sessions = ConcurrentHashMap.newKeySet<Connection>()
    private val listener = ServerSocket().apply {
        reuseAddress = true
        bind(InetSocketAddress(InetAddress.getByName("127.0.0.1"), port), 12)
    }
    val localPort get() = listener.localPort
    val accepted = AtomicInteger()
    val authenticated = AtomicInteger()
    val wsReady = AtomicInteger()
    val cfAttempts = AtomicInteger()
    val cfReady = AtomicInteger()
    val cfReceived = AtomicLong()
    val plainAttempts = AtomicInteger()
    val plainReady = AtomicInteger()
    val plainReceived = AtomicLong()
    @Volatile var cfError = ""
        private set
    val tcpReady = AtomicInteger()
    val received = AtomicLong()
    // Last non-empty inbound transfer in the current network session. No payloads or addresses.
    data class Reply(val transport: String, val timestamp: Long)
    @Volatile var lastReply: Reply? = null
        private set
    val failures = AtomicInteger()
    @Volatile var lastError = ""
        private set

    fun start() = thread(name = "tg-accept", isDaemon = true) {
        while (!listener.isClosed) {
            val client = try { listener.accept() } catch (_: SocketException) { break }
            val connection = Connection(client)
            sessions.add(connection)
            if (listener.isClosed || sessions.size > 12) { connection.close(); continue }
            accepted.incrementAndGet()
            try { workers.execute { connection.use { it.run() } } }
            catch (_: RejectedExecutionException) { connection.close() }
        }
    }

    fun resetNetwork() {
        sessions.toList().forEach { it.close() }
        http.connectionPool.evictAll()
        lastError = ""
        cfError = ""
        lastReply = null
    }

    override fun close() {
        runCatching { listener.close() }
        resetNetwork()
        workers.shutdownNow()
        http.dispatcher.cancelAll()
        http.dispatcher.executorService.shutdown()
    }

    private inner class Connection(private val local: Socket) : Closeable {
        private val stopped = AtomicBoolean()
        private val ended = CountDownLatch(1)
        @Volatile private var ws: WebSocket? = null
        @Volatile private var tcp: Socket? = null
        private lateinit var ctx: CryptoCtx

        override fun close() {
            if (!stopped.compareAndSet(false, true)) return
            ended.countDown()
            sessions.remove(this)
            runCatching { local.close() }
            runCatching { tcp?.close() }
            ws?.cancel()
        }

        fun run() {
            try {
                local.tcpNoDelay = true
                local.soTimeout = 5000
                val input = local.getInputStream()
                val hs = MtProto.tryHandshake(input.readExactly(MtConst.HANDSHAKE_LEN), secret) ?: return
                val names = hosts(hs.dc, hs.isMedia)
                if (names.isEmpty() || stopped.get()) return
                authenticated.incrementAndGet()
                val init = MtProto.generateRelayInit(hs.protoTag, if (hs.isMedia) -hs.dc else hs.dc)
                ctx = MtProto.buildCryptoCtx(hs.prekeyAndIv, secret, init)
                local.soTimeout = 0
                val pool = mobile()?.takeIf { it.available() }
                var link: WebSocket? = null
                var relay: String? = null
                var plain = false
                val triedDirect = pool == null || pool.shouldTryDirect(hs.dc)
                if (triedDirect) {
                    for (name in names) {
                        if (stopped.get()) return
                        link = openWeb(name, hs.dc, null)
                        if (link != null) break
                    }
                    if (link == null && !stopped.get()) pool?.directFailed(hs.dc)
                }
                if (link == null && pool != null) {
                    for (name in pool.candidates(hs.dc)) {
                        if (stopped.get() || !pool.available()) return
                        if (!pool.reserve(hs.dc, name)) {
                            if (triedDirect) break
                            // Avoid a tight reconnect loop in the Telegram client.
                            ended.await(4, TimeUnit.SECONDS)
                            return
                        }
                        plain = pool.usePlainWs(hs.dc, name)
                        if (!pool.permits(hs.dc, name, plain)) return
                        cfAttempts.incrementAndGet()
                        if (plain) plainAttempts.incrementAndGet()
                        link = openWeb(name, hs.dc, pool, plain)
                        if (link != null) {
                            if (!pool.permits(hs.dc, name, plain)) return
                            relay = name
                            cfReady.incrementAndGet()
                            if (plain) plainReady.incrementAndGet()
                            break
                        }
                        pool.failed(hs.dc, name)
                    }
                }
                val channel = link
                if (channel != null) {
                    // No fallback or replay once the initial stream is sent.
                    val destination = relay
                    if (destination == null) wsReady.incrementAndGet()
                    if (stopped.get()) return
                    if (!channel.send(init.toByteString())) return
                    val splitter = MsgSplitter(MtConst.protoInt(hs.protoTag))
                    val buf = ByteArray(16384)
                    while (!stopped.get()) {
                        val n = input.read(buf)
                        if (n < 0) break
                        if (destination != null && pool?.permits(hs.dc, destination, plain) != true) return
                        val body = ctx.cltDec.update(buf, 0, n)
                        val chunk = ctx.tgEnc.update(body)
                        for (part in splitter.split(chunk, body)) {
                            if (channel.queueSize() > 2L * 1024 * 1024 || !channel.send(part.toByteString())) return
                        }
                    }
                    return
                }
                if (!stopped.get()) bridgeTcp(hs.dc, init)
            } catch (_: Exception) {
                if (!stopped.get()) failures.incrementAndGet()
            }
        }

        private fun deliver(payload: ByteArray, transport: String) {
            if (payload.isEmpty() || stopped.get()) return
            local.getOutputStream().write(ctx.cltEnc.update(ctx.tgDec.update(payload)))
            received.addAndGet(payload.size.toLong())
            val now = System.currentTimeMillis()
            val old = lastReply
            if (!stopped.get() && (old?.transport != transport || old.timestamp / 1000 != now / 1000))
                lastReply = Reply(transport, now)
        }

        private fun openWeb(host: String, dc: Int, pool: TelegramMobile?, plain: Boolean = false): WebSocket? {
            if (plain && pool?.usePlainWs(dc, host) != true) return null
            val transport = when {
                plain -> "WS 80"
                pool != null -> "CF WSS"
                else -> "WSS"
            }
            val scheme = if (plain) "ws" else "wss"
            val latch = CountDownLatch(1)
            val state = AtomicInteger(0) // 0 connecting, 1 open, 2 rejected
            val request = Request.Builder().url("$scheme://$host/apiws")
                .header("Sec-WebSocket-Protocol", "binary")
                .apply { if (pool == null) header("Origin", "https://web.telegram.org") }.build()
            val channel = (pool?.factory ?: wsFactory ?: http).newWebSocket(request, object : WebSocketListener() {
                private var hasData = false
                private fun end() {
                    if (state.getAndSet(2) == 1) close()
                    latch.countDown()
                }
                override fun onOpen(webSocket: WebSocket, response: Response) {
                    val protocol = response.header("Sec-WebSocket-Protocol")
                    if (response.code != 101 || (protocol != "binary" && !(pool != null && !plain && protocol == null)) ||
                        (pool != null && !pool.permits(dc, host, plain)) ||
                        stopped.get() || !state.compareAndSet(0, 1)) {
                        webSocket.cancel()
                        end()
                    } else latch.countDown()
                }
                override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                    if (!stopped.get() && state.get() == 0) {
                        val detail = when {
                            response != null -> "HTTP ${response.code}"
                            t is SocketTimeoutException -> "Тайм-аут"
                            t is javax.net.ssl.SSLException -> "Ошибка TLS"
                            t is UnknownHostException -> "Ошибка DNS"
                            else -> "Нет соединения"
                        }
                        if (pool == null) lastError = detail else cfError = detail
                    }
                    end()
                }
                override fun onMessage(webSocket: WebSocket, bytes: ByteString) {
                    if (state.get() != 1 || stopped.get() || bytes.size == 0) return
                    if (pool != null && !hasData && !pool.permits(dc, host, plain)) { end(); return }
                    try {
                        deliver(bytes.toByteArray(), transport)
                        if (pool != null) {
                            if (!hasData) pool.success(dc, host)
                            if (plain) plainReceived.addAndGet(bytes.size.toLong())
                            cfReceived.addAndGet(bytes.size.toLong())
                        }
                        hasData = true
                    } catch (_: Exception) { end() }
                }
                override fun onMessage(webSocket: WebSocket, text: String) = end()
                override fun onClosing(webSocket: WebSocket, code: Int, reason: String) = end()
                override fun onClosed(webSocket: WebSocket, code: Int, reason: String) = end()
            })
            ws = channel
            if (stopped.get()) { channel.cancel(); return null }
            if (!latch.await(5100, TimeUnit.MILLISECONDS) && state.compareAndSet(0, 2) && !stopped.get()) {
                if (pool == null) lastError = "Тайм-аут" else cfError = "Тайм-аут"
            }
            if (state.get() == 1 && !stopped.get()) return channel
            channel.cancel()
            return null
        }

        private fun bridgeTcp(dc: Int, init: ByteArray) {
            val remote = Socket(Proxy.NO_PROXY)
            tcp = remote
            if (stopped.get()) { remote.close(); return }
            remote.tcpNoDelay = true
            remote.connect(tcpAddress(dc), 3600)
            tcpReady.incrementAndGet()
            val out = remote.getOutputStream()
            out.write(init)
            workers.execute {
                try {
                    val buf = ByteArray(16384)
                    val input = remote.getInputStream()
                    while (!stopped.get()) {
                        val n = input.read(buf)
                        if (n < 0) return@execute
                        deliver(buf.copyOf(n), "TCP")
                    }
                } catch (_: Exception) { /* closed */ } finally { close() }
            }
            val buf = ByteArray(16384)
            val input = local.getInputStream()
            while (!stopped.get()) {
                val n = input.read(buf)
                if (n < 0) break
                out.write(ctx.tgEnc.update(ctx.cltDec.update(buf, 0, n)))
            }
        }
    }
}
