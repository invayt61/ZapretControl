package io.github.invayt61.zapretcontrol.services

import android.app.Notification
import android.app.PendingIntent
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.os.Build
import android.os.ParcelFileDescriptor
import android.system.Os
import android.system.OsConstants
import android.util.Log
import androidx.lifecycle.lifecycleScope
import io.github.invayt61.zapretcontrol.R
import io.github.invayt61.zapretcontrol.activities.MainActivity

import io.github.invayt61.zapretcontrol.core.*
import io.github.invayt61.zapretcontrol.data.*
import io.github.invayt61.zapretcontrol.utility.*
import kotlinx.coroutines.*

import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.File

class LocalVpnService : LifecycleVpnService() {
    companion object {
        private const val TAG = "ZC-VPN"
        private const val FOREGROUND_SERVICE_ID = 1
        private const val NOTIFICATION_CHANNEL_ID = "ZapretControlVPN"
        const val CHANGED = "io.github.invayt61.zapretcontrol.CHANGED"
        var enabled = false
            private set
        internal var engine: Relay? = null
            private set
        var connecting = false
            private set
        var activeType: String? = null
            private set
        var message = "Обход выключен"
            private set
    }

    private lateinit var cm: ConnectivityManager
    @Volatile private var tunFd: ParcelFileDescriptor? = null
    private var transition: Job? = null
    private var debounce: Job? = null
    private val mutex = Mutex()
    private var proxyJob: Job? = null
    private var discordJob: Job? = null
    private var scheduled: String? = null
    private var lastNetwork: Network? = null

    private val callback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) = schedule()
        override fun onLost(network: Network) = schedule()
        override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) {
            val type = NetworkPlan.typeOf(caps)
            lifecycleScope.launch(Dispatchers.Main) {
                if (network != lastNetwork || type != scheduled) schedule()
            }
        }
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
                        connecting = false
                        closeEngine()
                        notifyState("Ожидание сети")
                        return@withLock
                    }
                    val prefs = getPreferences()
                    connecting = true
                    notifyState("Подключение…")
                    closeEngine()
                    ensureActive()
                    val mode = NetworkPlan.policy(prefs, type)
                    val dns = prefs.getString("dns_ip", "1.1.1.1")
                    val servers = if (dns == "1.1.1.1") {
                        setOf(java.net.InetAddress.getByAddress(byteArrayOf(1, 1, 1, 1)))
                    } else cm.getLinkProperties(network)?.dnsServers.orEmpty().toSet()
                    val strict = Build.VERSION.SDK_INT >= 28 && cm.getLinkProperties(network)?.privateDnsServerName != null
                    val smallSegments = prefs.getBoolean("small_segments", true)
                    val relay = Relay(mode, NetworkPlan.blockQuic(prefs, type), dnsServers = servers,
                        cellular = type == NetworkPlan.MOBILE,
                        telegramPeerEnabled = false,
                        adapt = prefs.getBoolean("adaptive_address", true),
                        videoDns = !strict && dns == "1.1.1.1" && prefs.getBoolean("video_dns", false),
                        selectedDns = !strict && dns == "1.1.1.1",
                        configureSocket = { socket ->
                            if (smallSegments && Build.VERSION.SDK_INT >= 29) {
                                // TCP_MAXSEG is Linux UAPI option 2. Android 10+ returns a duplicate fd.
                                runCatching {
                                    ParcelFileDescriptor.fromSocket(socket).use { fd ->
                                        Os.setsockoptInt(fd.fileDescriptor, OsConstants.IPPROTO_TCP, 2, 1200)
                                    }
                                }
                            }
                        })
                    engine = relay
                    proxyJob = lifecycleScope.launch(Dispatchers.IO) {
                        try {
                            relay.run()
                        } catch (e: Exception) {
                            Log.e(TAG, "Local transport failed", e)
                        } finally {
                            withContext(Dispatchers.Main) {
                                if (engine === relay && enabled) shutdown("Передача остановлена")
                            }
                        }
                    }
                    startTun2Socks(relay)
                    connecting = false
                    Log.i(TAG, "Connected $type mode=$mode")
                    notifyState("Локальный VPN включён", connected = true)
                    if (relay.adaptive && prefs.getBoolean("auto_discord", false)) {
                        val resolver = PageProbe.resolver(dns == "1.1.1.1", strict)
                        discordJob = lifecycleScope.launch(Dispatchers.IO) {
                            try {
                                DiscordCheck.run(relay, type, resolver)
                            } catch (e: CancellationException) {
                                throw e
                            } catch (_: Exception) {
                                relay.discordStatus = "проверка недоступна"
                            }
                        }
                    }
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
        val action = if (connected) STARTED_BROADCAST else if (!enabled) STOPPED_BROADCAST else CHANGED
        sendBroadcast(Intent(action).setPackage(packageName))
    }

    private suspend fun closeEngine() = withContext(NonCancellable) {
        discordJob?.cancel()
        discordJob = null
        val proxy = engine
        engine = null
        val job = proxyJob
        proxyJob = null
        withContext(Dispatchers.IO) {
            runCatching { stopTun2Socks() }.onFailure { Log.w(TAG, "Tunnel cleanup", it) }
            runCatching { proxy?.close() }.onFailure { Log.w(TAG, "Proxy cleanup", it) }
            job?.join()
        }
    }

    private fun shutdown(reason: String = "Обход выключен") {
        enabled = false
        connecting = false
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
        connecting = false
        activeType = null
        runCatching { stopTun2Socks() }
        val remaining = engine
        engine = null
        remaining?.close()
        message = "Обход выключен"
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

    private fun startTun2Socks(relay: Relay) {
        Log.i(TAG, "Starting tun2socks")

        if (tunFd != null) {
            throw IllegalStateException("VPN field not null")
        }

        val sharedPreferences = getPreferences()
        val port = relay.port
        val dns = sharedPreferences.getString("dns_ip", null) ?: "1.1.1.1"
        val ipv6 = sharedPreferences.getBoolean("ipv6_enable", false)
        val blockQuic = relay.blockQuic

        val tun2socksConfig = """
        | misc:
        |   task-stack-size: 81920
        | socks5:
        |   mtu: 8500
        |   address: 127.0.0.1
        |   port: $port
        |   username: 'zc'
        |   password: '${relay.password}'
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
        val fd = tunFd ?: return
        tunFd = null
        Log.i(TAG, "Stopping tun2socks")

        TProxyService.TProxyStopService()

        try {
            File(cacheDir, "config.tmp").delete()
        } catch (e: SecurityException) {
            Log.e(TAG, "Failed to delete config file", e)
        }

        fd.close()

        Log.i(TAG, "Tun2socks stopped")
    }

    private fun createNotification(): Notification =
        createConnectionNotification(
            this,
            NOTIFICATION_CHANNEL_ID,
            R.string.notification_title,
            R.string.vpn_notification_content,
            LocalVpnService::class.java,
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
        // Telegram owns its proxy settings. Keep its sockets out of the media VPN.
        for (pkg in listOf(TelegramProxyService.CLIENT, "org.telegram.messenger.web")) {
            try { builder.addDisallowedApplication(pkg) }
            catch (_: android.content.pm.PackageManager.NameNotFoundException) { /* not installed */ }
        }

        return builder
    }
}
