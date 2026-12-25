package io.github.invayt61.zapretcontrol.core

import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress

/** A short-lived, per-network view of addresses returned for exactly the requested name. */
internal class ServiceAddresses {
    private class Group(val addresses: List<InetAddress>, val expires: Long) {
        var preferred: InetAddress? = null
        var preferredUntil = 0L
        var stale: InetAddress? = null
        var checked: InetAddress? = null
        fun best(now: Long) = preferred?.takeIf { preferredUntil > now }
        val failed = mutableSetOf<InetAddress>()
    }

    private val groups = object : LinkedHashMap<String, Group>(32, .75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Group>?) = size > 96
    }

    companion object {
        private val domains = listOf("youtube.com", "youtubei.googleapis.com", "youtube.googleapis.com", "googlevideo.com",
            "ytimg.com", "discord.com", "discord.gg", "discordapp.com", "discordapp.net",
            "telegram.org", "t.me")

        fun supported(host: String) = domains.any { host == it || host.endsWith(".$it") }

        fun publicV4(ip: InetAddress): Boolean {
            if (ip !is Inet4Address || ip.isLoopbackAddress || ip.isAnyLocalAddress ||
                ip.isLinkLocalAddress || ip.isSiteLocalAddress || ip.isMulticastAddress) return false
            val b = ip.address
            val first = b.byte(0)
            val second = b.byte(1)
            return first in 1..223 &&
                !(first == 100 && second in 64..127) &&
                !(first == 192 && (second == 0 || second == 88)) &&
                !(first == 198 && (second in 18..19 || second == 51 && b.byte(2) == 100)) &&
                !(first == 203 && second == 0 && b.byte(2) == 113)
        }
    }

    @Synchronized fun replace(host: String, records: List<InetAddress>, now: Long, ttl: Long) {
        if (!supported(host)) return
        val addresses = records.distinct()
        val old = groups.remove(host)
        val minCount = if (FlowStats.isVideo(host) || FlowStats.isYouTube(host)) 1 else 2
        if (ttl <= 0 || addresses.size !in minCount..16 || !addresses.all(::publicV4)) return
        val group = Group(addresses, now + minOf(120_000L, ttl))
        if (old != null) {
            // A new DNS answer can confirm an earlier choice. Never route on expired DNS data.
            group.preferred = old.best(now)?.takeIf { it in addresses }
            group.preferredUntil = old.preferredUntil
            if (old.expires > now) group.failed.addAll(old.failed.intersect(addresses.toSet()))
        }
        groups[host] = group
    }

    private fun group(host: String, original: InetAddress, now: Long): Group? =
        groups[host]?.takeIf { it.expires > now && original in it.addresses }

    @Synchronized fun choose(host: String, original: InetAddress, now: Long, retry: Boolean): InetAddress? {
        val group = group(host, original, now) ?: return null
        val preferred = group.best(now)
        if (preferred != null && (!retry || preferred != original)) return preferred
        if (!retry && original !in group.failed) return original
        return group.addresses.firstOrNull { it != original && it !in group.failed }
    }

    @Synchronized fun observe(host: String, ip: InetAddress, success: Boolean, now: Long) {
        val group = group(host, ip, now) ?: return
        if (success) {
            group.preferred = ip
            group.preferredUntil = now + 10 * 60_000L
            group.failed.remove(ip)
        } else {
            if (group.preferred == ip) group.preferred = null
            group.failed.add(ip)
            if (group.failed.size == group.addresses.size) group.failed.clear()
        }
    }

    @Synchronized fun retryGroup(host: String, original: InetAddress, answer: DnsObserver.Answer, now: Long): Boolean {
        if (!FlowStats.isVideo(host) || original !in answer.records || answer.ttlMillis <= 0 ||
            answer.records.distinct().size !in 2..16 || !answer.records.all(::publicV4)) return false
        // Never displace a route that succeeded while the extra lookup was in flight.
        if (group(host, original, now)?.best(now) != null) return false
        replace(host, answer.records, now, answer.ttlMillis)
        observe(host, original, false, now)
        return true
    }

    /** A player can retain a single old IP after a DNS rotation. The new IP must
     * have passed a separate authenticated TLS handshake for this exact host. */
    @Synchronized fun verifiedRefresh(host: String, original: InetAddress, verified: InetAddress,
                                      answer: DnsObserver.Answer, now: Long): Boolean {
        if (!FlowStats.isVideo(host) || !publicV4(original) || original in answer.records ||
            verified !in answer.records || answer.records.size !in 1..16 || answer.ttlMillis <= 0 ||
            !answer.records.all(::publicV4)) return false
        if (groups[host]?.let { it.expires > now && it.best(now) != null } == true) return false
        replace(host, answer.records, now, answer.ttlMillis)
        val group = groups[host] ?: return false
        group.stale = original
        group.checked = verified
        return true
    }

    @Synchronized fun refreshed(hello: Hello, original: InetAddress, now: Long): InetAddress? {
        if (!hello.standalone) return null
        val group = groups[hello.host] ?: return null
        if (group.stale != original || group.expires <= now) return null
        return group.checked?.takeUnless { it in group.failed }
    }

    @Synchronized fun hasMedia(ip: InetAddress, now: Long) =
        groups.any { (name, group) -> group.expires > now && (ip in group.addresses || ip == group.stale) &&
            (FlowStats.isVideo(name) || FlowStats.isYouTube(name)) }

    @Synchronized fun hasChoice(ip: InetAddress, now: Long): Boolean =
        groups.values.any { it.expires > now && ip in it.addresses && (it.best(now) != null || ip in it.failed) }
}

/** Observe existing A lookups. No new queries, modified DNS replies or logging. */
internal class DnsObserver(private val addresses: ServiceAddresses) {
    data class Answer(val records: List<InetAddress>, val ttlMillis: Long)
    private data class Query(val server: InetSocketAddress, val id: Int)
    private data class Question(val host: String, val at: Long)
    private val questions = object : LinkedHashMap<Query, Question>() {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Query, Question>?) = size > 32
    }

    fun observe(server: InetSocketAddress, bytes: ByteArray, offset: Int, limit: Int, reply: Boolean, time: Long): Answer? {
        if (server.port != 53 || offset < 0 || limit > bytes.size || limit - offset !in 12..4096) return null
        // Don't let an invalid or unsupported DNS packet interrupt normal UDP forwarding.
        try {
            val r = Wire(bytes, offset, limit)
            val key = Query(server, r.short())
            val flags = r.short()
            if ((flags and 0xfa0f) != (if (reply) 0x8000 else 0) || r.short() != 1) return null
            val answers = r.short()
            r.skip(4)
            val host = r.name()
            if (r.short() != 1 || r.short() != 1 || !ServiceAddresses.supported(host)) return null
            if (!reply) {
                questions[key] = Question(host, time)
                return null
            }
            val question = questions.remove(key) ?: return null
            if (host != question.host || time - question.at !in 0..10_000 || answers !in 1..32) return null
            val aliases = mutableSetOf(host)
            val candidates = mutableListOf<InetAddress>()
            var ttl = 120L
            repeat(answers) {
                val owner = r.name()
                val kind = r.short()
                val cls = r.short()
                val seconds = (r.short().toLong() shl 16) + r.short()
                val length = r.short()
                if (cls == 1 && owner in aliases && (kind == 1 || kind == 5)) {
                    ttl = minOf(ttl, seconds)
                    if (kind == 5) {
                        val end = r.pos + length
                        aliases += r.name()
                        require(r.pos == end)
                    } else {
                        require(length == 4)
                        val start = r.pos
                        r.skip(4)
                        candidates += InetAddress.getByAddress(bytes.copyOfRange(start, start + 4))
                    }
                } else r.skip(length)
            }
            addresses.replace(host, candidates, time, ttl * 1000)
            return Answer(candidates.distinct(), ttl * 1000)
        } catch (_: IllegalArgumentException) {
            return null
        }
    }

    private class Wire(val bytes: ByteArray, val base: Int, val limit: Int) {
        var pos = base
        fun skip(n: Int) { require(pos + n <= limit); pos += n }
        fun short(): Int { skip(2); return bytes.u16(pos - 2) }

        fun name(): String {
            var cursor = pos
            var end = -1
            var jumps = 0
            val out = StringBuilder()
            while (cursor < limit) {
                val n = bytes.byte(cursor++)
                when {
                    n == 0 -> {
                        pos = if (end < 0) cursor else end
                        return out.toString().lowercase()
                    }
                    n and 192 == 192 -> {
                        require(cursor < limit && ++jumps <= 12)
                        val back = base + ((n and 63) shl 8) + bytes.byte(cursor++)
                        require(back >= base + 12 && back < cursor - 2)
                        if (end < 0) end = cursor
                        cursor = back
                    }
                    else -> {
                        require(n in 1..63 && cursor + n <= limit)
                        if (out.isNotEmpty()) out.append('.')
                        repeat(n) {
                            val c = bytes.byte(cursor++).toChar()
                            require(c in 'a'..'z' || c in 'A'..'Z' || c in '0'..'9' || c == '-')
                            out.append(c)
                        }
                        require(out.length <= 253)
                    }
                }
            }
            throw IllegalArgumentException()
        }
    }
}
