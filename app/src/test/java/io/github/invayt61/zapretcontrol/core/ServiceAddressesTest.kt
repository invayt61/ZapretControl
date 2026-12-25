package io.github.invayt61.zapretcontrol.core

import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import kotlin.random.Random
import org.junit.Assert.*
import org.junit.Test

class ServiceAddressesTest {
    private val book = ServiceAddresses()
    private val wire = DnsObserver(book)
    private val server = InetSocketAddress(InetAddress.getByAddress(byteArrayOf(1,1,1,1)), 53)
    private val first = InetAddress.getByAddress(byteArrayOf(11,2,3,4))
    private val other = InetAddress.getByAddress(byteArrayOf(11,2,3,5))
    private val name = "discord.com"
    private val entries = listOf(first, other)

    private fun packet(response: Boolean, id: Int = 29, host: String = name, alias: Boolean = false): ByteArray {
        val bytes = ByteArrayOutputStream()
        val out = DataOutputStream(bytes)
        fun encode(hostname: String) {
            hostname.split('.').forEach { out.writeByte(it.length); out.writeBytes(it) }
            out.writeByte(0)
        }
        out.writeShort(id)
        out.writeShort(if (response) 0x8180 else 0x0100)
        out.writeShort(1)
        out.writeShort(if (!response) 0 else if (alias) 3 else 2)
        out.writeInt(0)
        encode(host)
        out.writeInt(0x00010001)
        var pointer = 12
        if (response && alias) {
            out.writeShort(0xc00c); out.writeInt(0x00050001); out.writeInt(30); out.writeShort(6)
            pointer = bytes.size()
            out.writeByte(3); out.writeBytes("cdn"); out.writeShort(0xc00c)
        }
        if (response) for (ip in entries) {
            out.writeShort(0xc000 + pointer)
            out.writeInt(0x00010001)
            out.writeInt(60)
            out.writeShort(4)
            out.write(ip.address)
        }
        return bytes.toByteArray()
    }

    private fun send(b: ByteArray, reply: Boolean, now: Long = 1) {
        val padded = ByteArray(22) + b
        wire.observe(server, padded, 22, padded.size, reply, now)
    }

    @Test fun followsOnlyMatchedDnsAnswerWithBoundedTtl() {
        send(packet(false), false)
        send(packet(true, alias = true), true)
        assertEquals(other, book.choose(name, first, 3, true))
        assertNull(book.choose(name, first, 30001, true))
    }

    @Test fun noCrossOriginRoutingOnSharedIp() {
        book.replace(name, entries, 0, 90000)
        book.observe(name, other, true, 3)
        assertEquals(other, book.choose(name, first, 10, false))
        assertNull(book.choose("cdn.discord.com", first, 10, false))
        assertNull(book.choose(name, server.address, 10, false))
        assertNull(ServiceAddresses().choose(name, first, 10, false))
        assertNull(book.choose(name, first, 90000, false))
    }

    @Test fun failedAddressSelectsSiblingAndRefreshDropsOldResults() {
        book.replace(name, entries, 0, 60000)
        assertFalse(book.hasChoice(first, 1))
        book.observe(name, first, false, 1)
        assertTrue(book.hasChoice(first, 2))
        assertEquals(other, book.choose(name, first, 2, false))
        book.replace(name, listOf(first), 3, 30000)
        assertNull(book.choose(name, first, 4, false))
    }

    @Test fun rejectedUnsolicitedExpiredOrWrongQuestion() {
        send(packet(true), true)
        assertNull(book.choose(name, first, 2, true))
        send(packet(false, id = 14), false)
        send(packet(true), true)
        assertNull(book.choose(name, first, 2, true))
        send(packet(false, host = "youtube.com"), false)
        send(packet(true), true)
        assertNull(book.choose(name, first, 2, true))
        send(packet(false), false)
        send(packet(true), true, 12000)
        assertNull(book.choose(name, first, 12001, true))
    }

    @Test fun privateLocalAndUnrelatedNamesStayOutOfBook() {
        for (ip in listOf("127.0.0.1", "192.168.10.1", "10.0.0.1", "169.254.1.1",
            "100.64.0.1", "198.18.1.1", "224.1.2.3", "::1")) {
            book.replace(name, listOf(first, InetAddress.getByName(ip)), 0, 5000)
            assertNull(book.choose(name, first, 1, true))
        }
        for (host in listOf("notdiscord.com", "youtube.com.test", "accounts.google.com")) {
            assertFalse(ServiceAddresses.supported(host))
        }
        assertTrue(ServiceAddresses.supported("rr1.googlevideo.com"))
    }

    @Test fun rejectsTruncationAndPointerLoopsAndPassesMalformedInput() {
        val valid = packet(true)
        for (i in valid.indices) {
            send(packet(false), false)
            send(valid.copyOf(i), true)
            assertNull(book.choose(name, first, 1, true))
        }
        val loop = valid.copyOf()
        loop[12] = 0xc0.toByte()
        loop[13] = 12
        send(packet(false), false)
        send(loop, true)
        assertNull(book.choose(name, first, 1, true))
        val r = Random(31)
        repeat(2000) {
            val b = valid.copyOf()
            repeat(3) { b[r.nextInt(b.size)] = r.nextInt(256).toByte() }
            send(packet(false), false)
            send(b, true)
        }
    }

    @Test fun expiredAddressOnlyReturnsWithFreshMatchingAnswerAndRecentSuccess() {
        book.replace(name, entries, 0, 1000)
        book.observe(name, other, true, 1)
        assertFalse(book.hasChoice(first, 1001))
        assertNull(book.choose(name, first, 1001, false))
        book.replace(name, entries.reversed(), 2000, 1000)
        assertEquals(other, book.choose(name, first, 2001, false))
        book.replace(name, entries, 599000, 90000)
        assertEquals(first, book.choose(name, first, 600002, false))
        book.observe(name, other, true, 600003)
        book.replace(name, listOf(first, server.address), 600004, 10000)
        assertEquals(first, book.choose(name, first, 600005, false))
    }

    @Test fun manualProbeRequiresExactQuestionAndKeepsCnameLifetime() {
        for (invalid in listOf("localhost", "telegram.org.test", "a..youtube.com", "a b.discord.com",
            "x".repeat(64) + ".discord.com")) assertNull(ProbeDns.question(invalid))
        val q = ProbeDns.question(name)!!
        val id = q.u16(0)
        assertArrayEquals(packet(false, id), q)
        assertNull(wire.observe(server, q, 0, q.size, false, 1))
        val wrong = packet(true, id xor 1)
        assertNull(wire.observe(server, wrong, 0, wrong.size, true, 2))
        val reply = packet(true, id, alias = true)
        val answer = wire.observe(server, reply, 0, reply.size, true, 3)!!
        assertEquals(entries, answer.records)
        assertEquals(30000L, answer.ttlMillis)
        assertNull(wire.observe(server, reply, 0, reply.size, true, 4))
    }

    @Test fun connectionChecksAreRateLimitedByNetworkWithoutTimers() {
        val budget = CheckBudget()
        assertTrue(budget.reserve("wifi", 100L))
        assertTrue(budget.reserve("wifi", 200L))
        repeat(30) { assertFalse(budget.reserve("wifi", 300L + it)) }
        assertTrue(budget.reserve("cellular", 301L))
        assertFalse(budget.reserve("wifi", 600099L))
        assertTrue(budget.reserve("wifi", 600100L))
        assertFalse(budget.reserve("wifi", 600101L))
        assertTrue(budget.reserve("wifi", 600200L))
    }

    @Test fun profileNeverOverridesStrictDnsOrChoosesPrivateMixedAndExpiredRecords() {
        assertNull(PageProbe.resolver(true, true))
        assertNull(PageProbe.resolver(false, false))
        assertEquals(server, PageProbe.resolver(true, false))
        assertTrue(PageProbe.candidates(DnsObserver.Answer(entries, 0)).isEmpty())
        assertTrue(PageProbe.candidates(DnsObserver.Answer(entries + InetAddress.getByName("127.0.0.1"), 10)).isEmpty())
        assertTrue(PageProbe.candidates(DnsObserver.Answer(listOf(first), 10)).isEmpty())
        assertEquals(entries, PageProbe.candidates(DnsObserver.Answer(entries, 10)))
    }

    @Test fun lookupBudgetAllowsOnlyVideoHostnamesAndFourPerMinute() {
        val budget = VideoDns.Budget()
        for (host in listOf("youtube.com", "googlevideo.com.test", "somegooglevideo.com"))
            assertFalse(budget.allow(host, 10))
        for (i in 1..4) {
            assertTrue(budget.allow("rr$i.googlevideo.com", 10))
            assertFalse(budget.allow("rr$i.googlevideo.com", 11))
        }
        assertFalse(budget.allow("rr5.googlevideo.com", 60009))
        assertTrue(budget.allow("rr5.googlevideo.com", 60010))
    }

    @Test fun videoAddressRefreshRequiresOriginalAndProtectsSuccess() {
        val host = "rr1.test.googlevideo.com"
        val answer = DnsObserver.Answer(entries, 3000)
        assertFalse(book.retryGroup(host, server.address, answer, 0))
        assertFalse(book.retryGroup(name, first, answer, 0))
        assertFalse(book.retryGroup(host, first, answer.copy(ttlMillis = 0), 0))
        assertFalse(book.retryGroup(host, first, answer.copy(records = listOf(first)), 0))
        assertTrue(book.retryGroup(host, first, answer, 1000))
        assertEquals(other, book.choose(host, first, 1010, false))
        book.observe(host, first, true, 1020)
        assertFalse(book.retryGroup(host, first, answer, 1030))
        assertEquals(first, book.choose(host, first, 1040, false))
        assertNull(book.choose(host, first, 4000, false))
    }
}
