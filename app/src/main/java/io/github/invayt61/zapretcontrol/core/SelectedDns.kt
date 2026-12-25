package io.github.invayt61.zapretcontrol.core

import java.io.ByteArrayOutputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.URL
import java.util.concurrent.TimeUnit
import javax.net.ssl.HttpsURLConnection

/** Used only for opt-in lookups when 1.1.1.1 is selected and Android has no strict Private DNS. */
internal object SelectedDns {
    private fun now() = TimeUnit.NANOSECONDS.toMillis(System.nanoTime())

    fun lookup(host: String): DnsObserver.Answer? {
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

}
