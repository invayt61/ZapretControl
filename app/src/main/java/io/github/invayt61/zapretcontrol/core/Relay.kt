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
                     private val endpoint: (InetSocketAddress) -> InetSocketAddress = { it }) : Closeable {
    private val selector = Selector.open()
    private val listener = ServerSocketChannel.open()
    private val sessions = mutableSetOf<Session>()
    private val memory = RouteMemory(mode)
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

    fun run() {
        try {
            while (running) {
                val time = now()
                var nearest = Long.MAX_VALUE
                val iterator = sessions.iterator()
                while (iterator.hasNext()) {
                    val session = iterator.next()
                    if (session.deadline <= time) {
                        try { session.expire() } catch (_: Exception) { session.finish() }
                    }
                    if (session.done) iterator.remove() else nearest = minOf(nearest, session.deadline)
                }
                if (!running) break
                if (nearest == Long.MAX_VALUE) selector.select()
                else selector.select(maxOf(1L, nearest - now()))
                val selected = selector.selectedKeys().iterator()
                while (selected.hasNext() && running) {
                    val key = selected.next()
                    selected.remove()
                    if (!key.isValid) continue
                    if (key.channel() === listener) {
                        val client = listener.accept() ?: continue
                        if (sessions.size >= 256) client.close()
                        else try { sessions.add(Session(client)) } catch (_: Exception) { client.close() }
                        continue
                    }
                    val session = key.attachment() as Session
                    try { session.ready(key) } catch (_: Exception) { session.finish(key.channel() === session.remote) }
                }
            }
        } finally {
            sessions.forEach { it.finish() }
            sessions.clear()
            listener.close()
            selector.close()
        }
    }

    private inner class Session(private val client: SocketChannel) {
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
        private var spacing = false
        private var clientEof = false
        private var serverEof = false
        private var sentFin = false
        private var datagrams: UdpBridge? = null
        private var pending: Hello? = null
        private var route = Route.PLAIN
        private val prefix = ByteArray(6)
        private var count = 0
        var deadline = now() + 5000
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
            if (step != Step.STREAM) {
                finish()
                return
            }
            if (spacing) {
                spacing = false
                deadline = if (pending == null) Long.MAX_VALUE else now() + 4500
                interests()
                return
            }
            // An incomplete or delayed first record is passed through unchanged.
            inspect = false
            feedback(false)
            deadline = Long.MAX_VALUE
            interests()
        }

        private fun feedback(ok: Boolean) {
            val hello = pending ?: return
            pending = null
            memory.observe(hello.host, route, ok, now())
            if (ok) answers++ else failures++
            if (!spacing) deadline = Long.MAX_VALUE
        }

        private fun sample(start: Int) {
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
            route = memory.select(hello.host, now())
            if (route != Route.PLAIN) {
                val payload = hello.format(up.array(), n, route)
                // Never discard trailing records, including application data sent in the same read.
                if (payload.size > up.capacity()) return
                up.clear()
                up.put(payload)
                // Send the content type or the first record separately. Do not block other sockets.
                firstWrite = when (route) {
                    Route.RECORDS -> 1
                    Route.NAME -> hello.hostStart + hello.host.length / 2
                    else -> 0
                }
                framed++
            }
            pending = hello
            deadline = now() + 4500
        }

        private fun reply(code: Int, bound: Int = 0) {
            down.put(byteArrayOf(5, code.toByte(), 0, 1, 127, 0, 0, 1))
            down.putShort(bound.toShort())
            if (code != 0) step = Step.REFUSED
        }

        private fun connected() {
            step = Step.STREAM
            deadline = Long.MAX_VALUE
            reply(0)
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
                            val out = SocketChannel.open()
                            remote = out
                            remoteKey = register(out, OP_CONNECT)
                            out.socket().tcpNoDelay = true
                            inspect = target.port == 443
                            step = Step.CONNECTING
                            deadline = now() + 10000
                            if (out.connect(endpoint(target))) connected()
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
                    val len = client.read(up)
                    if (len < 0 && step != Step.STREAM) return finish()
                    if (step == Step.UDP) return finish()
                    if (len < 0) clientEof = true
                    if (step != Step.STREAM) negotiate()
                    else if (inspect) inspectFirst()
                }
            } else {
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
                            spacing = true
                            deadline = now() + 12
                        }
                    }
                }
                if (key.isReadable) {
                    val prev = down.position()
                    if (out.read(down) < 0) {
                        serverEof = true
                        feedback(false)
                    } else sample(prev)
                }
            }
            interests()
        }

        private fun interests() {
            val sending = down.position() != 0
            if ((serverEof || step == Step.REFUSED) && !sending) return finish()
            var localOps = if (sending) OP_WRITE else 0
            if (step == Step.STREAM) {
                if (!clientEof && up.hasRemaining() && !serverEof) localOps = localOps or OP_READ
                var remoteOps = if (down.hasRemaining() && !serverEof) OP_READ else 0
                if (!inspect && !spacing && up.position() != 0) remoteOps = remoteOps or OP_WRITE
                if (clientEof && !sentFin && up.position() == 0) {
                    remote?.socket()?.shutdownOutput()
                    sentFin = true
                }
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
