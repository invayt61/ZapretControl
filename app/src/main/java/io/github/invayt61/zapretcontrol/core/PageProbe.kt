package io.github.invayt61.zapretcontrol.core

import java.net.InetAddress
import java.net.InetSocketAddress

/** HTTPS checks issued by this app only. No account data, redirects or cookies. */
internal object PageProbe {
    fun resolver(usePublicDns: Boolean, strictDns: Boolean): InetSocketAddress? =
        if (usePublicDns && !strictDns) InetSocketAddress(InetAddress.getByAddress(byteArrayOf(1,1,1,1)), 53)
        else null

    fun resolve(host: String, resolver: InetSocketAddress?): DnsObserver.Answer {
        resolver?.let { ProbeDns.query(host, it) }?.let { return it }
        val records = try {
            InetAddress.getAllByName(host).toList().distinct()
        } catch (_: java.net.UnknownHostException) { emptyList() }
        return DnsObserver.Answer(records, 90_000L)
    }

    fun candidates(answer: DnsObserver.Answer): List<InetAddress> {
        val v4 = answer.records.filterIsInstance<java.net.Inet4Address>()
        if (answer.ttlMillis <= 0 || v4.size !in 2..16 || !v4.all(ServiceAddresses::publicV4)) return emptyList()
        return v4
    }

    fun checkTls(socket: java.net.Socket, host: String, path: String, connected: () -> Unit): DownloadCheck.Result {
        val factory = javax.net.ssl.SSLSocketFactory.getDefault() as javax.net.ssl.SSLSocketFactory
        return (factory.createSocket(socket, host, 443, true) as javax.net.ssl.SSLSocket).use { tls ->
            tls.soTimeout = 7000
            tls.sslParameters = tls.sslParameters.apply { endpointIdentificationAlgorithm = "HTTPS" }
            tls.startHandshake()
            connected()
            tls.soTimeout = 4500
            val request = "GET $path HTTP/1.1\r\nHost: $host\r\nConnection: close\r\n\r\n"
            tls.outputStream.write(request.toByteArray(Charsets.US_ASCII))
            DownloadCheck(tls.inputStream).read()
        }
    }
}
