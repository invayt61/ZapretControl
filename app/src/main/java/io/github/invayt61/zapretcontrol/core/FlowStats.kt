package io.github.invayt61.zapretcontrol.core

import java.net.InetAddress

/** Only cumulative counters. No connection IDs, hostnames, content or persistent logs. */
internal class FlowStats {
    class Meter {
        @Volatile var opened = 0L
            private set
        @Volatile var connected = 0L
            private set
        @Volatile var replies = 0L
            private set
        @Volatile var bytes = 0L
            private set

        // All updates are confined to the selector.
        fun start() { opened++ }
        fun ready() { connected++ }
        fun received(n: Int, first: Boolean) {
            if (n <= 0) return
            if (first) replies++
            bytes += n
        }
        fun summary() = "$opened / $connected / $replies · ${bytes / 1024} КиБ"
    }

    val youtube = Meter()
    val video = Meter()
    val telegram = Meter()
    val telegramAlt = Meter()

    private val videoAttempts = java.util.concurrent.atomic.AtomicIntegerArray(Route.values().size)
    private val videoReplies = java.util.concurrent.atomic.AtomicIntegerArray(Route.values().size)

    fun videoAttempt(route: Route) { videoAttempts.incrementAndGet(route.ordinal) }
    fun videoReply(route: Route) { videoReplies.incrementAndGet(route.ordinal) }
    fun videoMethods() = Route.values().filter { videoAttempts.get(it.ordinal) > 0 }.joinToString(" ") {
        val label = when (it) {
            Route.MEDIA -> "М"
            Route.COMPACT -> "К"
            Route.COMPACT_SPLIT -> "КП"
            Route.PACED -> "П"
            Route.PLAIN -> "0"
            Route.TCP -> "Т"
            Route.NAME -> "2"
            Route.RECORDS -> "3"
        }
        "$label ${videoReplies.get(it.ordinal)}/${videoAttempts.get(it.ordinal)}"
    }

    fun byHost(host: String) = when {
        isVideo(host) -> video
        isYouTube(host) -> youtube
        else -> null
    }

    companion object {
        fun isVideo(host: String) = host == "googlevideo.com" || host.endsWith(".googlevideo.com")
        fun isYouTube(host: String) = host == "youtube.com" || host.endsWith(".youtube.com") ||
            host == "youtubei.googleapis.com" || host == "youtube.googleapis.com"
        // https://core.telegram.org/resources/cidr.txt — classification only, never a routing rule.
        fun telegramV4(address: InetAddress): Boolean {
            val b = address.address
            if (b.size != 4) return false
            val a = b.byte(0)
            val s = b.byte(1)
            val t = b.byte(2)
            return when (a) {
                91 -> s == 108 && (t in 4..23 || t in 56..59) || s == 105 && t in 192..193
                149 -> s == 154 && t in 160..175
                185 -> s == 76 && t == 151
                95 -> s == 161 && t == 76 && b.byte(3) == 100
                else -> false
            }
        }
    }
}
