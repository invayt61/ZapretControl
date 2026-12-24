package io.github.dovecoteescapee.byedpi.services

import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.util.Log
import io.github.dovecoteescapee.byedpi.R
import io.github.dovecoteescapee.byedpi.activities.MainActivity
import io.github.dovecoteescapee.byedpi.data.STARTED_BROADCAST
import io.github.dovecoteescapee.byedpi.data.START_ACTION
import io.github.dovecoteescapee.byedpi.data.STOPPED_BROADCAST
import io.github.dovecoteescapee.byedpi.data.STOP_ACTION
import io.github.dovecoteescapee.byedpi.data.TELEGRAM_STARTED_BROADCAST
import io.github.dovecoteescapee.byedpi.data.TELEGRAM_STOPPED_BROADCAST
import io.github.dovecoteescapee.byedpi.utility.createConnectionNotification
import io.github.dovecoteescapee.byedpi.utility.getPreferences
import io.github.dovecoteescapee.byedpi.utility.registerNotificationChannel
import org.flowseal.tgwsproxy.proxy.ProxyServer
import org.flowseal.tgwsproxy.proxy.ProxySettings
import java.util.UUID
import java.util.concurrent.Executors

class TelegramProxyService : Service() {
    private val executor = Executors.newSingleThreadExecutor()
    private var server: ProxyServer? = null

    override fun onCreate() {
        super.onCreate()
        registerNotificationChannel(this, CHANNEL_ID, R.string.telegram_channel_name)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            START_ACTION -> {
                startForeground()
                executor.execute { startServer() }
                return START_STICKY
            }
            STOP_ACTION -> {
                executor.execute { stopServer() }
                return START_NOT_STICKY
            }
            RESTART_ACTION -> {
                executor.execute { restartServer() }
                return START_STICKY
            }
            else -> return START_NOT_STICKY
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        server?.stop()
        server = null
        running = false
        proxyLink = null
        executor.shutdownNow()
        super.onDestroy()
    }

    private fun startServer() {
        if (server != null) return
        val preferences = getPreferences()
        val secret = preferences.getString(SECRET_KEY, null) ?: UUID.randomUUID()
            .toString().replace("-", "").also {
                preferences.edit().putString(SECRET_KEY, it).apply()
            }
        val settings = ProxySettings(
            secretHex = secret,
            fallbackCfproxy = false,
            disableSecure = false,
            poolSize = 1,
        )
        val newServer = ProxyServer(settings)
        try {
            newServer.start()
            server = newServer
            running = true
            proxyLink = settings.proxyLink()
            sendStatus(TELEGRAM_STARTED_BROADCAST)
        } catch (error: Exception) {
            Log.e(TAG, "Failed to start Telegram proxy", error)
            newServer.stop()
            running = false
            proxyLink = null
            sendStatus(TELEGRAM_STOPPED_BROADCAST)
            stopSelf()
        }
    }

    private fun restartServer() {
        server?.stop()
        server = null
        running = false
        proxyLink = null
        startServer()
    }

    private fun stopServer() {
        server?.stop()
        server = null
        running = false
        proxyLink = null
        sendStatus(TELEGRAM_STOPPED_BROADCAST)
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    private fun startForeground() {
        val notification = createConnectionNotification(
            this,
            CHANNEL_ID,
            R.string.notification_title,
            R.string.telegram_notification_content,
            TelegramProxyService::class.java,
        )
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    private fun sendStatus(action: String) {
        val intent = Intent(action).setPackage(packageName)
        sendBroadcast(intent)
    }

    companion object {
        private const val TAG = "TelegramProxyService"
        private const val CHANNEL_ID = "ZapretDirectTelegram"
        private const val NOTIFICATION_ID = 3
        private const val SECRET_KEY = "telegram_proxy_secret"
        const val RESTART_ACTION = "restart"

        @Volatile
        var running = false
            private set

        @Volatile
        var proxyLink: String? = null
            private set
    }
}
