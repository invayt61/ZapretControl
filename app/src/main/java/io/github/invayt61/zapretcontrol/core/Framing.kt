package io.github.invayt61.zapretcontrol.core

/** A complete, single-record ClientHello. All offsets refer to the original wire image. */
internal data class Hello(val end: Int, val hostStart: Int, val host: String, val standalone: Boolean) {
    companion object {
        const val MAX_RECORD = 16384 + 5
        const val CHUNK = 128
        const val EXTRA_HEADERS = (16384 / CHUNK - 1) * 5

        // -1 => forward untouched, 0 => incomplete header, positive => required bytes.
        fun expected(bytes: ByteArray, size: Int): Int {
            if (size >= 1 && bytes[0].toInt() != 22) return -1
            if (size >= 2 && bytes[1].toInt() != 3) return -1
            if (size < 5) return 0
            val n = 5 + bytes.u16(3)
            return if (bytes[2].toInt() in 1..3 && n in 50..MAX_RECORD) n else -1
        }

        fun parse(b: ByteArray, size: Int): Hello? {
            if (size !in 0..b.size) return null
            val end = expected(b, size)
            if (end !in 1..size || b.byte(5) != 1 || b.byte(6) != 0 ||
                b.u16(7) != end - 9 || b.byte(9) != 3) return null
            var pos = 43 // record + handshake + legacy version + random
            val session = b.byte(pos)
            if (session > 32) return null
            pos += 1 + session
            if (pos + 2 > end) return null
            val suites = b.u16(pos)
            if (suites < 2 || suites % 2 != 0) return null
            pos += 2 + suites
            if (pos >= end || b.byte(pos) == 0) return null
            pos += 1 + b.byte(pos)
            if (pos + 2 > end || pos + 2 + b.u16(pos) != end) return null
            pos += 2
            var nameStart = 0
            var host: String? = null
            var standalone = end == size
            while (pos + 4 <= end) {
                val kind = b.u16(pos)
                val len = b.u16(pos + 2)
                pos += 4
                if (pos + len > end) return null
                // Never repeat a PSK, early-data or session-ticket offer. This
                // check applies even to extensions located after server_name.
                if (kind == 41 || kind == 42 || (kind == 35 && len != 0)) standalone = false
                if (kind == 0) {
                    if (host != null || len < 6 || b.u16(pos) != len - 2 ||
                        b.byte(pos + 2) != 0 || b.u16(pos + 3) != len - 5 || len > 258) return null
                    val name = String(b, pos + 5, len - 5, Charsets.US_ASCII)
                    if (!name.all { it in 'a'..'z' || it in 'A'..'Z' || it in '0'..'9' || it == '.' || it == '-' }) return null
                    host = name.lowercase()
                    nameStart = pos + 5
                }
                pos += len
            }
            if (pos != end || host == null) return null
            return Hello(end, nameStart, host, standalone)
        }
    }

    // Keep both pieces non-empty even on very short names. Prefer the registered
    // service label over the generated node prefix on long media names.
    val mediaCut: Int
        get() {
            val label = when {
                FlowStats.isVideo(host) -> "googlevideo.com"
                host.endsWith("youtube.com") -> "youtube.com"
                else -> host
            }
            return hostStart + host.length - label.length + label.length / 2
        }

    /** Only record boundaries change. The handshake and any following records stay byte-for-byte intact. */
    fun format(input: ByteArray, size: Int, route: Route): ByteArray {
        if (!route.reframe) return input.copyOf(size)
        val boundaries = when (route) {
            Route.RECORDS -> if (hostStart + 1 < end) intArrayOf(6, hostStart + 1, end)
                else intArrayOf(6, hostStart, end)
            Route.MEDIA -> if (mediaCut > hostStart) intArrayOf(hostStart, mediaCut, end)
                else intArrayOf(hostStart, end)
            Route.COMPACT, Route.COMPACT_SPLIT ->
                IntArray((end - 5 + CHUNK - 1) / CHUNK) { minOf(end, 5 + (it + 1) * CHUNK) }
            Route.NAME -> intArrayOf(hostStart + host.length / 2, end)
            else -> error("Plain data needs no framing")
        }
        val result = ByteArray(size + 5 * (boundaries.size - 1))
        var previous = 5
        var output = 0
        for (next in boundaries) {
            val length = next - previous
            input.copyInto(result, output, 0, 3)
            result[output + 3] = (length shr 8).toByte()
            result[output + 4] = length.toByte()
            input.copyInto(result, output + 5, previous, next)
            output += 5 + length
            previous = next
        }
        input.copyInto(result, output, end, size)
        return result
    }
}

internal fun ByteArray.byte(i: Int) = this[i].toInt() and 255
internal fun ByteArray.u16(i: Int) = (byte(i) shl 8) or byte(i + 1)

internal enum class Route(val id: String, val reframe: Boolean = false) {
    RECORDS("records", true), TCP("tcp"), NAME("name", true), PLAIN("plain"),
    MEDIA("media", true), PACED("paced"), COMPACT("compact", true),
    COMPACT_SPLIT("compact_split", true);

    fun firstWrite(hello: Hello) = when (this) {
        RECORDS, TCP, COMPACT_SPLIT -> 1
        MEDIA -> hello.hostStart
        PACED -> hello.mediaCut
        NAME -> hello.hostStart + hello.host.length / 2
        PLAIN, COMPACT -> 0
    }

    fun secondWrite(hello: Hello) = when {
        this == COMPACT_SPLIT -> 4
        this == TCP -> hello.hostStart + hello.host.length / 2 - 1
        this == MEDIA && hello.mediaCut > hello.hostStart -> hello.mediaCut - hello.hostStart + 5
        else -> 0
    }

    val spacingMs get() = if (this == MEDIA || this == PACED) 65L else 12L

    fun next() = when (this) {
        COMPACT_SPLIT -> MEDIA
        MEDIA -> COMPACT
        COMPACT -> PACED
        PACED -> RECORDS
        RECORDS -> TCP
        TCP -> NAME
        NAME -> PLAIN
        PLAIN -> RECORDS
    }
}

/** Only lives for one physical network. No history, IPs or names on disk. */
internal class RouteMemory(private val mode: String, private val cellular: Boolean = false) {
    // Short-lived evidence shared only among video hosts on this cellular network.
    private var compactScore = 0
    private var compactUntil = Long.MIN_VALUE
    private data class Choice(val route: Route, val expiry: Long, val confirmed: Boolean)
    private val cache = object : LinkedHashMap<String, Choice>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Choice>?) = size > 256
    }
    private val fixed = Route.values().find { it.id == mode }
    val automatic = fixed == null

    fun select(host: String, now: Long): Route =
        fixed ?: cache[host]?.takeIf { it.expiry > now }?.route ?: initial(host)

    private fun initial(host: String) = when {
        FlowStats.isVideo(host) -> Route.COMPACT
        FlowStats.isYouTube(host) -> Route.MEDIA
        else -> Route.RECORDS
    }

    fun observe(host: String, attempted: Route, serverHello: Boolean, now: Long) {
        if (fixed != null || attempted != select(host, now)) return
        val mobileVideo = cellular && FlowStats.isVideo(host)
        if (mobileVideo) {
            if (now >= compactUntil) compactScore = 0
            if (attempted == Route.COMPACT || attempted == Route.COMPACT_SPLIT) {
                if (serverHello) {
                    compactScore = minOf(6, compactScore + 3)
                    compactUntil = now + 90_000
                } else compactScore = maxOf(0, compactScore - 1)
            }
        }
        // A cancelled parallel CDN connection shouldn't discard a proven route.
        // Allow a single retry with it. A second failure resumes normal rotation.
        val previous = cache[host]
        if (!serverHello && FlowStats.isVideo(host) && previous?.confirmed == true &&
            previous.expiry > now) {
            cache[host] = Choice(attempted, now + 60_000L, false)
            return
        }
        val next = when {
            serverHello -> attempted
            mobileVideo && attempted == Route.COMPACT -> Route.COMPACT_SPLIT
            mobileVideo && compactScore > 0 -> Route.COMPACT
            attempted == Route.PLAIN -> initial(host)
            attempted == Route.COMPACT && FlowStats.isVideo(host) -> Route.MEDIA
            attempted == Route.MEDIA && FlowStats.isVideo(host) -> Route.PACED
            else -> attempted.next()
        }
        cache[host] = Choice(next, now + if (serverHello) 30 * 60_000L else 60_000L, serverHello)
    }
}
