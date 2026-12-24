package io.github.dovecoteescapee.byedpi.services

import android.app.Notification
import android.app.PendingIntent
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.os.Build
import android.os.ParcelFileDescriptor
import android.util.Log
import androidx.lifecycle.lifecycleScope
import io.github.dovecoteescapee.byedpi.R
import io.github.dovecoteescapee.byedpi.activities.MainActivity
import io.github.dovecoteescapee.byedpi.core.ByeDpiProxy
import io.github.dovecoteescapee.byedpi.core.StrategyAssets
import io.github.dovecoteescapee.byedpi.core.StrategyAutoSelector
import io.github.dovecoteescapee.byedpi.core.TProxyService
import io.github.dovecoteescapee.byedpi.data.*
import io.github.dovecoteescapee.byedpi.utility.*
import kotlinx.coroutines.*
import io.github.dovecoteescapee.byedpi.core.NetworkPlan
import io.github.dovecoteescapee.byedpi.core.ByeDpiProxyCmdPreferences
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File

class ByeDpiVpnService : LifecycleVpnService() {
    companion object {
        private const val TAG = "ZC-VPN"
        private const val FOREGROUND_SERVICE_ID = 1
        private const val NOTIFICATION_CHANNEL_ID = "ZapretControlVPN"
        const val CHANGED = "io.github.invayt61.zapretcontrol.CHANGED"
        var enabled = false
            private set
        var selecting = false
            private set
        var activeType: String? = null
            private set
        var message = "Обход выключен"
            private set
    }

    private lateinit var cm: ConnectivityManager
    private var tunFd: ParcelFileDescriptor? = null
    private var transition: Job? = null
    private var debounce: Job? = null
    private val mutex = Mutex()
    private var listener: ByeDpiProxy? = null
    private var proxyJob: Job? = null
    private var scheduled: String? = null
    private var lastNetwork: Network? = null

    private val callback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) = schedule()
        override fun onLost(network: Network) = schedule()
        override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) = schedule()
    }

    private fun schedule() {
        lifecycleScope.launch(Dispatchers.Main) {
            if (!enabled) return@launch
            debounce?.cancel()
            debounce = launch {
                delay(700)
                if (enabled) refresh()
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        registerNotificationChannel(this, NOTIFICATION_CHANNEL_ID, R.string.vpn_channel_name)
        cm = getSystemService(ConnectivityManager::class.java)
        cm.registerDefaultNetworkCallback(callback)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        super.onStartCommand(intent, flags, startId)
        if (intent?.action == STOP_ACTION) {
            shutdown()
            return START_NOT_STICKY
        }
        if (intent?.action != START_ACTION && intent != null) {
            stopSelf(startId)
            return START_NOT_STICKY
        }
        enabled = true
        startForeground()
        refresh(force = true)
        return START_STICKY
    }

    private fun refresh(force: Boolean = false) {
        val network = cm.activeNetwork
        val type = NetworkPlan.typeOf(cm.getNetworkCapabilities(network))
        if (!force && type == scheduled && lastNetwork == network) return
        scheduled = type
        lastNetwork = network
        transition?.cancel()
        transition = lifecycleScope.launch {
            mutex.withLock {
                try {
                    if (!enabled) return@withLock
                    activeType = type
                    if (type == null) {
                        closeEngine()
                        notifyState("Ожидание сети")
                        return@withLock
                    }
                    val prefs = getPreferences()
                    val auto = NetworkPlan.policy(prefs, type) == NetworkPlan.AUTO
                    selecting = auto && !NetworkPlan.cached(prefs, type)
                    notifyState(if (selecting) "Подбираю стратегию…" else "Подключение…")
                    closeEngine()
                    ensureActive()
                    if (selecting) StrategyAutoSelector.select(this@ByeDpiVpnService, type)
                    ensureActive()
                    selecting = false
                    val args = NetworkPlan.arguments(prefs, type, StrategyAssets.install(this@ByeDpiVpnService))
                    val proxy = ByeDpiProxy()
                    val socket = proxy.bind(ByeDpiProxyCmdPreferences(args))
                    listener = proxy
                    proxyJob = lifecycleScope.launch(Dispatchers.IO) {
                        val code = proxy.serve(socket)
                        withContext(Dispatchers.Main) {
                            if (listener === proxy && enabled) {
                                Log.w(TAG, "Local proxy exited: $code")
                                shutdown("Локальный прокси остановлен")
                            }
                        }
                    }
                    startTun2Socks()
                    val verified = auto && NetworkPlan.cached(prefs, type)
                    Log.i(TAG, "Connected $type profile=" + NetworkPlan.profile(prefs, type).id + " verified=" + verified)
                    notifyState(when {
                        auto && !verified -> "Резервная стратегия"
                        auto && prefs.getInt("score_$type", 0) < 3 -> "Частичный доступ"
                        else -> "Обход включён"
                    }, connected = true)
                } catch (cancel: CancellationException) {
                    throw cancel
                } catch (failure: Exception) {
                    Log.e(TAG, "Unable to start", failure)
                    shutdown("Не удалось подключиться")
                }
            }
        }
    }

    private fun notifyState(text: String, connected: Boolean = false) {
        message = text
        setStatus(if (enabled) AppStatus.Running else AppStatus.Halted, Mode.VPN)
        val action = if (connected) STARTED_BROADCAST else if (!enabled) STOPPED_BROADCAST else CHANGED
        sendBroadcast(Intent(action).putExtra(SENDER, Sender.VPN.ordinal).setPackage(packageName))
    }

    private suspend fun closeEngine() = withContext(NonCancellable) {
        val proxy = listener
        listener = null
        val job = proxyJob
        proxyJob = null
        withContext(Dispatchers.IO) {
            runCatching { stopTun2Socks() }.onFailure { Log.w(TAG, "Tunnel cleanup", it) }
            runCatching { proxy?.stopProxy() }.onFailure { Log.w(TAG, "Proxy cleanup", it) }
            job?.join()
        }
    }

    private fun shutdown(reason: String = "Обход выключен") {
        enabled = false
        selecting = false
        activeType = null
        debounce?.cancel()
        transition?.cancel()
        notifyState(reason)
        lifecycleScope.launch {
            mutex.withLock {
                if (enabled) return@withLock
                closeEngine()
                if (!enabled) {
                    stopForeground(STOP_FOREGROUND_REMOVE)
                    stopSelf()
                }
            }
        }
    }

    override fun onRevoke() {
        lifecycleScope.launch(Dispatchers.Main) { shutdown("Разрешение VPN отозвано") }
    }

    override fun onDestroy() {
        cm.unregisterNetworkCallback(callback)
        enabled = false
        selecting = false
        activeType = null
        runCatching { stopTun2Socks() }
        val remaining = listener
        listener = null
        if (remaining != null) runBlocking { runCatching { remaining.stopProxy() } }
        setStatus(AppStatus.Halted, Mode.VPN)
        super.onDestroy()
    }

    private fun startForeground() {
        val notification: Notification = createNotification()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startForeground(
                FOREGROUND_SERVICE_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE,
            )
        } else {
            startForeground(FOREGROUND_SERVICE_ID, notification)
        }
    }

    private fun startTun2Socks() {
        Log.i(TAG, "Starting tun2socks")

        if (tunFd != null) {
            throw IllegalStateException("VPN field not null")
        }

        val sharedPreferences = getPreferences()
        val port = NetworkPlan.PORT
        val dns = sharedPreferences.getStringNotNull("dns_ip", "1.1.1.1")
        val ipv6 = sharedPreferences.getBoolean("ipv6_enable", false)
        val blockQuic = sharedPreferences.getBoolean("block_quic", true)

        val tun2socksConfig = """
        | misc:
        |   task-stack-size: 81920
        | socks5:
        |   mtu: 8500
        |   address: 127.0.0.1
        |   port: $port
        |   udp: udp
        |   block-quic: $blockQuic
        """.trimMargin("| ")

        val configPath = try {
            File(cacheDir, "config.tmp").apply {
                writeText(tun2socksConfig)
            }
        } catch (e: Exception) {
            Log.e(TAG, "Failed to create config file", e)
            throw e
        }

        val fd = createBuilder(dns, ipv6).establish()
            ?: throw IllegalStateException("VPN connection failed")

        this.tunFd = fd

        TProxyService.TProxyStartService(configPath.absolutePath, fd.fd)

        Log.i(TAG, "Tun2Socks started")
    }

    private fun stopTun2Socks() {
        if (tunFd == null) return
        Log.i(TAG, "Stopping tun2socks")

        TProxyService.TProxyStopService()

        try {
            File(cacheDir, "config.tmp").delete()
        } catch (e: SecurityException) {
            Log.e(TAG, "Failed to delete config file", e)
        }

        tunFd?.close() ?: Log.w(TAG, "VPN not running")
        tunFd = null

        Log.i(TAG, "Tun2socks stopped")
    }

    private fun createNotification(): Notification =
        createConnectionNotification(
            this,
            NOTIFICATION_CHANNEL_ID,
            R.string.notification_title,
            R.string.vpn_notification_content,
            ByeDpiVpnService::class.java,
        )

    private fun createBuilder(dns: String, ipv6: Boolean): Builder {
        val builder = Builder()
        builder.setSession(getString(R.string.app_name))
        builder.setMtu(1500)
        builder.setConfigureIntent(
            PendingIntent.getActivity(
                this,
                0,
                Intent(this, MainActivity::class.java),
                PendingIntent.FLAG_IMMUTABLE,
            )
        )

        builder.addAddress("10.10.10.10", 32)
            .addRoute("0.0.0.0", 0)

        if (ipv6) {
            builder.addAddress("fd00::1", 128)
                .addRoute("::", 0)
        }

        if (dns.isNotBlank()) {
            builder.addDnsServer(dns)
        }

        builder.addDisallowedApplication(applicationContext.packageName)

        return builder
    }
}
