package io.github.invayt61.zapretcontrol.core

import java.io.ByteArrayOutputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.URL
import java.util.ArrayDeque
import java.util.concurrent.TimeUnit
import javax.net.ssl.HttpsURLConnection
import kotlinx.coroutines.*

/** Only invoked on a failed connection, with Cloudflare already selected as VPN DNS.
 * No periodic jobs, media URLs, request headers from the player or cross-origin routes.
 */
internal class VideoDns(private val addresses: ServiceAddresses) : java.io.Closeable {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val limit = Budget()
    @Volatile var checks = 0
        private set
    @Volatile var answers = 0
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
            val answer = try { lookup(host) } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) { null } ?: return@launch
            ensureActive()
            synchronized(this@VideoDns) {
                answers++
                if (addresses.retryGroup(host, ip, answer, now())) choices++
            }
        }
    }

    private fun lookup(host: String): DnsObserver.Answer? {
        val query = ProbeDns.question(host) ?: return null
        val server = InetSocketAddress(InetAddress.getByAddress(byteArrayOf(1,1,1,1)), 53)
        val parser = DnsObserver(ServiceAddresses())
        parser.observe(server, query, 0, query.size, false, now())
        val connection = URL("https://cloudflare-dns.com/dns-query").openConnection(Proxy.NO_PROXY) as HttpsURLConnection
        try {
            connection.connectTimeout = 2400
            connection.readTimeout = 2200
            connection.instanceFollowRedirects = false
            connection.useCaches = false
            connection.requestMethod = "POST"
            connection.doOutput = true
            connection.setFixedLengthStreamingMode(query.size)
            connection.setRequestProperty("Accept", "application/dns-message")
            connection.setRequestProperty("Content-Type", "application/dns-message")
            connection.outputStream.use { it.write(query) }
            if (connection.responseCode != 200 ||
                !connection.contentType.orEmpty().substringBefore(';').trim().equals("application/dns-message", true)) return null
            val bytes = ByteArrayOutputStream()
            connection.inputStream.use { input ->
                val buffer = ByteArray(1024)
                while (bytes.size() <= 4096) {
                    val n = input.read(buffer)
                    if (n < 0) break
                    if (n == 0 || bytes.size() + n > 4096) return null
                    bytes.write(buffer, 0, n)
                }
            }
            val reply = bytes.toByteArray()
            return parser.observe(server, reply, 0, reply.size, true, now())
        } finally {
            connection.disconnect()
        }
    }

    override fun close() { scope.cancel() }
}
