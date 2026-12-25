package io.github.invayt61.zapretcontrol.core

import android.content.SharedPreferences
import android.net.ConnectivityManager
import android.net.NetworkCapabilities

object NetworkPlan {
    const val AUTO = "auto"
    const val WIFI = "wifi"
    const val MOBILE = "cellular"
    const val OTHER = "other"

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
        "records" -> "Три записи TLS"
        "name" -> "Две записи TLS"
        "tcp" -> "Разделение TCP"
        "plain" -> "Без изменений"
        else -> "Автоподбор для сайтов"
    }
    fun policyKey(type: String) = "route_v1_$type"
    fun policy(p: SharedPreferences, type: String) = p.getString(policyKey(type), AUTO) ?: AUTO
}
