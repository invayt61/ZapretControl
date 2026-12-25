package io.github.invayt61.zapretcontrol.core

import java.io.Closeable
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.nio.ByteBuffer
import java.nio.channels.*
import java.nio.channels.SelectionKey.*
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.concurrent.TimeUnit

private val loopback = InetAddress.getByAddress(byteArrayOf(127, 0, 0, 1))
private fun now() = TimeUnit.NANOSECONDS.toMillis(System.nanoTime())
private enum class Step { METHODS, AUTH, REQUEST, WAIT_HELLO, CONNECTING, STREAM, WEB, UDP, REFUSED }

/** One non-blocking pump for all connections. SOCKS is private to the bundled TUN adapter. */
internal class Relay(mode: String, val blockQuic: Boolean,
                     private val firstResponseMs: Long = 1650,
                     private val dnsServers: Set<InetAddress> = emptySet(),
                     private val adapt: Boolean = true,
                     videoDns: Boolean = false,
                     private val telegramPeerEnabled: Boolean = true,
                     val telegramPorts: Boolean = false,
                     val telegramDirect: Boolean = false,
                     private val videoIdleMs: Long = 12000,
                     private val cellular: Boolean = false,
                     val telegramWeb: Boolean = false,
                     selectedDns: Boolean = false,
                     private val webFactory: okhttp3.WebSocket.Factory? = null,
                     private val configureSocket: (Socket) -> Unit = {},
                     private val endpoint: (InetSocketAddress) -> InetSocketAddress = { it }) : Closeable {
    private val selector = Selector.open()
    private val listener = ServerSocketChannel.open()
    private val sessions = mutableSetOf<Session>()
    private val webEvents = java.util.concurrent.ConcurrentLinkedQueue<Session>()
    private val webBudget = TelegramTransport.Budget()
    private var activeWeb = 0
    val webMeter = FlowStats.Meter()
    private val direct = TelegramTransport.Direct()
    val dcPort80 = FlowStats.Meter()
    val dcWeb80 = FlowStats.Meter()
    @Volatile var videoStalls = 0L
        private set
    val webNetwork = TelegramNetwork(selectedDns)
    private var sequence = 0L
    // Single selector thread. A transfer on one socket must not scan all idle sockets.
    private val timers = java.util.TreeSet(compareBy<Session> { it.scheduled }.thenBy { it.id })
    @Volatile private var memory = RouteMemory(mode, cellular)
    private val addresses = ServiceAddresses()
    val flows = FlowStats()
    val mediaLookup = if (videoDns) VideoDns(addresses, this) else null
    @Volatile var discordStatus: String? = null
    @Volatile var switched = 0L
        private set
    @Volatile var learned = 0L
        private set
    @Volatile var dnsAnswers = 0L
        private set
    @Volatile var udpResponses = 0L
        private set

    @Volatile var telegramConnections = 0L
        private set
    @Volatile var telegramFallbacks = 0L
        private set
    @Volatile var telegramPeers = 0L
        private set
    @Volatile var telegramReplies = 0L
        private set

    val adaptive get() = adapt && memory.automatic

    fun resolved(host: String, records: List<InetAddress>, ttl: Long = 90_000L) {
        if (adaptive) addresses.replace(host, records, now(), ttl)
    }

    fun measured(host: String, address: InetAddress, ok: Boolean) {
        if (adaptive) addresses.observe(host, address, ok, now())
    }

    private val packet = ByteBuffer.allocate(65536)
    private val keyBytes = ByteArray(24).also { SecureRandom().nextBytes(it) }
    val password = keyBytes.joinToString("") { "%02x".format(it) }
    val port: Int get() = listener.socket().localPort
    @Volatile private var running = true
    @Volatile var framed = 0L
        private set
    @Volatile var answers = 0L
        private set
    @Volatile var failures = 0L
        private set

    @Volatile var retries = 0L
        private set
    @Volatile var recovered = 0L
        private set

    init {
        try {
            listener.configureBlocking(false)
            listener.socket().bind(InetSocketAddress(loopback, 0))
            listener.register(selector, OP_ACCEPT)
        } catch (e: Exception) {
            listener.close()
            selector.close()
            throw e
        }
    }

    override fun close() {
        running = false
        selector.wakeup()
    }

    // Publish a fresh table. Only the selector ever reads or mutates its entries.
    // Established streams stay open and old feedback cannot alter the new choice.
    fun changeMode(mode: String) {
        memory = RouteMemory(mode, cellular)
    }

    private fun reschedule(session: Session) {
        if (session.done) sessions.remove(session)
        val next = if (session.done) Long.MAX_VALUE else session.nextWakeup
        if (next == session.scheduled) return
        if (session.scheduled != Long.MAX_VALUE) timers.remove(session)
        session.scheduled = next
        if (next != Long.MAX_VALUE) timers.add(session)
    }

    fun run() {
        try {
            while (running) {
                while (true) {
                    val session = webEvents.poll() ?: break
                    session.signalled.set(false)
                    if (!session.done) {
                        try { session.pumpWeb() } catch (_: Exception) { session.finish() }
                        reschedule(session)
                    }
                }
                val time = now()
                while (timers.isNotEmpty() && timers.first().scheduled <= time) {
                    val session = timers.pollFirst() ?: break
                    session.scheduled = Long.MAX_VALUE
                    try { session.expire() } catch (_: Exception) { session.finish() }
                    reschedule(session)
                }
                if (!running) break
                if (timers.isEmpty()) selector.select()
                else selector.select(maxOf(1L, timers.first().scheduled - now()))
                val selected = selector.selectedKeys().iterator()
                while (selected.hasNext() && running) {
                    val key = selected.next()
                    selected.remove()
                    if (!key.isValid) continue
                    if (key.channel() === listener) {
                        val client = listener.accept() ?: continue
                        if (sessions.size >= 256) client.close()
                        else try {
                            val session = Session(client)
                            sessions.add(session)
                            reschedule(session)
                        } catch (_: Exception) { client.close() }
                        continue
                    }
                    val session = key.attachment() as Session
                    try {
                        session.ready(key)
                    } catch (e: Exception) {
                        val serverError = key.channel() === session.remote
                        val replaced = serverError && e is java.io.IOException &&
                            runCatching { session.retryTransport() || session.retryHello() }.getOrDefault(false)
                        if (!replaced) session.finish(serverError)
                    }
                    reschedule(session)
                }
            }
        } finally {
            mediaLookup?.close()
            sessions.forEach { it.finish() }
            sessions.clear()
            timers.clear()
            listener.close()
            selector.close()
        }
    }

    private inner class Session(private val client: SocketChannel) {
        val id = sequence++
        var scheduled = Long.MAX_VALUE
        private fun register(channel: SelectableChannel, ops: Int): SelectionKey {
            channel.configureBlocking(false)
            return channel.register(selector, ops, this)
        }
        private val localKey = register(client, OP_READ)
        var remote: SocketChannel? = null
        private var remoteKey: SelectionKey? = null
        private val up = ByteBuffer.allocate(Hello.MAX_RECORD + Hello.EXTRA_HEADERS)
        private val down = ByteBuffer.allocate(16384)
        private var step = Step.METHODS
        private var inspect = false
        private var firstWrite = 0
        private var secondWrite = 0
        private var spacing = false
        private var clientEof = false
        private var serverEof = false
        private var sentFin = false
        private var datagrams: UdpBridge? = null
        private var web: TelegramWeb? = null
        private var webReady = false
        private var webDeadline = Long.MAX_VALUE
        val signalled = java.util.concurrent.atomic.AtomicBoolean()
        private var pending: Hello? = null
        private var selectedTable: RouteMemory? = null
        private var route = Route.PLAIN
        private val prefix = ByteArray(6)
        private var count = 0
        private var deadline = now() + 5000
        private var drainUntil = Long.MAX_VALUE
        private var records: VideoRecords? = null
        private var recordUntil = Long.MAX_VALUE
        val nextWakeup get() = minOf(deadline, drainUntil, recordUntil)
        private lateinit var destination: InetSocketAddress
        private var standaloneHello: ByteArray? = null
        private var secondAttempt = false
        private var videoHandshakeOnly = false
        private var replied = false
        private var diagnostic = false
        private var meter: FlowStats.Meter? = null
        private var firstHost: String? = null
        private var retriedConnect = false
        private var telegram = false
        private var alternateTransport = false
        private var directOrigin: InetSocketAddress? = null
        private var directMeter: FlowStats.Meter? = null
        private var originName: String? = null
        private var inbound = 0L
        private var clientFinSent = false
        var done = false

        fun finish(serverError: Boolean = false) {
            if (done) return
            done = true
            if (running && (serverError || (meter === flows.video && count == 0 &&
                    step == Step.STREAM && !spacing && up.position() == 0))) feedback(false)
            runCatching { client.close() }
            runCatching { remote?.close() }
            datagrams?.close()
            web?.let { activeWeb--; it.cancel() }
            web = null
        }

        fun expire() {
            if (recordUntil <= now()) {
                recordUntil = Long.MAX_VALUE
                // Only a partial incoming application record, with nothing queued
                // locally. Do not retry, synthesize or replay any part of the stream.
                if (step == Step.STREAM && !clientEof && !serverEof && adaptive &&
                    count == prefix.size && prefix.byte(5) == 2 && records?.incomplete == true &&
                    up.position() == 0 && down.position() == 0) {
                    videoStalls++
                    return finish()
                }
                if (nextWakeup > now()) return
            }
            if (step == Step.WEB) {
                if (now() >= webDeadline) {
                    if (!webReady) webNetwork.failed(java.net.SocketTimeoutException(), null)
                    finish()
                } else pumpWeb()
                return
            }
            if (step == Step.WAIT_HELLO) {
                openRemote()
                interests()
                return
            }
            if (retryTransport()) return
            if (step != Step.STREAM || drainUntil <= now()) {
                finish()
                return
            }
            if (spacing) {
                spacing = false
                deadline = if (pending == null) Long.MAX_VALUE else responseDeadline()
                interests()
                return
            }
            if (retryHello()) return
            if (videoHandshakeOnly && !clientEof && !serverEof && pending != null &&
                selectedTable === memory && adaptive && count == 0 && up.position() == 0) {
                // Both isolated handshakes were silent. Let the app pick its next
                // CDN instead of holding a dead connection open indefinitely.
                feedback(false)
                return finish()
            }
            // An incomplete or delayed first record is passed through unchanged.
            inspect = false
            feedback(false)
            deadline = Long.MAX_VALUE
            interests()
        }

        // A second transport is only considered before a TCP connection exists.
        // Never translate a website, inspect MTProto messages or duplicate a stream.
        fun retryTransport(): Boolean {
            if (!running || done || step != Step.CONNECTING || !adaptive ||
                remote?.isConnected == true || diagnostic) return false
            val host = firstHost
            if (host != null && !retriedConnect && !telegram && !secondAttempt) {
                val ip = addresses.choose(host, destination.address, now(), true) ?: return false
                if (ip == destination.address) return false
                remoteKey?.cancel()
                remote?.close()
                measured(host, destination.address, false)
                destination = InetSocketAddress(ip, 443)
                retriedConnect = true
                switched++
                openRemote()
                interests()
                return true
            }
            if (!telegram || alternateTransport) return false
            if (!telegramDirect && telegramWeb && activeWeb < 4) {
                val dc = TelegramTransport.dc(destination)
                val useK = dc?.let { webBudget.take(it, now()) }
                if (dc != null && useK != null) {
                    remoteKey?.cancel()
                    remote?.close()
                    remote = null
                    remoteKey = null
                    step = Step.WEB
                    alternateTransport = true
                    webDeadline = now() + 5500
                    deadline = webDeadline
                    activeWeb++
                    webMeter.start()
                    val channel = TelegramWeb(webNetwork) {
                        if (running && signalled.compareAndSet(false, true)) {
                            webEvents.add(this)
                            selector.wakeup()
                        }
                    }
                    web = channel
                    channel.connect(dc, useK, webFactory ?: webNetwork.factory)
                    pumpWeb()
                    return true
                }
            }
            val fallback = when {
                telegramDirect -> {
                    val target = direct.choose(destination, now()) ?: return false
                    directOrigin = destination
                    directMeter = if (direct.usesWebAddress(target)) dcWeb80 else dcPort80
                    directMeter?.start()
                    target
                }
                telegramPorts -> InetSocketAddress(destination.address, 5222)
                else -> TelegramTransport.peer(destination) ?: return false
            }
            remoteKey?.cancel()
            remote?.close()
            destination = fallback
            alternateTransport = true
            if (!telegramDirect) {
                if (telegramPorts) telegramFallbacks++ else telegramPeers++
            }
            openRemote()
            interests()
            return true
        }

        // Only a failed TCP connect can reach this path. No MTProto bytes are replayed.
        fun pumpWeb() {
            val channel = web ?: return
            if (done || step != Step.WEB) return
            if (channel.opened && !webReady) {
                webReady = true
                webMeter.ready()
                webDeadline = now() + 12000
            }
            if (webReady && !channel.ended && up.position() != 0 && !channel.send(up)) return finish()
            val n = channel.drain(down)
            if (n > 0) {
                webMeter.received(n, inbound == 0L)
                if (inbound == 0L) {
                    telegramReplies++
                    TelegramTransport.dc(destination)?.let { webBudget.success(it) }
                    webDeadline = Long.MAX_VALUE
                }
                inbound += n
            }
            if (channel.ended && down.position() == 0) return finish()
            val writable = channel.writable()
            var ops = if (down.position() != 0) OP_WRITE else 0
            if (writable && up.hasRemaining()) ops = ops or OP_READ
            if (channel.ended && webDeadline == Long.MAX_VALUE) webDeadline = now() + 15000
            deadline = if (!channel.ended && webReady && !writable) minOf(now() + 50, webDeadline)
                else webDeadline
            localKey.interestOps(ops)
        }

        private fun responseDeadline() = now() + if (standaloneHello != null) firstResponseMs else 4500

        // Only a complete, isolated first handshake is eligible. No re-resolution,
        // new SOCKS response, forwarding of server bytes or resending of requests.
        fun retryHello(): Boolean {
            val original = standaloneHello ?: return false
            if (done || !running || secondAttempt || step != Step.STREAM || count != 0 ||
                clientEof || serverEof || up.position() != 0 || firstWrite != 0 || spacing) return false
            val hello = pending ?: return false
            val table = selectedTable ?: return false
            if (table !== memory) return false
            val previous = route
            val alternate = if (adaptive) addresses.refreshed(hello, destination.address, now())
                ?: addresses.choose(hello.host, destination.address, now(), true) else null
            if (alternate != null) {
                // Retry a sibling from the same DNS answer before discarding a working TLS mode.
                measured(hello.host, destination.address, false)
                destination = InetSocketAddress(alternate, 443)
                switched++
                failures++
                pending = null
                standaloneHello = null
                selectedTable = null
            } else {
                feedback(false)
                if (table.select(hello.host, now()) == previous && meter !== flows.video) return false
            }
            remoteKey?.cancel()
            remote?.close()
            secondAttempt = true
            retries++
            up.put(original)
            openRemote()
            interests()
            return true
        }

        private fun feedback(ok: Boolean) {
            val hello = pending ?: return
            if (running && !ok && !diagnostic && count == 0 && adaptive && meter === flows.video &&
                selectedTable === memory && addresses.choose(hello.host, destination.address, now(), true) == null) {
                mediaLookup?.failed(hello.host, destination.address)
            }
            pending = null
            standaloneHello = null
            if (!diagnostic) selectedTable?.observe(hello.host, route, ok, now())
            selectedTable = null
            if (ok) {
                answers++
                if (secondAttempt) recovered++
            } else failures++
            if (!spacing) deadline = Long.MAX_VALUE
        }

        private fun sample(start: Int) {
            if (down.position() == start) return
            records?.received(down.array(), start, down.position())
            if (telegram && inbound == 0L) {
                telegramReplies++
                directOrigin?.let { direct.received(it) }
            }
            directMeter?.received(down.position() - start, inbound == 0L)
            if (meter === flows.video && inbound == 0L) flows.videoReply(route)
            meter?.received(down.position() - start, inbound == 0L)
            inbound += down.position() - start
            val name = originName
            if (name != null && inbound >= 80 * 1024 && count == prefix.size && prefix.byte(5) == 2) {
                measured(name, destination.address, true)
                learned++
                originName = null
            }
            standaloneHello = null
            if (inspect) {
                inspect = false
                deadline = Long.MAX_VALUE
            }
            if (pending == null) return
            val n = minOf(prefix.size - count, down.position() - start)
            down.array().copyInto(prefix, count, start, start + n)
            count += n
            if (count == prefix.size) feedback(prefix.byte(0) == 22 && prefix.byte(1) == 3 &&
                prefix.u16(3) > 0 && prefix.byte(5) == 2)
        }

        private fun canTryTelegram(dest: InetSocketAddress): Boolean =
            if (telegramPorts || telegramWeb || telegramDirect) TelegramTransport.matches(dest)
            else telegramPeerEnabled && TelegramTransport.peer(dest) != null

        // Await a TLS name on known DNS groups, or a binary prefix at exact DC defaults.
        // On a shared CDN, the address alone never authorizes switching to a sibling.
        private fun waitForName() {
            val n = up.position()
            val expected = Hello.expected(up.array(), n)
            if (expected == 0 || expected > n) return
            if (adaptive && canTryTelegram(destination) && expected < 0) {
                if (n < 64) return
                if (TelegramTransport.binaryStream(up.array())) {
                    telegram = true
                    telegramConnections++
                }
            }
            val hello = Hello.parse(up.array(), n)
            if (hello != null && adaptive) {
                if (flows.byHost(hello.host) != null) firstHost = hello.host
                val ip = addresses.refreshed(hello, destination.address, now())
                    ?: addresses.choose(hello.host, destination.address, now(), false)
                if (ip != null && ip != destination.address) {
                    destination = InetSocketAddress(ip, 443)
                    switched++
                }
            }
            openRemote()
        }

        private fun inspectFirst() {
            val n = up.position()
            if (n == 0) return
            val length = Hello.expected(up.array(), n)
            if ((length == 0 || length > n) && !clientEof) {
                if (deadline == Long.MAX_VALUE) deadline = now() + 350
                return
            }
            inspect = false
            deadline = Long.MAX_VALUE
            val hello = Hello.parse(up.array(), n) ?: return
            if (!diagnostic && meter == null) {
                firstHost = hello.host.takeIf { flows.byHost(it) != null }
                meter = flows.byHost(hello.host)?.apply { start(); ready() }
            }
            val table = memory
            selectedTable = table
            if (!diagnostic && adaptive && ServiceAddresses.supported(hello.host)) originName = hello.host
            route = if (diagnostic && table.automatic) Route.RECORDS else table.select(hello.host, now())
            if (meter === flows.video) flows.videoAttempt(route)
            if (meter === flows.video && adaptive && !diagnostic) records = VideoRecords()
            if (!diagnostic && table.automatic && !secondAttempt && !clientEof && hello.standalone) {
                standaloneHello = up.array().copyOf(hello.end)
            }
            if (route.reframe) {
                val payload = hello.format(up.array(), n, route)
                // Never discard trailing records, including application data sent in the same read.
                if (payload.size > up.capacity()) return
                up.clear()
                up.put(payload)
                framed++
            }
            firstWrite = route.firstWrite(hello)
            secondWrite = route.secondWrite(hello)
            pending = hello
            videoHandshakeOnly = secondAttempt && hello.standalone && meter === flows.video
            deadline = responseDeadline()
        }

        private fun reply(code: Int, bound: Int = 0) {
            down.put(byteArrayOf(5, code.toByte(), 0, 1, 127, 0, 0, 1))
            down.putShort(bound.toShort())
            if (code != 0) step = Step.REFUSED
        }

        private fun openRemote() {
            if (!diagnostic) {
                meter = when {
                    FlowStats.telegramV4(destination.address) -> if (destination.port == 443) flows.telegram else flows.telegramAlt
                    else -> firstHost?.let { flows.byHost(it) }
                }
                meter?.start()
            }
            val out = SocketChannel.open()
            remote = out
            remoteKey = register(out, OP_CONNECT)
            out.socket().tcpNoDelay = true
            inspect = !telegram && destination.port == 443
            step = Step.CONNECTING
            deadline = now() + when {
                telegram && !alternateTransport -> 2000L
                !retriedConnect && !secondAttempt && firstHost?.let {
                    addresses.choose(it, destination.address, now(), true) != null
                } == true -> 1800L
                secondAttempt || alternateTransport -> 3500L
                else -> 10000L
            }
            if (adaptive && inspect) configureSocket(out.socket())
            if (out.connect(endpoint(destination))) connected()
        }

        private fun connected() {
            meter?.ready()
            directMeter?.ready()
            step = Step.STREAM
            deadline = Long.MAX_VALUE
            if (!replied) { reply(0); replied = true }
            if (inspect) inspectFirst()
        }

        private fun negotiate() {
            val b = up.array()
            val n = up.position()
            when (step) {
                Step.METHODS -> {
                    if (n < 2) return
                    require(b.byte(0) == 5 && b.byte(1) == 1)
                    if (n < 3) return
                    require(b.byte(2) == 2)
                    up.consume(3)
                    down.put(byteArrayOf(5, 2))
                    step = Step.AUTH
                }
                Step.AUTH -> {
                    if (n < 5) return
                    require(b.byte(0) == 1 && b.byte(1) == 2 && b.byte(2) == 122 &&
                        (b.byte(3) == 99 || b.byte(3) == 116) && b.byte(4) == password.length)
                    diagnostic = b.byte(3) == 116
                    val end = 5 + password.length
                    if (n < end) return
                    val valid = MessageDigest.isEqual(password.toByteArray(), b.copyOfRange(5, end))
                    up.consume(end)
                    down.put(byteArrayOf(1, if (valid) 0 else 1))
                    step = if (valid) Step.REQUEST else Step.REFUSED
                }
                Step.REQUEST -> {
                    if (n < 4) return
                    require(b.byte(0) == 5 && b.byte(2) == 0)
                    val length = when (b.byte(3)) { 1 -> 4; 4 -> 16; else -> return reply(8) }
                    if (n < length + 6) return
                    val cmd = b.byte(1)
                    val dest = InetAddress.getByAddress(b.copyOfRange(4, length + 4))
                    val target = InetSocketAddress(dest, b.u16(length + 4))
                    up.consume(length + 6)
                    when (cmd) {
                        1 -> {
                            if (!allowed(target)) return reply(2)
                            destination = target
                            if (!diagnostic && adaptive && target.port == 443 &&
                                (addresses.hasChoice(dest, now()) || addresses.hasMedia(dest, now()) ||
                                    canTryTelegram(target))) {
                                step = Step.WAIT_HELLO
                                deadline = now() + 300
                                reply(0)
                                replied = true
                                waitForName()
                            } else openRemote()
                        }
                        3 -> {
                            val bridge = UdpBridge()
                            datagrams = bridge
                            bridge.open()
                            step = Step.UDP
                            deadline = Long.MAX_VALUE
                            reply(0, bridge.local.socket().localPort)
                        }
                        else -> reply(7)
                    }
                }
                else -> Unit
            }
        }

        fun ready(key: SelectionKey) {
            if (done) return
            if (key.channel() is DatagramChannel) {
                datagrams?.forward(key.channel() as DatagramChannel)
                return
            }
            if (key === localKey) {
                if (step == Step.WEB) {
                    if (key.isWritable) down.flushTo(client)
                    if (key.isReadable && client.read(up) < 0) return finish()
                    pumpWeb()
                    return
                }
                if (key.isWritable) {
                    down.flushTo(client)
                    if (down.position() == 0 && step != Step.STREAM && up.position() != 0) negotiate()
                }
                if (key.isReadable) {
                    // Keep enough room for up to 127 additional record headers.
                    if (inspect || step == Step.WAIT_HELLO) up.limit(Hello.MAX_RECORD)
                    val len = client.read(up)
                    up.limit(up.capacity())
                    if (len != 0) {
                        standaloneHello = null
                        videoHandshakeOnly = false
                    }
                    if (len < 0 && step != Step.STREAM) return finish()
                    if (step == Step.UDP) return finish()
                    if (len < 0) clientEof = true
                    if (step == Step.WAIT_HELLO) waitForName()
                    else if (step != Step.STREAM) negotiate()
                    else if (inspect) inspectFirst()
                }
            } else {
                if (key !== remoteKey) return
                val out = remote ?: return
                if (key.isConnectable && out.finishConnect()) connected()
                if (key.isWritable && !spacing) {
                    if (firstWrite == 0) up.flushTo(out)
                    else {
                        up.flip()
                        val size = up.limit()
                        up.limit(firstWrite)
                        firstWrite -= out.write(up)
                        up.limit(size)
                        up.compact()
                        if (firstWrite == 0) {
                            firstWrite = secondWrite
                            secondWrite = 0
                            spacing = true
                            deadline = now() + route.spacingMs
                        }
                    }
                }
                if (key.isReadable) {
                    val prev = down.position()
                    if (out.read(down) < 0) {
                        if (retryHello()) return
                        serverEof = true
                        feedback(false)
                    } else sample(prev)
                }
            }
            if (clientEof || serverEof) drainUntil = now() + 30_000
            interests()
        }

        private fun interests() {
            val sending = down.position() != 0
            // Restart the timer only after all queued data reaches the client.
            if (records != null) {
                if (sending || up.position() != 0 || step != Step.STREAM || clientEof ||
                    serverEof || records?.incomplete != true) recordUntil = Long.MAX_VALUE
                else if (recordUntil == Long.MAX_VALUE) recordUntil = now() + videoIdleMs
            }
            if (step == Step.REFUSED && !sending) return finish()
            var localOps = if (sending) OP_WRITE else 0
            if (step == Step.STREAM) {
                if (serverEof && !sending && !clientFinSent) {
                    client.socket().shutdownOutput()
                    clientFinSent = true
                }
                if (!clientEof && up.hasRemaining()) localOps = localOps or OP_READ
                var remoteOps = if (down.hasRemaining() && !serverEof) OP_READ else 0
                if (!inspect && !spacing && up.position() != 0) remoteOps = remoteOps or OP_WRITE
                if (clientEof && !sentFin && up.position() == 0) {
                    remote?.socket()?.shutdownOutput()
                    sentFin = true
                }
                if (sentFin && clientFinSent) return finish()
                remoteKey?.interestOps(remoteOps)
            } else if (!sending && step != Step.CONNECTING && up.hasRemaining()) localOps = localOps or OP_READ
            localKey.interestOps(localOps)
        }

        /** The TCP association owns both datagram sockets. Replies only go to its local peer. */
        private inner class UdpBridge {
            val local = DatagramChannel.open()
            private var internet: DatagramChannel? = null
            private val dns = DnsObserver(addresses)
            private var peer: InetSocketAddress? = null
            private val sent = object : LinkedHashMap<InetSocketAddress, Long>(16, .75f, true) {
                override fun removeEldestEntry(eldest: MutableMap.MutableEntry<InetSocketAddress, Long>?) = size > 64
            }

            fun open() {
                local.socket().bind(InetSocketAddress(loopback, 0))
                register(local, OP_READ)
                val out = DatagramChannel.open()
                internet = out
                out.socket().bind(InetSocketAddress(0))
                register(out, OP_READ)
            }

            fun close() {
                runCatching { local.close() }
                runCatching { internet?.close() }
            }

            fun forward(source: DatagramChannel) {
                packet.clear()
                val isClient = source === local
                if (!isClient) packet.position(22)
                val addr = source.receive(packet) as? InetSocketAddress ?: return
                packet.flip()
                if (isClient) {
                    if (!addr.address.isLoopbackAddress || (peer != null && peer != addr)) return
                    val b = packet.array()
                    if (packet.limit() < 10 || b.u16(0) != 0 || b.byte(2) != 0) return
                    val n = when (b.byte(3)) { 1 -> 4; 4 -> 16; else -> return }
                    if (packet.limit() < 6 + n) return
                    val dest = InetSocketAddress(InetAddress.getByAddress(b.copyOfRange(4, 4 + n)), b.u16(4 + n))
                    if (!allowed(dest) || (blockQuic && dest.port == 443)) return
                    peer = addr
                    packet.position(6 + n)
                    if (adaptive && dest.port == 53 && dest.address in dnsServers) {
                        dns.observe(dest, b, packet.position(), packet.limit(), false, now())
                    }
                    val target = endpoint(dest)
                    if ((internet?.send(packet, target) ?: 0) > 0) sent[target] = now()
                } else {
                    val receiver = peer ?: return
                    if (now() - (sent[addr] ?: return) > 120_000L) return
                    if (adaptive && addr.port == 53 && addr.address in dnsServers) {
                        dns.observe(addr, packet.array(), 22, packet.limit(), true, now())
                        dnsAnswers++
                    }
                    if (addr.port == 443) udpResponses++
                    val bytes = addr.address.address
                    val start = 22 - bytes.size - 6
                    packet.position(start)
                    packet.putInt(if (bytes.size == 4) 1 else 4)
                    packet.put(bytes)
                    packet.putShort(addr.port.toShort())
                    packet.position(start)
                    local.send(packet, receiver)
                }
            }
        }
    }

    /** Used by the explicit in-app diagnostic, with the same authentication as the TUN. */
    fun connect(target: InetSocketAddress, probeAddress: Boolean = false): Socket {
        val socket = Socket()
        try {
            socket.soTimeout = 5000
            socket.connect(InetSocketAddress(loopback, port), 1500)
            val input = java.io.DataInputStream(socket.getInputStream())
            val output = java.io.DataOutputStream(socket.getOutputStream())
            output.write(byteArrayOf(5, 1, 2))
            check(input.readUnsignedShort() == 0x0502)
            output.write(byteArrayOf(1, 2, 122, if (probeAddress) 116 else 99, password.length.toByte()))
            output.writeBytes(password)
            check(input.readUnsignedShort() == 0x0100)
            val bytes = target.address.address
            output.write(byteArrayOf(5, 1, 0, if (bytes.size == 4) 1 else 4))
            output.write(bytes)
            output.writeShort(target.port)
            val response = ByteArray(10)
            input.readFully(response)
            check(response.byte(1) == 0)
            return socket
        } catch (e: Exception) {
            socket.close()
            throw e
        }
    }

    private fun allowed(addr: InetSocketAddress) = addr.port != 0 &&
        !addr.address.isLoopbackAddress && !addr.address.isAnyLocalAddress && !addr.address.isMulticastAddress
}

private fun ByteBuffer.consume(n: Int) {
    flip()
    position(n)
    compact()
}

private fun ByteBuffer.flushTo(channel: SocketChannel) {
    flip()
    channel.write(this)
    if (hasRemaining()) compact() else clear()
}
