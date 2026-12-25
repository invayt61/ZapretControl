package io.github.invayt61.zapretcontrol.services

import android.app.*
import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import io.github.invayt61.zapretcontrol.R
import io.github.invayt61.zapretcontrol.activities.MainActivity
import io.github.invayt61.zapretcontrol.core.TgWsProxy
import io.github.invayt61.zapretcontrol.core.TelegramMobile
import io.github.invayt61.zapretcontrol.utility.getPreferences
import okhttp3.OkHttpClient
import okhttp3.Dns
import java.util.concurrent.TimeUnit
import org.flowseal.tgwsproxy.proxy.Bytes

class TelegramProxyService : Service() {
    companion object {
        const val CHANGED = "io.github.invayt61.zapretcontrol.TG_CHANGED"
        const val CLIENT = "org.telegram.messenger"
        const val MOBILE_OPT_IN = "telegram_cf_mobile"
        const val WS_OPT_IN = "telegram_ws80_mobile"
        const val PARTIAL_OPT_IN = "telegram_partial_mobile"
        private const val CHANNEL = "TelegramLocal"
        private const val ID = 143
        @Volatile internal var proxy: TgWsProxy? = null
            private set
        @Volatile var error: String? = null
            private set
        internal fun secret(context: Context): ByteArray {
            val p = context.getSharedPreferences("tg_local", MODE_PRIVATE)
            val stored = p.getString("secret", null)
            if (stored != null && stored.matches(Regex("[a-f0-9]{32}"))) return Bytes.fromHex(stored)
            return Bytes.random(16).also { p.edit().putString("secret", Bytes.toHex(it)).apply() }
        }
    }

    private val cm by lazy { getSystemService(ConnectivityManager::class.java) }
    @Volatile private var closed = false
    private var cfClient: OkHttpClient? = null
    private var cfRoute: TelegramMobile? = null
    private var cfUsesPlainWs = false
    @Volatile private var cfNetwork: Network? = null

    private fun allowed(network: Network): Boolean {
        val prefs = getPreferences()
        if (closed || !prefs.getBoolean(MOBILE_OPT_IN, false)) return false
        val caps = cm.getNetworkCapabilities(network) ?: return false
        return TelegramMobile.eligible(
            enabled = true, same = cm.activeNetwork == network,
            cell = caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR),
            wifi = caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI),
            vpn = caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN),
            validated = caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED),
            internet = caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET),
            captive = caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_CAPTIVE_PORTAL),
            partialOptIn = prefs.getBoolean(PARTIAL_OPT_IN, false)
        )
    }

    @Synchronized private fun clearRoute() {
        cfClient?.let {
            it.dispatcher.cancelAll()
            it.connectionPool.evictAll()
            it.dispatcher.executorService.shutdown()
        }
        cfClient = null
        cfRoute = null
        cfNetwork = null
    }

    // Both name resolution and the physical sockets use this one Android Network.
    // Losing the SIM cannot move an outstanding connection onto Wi-Fi.
    @Synchronized private fun mobileRoute(): TelegramMobile? {
        val network = cm.activeNetwork ?: return null
        if (!allowed(network)) return null
        // A manual transport change must not inherit the previous port's failures or budget.
        val plain = getPreferences().getBoolean(WS_OPT_IN, false)
        if (cfNetwork == network && cfUsesPlainWs == plain) return cfRoute
        clearRoute()
        val client = OkHttpClient.Builder()
            .socketFactory(network.socketFactory)
            .dns(object : Dns {
                override fun lookup(hostname: String): List<java.net.InetAddress> {
                    if (!allowed(network)) throw java.net.UnknownHostException()
                    val addresses = network.getAllByName(hostname).toList()
                    val v4 = addresses.filterIsInstance<java.net.Inet4Address>().shuffled()
                    val v6 = addresses.filterIsInstance<java.net.Inet6Address>().shuffled()
                    val selected = (v4 + v6).take(2)
                    if (selected.isEmpty()) throw java.net.UnknownHostException()
                    return selected
                }
            })
            .proxy(java.net.Proxy.NO_PROXY).followRedirects(false).followSslRedirects(false)
            .retryOnConnectionFailure(true).connectTimeout(2100, TimeUnit.MILLISECONDS)
            .readTimeout(5, TimeUnit.SECONDS).writeTimeout(8, TimeUnit.SECONDS).build()
        cfUsesPlainWs = plain
        cfNetwork = network
        cfClient = client
        cfRoute = TelegramMobile(client, { allowed(network) },
            wsOptIn = { plain && getPreferences().getBoolean(WS_OPT_IN, false) })
        return cfRoute
    }

    private var boundNetwork: Network? = null
    private val observer = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) {
            if (boundNetwork != null && boundNetwork != network) {
                clearRoute()
                proxy?.resetNetwork()
            }
            boundNetwork = network
        }
        override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) {
            if (network == cfNetwork && !allowed(network)) {
                clearRoute()
                proxy?.resetNetwork()
            }
        }
        override fun onLost(network: Network) {
            if (boundNetwork == network) {
                boundNetwork = null
                clearRoute()
                proxy?.resetNetwork()
            }
        }
    }
    private fun changed() = sendBroadcast(Intent(CHANGED).setPackage(packageName))
    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == "stop") {
            stopSelf()
            return START_NOT_STICKY
        }
        if (proxy != null) return START_STICKY
        val nm = getSystemService(NotificationManager::class.java)
        if (Build.VERSION.SDK_INT >= 26) nm.createNotificationChannel(
            NotificationChannel(CHANNEL, "Прокси Telegram", NotificationManager.IMPORTANCE_LOW))
        val stop = PendingIntent.getService(this, ID, Intent(this, javaClass).setAction("stop"),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val home = PendingIntent.getActivity(this, ID, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        startForeground(ID, NotificationCompat.Builder(this, CHANNEL)
            .setContentTitle("TG WS Proxy")
            .setContentText("Локальный прокси Telegram · 127.0.0.1:${TgWsProxy.PORT}")
            .setSmallIcon(R.drawable.ic_notification).setOngoing(true)
            .setContentIntent(home).addAction(0, "Остановить прокси", stop).build())
        error = null
        try {
            proxy = TgWsProxy(secret(this), mobile = ::mobileRoute).also { it.start() }
            cm.registerDefaultNetworkCallback(observer)
            changed()
        } catch (_: Exception) {
            error = "Не удалось запустить прокси. Проверь, свободен ли порт ${TgWsProxy.PORT}."
            stopSelf()
            return START_NOT_STICKY
        }
        return START_STICKY
    }

    override fun onDestroy() {
        closed = true
        runCatching { cm.unregisterNetworkCallback(observer) }
        proxy?.close()
        clearRoute()
        proxy = null
        stopForeground(STOP_FOREGROUND_REMOVE)
        changed()
        super.onDestroy()
    }
}
