package io.github.invayt61.zapretcontrol.core

import java.net.InetSocketAddress

/** Only production default IPv4 DCs from Telegram Android's ConnectionsManager.
 * https://github.com/DrKLO/Telegram/blob/master/TMessagesProj/jni/tgnet/ConnectionsManager.cpp
 * https://core.telegram.org/mtproto/transports#tcp
 */
internal object TelegramTransport {
    private val dc = setOf("149.154.175.50", "149.154.167.51", "95.161.76.100",
        "149.154.175.100", "149.154.167.91", "149.154.171.5")

    fun matches(dest: InetSocketAddress) = dest.port == 443 && dest.address?.hostAddress in dc

    // Inspect only the first four bytes to leave HTTP and TLS on the original port.
    fun binaryStream(b: ByteArray) = b.size >= 64 && b.byte(0) != 22 &&
        !(0..3).all { b.byte(it) in 32..126 }
}
