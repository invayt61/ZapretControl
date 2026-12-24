package io.github.invayt61.zapretcontrol.services

import android.content.Context
import android.content.Intent
import androidx.core.content.ContextCompat
import io.github.invayt61.zapretcontrol.data.*

object ServiceManager {
    fun start(context: Context) {
        ContextCompat.startForegroundService(context, Intent(context, LocalVpnService::class.java).setAction(START_ACTION))
    }

    fun stop(context: Context) {
        context.startService(Intent(context, LocalVpnService::class.java).setAction(STOP_ACTION))
    }
}
