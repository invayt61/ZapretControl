package io.github.invayt61.zapretcontrol.core

import java.net.InetAddress
import java.net.InetSocketAddress

/** Only production default IPv4 DCs from Telegram Android's ConnectionsManager.
 * https://github.com/DrKLO/Telegram/blob/master/TMessagesProj/jni/tgnet/ConnectionsManager.cpp
 * https://core.telegram.org/mtproto/transports#tcp
 */
internal object TelegramTransport {
    enum class Dc(val number: Int, val web: String) {
        ONE(1, "pluto"), TWO(2, "venus"), THREE(3, "aurora"), FOUR(4, "vesta"), FIVE(5, "flora")
    }

    fun dc(dest: InetSocketAddress): Dc? {
        if (dest.port != 443) return null
        return when (dest.address?.hostAddress) {
            "149.154.175.50" -> Dc.ONE
            "149.154.167.51", "95.161.76.100" -> Dc.TWO
            "149.154.175.100" -> Dc.THREE
            "149.154.167.91" -> Dc.FOUR
            "149.154.171.5" -> Dc.FIVE
            else -> null
        }
    }

    fun matches(dest: InetSocketAddress) = dc(dest) != null

    /** Two distinct official hosts per DC before a one-minute cooldown. */
    class Budget {
        private class Window(val start: Long, var count: Int = 0)
        private val recent = mutableMapOf<Dc, Window>()
        fun take(dc: Dc, now: Long): Boolean? {
            val w = recent[dc]?.takeIf { now - it.start < 60000 } ?: Window(now).also { recent[dc] = it }
            if (w.count >= 2) return null
            return w.count++ == 0
        }
        fun success(dc: Dc) { recent.remove(dc) }
    }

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
