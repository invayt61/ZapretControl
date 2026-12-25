package io.github.invayt61.zapretcontrol.core

import java.net.InetAddress
import java.net.InetSocketAddress
import java.util.ArrayDeque
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.*

/** Only invoked on a failed connection, with Cloudflare already selected as VPN DNS.
 * No periodic jobs, media URLs, request headers from the player or cross-origin routes.
 */
internal class VideoDns(private val addresses: ServiceAddresses, private val relay: Relay) : java.io.Closeable {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val limit = Budget()
    @Volatile var checks = 0
        private set
    @Volatile var answers = 0
        private set
    @Volatile var stale = 0
        private set
    @Volatile var verified = 0
        private set
    @Volatile var choices = 0
        private set

    private fun now() = TimeUnit.NANOSECONDS.toMillis(System.nanoTime())

    class Budget {
        private val recent = ArrayDeque<Pair<String, Long>>()
        fun allow(host: String, time: Long): Boolean {
            if (!host.endsWith(".googlevideo.com") || host.length > 253) return false
            while (recent.isNotEmpty() && time - recent.first.second >= 60_000L) recent.removeFirst()
            if (recent.size >= 4 || recent.any { it.first == host }) return false
            recent.addLast(host to time)
            return true
        }
    }

    // Called from the selector thread. Slow DNS must never block the relay.
    fun failed(host: String, ip: InetAddress) {
        if (!scope.isActive || !ServiceAddresses.publicV4(ip) || !limit.allow(host, now())) return
        checks++
        scope.launch {
            val answer = try { SelectedDns.lookup(host) } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) { null } ?: return@launch
            ensureActive()
            synchronized(this@VideoDns) {
                answers++
                if (addresses.retryGroup(host, ip, answer, now())) choices++
                if (ip !in answer.records && answer.records.isNotEmpty()) stale++
            }
            if (ip in answer.records || answer.ttlMillis <= 0L || answer.records.size !in 1..16 ||
                !answer.records.all(ServiceAddresses::publicV4)) return@launch
            val expires = now() + answer.ttlMillis
            for (fresh in answer.records.take(2)) {
                ensureActive()
                if (now() >= expires || !relay.adaptive) return@launch
                if (!checkCertificate(host, fresh)) continue
                ensureActive()
                val time = now()
                if (addresses.verifiedRefresh(host, ip, fresh, answer.copy(ttlMillis = expires - time), time)) {
                    synchronized(this@VideoDns) { verified++ }
                }
                break
            }
        }
    }

    private fun checkCertificate(host: String, address: InetAddress): Boolean = try {
        relay.connect(InetSocketAddress(address, 443), true).use { socket ->
            val factory = javax.net.ssl.SSLSocketFactory.getDefault() as javax.net.ssl.SSLSocketFactory
            (factory.createSocket(socket, host, 443, true) as javax.net.ssl.SSLSocket).use { tls ->
                tls.soTimeout = 2400
                tls.sslParameters = tls.sslParameters.apply { endpointIdentificationAlgorithm = "HTTPS" }
                tls.startHandshake()
                true
            }
        }
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) { false }

    override fun close() { scope.cancel() }
}
