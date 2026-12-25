package io.github.invayt61.zapretcontrol.core

import java.net.InetAddress
import java.net.InetSocketAddress

/** Only production default IPv4 DCs from Telegram Android's ConnectionsManager.
 * https://github.com/DrKLO/Telegram/blob/master/TMessagesProj/jni/tgnet/ConnectionsManager.cpp
 * https://core.telegram.org/mtproto/transports#tcp
 */
internal object TelegramTransport {
    private val dc = setOf("149.154.175.50", "149.154.167.51", "95.161.76.100",
        "149.154.175.100", "149.154.167.91", "149.154.171.5")

    fun matches(dest: InetSocketAddress) = dest.port == 443 && dest.address?.hostAddress in dc

    // These are the only two IPv4 defaults published together for the same DC (2).
    // No names are resolved here. Never infer a DC from a subnet or a TLS hostname.
    fun peer(dest: InetSocketAddress): InetSocketAddress? {
        if (dest.port != 443) return null
        val bytes = when (dest.address?.hostAddress) {
            "149.154.167.51" -> byteArrayOf(95, 161.toByte(), 76, 100)
            "95.161.76.100" -> byteArrayOf(149.toByte(), 154.toByte(), 167.toByte(), 51)
            else -> return null
        }
        return InetSocketAddress(InetAddress.getByAddress(bytes), 443)
    }

    // Inspect only the first four bytes to leave HTTP and TLS on the original port.
    fun binaryStream(b: ByteArray) = b.size >= 64 && b.byte(0) != 22 &&
        !(0..3).all { b.byte(it) in 32..126 }
}
