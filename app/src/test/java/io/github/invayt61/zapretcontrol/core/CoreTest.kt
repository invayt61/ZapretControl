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
        assertEquals(Route.NAME, wifi.select("a", 100))
        assertEquals(Route.RECORDS, mobile.select("a", 100))
        assertEquals(Route.RECORDS, wifi.select("b", 100))
        wifi.observe("a", Route.NAME, true, 200)
        wifi.observe("a", Route.RECORDS, false, 300)
        assertEquals(Route.NAME, wifi.select("a", 90_000))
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
        assertEquals(Route.NAME, m.select("test1", 10))
        assertEquals(Route.RECORDS, m.select("test1", 60_001))
    }

    private val local = InetAddress.getByAddress(byteArrayOf(127, 0, 0, 1))

    private fun withRelay(target: InetSocketAddress? = null, block: (Relay) -> Unit) {
        // Tests stay on loopback. The target substitution happens after normal address validation.
        val relay = Relay("auto", true) { target ?: it }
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
}
