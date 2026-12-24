package io.github.dovecoteescapee.byedpi.core

import android.content.SharedPreferences
import android.net.ConnectivityManager
import android.net.NetworkCapabilities

object NetworkPlan {
    const val AUTO = "auto"
    const val WIFI = "wifi"
    const val MOBILE = "cellular"
    const val OTHER = "other"
    const val PORT = 18671
    private const val CACHE_MS = 12 * 60 * 60 * 1000L

    fun typeOf(caps: NetworkCapabilities?): String? = when {
        caps == null || !caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) -> null
        caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN) -> null
        caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_CAPTIVE_PORTAL) -> null
        caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> WIFI
        caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> MOBILE
        else -> OTHER
    }

    // Our process is excluded from its own VPN. Observe its default route, not every
    // validated cellular interface kept online by the device while it is on Wi-Fi.
    fun current(cm: ConnectivityManager) = typeOf(cm.getNetworkCapabilities(cm.activeNetwork))
    fun label(type: String?) = when (type) {
        WIFI -> "Wi-Fi"
        MOBILE -> "Мобильная сеть"
        OTHER -> "Другая сеть"
        else -> "Ожидание сети"
    }
    fun name(id: String?) = when (id) {
        "youtube" -> "Видео"
        "balanced" -> "Баланс"
        "split" -> "Разбиение"
        "automatic" -> "По требованию"
        else -> "Автоподбор"
    }

    fun policyKey(type: String) = "policy_$type"
    fun policy(p: SharedPreferences, type: String) = p.getString(policyKey(type), AUTO) ?: AUTO
    fun fresh(now: Long, checkedAt: Long) = checkedAt > 0 && (now - checkedAt) in 0 until CACHE_MS
    fun cached(p: SharedPreferences, type: String) =
        fresh(System.currentTimeMillis(), p.getLong("verified_$type", 0)) &&
            StoredStrategy.decode(p.getString(StoredStrategy.preferenceKey(type), null)) != null

    fun profile(p: SharedPreferences, type: String): ConnectionProfile {
        val choice = policy(p, type)
        val selected = if (choice == AUTO) p.getString("last_profile_$type", "automatic") else choice
        return ConnectionProfile.fromId(selected)
    }

    fun arguments(p: SharedPreferences, type: String, paths: StrategyAssets.Paths): Array<String> {
        if (policy(p, type) == AUTO) {
            val saved = StoredStrategy.decode(p.getString(StoredStrategy.preferenceKey(type), null))
            if (saved != null) return StoredStrategy.withProxyAddress(saved, "127.0.0.1", PORT)
        }
        return profile(p, type).arguments("127.0.0.1", PORT, paths.tls, paths.quic)
    }
}
