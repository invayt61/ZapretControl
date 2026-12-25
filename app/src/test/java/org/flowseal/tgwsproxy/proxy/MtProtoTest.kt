// Adapted from ihtfw/tg-ws-proxy-android @9603b85. See assets/tg-ws-proxy-MIT.txt.
package org.flowseal.tgwsproxy.proxy

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import io.github.invayt61.zapretcontrol.core.TelegramMobile
import io.github.invayt61.zapretcontrol.core.TgWsProxy

/** A Telegram client and a Telegram server, simulated, on both sides of the proxy's crypto. */
class MtProtoTest {

    private val secret = Bytes.fromHex("0123456789abcdef0123456789abcdef")

    @Test
    fun mobileFallbackRequiresExplicitOptInAndSingleValidatedPhysicalNetwork() {
        for (mask in 0 until 64) {
            fun flag(bit: Int) = (mask and (1 shl bit)) != 0
            assertEquals("mask=$mask", mask == 39,
                TelegramMobile.eligible(flag(0), flag(1), flag(2), flag(3), flag(4), flag(5)))
        }
    }

    @Test
    fun failedDirectConnectionBackoffExpiresAndWifiStopsAllExternalSelection() {
        var time = 0L
        var allowed = false
        val pool = TelegramMobile(okhttp3.OkHttpClient(), { allowed }, { time })
        assertTrue(pool.candidates(4).isEmpty())
        allowed = true
        assertTrue(pool.candidates(999).isEmpty())
        val choices = pool.candidates(4)
        assertEquals(2, choices.distinct().size)
        assertTrue(choices.all { it.startsWith("kws4.") && it.endsWith(".co.uk") })
        pool.success(4, choices[1])
        pool.success(4, "untrusted.invalid")
        assertEquals(choices[1], pool.candidates(4).first())
        pool.directFailed(4)
        assertFalse(pool.shouldTryDirect(4))
        assertTrue(pool.shouldTryDirect(2))
        time = 45000
        assertTrue(pool.shouldTryDirect(4))
        allowed = false
        assertTrue(pool.candidates(4).isEmpty())
    }

    @Test
    fun coldEndpointsShareOneBudgetAndVerifiedEndpointsStillNeedCellular() {
        var cell = true
        var time = 0L
        val pool = TelegramMobile(okhttp3.OkHttpClient(), { cell }, { time })
        val known = pool.candidates(2).first()
        val other = pool.candidates(4).first()
        repeat(8) { assertTrue(pool.reserve(2, known)) }
        assertFalse(pool.reserve(4, other))
        pool.success(2, known)
        assertTrue(pool.reserve(2, known))
        cell = false
        assertFalse(pool.reserve(2, known))
        cell = true
        time = 60_000L
        assertTrue(pool.reserve(4, other))
        assertFalse(pool.reserve(2, other))
        assertFalse(pool.reserve(2, "kws2.other.invalid"))
    }

    @Test(timeout = 5000)
    fun noThirdPartyConnectionsWhenMobileOptInIsOff() {
        val tries = java.util.concurrent.atomic.AtomicInteger()
        val out = object : okhttp3.WebSocket.Factory {
            override fun newWebSocket(request: okhttp3.Request, listener: okhttp3.WebSocketListener): okhttp3.WebSocket {
                tries.incrementAndGet()
                throw AssertionError("Off-network fallback")
            }
        }
        val pool = TelegramMobile(out, { false })
        val blocked = object : okhttp3.WebSocket.Factory {
            override fun newWebSocket(request: okhttp3.Request, listener: okhttp3.WebSocketListener): okhttp3.WebSocket {
                val ws = object : okhttp3.WebSocket {
                    override fun request() = request
                    override fun queueSize() = 0L
                    override fun send(text: String) = false
                    override fun send(bytes: okio.ByteString) = false
                    override fun close(code: Int, reason: String?) = true
                    override fun cancel() = Unit
                }
                listener.onFailure(ws, java.net.ConnectException(), null)
                return ws
            }
        }
        TgWsProxy(secret, 0, blocked, { pool }) { throw java.net.ConnectException() }.use { server ->
            server.start()
            java.net.Socket("127.0.0.1", server.localPort).use { client ->
                client.soTimeout = 2000
                client.getOutputStream().write(Client(secret, MtConst.PROTO_TAG_SECURE, 4).init)
                assertEquals(-1, client.getInputStream().read())
                assertEquals(1, server.authenticated.get())
                assertEquals(0, tries.get())
                assertEquals(0, server.cfAttempts.get())
            }
        }
    }

    @Test(timeout = 5000)
    fun localProxyAcceptsTelegramButRejectsWrongSecretAndNeverUsesExternalFallback() {
        val frames = java.util.concurrent.LinkedBlockingQueue<ByteArray>()
        val endpoint = java.util.concurrent.atomic.AtomicReference<String>()
        val fake = object : okhttp3.WebSocket.Factory {
            override fun newWebSocket(request: okhttp3.Request, listener: okhttp3.WebSocketListener): okhttp3.WebSocket {
                endpoint.set(request.url.host)
                val socket = object : okhttp3.WebSocket {
                    override fun request() = request
                    override fun queueSize() = 0L
                    override fun send(text: String): Boolean = error("text forbidden")
                    override fun send(bytes: okio.ByteString) = frames.offer(bytes.toByteArray())
                    override fun close(code: Int, reason: String?) = true
                    override fun cancel() = Unit
                }
                listener.onOpen(socket, okhttp3.Response.Builder().request(request)
                    .protocol(okhttp3.Protocol.HTTP_1_1).code(101).message("OK")
                    .header("Sec-WebSocket-Protocol", "binary").build())
                return socket
            }
        }
        val server = io.github.invayt61.zapretcontrol.core.TgWsProxy(secret, 0, fake) { error("No TCP expected") }
        val accept = server.start()
        server.use {
            java.net.Socket("127.0.0.1", server.localPort).use { bad ->
                bad.soTimeout = 1500
                bad.getOutputStream().write(Client(ByteArray(16), MtConst.PROTO_TAG_SECURE, 4).init)
                assertEquals(-1, bad.getInputStream().read())
                assertEquals(0, server.authenticated.get())
                assertNull(endpoint.get())
            }
            java.net.Socket("127.0.0.1", server.localPort).use { good ->
                val client = Client(secret, MtConst.PROTO_TAG_SECURE, 4)
                good.getOutputStream().write(client.init)
                val packet = byteArrayOf(8, 0, 0, 0) + Bytes.random(8)
                good.getOutputStream().write(client.enc.update(packet))
                val init = frames.poll(2, java.util.concurrent.TimeUnit.SECONDS)!!
                assertEquals(64, init.size)
                assertEquals(12, frames.poll(1, java.util.concurrent.TimeUnit.SECONDS)!!.size)
                assertEquals("kws4.web.telegram.org", endpoint.get())
                assertEquals(1, server.wsReady.get())
                assertEquals(1, server.authenticated.get())
                assertEquals(0, server.tcpReady.get())
                server.resetNetwork()
                good.soTimeout = 1500
                assertEquals(-1, good.getInputStream().read())
            }
        }
        accept.join(1000)
        assertFalse(accept.isAlive)
    }

    @Test
    fun privateLinkAndEndpoints() {
        val proxy = io.github.invayt61.zapretcontrol.core.TgWsProxy
        assertEquals("tg://proxy?server=127.0.0.1&port=1443&secret=dd" + Bytes.toHex(secret),
            proxy.proxyLink(secret))
        assertTrue(proxy.hosts(9999, false).isEmpty())
        assertEquals(listOf("kws2-1.web.telegram.org", "kws2.web.telegram.org"), proxy.hosts(2, true))
    }

    /** What a client builds for an MTProto proxy with [secret] (as tdesktop does). */
    private class Client(secret: ByteArray, tag: ByteArray, dcIdx: Int) {
        val init: ByteArray
        val enc: AesCtr
        val dec: AesCtr

        init {
            val rnd = Bytes.random(64)
            System.arraycopy(tag, 0, rnd, 56, 4)
            rnd[60] = (dcIdx and 0xFF).toByte()
            rnd[61] = ((dcIdx shr 8) and 0xFF).toByte()
            val encKey = Bytes.sha256(rnd.copyOfRange(8, 40), secret)
            val encIv = rnd.copyOfRange(40, 56)
            enc = AesCtr(encKey, encIv)
            val encrypted = enc.update(rnd)
            init = rnd.copyOf()
            System.arraycopy(encrypted, 56, init, 56, 8)
            val rev = Bytes.reversed(rnd.copyOfRange(8, 56))
            dec = AesCtr(Bytes.sha256(rev.copyOfRange(0, 32), secret), rev.copyOfRange(32, 48))
        }
    }

    @Test
    fun handshakeReadsDcAndTag() {
        for ((tag, dcIdx) in listOf(
            MtConst.PROTO_TAG_ABRIDGED to 2,
            MtConst.PROTO_TAG_INTERMEDIATE to -4,
            MtConst.PROTO_TAG_SECURE to 10003,
        )) {
            val c = Client(secret, tag, dcIdx)
            val hs = MtProto.tryHandshake(c.init, secret)
            assertNotNull(hs)
            assertEquals(kotlin.math.abs(dcIdx), hs!!.dc)
            assertEquals(dcIdx < 0, hs.isMedia)
            assertArrayEquals(tag, hs.protoTag)
        }
    }

    @Test
    fun wrongSecretIsRejected() {
        val c = Client(secret, MtConst.PROTO_TAG_SECURE, 2)
        assertNull(MtProto.tryHandshake(c.init, Bytes.fromHex("ffffffffffffffffffffffffffffffff")))
    }

    @Test
    fun relayInitAvoidsReservedPrefixesAndCarriesDc() {
        repeat(200) {
            val init = MtProto.generateRelayInit(MtConst.PROTO_TAG_SECURE, -2)
            assertFalse((init[0].toInt() and 0xFF) == 0xEF)
            assertFalse(MtConst.RESERVED_STARTS.any { Bytes.startsWith(init, it) })
            assertFalse(Bytes.startsWith(init, ByteArray(4), 4))
            // Telegram decrypts it with the raw key from the init itself
            val plain = AesCtr(init.copyOfRange(8, 40), init.copyOfRange(40, 56)).update(init)
            assertArrayEquals(MtConst.PROTO_TAG_SECURE, plain.copyOfRange(56, 60))
            assertEquals(-2, ((plain[60].toInt() and 0xFF) or (plain[61].toInt() shl 8)).toShort().toInt())
        }
    }

    @Test
    fun reencryptionRoundTrip() {
        val c = Client(secret, MtConst.PROTO_TAG_INTERMEDIATE, 2)
        val hs = MtProto.tryHandshake(c.init, secret)!!
        val relayInit = MtProto.generateRelayInit(hs.protoTag, 2)
        val ctx = MtProto.buildCryptoCtx(hs.prekeyAndIv, secret, relayInit)

        // Telegram's side of the relay connection
        val tgDec = AesCtr(relayInit.copyOfRange(8, 40), relayInit.copyOfRange(40, 56))
        tgDec.update(MtConst.ZERO_64)
        val rev = Bytes.reversed(relayInit.copyOfRange(8, 56))
        val tgEnc = AesCtr(rev.copyOfRange(0, 32), rev.copyOfRange(32, 48))

        for (size in listOf(1, 17, 4096, 70000)) {
            val up = Bytes.random(size)
            val onWire = c.enc.update(up)
            val toTelegram = ctx.tgEnc.update(ctx.cltDec.update(onWire))
            assertArrayEquals(up, tgDec.update(toTelegram))

            val down = Bytes.random(size)
            val fromTelegram = tgEnc.update(down)
            val toClient = ctx.cltEnc.update(ctx.tgDec.update(fromTelegram))
            assertArrayEquals(down, c.dec.update(toClient))
        }
    }

    @Test
    fun splitterCutsIntermediatePackets() {
        val s = MsgSplitter(MtConst.PROTO_INTERMEDIATE_INT)
        fun packet(n: Int): ByteArray {
            val p = ByteArray(4 + n)
            p[0] = n.toByte(); p[1] = (n shr 8).toByte()
            return p
        }
        val a = packet(8)
        val b = packet(300)
        val stream = a + b
        // cipher == plain here; the splitter cuts by the plain lengths
        val first = s.split(stream.copyOfRange(0, 20), stream.copyOfRange(0, 20))
        assertEquals(1, first.size)
        assertArrayEquals(a, first[0])
        val rest = s.split(stream.copyOfRange(20, stream.size), stream.copyOfRange(20, stream.size))
        assertEquals(1, rest.size)
        assertArrayEquals(b, rest[0])
        assertTrue(s.flush().isEmpty())
    }

    @Test
    fun splitterCutsAbridgedPackets() {
        val s = MsgSplitter(MtConst.PROTO_ABRIDGED_INT)
        val small = byteArrayOf(2) + ByteArray(8)
        val big = byteArrayOf(0x7F, 0x00, 0x01, 0x00) + ByteArray(256 * 4)
        val stream = small + big
        val parts = s.split(stream, stream)
        assertEquals(2, parts.size)
        assertArrayEquals(small, parts[0])
        assertArrayEquals(big, parts[1])
    }

}
