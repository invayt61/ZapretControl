package io.github.invayt61.zapretcontrol.core

import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetSocketAddress
import java.security.SecureRandom
import java.util.concurrent.TimeUnit

/** The UI is outside the VPN. Match the VPN's explicit resolver during a manual
 * service check. Never used with the network DNS option or strict Private DNS. */
internal object ProbeDns {
    private val random = SecureRandom()
    private fun now() = TimeUnit.NANOSECONDS.toMillis(System.nanoTime())

    fun question(host: String): ByteArray? {
        if (!ServiceAddresses.supported(host) || host.length > 253) return null
        val bytes = ByteArrayOutputStream()
        val out = DataOutputStream(bytes)
        out.writeShort(random.nextInt(65536))
        out.writeShort(0x0100)
        out.writeShort(1)
        repeat(3) { out.writeShort(0) }
        for (label in host.split('.')) {
            if (label.length !in 1..63 || !label.all { it in 'a'..'z' || it in '0'..'9' || it == '-' }) return null
            out.writeByte(label.length)
            out.writeBytes(label)
        }
        out.writeByte(0)
        out.writeShort(1)
        out.writeShort(1)
        return bytes.toByteArray()
    }

    fun query(host: String, resolver: InetSocketAddress): DnsObserver.Answer? {
        if (resolver.port != 53) return null
        val query = question(host) ?: return null
        val verifier = DnsObserver(ServiceAddresses())
        verifier.observe(resolver, query, 0, query.size, false, now())
        return try {
            DatagramSocket().use { socket ->
                socket.soTimeout = 1600
                socket.connect(resolver)
                socket.send(DatagramPacket(query, query.size, resolver))
                val reply = DatagramPacket(ByteArray(4097), 4097)
                socket.receive(reply)
                verifier.observe(resolver, reply.data, 0, reply.length, true, now())
                    ?.takeIf { it.records.isNotEmpty() && it.records.all(ServiceAddresses::publicV4) }
            }
        } catch (_: java.io.IOException) {
            null
        } catch (_: SecurityException) {
            null
        }
    }
}
