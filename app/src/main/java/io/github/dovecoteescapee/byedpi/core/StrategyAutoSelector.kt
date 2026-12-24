package io.github.dovecoteescapee.byedpi.core

import android.content.Context
import android.net.ConnectivityManager
import android.os.SystemClock
import android.util.Log
import io.github.dovecoteescapee.byedpi.utility.getPreferences
import kotlinx.coroutines.*
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.InetSocketAddress
import java.net.Socket
import javax.net.ssl.SSLSocketFactory

object StrategyAutoSelector {
    private const val TAG = "StrategyAutoSelector"
    private const val TEST_PORT = 18672
    private val targets = listOf("www.youtube.com" to "/generate_204",
        "discord.com" to "/api/v10/gateway", "www.google.com" to "/generate_204")
    private data class Candidate(val profile: ConnectionProfile, val arguments: Array<String>)

    // Bound the selection pass to network transitions. DNS and the proxy are always local
    // to the current physical route. Do not mix results across different Android networks.
    suspend fun select(context: Context, networkType: String) = withContext(Dispatchers.IO) {
        val assets = StrategyAssets.install(context)
        val prefs = context.getPreferences()
        val key = StoredStrategy.preferenceKey(networkType)
        val cm = context.getSystemService(ConnectivityManager::class.java)
        val network = cm.activeNetwork ?: return@withContext
        val addresses = targets.map { (host, _) ->
            async {
                runCatching { network.getAllByName(host).firstOrNull { it.address.size == 4 }?.address }.getOrNull()
            }
        }.awaitAll()
        val previous = StoredStrategy.decode(prefs.getString(key, null))
        val options = candidates(assets, previous, NetworkPlan.profile(prefs, networkType))
        var best: Candidate? = null
        var bestScore = 0
        val started = SystemClock.elapsedRealtime()
        for ((index, option) in options.withIndex()) {
            ensureActive()
            if (SystemClock.elapsedRealtime() - started > 21000 || cm.activeNetwork != network) break
            val checks = test(option, addresses)
            val score = if (!checks[2]) 0 else (if (checks[0]) 2 else 0) + (if (checks[1]) 1 else 0)
            Log.i(TAG, "$networkType #$index ${option.profile} YouTube=${checks[0]} Discord=${checks[1]} control=${checks[2]}")
            if (score > bestScore) {
                best = option
                bestScore = score
            }
            if (score == 3) break
        }
        ensureActive()
        if (cm.activeNetwork != network) return@withContext
        val edit = prefs.edit().putInt("score_$networkType", bestScore)
        if (best != null) {
            edit.putString("last_profile_$networkType", best.profile.id)
                .putString(key, StoredStrategy.encode(best.arguments))
                .putLong("verified_$networkType", System.currentTimeMillis())
        } else {
            edit.putString("last_profile_$networkType", ConnectionProfile.Split.id)
                .remove(key).remove("verified_$networkType")
        }
        edit.apply()
    }

    private suspend fun test(candidate: Candidate, addresses: List<ByteArray?>): List<Boolean> = coroutineScope {
        val proxy = ByeDpiProxy()
        val fd = proxy.bind(ByeDpiProxyCmdPreferences(candidate.arguments))
        val job = launch(Dispatchers.IO) { proxy.serve(fd) }
        try {
            delay(65)
            targets.mapIndexed { i, (host,path) ->
                async(Dispatchers.IO) {
                    try {
                        request(host, path, TEST_PORT, addresses[i], 2200)
                    } catch (e: Exception) {
                        if (e is CancellationException) throw e
                        Log.d(TAG, "$host: ${e.javaClass.simpleName}")
                        false
                    }
                }
            }.awaitAll()
        } finally {
            withContext(NonCancellable) {
                runCatching { proxy.stopProxy() }
                job.join()
            }
        }
    }

    private fun candidates(paths: StrategyAssets.Paths, saved: Array<String>?, last: ConnectionProfile): List<Candidate> {
        fun standard(profile: ConnectionProfile) = Candidate(profile,
            profile.arguments("127.0.0.1", TEST_PORT, paths.tls, paths.quic))
        val base = standard(ConnectionProfile.Split).arguments.take(5)
        fun split(vararg options: String) = Candidate(ConnectionProfile.Split,
            (base + "--proto=tls,http" + options).toTypedArray())
        val video = standard(ConnectionProfile.YouTube)
        return buildList {
            if (saved != null) add(Candidate(last, StoredStrategy.withProxyAddress(saved, "127.0.0.1", TEST_PORT)))
            add(standard(ConnectionProfile.Split))
            add(split("--disorder=1"))
            add(split("--tlsrec=1+s", "--disorder=1+s"))
            add(video)
            add(standard(ConnectionProfile.Balanced))
            add(split("--split=1", "--split=1+s"))
            add(split("--tlsrec=1", "--tlsrec=1+s", "--split=1+s"))
            add(Candidate(ConnectionProfile.YouTube, video.arguments + "--md5sig"))
            add(Candidate(ConnectionProfile.YouTube, video.arguments + "--drop-sack"))
            add(standard(ConnectionProfile.Automatic))
        }.distinctBy { it.arguments.toList() }
    }

    fun request(host: String, path: String, port: Int, address: ByteArray? = null, timeout: Int = 3500): Boolean {
        Socket().use { socket ->
            socket.connect(InetSocketAddress("127.0.0.1", port), 1_000)
            socket.soTimeout = timeout
            val output = socket.getOutputStream()
            output.write(byteArrayOf(5, 1, 0))
            output.flush()
            val input = java.io.DataInputStream(socket.getInputStream())
            check(input.read() == 5 && input.read() == 0) { "SOCKS auth failed" }
            val destination = if (address != null && address.size == 4) byteArrayOf(1) + address
                else byteArrayOf(3, host.length.toByte()) + host.toByteArray(Charsets.US_ASCII)
            output.write(byteArrayOf(5, 1, 0) + destination + byteArrayOf(1, 187.toByte()))
            output.flush()
            check(input.read() == 5)
            val response = input.readUnsignedByte()
            check(response == 0) { "SOCKS status $response" }
            input.readUnsignedByte()
            when (input.read()) {
                1 -> input.readFully(ByteArray(4))
                3 -> input.readFully(ByteArray(input.readUnsignedByte()))
                4 -> input.readFully(ByteArray(16))
                else -> error("Invalid SOCKS response")
            }
            input.readUnsignedShort()

            val factory = SSLSocketFactory.getDefault() as SSLSocketFactory
            val ssl = factory.createSocket(socket, host, 443, true) as javax.net.ssl.SSLSocket
            ssl.setSoTimeout(timeout)
            ssl.startHandshake()
            check(javax.net.ssl.HttpsURLConnection.getDefaultHostnameVerifier().verify(host, ssl.session)) {
                "Сертификат не соответствует имени сервера"
            }
            val writer = ssl.outputStream.bufferedWriter()
            writer.write("GET $path HTTP/1.1\r\nHost: $host\r\nConnection: close\r\n\r\n")
            writer.flush()
            val status = BufferedReader(InputStreamReader(ssl.inputStream)).readLine()
            ssl.close()
            val code = status?.split(' ')?.getOrNull(1)?.toIntOrNull() ?: return false
            return if (path == "/generate_204") code == 204 else code in 200..399
        }
    }

}
