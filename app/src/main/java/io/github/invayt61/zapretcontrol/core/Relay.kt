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
private enum class Step { METHODS, AUTH, REQUEST, CONNECTING, STREAM, UDP, REFUSED }

/** One non-blocking pump for all connections. SOCKS is private to the bundled TUN adapter. */
internal class Relay(mode: String, private val blockQuic: Boolean,
                     private val firstResponseMs: Long = 1650,
                     private val endpoint: (InetSocketAddress) -> InetSocketAddress = { it }) : Closeable {
    private val selector = Selector.open()
    private val listener = ServerSocketChannel.open()
    private val sessions = mutableSetOf<Session>()
    private var sequence = 0L
    // Single selector thread. A transfer on one socket must not scan all idle sockets.
    private val timers = java.util.TreeSet(compareBy<Session> { it.scheduled }.thenBy { it.id })
    @Volatile private var memory = RouteMemory(mode)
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
        memory = RouteMemory(mode)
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
                            runCatching { session.retryHello() }.getOrDefault(false)
                        if (!replaced) session.finish(serverError)
                    }
                    reschedule(session)
                }
            }
        } finally {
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
        private val up = ByteBuffer.allocate(Hello.MAX_RECORD + 10)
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
        private var pending: Hello? = null
        private var selectedTable: RouteMemory? = null
        private var route = Route.PLAIN
        private val prefix = ByteArray(6)
        private var count = 0
        private var deadline = now() + 5000
        private var drainUntil = Long.MAX_VALUE
        val nextWakeup get() = minOf(deadline, drainUntil)
        private lateinit var destination: InetSocketAddress
        private var standaloneHello: ByteArray? = null
        private var secondAttempt = false
        private var clientFinSent = false
        var done = false

        fun finish(serverError: Boolean = false) {
            if (done) return
            done = true
            if (serverError && running) feedback(false)
            runCatching { client.close() }
            runCatching { remote?.close() }
            datagrams?.close()
        }

        fun expire() {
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
            // An incomplete or delayed first record is passed through unchanged.
            inspect = false
            feedback(false)
            deadline = Long.MAX_VALUE
            interests()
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
            feedback(false)
            if (table.select(hello.host, now()) == previous) return false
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
            pending = null
            standaloneHello = null
            selectedTable?.observe(hello.host, route, ok, now())
            selectedTable = null
            if (ok) {
                answers++
                if (secondAttempt) recovered++
            } else failures++
            if (!spacing) deadline = Long.MAX_VALUE
        }

        private fun sample(start: Int) {
            if (down.position() == start) return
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
            val table = memory
            selectedTable = table
            route = table.select(hello.host, now())
            if (table.automatic && !secondAttempt && !clientEof && hello.standalone) {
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
            deadline = responseDeadline()
        }

        private fun reply(code: Int, bound: Int = 0) {
            down.put(byteArrayOf(5, code.toByte(), 0, 1, 127, 0, 0, 1))
            down.putShort(bound.toShort())
            if (code != 0) step = Step.REFUSED
        }

        private fun openRemote() {
            val out = SocketChannel.open()
            remote = out
            remoteKey = register(out, OP_CONNECT)
            out.socket().tcpNoDelay = true
            inspect = destination.port == 443
            step = Step.CONNECTING
            deadline = now() + if (secondAttempt) 3500 else 10000
            if (out.connect(endpoint(destination))) connected()
        }

        private fun connected() {
            step = Step.STREAM
            deadline = Long.MAX_VALUE
            if (!secondAttempt) reply(0)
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
                        b.byte(3) == 99 && b.byte(4) == password.length)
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
                            openRemote()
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
                if (key.isWritable) {
                    down.flushTo(client)
                    if (down.position() == 0 && step != Step.STREAM && up.position() != 0) negotiate()
                }
                if (key.isReadable) {
                    // Reserve ten bytes for up to two extra TLS record headers.
                    if (inspect) up.limit(Hello.MAX_RECORD)
                    val len = client.read(up)
                    up.limit(up.capacity())
                    if (len != 0) standaloneHello = null
                    if (len < 0 && step != Step.STREAM) return finish()
                    if (step == Step.UDP) return finish()
                    if (len < 0) clientEof = true
                    if (step != Step.STREAM) negotiate()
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
                            deadline = now() + 12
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
                    val target = endpoint(dest)
                    if ((internet?.send(packet, target) ?: 0) > 0) sent[target] = now()
                } else {
                    val receiver = peer ?: return
                    if (now() - (sent[addr] ?: return) > 120_000L) return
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
    fun connect(target: InetSocketAddress): Socket {
        val socket = Socket()
        try {
            socket.soTimeout = 5000
            socket.connect(InetSocketAddress(loopback, port), 1500)
            val input = java.io.DataInputStream(socket.getInputStream())
            val output = java.io.DataOutputStream(socket.getOutputStream())
            output.write(byteArrayOf(5, 1, 2))
            check(input.readUnsignedShort() == 0x0502)
            output.write(byteArrayOf(1, 2, 122, 99, password.length.toByte()))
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
