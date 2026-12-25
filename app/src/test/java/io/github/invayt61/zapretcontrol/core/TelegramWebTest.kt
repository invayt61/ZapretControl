package io.github.invayt61.zapretcontrol.core

import okhttp3.*
import okio.ByteString
import okio.ByteString.Companion.toByteString
import org.junit.Assert.*
import org.junit.Test
import java.io.DataInputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.nio.ByteBuffer
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/** All traffic terminates on loopback or in a fake WebSocket. */
class TelegramWebTest {
    private val dc = InetSocketAddress(InetAddress.getByName("149.154.167.51"), 443)
    private val loop = InetAddress.getByName("127.0.0.1")

    private class Fake : WebSocket.Factory, WebSocket {
        lateinit var target: Request
        lateinit var listener: WebSocketListener
        val sent = LinkedBlockingQueue<ByteString>()
        val started = java.util.concurrent.CountDownLatch(1)
        @Volatile var stopped = false
        override fun newWebSocket(request: Request, listener: WebSocketListener): WebSocket {
            target = request
            this.listener = listener
            started.countDown()
            return this
        }
        override fun request() = target
        override fun send(bytes: ByteString) = sent.offer(bytes)
        override fun send(text: String): Boolean = error("text forbidden")
        override fun close(code: Int, reason: String?) = true
        override fun cancel() { stopped = true }
        override fun queueSize() = 0L
        fun open(protocol: String = "binary") {
            listener.onOpen(this, Response.Builder().request(target).protocol(Protocol.HTTP_1_1)
                .code(101).message("Switching Protocols").header("Sec-WebSocket-Protocol", protocol).build())
        }
    }

    @Test fun onlyExactDefaultsMapToAnOfficialEndpoint() {
        val known = mapOf("149.154.175.50" to 1, "149.154.167.51" to 2, "95.161.76.100" to 2,
            "149.154.175.100" to 3, "149.154.167.91" to 4, "149.154.171.5" to 5)
        for ((ip, n) in known) {
            val mapped = TelegramTransport.dc(InetSocketAddress(InetAddress.getByName(ip),443))!!
            assertEquals(n, mapped.number)
            val fake = Fake()
            TelegramWeb {}.connect(mapped, true, fake)
            assertEquals("https://kws$n.web.telegram.org/apiws", fake.target.url.toString())
            assertEquals("binary", fake.target.header("Sec-WebSocket-Protocol"))
        }
        assertNull(TelegramTransport.dc(InetSocketAddress(InetAddress.getByName("149.154.167.52"),443)))
        assertNull(TelegramTransport.dc(InetSocketAddress(dc.address, 80)))
    }

    @Test fun throttleIsPerDcAndResetsAfterCooldownOrSuccess() {
        val b = TelegramTransport.Budget()
        val two = TelegramTransport.Dc.TWO
        assertEquals(true, b.take(two, 1))
        assertEquals(false, b.take(two, 2))
        assertNull(b.take(two, 3))
        assertNull(b.take(two, 60000))
        assertEquals(true, b.take(TelegramTransport.Dc.THREE, 4))
        assertEquals(true, b.take(two, 60001))
        b.success(two)
        assertEquals(true, b.take(two, 60002))
    }

    @Test fun noPayloadUntilCorrectProtocolAndNoText() {
        val fake = Fake()
        val ws = TelegramWeb {}
        ws.connect(TelegramTransport.Dc.TWO, false, fake)
        assertEquals("venus.web.telegram.org", fake.target.url.host)
        val data = ByteBuffer.allocate(16).put(67)
        assertFalse(ws.send(data))
        fake.open("text")
        assertFalse(ws.send(data))
        assertTrue(fake.stopped)
        assertTrue(fake.sent.isEmpty())
        assertEquals(1, data.position())
    }

    @Test fun incomingQueueStopsAtLimitAndPreservesOrder() {
        val fake = Fake()
        val ws = TelegramWeb {}
        ws.connect(TelegramTransport.Dc.TWO, true, fake)
        fake.open()
        val piece = ByteArray(16384) { it.toByte() }.toByteString()
        repeat(64) { ws.onMessage(fake, piece) }
        assertFalse(fake.stopped)
        ws.onMessage(fake, piece)
        assertTrue(fake.stopped)
        val b = ByteBuffer.allocate(17)
        assertEquals(17, ws.drain(b))
        assertArrayEquals(piece.toByteArray().take(17).toByteArray(), b.array())
        ws.cancel()
        assertEquals(0, ws.drain(ByteBuffer.allocate(20)))
    }

    @Test(timeout = 9000) fun selectorBridgesOpaqueBytesOnlyAfterFailedTcp() {
        val refusedPort = ServerSocket(0, 1, loop).use { it.localPort }
        val fake = Fake()
        val target = Relay("auto", false, telegramWeb = true, webFactory = fake) {
            InetSocketAddress(loop, refusedPort)
        }
        val pump = thread(isDaemon = true) { target.run() }
        try {
            target.connect(dc).use { client ->
                val data = ByteArray(96) { it.toByte() }
                client.getOutputStream().write(data)
                assertTrue(fake.started.await(4200, TimeUnit.MILLISECONDS))
                assertNull(fake.sent.poll())
                fake.open()
                assertEquals(data.toByteString(), fake.sent.poll(2, TimeUnit.SECONDS))
                val second = ByteArray(29000) { (it * 17).toByte() }
                fake.listener.onMessage(fake, data.toByteString())
                fake.listener.onMessage(fake, second.toByteString())
                val received = ByteArray(data.size + second.size)
                DataInputStream(client.getInputStream()).readFully(received)
                assertArrayEquals(data + second, received)
                assertEquals(1L, target.webMeter.opened)
                assertEquals(1L, target.webMeter.connected)
                assertEquals(1L, target.webMeter.replies)
                assertEquals(received.size.toLong(), target.webMeter.bytes)
                fake.listener.onClosing(fake, 1000, "")
                assertEquals(-1, client.getInputStream().read())
                assertTrue(fake.sent.isEmpty())
            }
        } finally { target.close(); pump.join(2000) }
        assertFalse(pump.isAlive)
        assertTrue(fake.stopped)
    }
}
