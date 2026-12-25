package io.github.invayt61.zapretcontrol.core

import okhttp3.OkHttpClient
import okhttp3.Dns
import java.util.concurrent.atomic.AtomicInteger
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import okio.ByteString.Companion.toByteString
import java.net.Proxy
import java.nio.ByteBuffer
import java.util.ArrayDeque
import java.util.concurrent.TimeUnit

/**
 * Binary stream adapter for Telegram's own secure WebSocket service.
 * Refuse redirects, text frames and any protocol other than binary.
 * The selector is the only writer to the client's socket.
 */
internal class TelegramWeb(private val network: TelegramNetwork? = null, private val signal: () -> Unit) : WebSocketListener() {
    companion object {
        private const val MAX_PENDING = 1024 * 1024
    }

    private val pending = ArrayDeque<ByteBuffer>()
    private var queued = 0
    @Volatile private var socket: WebSocket? = null
    @Volatile var opened = false
        private set
    @Volatile var ended = false
        private set

    fun connect(dc: TelegramTransport.Dc, useK: Boolean, client: WebSocket.Factory) {
        val name = if (useK) "kws${dc.number}" else dc.web
        val request = Request.Builder().url("wss://$name.web.telegram.org/apiws")
            .header("Sec-WebSocket-Protocol", "binary").build()
        socket = client.newWebSocket(request, this)
    }

    override fun onOpen(webSocket: WebSocket, response: Response) {
        if (ended || response.code != 101 || response.header("Sec-WebSocket-Protocol") != "binary") {
            webSocket.cancel()
            return end()
        }
        opened = true
        signal()
    }

    override fun onMessage(webSocket: WebSocket, bytes: ByteString) {
        if (ended || bytes.size == 0) return
        val accepted = synchronized(pending) {
            if (!opened || bytes.size > MAX_PENDING - queued || pending.size >= 256) false
            else {
                pending.addLast(bytes.asByteBuffer())
                queued += bytes.size
                true
            }
        }
        if (!accepted) {
            webSocket.cancel()
            end()
        } else signal()
    }

    override fun onMessage(webSocket: WebSocket, text: String) {
        webSocket.cancel()
        end()
    }

    override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
        webSocket.close(1000, null)
        end()
    }
    override fun onClosed(webSocket: WebSocket, code: Int, reason: String) = end()
    override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
        if (!ended && !opened) network?.failed(t, response?.code)
        end()
    }

    private fun end() {
        ended = true
        signal()
    }

    fun drain(into: ByteBuffer) = synchronized(pending) {
        val before = into.position()
        while (into.hasRemaining() && pending.isNotEmpty()) {
            val head = pending.first
            val limit = head.limit()
            head.limit(head.position() + minOf(into.remaining(), head.remaining()))
            into.put(head)
            head.limit(limit)
            if (!head.hasRemaining()) pending.removeFirst()
        }
        val n = into.position() - before
        queued -= n
        n
    }

    fun writable() = opened && !ended && (socket?.queueSize() ?: Long.MAX_VALUE) < MAX_PENDING

    fun send(buffer: ByteBuffer): Boolean {
        if (!opened || ended || buffer.position() == 0) return false
        val sent = socket?.send(buffer.array().toByteString(0, buffer.position())) == true
        if (sent) buffer.clear()
        return sent
    }

    fun cancel() {
        ended = true
        socket?.cancel()
        synchronized(pending) { pending.clear(); queued = 0 }
    }
}

/** One shared HTTP client per VPN session. No system proxy, redirects, cookies or retries. */
internal class TelegramNetwork(private val useSelectedDns: Boolean) {
    val dns = AtomicInteger()
    @Volatile var lastError: String? = null
        private set

    fun failed(error: Throwable, http: Int?) {
        lastError = when {
            http != null -> "HTTP $http"
            error is java.net.UnknownHostException -> "DNS"
            error is javax.net.ssl.SSLException -> "TLS"
            error is java.net.SocketTimeoutException -> "тайм-аут"
            error is java.net.ConnectException || error is java.net.NoRouteToHostException -> "TCP"
            else -> "нет соединения"
        }
    }

    val factory: WebSocket.Factory by lazy {
        OkHttpClient.Builder().proxy(Proxy.NO_PROXY)
            .followRedirects(false).followSslRedirects(false).retryOnConnectionFailure(false)
            .dns(object : Dns {
                override fun lookup(hostname: String): List<java.net.InetAddress> {
                    if (useSelectedDns && hostname.endsWith(".web.telegram.org")) {
                        val ips = runCatching { SelectedDns.lookup(hostname) }.getOrNull()?.records
                        if (!ips.isNullOrEmpty() && ips.all(ServiceAddresses::publicV4)) {
                            dns.incrementAndGet()
                            return ips
                        }
                    }
                    return Dns.SYSTEM.lookup(hostname)
                }
            })
            .connectTimeout(3, TimeUnit.SECONDS).readTimeout(5, TimeUnit.SECONDS)
            .writeTimeout(5, TimeUnit.SECONDS).build()
    }
}
