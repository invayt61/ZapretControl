package io.github.invayt61.zapretcontrol.core

import org.junit.Assert.*
import org.junit.Test
import java.io.*
import java.net.*
import java.nio.ByteBuffer
import kotlin.concurrent.thread
import kotlin.random.Random

class CoreTest {
    private fun hello(host: String = "example.org", tail: ByteArray = byteArrayOf()): ByteArray {
        val name = host.toByteArray()
        val end = 61 + name.size
        return ByteBuffer.allocate(end + tail.size).apply {
            put(byteArrayOf(22, 3, 1))
            putShort((end - 5).toShort())
            put(1); put(0); putShort((end - 9).toShort())
            put(byteArrayOf(3, 3)); put(ByteArray(32)); put(0)
            putShort(2); putShort(0x1301); put(1); put(0)
            putShort((9 + name.size).toShort())
            putShort(0); putShort((5 + name.size).toShort()); putShort((3 + name.size).toShort())
            put(0); putShort(name.size.toShort()); put(name); put(tail)
        }.array()
    }

    @Test fun framingPreservesAllBytesIncludingFollowingRecords() {
        val tail = byteArrayOf(23, 3, 3, 0, 3, 2, 1, 0)
        val input = hello("www.Example.org", tail)
        val h = Hello.parse(input, input.size)!!
        assertEquals("www.example.org", h.host)
        for (route in Route.values()) {
            val result = h.format(input, input.size, route)
            var cursor = 0
            val joined = ByteArrayOutputStream()
            while (result.byte(cursor) == 22) {
                val n = result.u16(cursor + 3)
                assertTrue(n > 0)
                joined.write(result, cursor + 5, n)
                cursor += 5 + n
            }
            assertArrayEquals(input.copyOfRange(5, h.end), joined.toByteArray())
            assertArrayEquals(tail, result.copyOfRange(cursor, result.size))
        }
    }

    @Test fun handlesEveryTruncation() {
        val b = hello()
        for (i in b.indices) assertNull(Hello.parse(b.copyOf(i), i))
        assertEquals(b.size, Hello.expected(b, 5))
        assertNull(Hello.parse(b, b.size + 1))
    }

    @Test fun rejectsMalformedLengthsAndUnknownTraffic() {
        for (offset in listOf(0, 1, 3, 5, 6, 8, 43, 44, 48, 50, 54, 56, 58, 60)) {
            val b = hello()
            b[offset] = -1
            assertNull("at $offset", Hello.parse(b, b.size))
        }
        assertNull(Hello.parse(hello("a/b"), hello("a/b").size))
        assertEquals(-1, Hello.expected("GET /".toByteArray(), 5))
    }

    @Test fun boundedMutationsNeverThrow() {
        val random = Random(15)
        repeat(4000) {
            val b = hello()
            repeat(3) { b[random.nextInt(b.size)] = random.nextInt(256).toByte() }
            Hello.parse(b, b.size)?.format(b, b.size, Route.RECORDS)
        }
    }

    @Test fun oneSiteDoesNotChangeOtherRoutesOrAnotherNetwork() {
        val wifi = RouteMemory("auto")
        val mobile = RouteMemory("auto")
        wifi.observe("a", Route.RECORDS, false, 1)
        assertEquals(Route.TCP, wifi.select("a", 100))
        assertEquals(Route.RECORDS, mobile.select("a", 100))
        assertEquals(Route.RECORDS, wifi.select("b", 100))
        wifi.observe("a", Route.TCP, true, 200)
        wifi.observe("a", Route.RECORDS, false, 300)
        assertEquals(Route.TCP, wifi.select("a", 90_000))
        assertEquals(Route.RECORDS, wifi.select("a", 1_900_000))
    }

    @Test fun manualSelectionNeverChanges() {
        val m = RouteMemory("plain")
        m.observe("site", Route.PLAIN, false, 12)
        assertEquals(Route.PLAIN, m.select("site", 14))
    }

    @Test fun evictsOldestAndExpiresFailures() {
        val m = RouteMemory("auto")
        repeat(257) { m.observe("test$it", Route.RECORDS, false, 1) }
        assertEquals(Route.RECORDS, m.select("test0", 10))
        assertEquals(Route.TCP, m.select("test1", 10))
        assertEquals(Route.RECORDS, m.select("test1", 60_001))
    }

    private val local = InetAddress.getByAddress(byteArrayOf(127, 0, 0, 1))

    private fun withRelay(target: InetSocketAddress? = null, mode: String = "auto", waitMs: Long = 1650, block: (Relay) -> Unit) {
        // Tests stay on loopback. The target substitution happens after normal address validation.
        val relay = Relay(mode, true, waitMs) { target ?: it }
        val pump = thread(isDaemon = true) { relay.run() }
        try {
            block(relay)
        } finally {
            relay.close()
            pump.join(2000)
            assertFalse("Selector did not wake up", pump.isAlive)
        }
    }

    @Test(timeout = 6000) fun rejectsUnauthenticatedClientsAndStopsWhenIdle() = withRelay { relay ->
        Socket(local, relay.port).use { client ->
            client.soTimeout = 1500
            client.getOutputStream().write(byteArrayOf(5, 1, 0))
            assertEquals(-1, client.getInputStream().read())
        }
    }

    @Test(timeout = 6000) fun rejectsWrongSessionPassword() = withRelay { relay ->
        Socket(local, relay.port).use { client ->
            client.soTimeout = 1500
            val input = DataInputStream(client.getInputStream())
            val output = client.getOutputStream()
            output.write(byteArrayOf(5, 1, 2))
            assertEquals(0x0502, input.readUnsignedShort())
            output.write(byteArrayOf(1, 2, 122, 99, 48) + ByteArray(48))
            assertEquals(0x0101, input.readUnsignedShort())
        }
    }

    private val fake = InetAddress.getByAddress(byteArrayOf(192.toByte(), 0, 2, 1))

    @Test(timeout = 7000) fun fullDuplexAndBackpressure() {
        ServerSocket(0, 1, local).use { server ->
            server.soTimeout = 2000
            withRelay(InetSocketAddress(local, server.localPort)) { relay ->
                relay.connect(InetSocketAddress(fake, 80)).use { client ->
                    server.accept().use { remote ->
                        remote.soTimeout = 2000
                        val payload = Random(7).nextBytes(131072)
                        client.getOutputStream().write(payload)
                        val received = ByteArray(payload.size)
                        DataInputStream(remote.getInputStream()).readFully(received)
                        assertArrayEquals(payload, received)
                        remote.getOutputStream().write(payload)
                        DataInputStream(client.getInputStream()).readFully(received)
                        assertArrayEquals(payload, received)
                    }
                }
            }
        }
    }

    @Test(timeout = 7000) fun partialHelloAndSplitResponse() {
        ServerSocket(0, 1, local).use { server ->
            server.soTimeout = 2000
            withRelay(InetSocketAddress(local, server.localPort)) { relay ->
                relay.connect(InetSocketAddress(fake, 443)).use { client ->
                    server.accept().use { remote ->
                        remote.soTimeout = 2000
                        val b = hello()
                        client.getOutputStream().write(b, 0, 4)
                        client.getOutputStream().write(b, 4, b.size - 4)
                        val bytes = ByteArray(b.size + 10)
                        DataInputStream(remote.getInputStream()).readFully(bytes)
                        assertArrayEquals(Hello.parse(b, b.size)!!.format(b, b.size, Route.RECORDS), bytes)
                        remote.getOutputStream().write(byteArrayOf(22, 3, 3))
                        val read = DataInputStream(client.getInputStream())
                        read.readFully(ByteArray(3))
                        remote.getOutputStream().write(byteArrayOf(0, 20, 2))
                        read.readFully(ByteArray(3))
                        assertEquals(1L, relay.answers)
                        assertEquals(1L, relay.framed)
                    }
                }
            }
        }
    }

    @Test(timeout = 7000) fun incompleteRecordIsReleasedWithoutCorruption() {
        ServerSocket(0, 1, local).use { server ->
            server.soTimeout = 2000
            withRelay(InetSocketAddress(local, server.localPort)) { relay ->
                relay.connect(InetSocketAddress(fake, 443)).use { client ->
                    server.accept().use { remote ->
                        remote.soTimeout = 2000
                        val b = hello().copyOf(10)
                        client.getOutputStream().write(b)
                        val received = ByteArray(b.size)
                        DataInputStream(remote.getInputStream()).readFully(received)
                        assertArrayEquals(b, received)
                        assertEquals(0L, relay.framed)
                    }
                }
            }
        }
    }

    @Test(timeout = 7000) fun udpReplyTravelsOnlyOnItsAssociation() {
        DatagramSocket(0, local).use { server ->
            server.soTimeout = 2000
            withRelay(InetSocketAddress(local, server.localPort)) { relay ->
                Socket(local, relay.port).use { control ->
                    control.soTimeout = 2000
                    val input = DataInputStream(control.getInputStream())
                    val out = control.getOutputStream()
                    out.write(byteArrayOf(5, 1, 2))
                    assertEquals(0x0502, input.readUnsignedShort())
                    out.write(byteArrayOf(1, 2, 122, 99, 48) + relay.password.toByteArray())
                    assertEquals(0x0100, input.readUnsignedShort())
                    out.write(byteArrayOf(5, 3, 0, 1, 0, 0, 0, 0, 0, 0))
                    val reply = ByteArray(10)
                    input.readFully(reply)
                    DatagramSocket(0, local).use { client ->
                        client.soTimeout = 2000
                        val payload = "ping".toByteArray()
                        val wire = byteArrayOf(0, 0, 0, 1) + fake.address + byteArrayOf(0, 53) + payload
                        client.send(DatagramPacket(wire, wire.size, local, reply.u16(8)))
                        val incoming = DatagramPacket(ByteArray(100), 100)
                        server.receive(incoming)
                        assertArrayEquals(payload, incoming.data.copyOf(incoming.length))
                        server.send(incoming)
                        val result = DatagramPacket(ByteArray(100), 100)
                        client.receive(result)
                        assertArrayEquals(payload, result.data.copyOfRange(10, result.length))
                    }
                }
            }
        }
    }

    private fun Socket.receiveBytes(n: Int) = ByteArray(n).also { DataInputStream(getInputStream()).readFully(it) }

    private fun testHandshake(mode: String = "auto", test: (Relay, ServerSocket, Socket, Socket) -> Unit) {
        ServerSocket(0, 3, local).use { server ->
            server.soTimeout = 2000
            withRelay(InetSocketAddress(local, server.localPort), mode, 300) { relay ->
                relay.connect(InetSocketAddress(fake, 443)).use { client ->
                    server.accept().use { remote ->
                        remote.soTimeout = 2000
                        test(relay, server, client, remote)
                    }
                }
            }
        }
    }

    private val answer = byteArrayOf(22, 3, 3, 0, 20, 2)

    @Test(timeout = 5000) fun noResponseRetriesOnlyHelloAndKeepsClientSocket() = testHandshake { relay, server, client, first ->
        val b = hello()
        client.getOutputStream().write(b)
        first.receiveBytes(b.size + 10)
        server.accept().use { other ->
            other.soTimeout = 2000
            assertArrayEquals(b, other.receiveBytes(b.size))
            other.getOutputStream().write(answer)
            assertArrayEquals(answer, client.receiveBytes(answer.size))
            assertEquals(1L, relay.retries)
            assertEquals(1L, relay.recovered)
            assertEquals(1L, relay.failures)
            val payload = Random(23).nextBytes(65536)
            client.getOutputStream().write(payload)
            assertArrayEquals(payload, other.receiveBytes(payload.size))
            assertEquals(-1, first.getInputStream().read())
        }
    }

    @Test(timeout = 5000) fun eofDoesNotRetryMoreThanOnce() = testHandshake { relay, server, client, first ->
        val b = hello()
        client.getOutputStream().write(b)
        first.receiveBytes(b.size + 10)
        first.shutdownOutput()
        server.accept().use { other ->
            other.soTimeout = 2000
            assertArrayEquals(b, other.receiveBytes(b.size))
            other.shutdownOutput()
            assertEquals(-1, client.getInputStream().read())
            assertEquals(1L, relay.retries)
            assertEquals(0L, relay.recovered)
        }
    }

    @Test(timeout = 5000) fun neverResendsTrailingTraffic() = testHandshake { relay, _, client, remote ->
        val b = hello(tail = byteArrayOf(23, 3, 3, 0, 3, 1, 2, 3))
        client.getOutputStream().write(b)
        remote.receiveBytes(b.size + 10)
        remote.shutdownOutput()
        assertEquals(-1, client.getInputStream().read())
        assertEquals(0L, relay.retries)
    }

    @Test(timeout = 5000) fun anyLaterClientBytesDisableRetry() = testHandshake { relay, _, client, remote ->
        val b = hello()
        client.getOutputStream().write(b)
        remote.receiveBytes(b.size + 10)
        client.getOutputStream().write(17)
        assertEquals(17, remote.getInputStream().read())
        remote.shutdownOutput()
        assertEquals(-1, client.getInputStream().read())
        assertEquals(0L, relay.retries)
    }

    @Test(timeout = 5000) fun firstServerByteCommitsToOriginalConnection() = testHandshake { relay, _, client, remote ->
        val b = hello()
        client.getOutputStream().write(b)
        remote.receiveBytes(b.size + 10)
        remote.getOutputStream().write(22)
        assertEquals(22, client.getInputStream().read())
        remote.shutdownOutput()
        assertEquals(-1, client.getInputStream().read())
        assertEquals(0L, relay.retries)
    }

    @Test(timeout = 5000) fun manualRouteNeverRetries() = testHandshake("tcp") { relay, _, client, remote ->
        val b = hello()
        client.getOutputStream().write(b)
        assertArrayEquals(b, remote.receiveBytes(b.size))
        remote.shutdownOutput()
        assertEquals(-1, client.getInputStream().read())
        assertEquals(0L, relay.retries)
    }

    @Test(timeout = 5000) fun finFromOneSideDoesNotTruncateOtherDirection() = testHandshake { _, _, client, remote ->
        remote.getOutputStream().write(42)
        remote.shutdownOutput()
        assertEquals(42, client.getInputStream().read())
        assertEquals(-1, client.getInputStream().read())
        val data = Random(12).nextBytes(98304)
        client.getOutputStream().write(data)
        client.shutdownOutput()
        assertArrayEquals(data, remote.receiveBytes(data.size))
        assertEquals(-1, remote.getInputStream().read())
    }

    @Test fun resumptionAndEarlyDataAreExcludedEvenAfterSni() {
        for (kind in listOf(35, 41, 42)) {
            val src = hello()
            val b = src + byteArrayOf(0, kind.toByte(), 0, 1, 0)
            for (offset in listOf(3, 7, 50)) ByteBuffer.wrap(b).putShort(offset, (src.u16(offset) + 5).toShort())
            assertFalse(Hello.parse(b, b.size)!!.standalone)
        }
    }

    @Test fun oneCharacterNameCannotProduceEmptyRecord() {
        val b = hello("a")
        val wire = Hello.parse(b, b.size)!!.format(b, b.size, Route.RECORDS)
        var offset = 0
        while (offset < wire.size) {
            val n = wire.u16(offset + 3)
            assertTrue(n > 0)
            offset += n + 5
        }
        assertEquals(wire.size, offset)
    }

    @Test(timeout = 7000) fun switchingModeKeepsOpenStreamAndForgetsStaleFeedback() =
        testHandshake { relay, server, client, first ->
            val b = hello()
            client.getOutputStream().write(b)
            first.receiveBytes(b.size + 10)
            relay.changeMode("plain")
            first.getOutputStream().write(answer)
            assertArrayEquals(answer, client.receiveBytes(answer.size))
            relay.connect(InetSocketAddress(fake, 443)).use { next ->
                server.accept().use { remote ->
                    remote.soTimeout = 2000
                    next.getOutputStream().write(b)
                    assertArrayEquals(b, remote.receiveBytes(b.size))
                }
            }
            client.getOutputStream().write(91)
            assertEquals(91, first.getInputStream().read())
            assertEquals(0L, relay.retries)
        }

    @Test(timeout = 7000) fun incompleteFirstRecordDoesNotBlockOtherStreams() {
        ServerSocket(0, 16, local).use { server ->
            server.soTimeout = 2000
            withRelay(InetSocketAddress(local, server.localPort)) { relay ->
                val clients = mutableListOf<Socket>()
                val remotes = mutableListOf<Socket>()
                try {
                    repeat(10) {
                        clients += relay.connect(InetSocketAddress(fake, 443))
                        remotes += server.accept().apply { soTimeout = 2000 }
                    }
                    val b = hello().copyOf(10)
                    clients.forEach { it.getOutputStream().write(b) }
                    relay.connect(InetSocketAddress(fake, 80)).use { http ->
                        server.accept().use { peer ->
                            peer.soTimeout = 1500
                            http.getOutputStream().write(65)
                            assertEquals(65, peer.getInputStream().read())
                        }
                    }
                    remotes.forEach { assertArrayEquals(b, it.receiveBytes(b.size)) }
                    assertEquals(0L, relay.retries)
                } finally {
                    (clients + remotes).forEach { it.close() }
                }
            }
        }
    }

    @Test(timeout = 5000) fun noRetryAfterClientFin() = testHandshake { relay, _, client, remote ->
        val b = hello()
        client.getOutputStream().write(b)
        client.shutdownOutput()
        remote.receiveBytes(b.size + 10)
        assertEquals(-1, remote.getInputStream().read())
        remote.shutdownOutput()
        assertEquals(-1, client.getInputStream().read())
        assertEquals(0L, relay.retries)
    }

    @Test(timeout = 7000) fun selectedAddressRequiresExactTlsNameAndPreservesWirePayload() {
        val a = InetAddress.getByAddress(byteArrayOf(11,2,3,4))
        val b = InetAddress.getByAddress(byteArrayOf(11,2,3,5))
        val destinations = java.util.concurrent.LinkedBlockingQueue<InetAddress>()
        ServerSocket(0, 8, local).use { server ->
            server.soTimeout = 1500
            val relay = Relay("auto", false) {
                destinations.offer(it.address)
                InetSocketAddress(local, server.localPort)
            }
            val pump = thread(isDaemon = true) { relay.run() }
            try {
                relay.resolved("discord.com", listOf(a,b))
                relay.measured("discord.com", b, true)
                fun send(host: String, expected: InetAddress, exact: Boolean = false) {
                    relay.connect(InetSocketAddress(a,443), exact).use { client ->
                        val data = hello(host)
                        client.getOutputStream().write(data)
                        server.accept().use { out ->
                            out.soTimeout = 1500
                            assertEquals(expected, destinations.poll())
                            assertArrayEquals(Hello.parse(data, data.size)!!.format(data, data.size, Route.RECORDS),
                                out.receiveBytes(data.size + 10))
                            out.getOutputStream().write(answer)
                            assertArrayEquals(answer, client.receiveBytes(answer.size))
                        }
                    }
                }
                send("discord.com",b)
                send("other.example",a)
                send("discord.com",a,true)
                relay.changeMode("records")
                send("discord.com",a)
                assertEquals(1L, relay.switched)
            } finally { relay.close(); pump.join(2000) }
        }
    }

    @Test fun telegramPortRuleExcludesWebsitesAndOtherTraffic() {
        val dc = InetAddress.getByName("149.154.167.51")
        assertTrue(TelegramTransport.matches(InetSocketAddress(dc, 443)))
        assertFalse(TelegramTransport.matches(InetSocketAddress(dc, 80)))
        assertFalse(TelegramTransport.matches(InetSocketAddress(dc, 5222)))
        assertFalse(TelegramTransport.matches(InetSocketAddress(InetAddress.getByName("149.154.167.99"), 443)))
        assertFalse(TelegramTransport.binaryStream("GET / HTTP/1.1".toByteArray().copyOf(100)))
        assertFalse(TelegramTransport.binaryStream(hello("telegram.org").copyOf(120)))
        assertFalse(TelegramTransport.binaryStream(ByteArray(63)))
    }

    @Test(timeout = 9000) fun telegramRetriesOnlyUnconnectedSocketAndNeverReplaysTheStream() =
        checkTelegramRetry(true)

    @Test(timeout = 9000) fun telegramCanRetryExactlyOneOtherAddressOnSameDc() =
        checkTelegramRetry(false)

    @Test fun dcFallbackNeverCrossesTheDcBoundaryOrChangesPort() {
        val first = InetSocketAddress(InetAddress.getByName("149.154.167.51"), 443)
        val second = InetSocketAddress(InetAddress.getByName("95.161.76.100"), 443)
        assertEquals(second, TelegramTransport.peer(first))
        assertEquals(first, TelegramTransport.peer(second))
        for (port in listOf(80, 5222, 8443)) assertNull(TelegramTransport.peer(InetSocketAddress(first.address, port)))
        for (ip in listOf("149.154.167.91", "149.154.167.50", "149.154.175.50", "95.161.76.101")) {
            assertNull(TelegramTransport.peer(InetSocketAddress(InetAddress.getByName(ip),443)))
        }
    }

    @Test(timeout = 9000) fun directRetryDoesNotReplayOrUseAnUnrelatedDc() =
        checkTelegramRetry(false, true)

    @Test fun directAlternativesAreBoundedAndIsolated() {
        fun addr(ip: String, port: Int = 443) = InetSocketAddress(InetAddress.getByName(ip), port)
        val first = addr("149.154.167.51")
        val other = addr("149.154.167.91")
        val web = addr("149.154.167.50", 80)
        val direct = TelegramTransport.Direct()
        assertNull(direct.choose(addr("149.154.167.99"), 0))
        assertNull(direct.choose(addr("149.154.167.51", 5222), 0))
        assertEquals(web, direct.choose(first, 0))
        assertEquals(addr("149.154.167.51", 80), direct.choose(first, 1))
        assertEquals(web, direct.choose(first, 2))
        assertEquals(addr("95.161.76.100", 80), direct.choose(addr("95.161.76.100"), 3))
        assertNull(direct.choose(first, 59999))
        assertEquals(addr("149.154.167.91", 80), direct.choose(other, 4))
        assertEquals(web, direct.choose(first, 60000))
        direct.received(first)
        assertEquals(web, direct.choose(first, 60001))
    }

    @Test fun networkSettingsDoNotShareQuicKeys() {
        assertEquals("block_quic", NetworkPlan.quicKey(NetworkPlan.OTHER))
        assertNotEquals(NetworkPlan.quicKey(NetworkPlan.MOBILE), NetworkPlan.quicKey(NetworkPlan.WIFI))
    }

    private fun checkTelegramRetry(usePort: Boolean, direct: Boolean = false) {
        val dc = InetAddress.getByName("149.154.167.51")
        val original = InetSocketAddress(dc, 443)
        val alternate = if (direct) InetSocketAddress(InetAddress.getByName("149.154.167.50"), 80)
            else if (usePort) InetSocketAddress(dc, 5222)
            else InetSocketAddress(InetAddress.getByName("95.161.76.100"), 443)
        val destinations = java.util.concurrent.LinkedBlockingQueue<InetSocketAddress>()
        ServerSocket(0, 4, local).use { server ->
            server.soTimeout = 4500
            val unused = ServerSocket(0, 1, local).use { it.localPort }
            val relay = Relay("auto", false, telegramPorts = usePort, telegramDirect = direct) { dest ->
                destinations.offer(dest)
                InetSocketAddress(local, if (dest == original) unused else server.localPort)
            }
            val pump = thread(isDaemon = true) { relay.run() }
            try {
                relay.connect(InetSocketAddress(dc, 443)).use { client ->
                    val payload = ByteArray(96) { it.toByte() }
                    client.getOutputStream().write(payload)
                    server.accept().use { out ->
                        out.soTimeout = 1800
                        assertArrayEquals(payload, out.receiveBytes(payload.size))
                        out.getOutputStream().write(73)
                        assertEquals(73, client.getInputStream().read())
                    }
                    assertEquals(-1, client.getInputStream().read())
                    assertEquals(listOf(original, alternate), destinations.toList())
                    assertEquals(1L, relay.telegramConnections)
                    assertEquals(if (usePort) 1L else 0L, relay.telegramFallbacks)
                    assertEquals(if (usePort || direct) 0L else 1L, relay.telegramPeers)
                    assertEquals(if (direct) 1L else 0L, relay.dcWeb80.replies)
                    assertEquals(1L, relay.telegramReplies)
                }
            } finally { relay.close(); pump.join(2000) }
        }
    }

    @Test fun mediaNamesAndNetworkCountersExcludeUnrelatedDestinations() {
        val stats = FlowStats()
        assertSame(stats.video, stats.byHost("rr1.example.googlevideo.com"))
        assertSame(stats.youtube, stats.byHost("youtubei.googleapis.com"))
        assertNull(stats.byHost("othergooglevideo.com"))
        assertNull(stats.byHost("www.youtube.com.example"))
        for (ip in listOf("91.108.4.0", "91.108.59.255", "149.154.175.255", "91.105.193.20", "95.161.76.100")) {
            assertTrue(ip, FlowStats.telegramV4(InetAddress.getByName(ip)))
        }
        for (ip in listOf("91.108.24.0", "91.108.60.1", "149.154.159.255", "91.105.194.1", "95.161.76.101", "::1")) {
            assertFalse(ip, FlowStats.telegramV4(InetAddress.getByName(ip)))
        }
    }

    @Test(timeout = 9000) fun videoFailoverBeforeAnyConnectionKeepsAllClientBytes() {
        val host = "rr1.test.googlevideo.com"
        val a = InetAddress.getByName("11.2.3.4")
        val b = InetAddress.getByName("11.2.3.5")
        val destinations = java.util.concurrent.LinkedBlockingQueue<InetAddress>()
        ServerSocket(0, 4, local).use { server ->
            server.soTimeout = 4800
            val unused = ServerSocket(0, 1, local).use { it.localPort }
            val relay = Relay("auto", false) { dest ->
                destinations.offer(dest.address)
                InetSocketAddress(local, if (dest.address == a) unused else server.localPort)
            }
            val pump = thread(isDaemon = true) { relay.run() }
            try {
                relay.resolved(host, listOf(a, b))
                relay.connect(InetSocketAddress(a, 443)).use { client ->
                    val payload = hello(host, byteArrayOf(11,12,13))
                    client.getOutputStream().write(payload)
                    server.accept().use { out ->
                        out.soTimeout = 1600
                        val framed = Hello.parse(payload, payload.size)!!.format(payload, payload.size, Route.COMPACT)
                        assertArrayEquals(framed, out.receiveBytes(framed.size))
                        out.getOutputStream().write(answer)
                        assertArrayEquals(answer, client.receiveBytes(answer.size))
                    }
                    assertEquals(listOf(a, b), destinations.toList())
                    assertEquals(0L, relay.retries)
                    assertEquals(1L, relay.switched)
                    assertEquals(2L, relay.flows.video.opened)
                    assertEquals(1L, relay.flows.video.connected)
                    assertEquals(1L, relay.flows.video.replies)
                    assertEquals(answer.size.toLong(), relay.flows.video.bytes)
                }
            } finally { relay.close(); pump.join(2000) }
        }
    }

    @Test fun pacedRecordsPreserveBytesAndNeverSplitTrailingData() {
        for (host in listOf("a", "youtubei.googleapis.com", "rr1.test.googlevideo.com", "m.youtube.com")) {
            val tail = byteArrayOf(23,3,3,0,2,72,73)
            val payload = hello(host, tail)
            val h = Hello.parse(payload, payload.size)!!
            val pieces = h.format(payload, payload.size, Route.MEDIA)
            val first = Route.MEDIA.firstWrite(h)
            val second = Route.MEDIA.secondWrite(h)
            assertEquals(5 + pieces.u16(3), first)
            if (second != 0) assertEquals(5 + pieces.u16(first + 3), second)
            val last = first + second
            assertEquals(pieces.size - tail.size, last + 5 + pieces.u16(last + 3))
            assertArrayEquals(tail, pieces.takeLast(tail.size).toByteArray())
            assertArrayEquals(payload, h.format(payload, payload.size, Route.PACED))
        }
    }

    @Test fun mediaFallbackIsBoundToOneHostAndCyclesWithoutAffectingOtherSites() {
        val m = RouteMemory("auto")
        val host = "sample.googlevideo.com"
        for (route in listOf(Route.COMPACT, Route.MEDIA, Route.PACED, Route.RECORDS, Route.TCP, Route.NAME, Route.PLAIN)) {
            assertEquals(route, m.select(host, 50))
            m.observe(host, route, false, 50)
            assertEquals(Route.RECORDS, m.select("discord.com", 50))
        }
        assertEquals(Route.COMPACT, m.select(host, 50))
        assertEquals(Route.PLAIN, RouteMemory("plain").select(host, 50))
    }

    @Test fun cellularVideoReusesRecentSuccessButEventuallyFallsBack() {
        val host = "sample.googlevideo.com"
        val other = "next.googlevideo.com"
        val m = RouteMemory("auto", cellular = true)
        m.observe(host, Route.COMPACT, true, 0)
        m.observe(other, Route.COMPACT, false, 1)
        assertEquals(Route.COMPACT_SPLIT, m.select(other, 2))
        m.observe(other, Route.COMPACT_SPLIT, false, 3)
        assertEquals(Route.COMPACT, m.select(other, 4))
        m.observe(other, Route.COMPACT, false, 5)
        m.observe(other, Route.COMPACT_SPLIT, false, 6)
        assertEquals(Route.MEDIA, m.select(other, 7))
        assertEquals(Route.COMPACT, m.select(host, 7))
        m.observe(host, Route.COMPACT, true, 8)
        m.observe(other, Route.COMPACT, false, 91_000)
        m.observe(other, Route.COMPACT_SPLIT, false, 91_001)
        assertEquals(Route.MEDIA, m.select(other, 91_002))
        assertEquals(Route.RECORDS, m.select("example.org", 91_003))
        assertEquals(Route.PLAIN, RouteMemory("plain", true).select(host, 0))
        val b = hello(host)
        val h = Hello.parse(b, b.size)!!
        assertArrayEquals(h.format(b, b.size, Route.COMPACT), h.format(b, b.size, Route.COMPACT_SPLIT))
        assertEquals(1, Route.COMPACT_SPLIT.firstWrite(h))
        assertEquals(4, Route.COMPACT_SPLIT.secondWrite(h))
    }

    @Test fun oneLostConnectionDoesNotDiscardConfirmedVideoRoute() {
        val m = RouteMemory("auto")
        val host = "sample.googlevideo.com"
        m.observe(host, Route.COMPACT, true, 0)
        m.observe(host, Route.COMPACT, false, 1)
        assertEquals(Route.COMPACT, m.select(host, 2))
        m.observe(host, Route.COMPACT, false, 3)
        assertEquals(Route.MEDIA, m.select(host, 4))
        m.observe(host, Route.MEDIA, true, 5)
        m.observe(host, Route.COMPACT, false, 1_900_000)
        assertEquals(Route.MEDIA, m.select(host, 1_900_001))
    }

    @Test fun partialRecordsAreDistinguishedFromPausesAndUnknownFormats() {
        val first = byteArrayOf(22, 3, 3, 0, 1, 2)
        val data = byteArrayOf(23, 3, 3, 0, 3, 9, 8, 7)
        val stream = first + data + data
        for (split in 0..stream.size) {
            val monitor = VideoRecords()
            monitor.received(stream, 0, split)
            assertEquals(split in 11..13 || split in 19..21, monitor.incomplete)
            monitor.received(stream, split, stream.size)
            assertFalse(monitor.incomplete)
        }
        val malformed = VideoRecords()
        val broken = first + byteArrayOf(23, 3, 3, 127, 0) + stream
        malformed.received(broken, 0, broken.size - 1)
        assertFalse(malformed.incomplete)
    }

    @Test(timeout = 6000) fun videoTimeoutClosesOnlyTruncatedStreamWithoutReplaying() {
        ServerSocket(0, 3, local).use { server ->
            server.soTimeout = 1800
            val relay = Relay("auto", false, videoIdleMs = 250) { InetSocketAddress(local, server.localPort) }
            val pump = thread(isDaemon = true) { relay.run() }
            try {
                relay.connect(InetSocketAddress(fake, 443)).use { client ->
                    client.soTimeout = 1800
                    val b = hello("rr.test.googlevideo.com")
                    client.getOutputStream().write(b)
                    server.accept().use { remote ->
                        remote.soTimeout = 1800
                        val wire = Hello.parse(b, b.size)!!.format(b, b.size, Route.COMPACT)
                        assertArrayEquals(wire, remote.receiveBytes(wire.size))
                        val response = byteArrayOf(22, 3, 3, 0, 1, 2, 23, 3, 3, 0, 2, 9, 8)
                        remote.getOutputStream().write(response)
                        assertArrayEquals(response, client.receiveBytes(response.size))
                        Thread.sleep(400)
                        val short = byteArrayOf(23, 3, 3, 0, 4, 7)
                        remote.getOutputStream().write(short)
                        assertArrayEquals(short, client.receiveBytes(short.size))
                        assertEquals(-1, client.getInputStream().read())
                        assertEquals(1L, relay.videoStalls)
                        assertEquals(0L, relay.retries)
                    }
                }
            } finally { relay.close(); pump.join(1800) }
        }
    }

    @Test fun rotatedVideoEndpointBoundToVerifiedHostIpAndTtl() {
        val old = InetAddress.getByName("11.2.3.4")
        val fresh = InetAddress.getByName("11.2.3.5")
        val unrelated = InetAddress.getByName("11.2.3.6")
        val name = "rr1.test.googlevideo.com"
        val p = hello(name)
        val h = Hello.parse(p, p.size)!!
        val group = DnsObserver.Answer(listOf(fresh), 2000)
        val book = ServiceAddresses()
        assertFalse(book.verifiedRefresh(name, old, unrelated, group, 0))
        assertFalse(book.verifiedRefresh("other.example", old, fresh, group, 0))
        assertFalse(book.verifiedRefresh(name, fresh, fresh, group, 0))
        assertFalse(book.verifiedRefresh(name, old, fresh, group.copy(ttlMillis = 0), 0))
        assertFalse(book.verifiedRefresh(name, old, fresh, group.copy(records = listOf(local, fresh)), 0))
        assertTrue(book.verifiedRefresh(name, old, fresh, group, 1))
        assertTrue(book.hasMedia(old, 500))
        assertEquals(fresh, book.refreshed(h, old, 500))
        assertNull(book.refreshed(h.copy(standalone = false), old, 500))
        assertNull(book.refreshed(h.copy(host = "rr2.test.googlevideo.com"), old, 500))
        assertNull(book.refreshed(h, unrelated, 500))
        assertNull(book.refreshed(h, old, 2001))
        book.replace(name, listOf(unrelated), 2100, 1000)
        assertNull(book.refreshed(h, old, 2200))
    }

    @Test fun smallRecordsPreserveMaximumHandshakeAndSuffix() {
        for (size in listOf(128, 129, 256, 1500, 16384)) {
            val end = 5 + size
            val h = Hello(end, 61, "example.googlevideo.com", false)
            val payload = Random(size).nextBytes(end + 9)
            val framed = h.format(payload, payload.size, Route.COMPACT)
            assertTrue(framed.size <= payload.size + Hello.EXTRA_HEADERS)
            var cursor = 0
            var copied = 0
            while (copied < size) {
                val n = framed.u16(cursor + 3)
                assertTrue(n in 1..128)
                assertArrayEquals(payload.copyOfRange(5 + copied, 5 + copied + n),
                    framed.copyOfRange(cursor + 5, cursor + 5 + n))
                copied += n
                cursor += 5 + n
            }
            assertArrayEquals(payload.copyOfRange(end, payload.size), framed.copyOfRange(cursor, framed.size))
        }
    }
}
