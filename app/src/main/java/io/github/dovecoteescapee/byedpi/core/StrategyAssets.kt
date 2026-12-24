package io.github.dovecoteescapee.byedpi.core

import android.content.Context
import java.io.File

object StrategyAssets {
    private const val TLS_FILE = "tls_clienthello_www_google_com.bin"
    private const val QUIC_FILE = "quic_initial_www_google_com.bin"

    data class Paths(val tls: String, val quic: String)

    fun install(context: Context): Paths {
        val directory = File(context.filesDir, "strategies-" + io.github.dovecoteescapee.byedpi.BuildConfig.VERSION_CODE).apply { mkdirs() }
        val tls = copyAsset(context, directory, TLS_FILE)
        val quic = copyAsset(context, directory, QUIC_FILE)
        return Paths(tls.absolutePath, quic.absolutePath)
    }

    private fun copyAsset(context: Context, directory: File, name: String): File {
        val target = File(directory, name)
        if (target.isFile && target.length() > 0) return target
        val temporary = File(directory, "$name.tmp")
        context.assets.open("strategies/$name").use { input ->
            temporary.outputStream().use { output -> input.copyTo(output) }
        }
        if (!temporary.renameTo(target)) {
            temporary.copyTo(target, overwrite = true)
            temporary.delete()
        }
        return target
    }
}
