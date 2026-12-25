package io.github.invayt61.zapretcontrol.core

/**
 * Follow only the five-byte outer headers in the server-to-client TCP stream.
 * The body is opaque. Idle time between complete records is never a stall.
 * A malformed record disables tracking for the rest of this connection.
 */
internal class VideoRecords {
    private val header = ByteArray(5)
    private var used = 0
    private var remaining = 0
    private var valid = true
    private var first = true
    val incomplete get() = valid && remaining > 0 && header.byte(0) == 23

    fun received(bytes: ByteArray, start: Int, end: Int) {
        var pos = start
        while (valid && pos < end) {
            if (remaining > 0) {
                val n = minOf(end - pos, remaining)
                pos += n
                remaining -= n
                continue
            }
            val n = minOf(end - pos, header.size - used)
            bytes.copyInto(header, used, pos, pos + n)
            pos += n
            used += n
            if (used < header.size) return
            used = 0
            val kind = header.byte(0)
            val size = header.u16(3)
            if ((first && kind != 22) || kind !in 20..23 || header.byte(1) != 3 ||
                header.byte(2) !in 1..3 || size !in 1..18432) {
                valid = false
                return
            }
            first = false
            remaining = size
        }
    }
}
