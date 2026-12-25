package io.github.invayt61.zapretcontrol.core

import okhttp3.WebSocket
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * tg-ws-proxy CF WebSocket fallback. Never share routes between physical networks.
 * The caller supplies an Android Network-bound socket factory AND a DNS resolver
 * for that same network. Only signed APK updates can change this endpoint list.
 */
internal class TelegramMobile(
    val factory: WebSocket.Factory,
    private val isCellularDefault: () -> Boolean,
    private val clock: () -> Long = { TimeUnit.NANOSECONDS.toMillis(System.nanoTime()) }
) {
    companion object {
        // Flowseal/tg-ws-proxy @22e3bb1 .github/cfproxy-domains.txt, decoded at build time.
        private val domains = listOf(
            "pclead.co.uk",
            "offshor.co.uk",
            "cakeisalie.co.uk",
            "noskomnadzor.co.uk",
            "lovetrue.co.uk",
            "sorokdva.co.uk",
            "pyatdesyatdva.co.uk",
            "kartoshka.co.uk",
            "sorokodin.co.uk",
            "pyatdesyatodin.co.uk",
            "notelega.co.uk",
            "ebally.co.uk",
            "nebally.co.uk",
            "havegreatday.co.uk",
            "pomogite.co.uk",
            "fixtelega.co.uk",
            "sadnews.co.uk",
            "onedaychamp.co.uk",
            "stopblocking.co.uk",
            "nothingthere.co.uk",
        )
        fun eligible(enabled: Boolean, same: Boolean, cell: Boolean, wifi: Boolean, vpn: Boolean, validated: Boolean) =
            enabled && same && cell && !wifi && !vpn && validated
    }

    private val cursor = AtomicInteger(java.security.SecureRandom().nextInt(domains.size))
    private val preferred = mutableMapOf<Int, String>()
    private val retryAt = mutableMapOf<Int, Long>()
    private val pending = java.util.ArrayDeque<Long>()

    // At most eight unproven relay attempts per minute across all DCs.
    // Existing working destinations are never blocked by other DCs failing.
    @Synchronized fun reserve(dc: Int, host: String): Boolean {
        if (!available() || domains.none { host == "kws$dc.$it" }) return false
        if (preferred[dc] == host) return true
        val now = clock()
        while (pending.isNotEmpty() && now - pending.first >= 60_000L) pending.removeFirst()
        if (pending.size >= 8) return false
        pending.addLast(now)
        return true
    }

    fun available() = runCatching { isCellularDefault() }.getOrDefault(false)

    @Synchronized fun shouldTryDirect(dc: Int): Boolean =
        !available() || (retryAt[dc] ?: Long.MIN_VALUE) <= clock()

    @Synchronized fun directFailed(dc: Int) {
        if (available()) retryAt[dc] = clock() + 45_000
    }

    @Synchronized fun candidates(dc: Int): List<String> {
        if (!available() || dc !in listOf(1, 2, 3, 4, 5, 203)) return emptyList()
        val out = linkedSetOf<String>()
        preferred[dc]?.let { out.add(it) }
        while (out.size < 2) {
            val index = Math.floorMod(cursor.getAndIncrement(), domains.size)
            out.add("kws$dc." + domains[index])
        }
        return out.toList()
    }

    @Synchronized fun success(dc: Int, host: String) {
        if (available() && domains.any { host == "kws$dc.$it" }) preferred[dc] = host
    }

    @Synchronized fun failed(dc: Int, host: String) {
        if (preferred[dc] == host) preferred.remove(dc)
    }
}
