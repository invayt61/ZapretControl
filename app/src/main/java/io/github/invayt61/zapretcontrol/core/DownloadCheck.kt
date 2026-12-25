package io.github.invayt61.zapretcontrol.core

import java.io.EOFException
import java.io.IOException
import java.io.InputStream
import java.net.ProtocolException
import java.net.SocketTimeoutException
import java.util.concurrent.TimeUnit

/** Bounded HTTP/1.1 reader for the app's own GET checks, never for forwarded traffic. */
internal class DownloadCheck(
    source: InputStream,
    private val now: () -> Long = { TimeUnit.NANOSECONDS.toMillis(System.nanoTime()) }
) {
    enum class State { COMPLETE, SAMPLE, INCOMPLETE, END_OF_STREAM, HTTP_ERROR }
    data class Result(val status: Int, val bytes: Int, val state: State)

    private val input = source.buffered()
    private val deadline = now() + 8000
    private var metadata = 32 * 1024
    private val buffer = ByteArray(4096)
    private var total = 0

    companion object {
        const val LIMIT = 64 * 1024
    }

    private fun timeLeft() {
        if (now() >= deadline) throw SocketTimeoutException()
    }

    private fun line(): String {
        timeLeft()
        val out = StringBuilder()
        while (metadata-- > 0) {
            val c = input.read()
            if (c < 0) throw EOFException()
            if (c == 13) {
                if (input.read() != 10) throw ProtocolException()
                return out.toString()
            }
            if (c == 10 || out.length >= 8192) throw ProtocolException()
            out.append(c.toChar())
        }
        throw ProtocolException()
    }

    private fun readBytes(count: Long, untilClose: Boolean = false): State {
        var left = count
        while (left > 0 && total < LIMIT) {
            timeLeft()
            val n = input.read(buffer, 0, minOf(left, buffer.size.toLong(), (LIMIT - total).toLong()).toInt())
            if (n == -1) return if (untilClose) State.END_OF_STREAM else State.INCOMPLETE
            if (n == 0) throw IOException()
            total += n
            left -= n
        }
        return if (left == 0L) State.COMPLETE else State.SAMPLE
    }

    private fun chunks(): State {
        while (true) {
            val length = line().substringBefore(';').trim()
            val n = length.toLongOrNull(16)?.takeIf { it >= 0 } ?: throw ProtocolException()
            if (n == 0L) {
                while (line().isNotEmpty()) { /* consume bounded trailers */ }
                return State.COMPLETE
            }
            val state = readBytes(n)
            if (state != State.COMPLETE) return state
            if (line().isNotEmpty()) throw ProtocolException()
        }
    }

    fun read(): Result {
        val fields = line().split(' ', limit = 3)
        if (fields[0] != "HTTP/1.1" && fields[0] != "HTTP/1.0") throw ProtocolException()
        val code = fields.getOrNull(1)?.toIntOrNull()?.takeIf { it in 100..599 } ?: throw ProtocolException()
        var size: Long? = null
        var chunked = false
        while (true) {
            val header = line()
            if (header.isEmpty()) break
            if (!header.contains(':')) throw ProtocolException()
            val value = header.substringAfter(':').trim()
            when (header.substringBefore(':').lowercase()) {
                "content-length" -> {
                    if (size != null || chunked) throw ProtocolException()
                    size = value.toLongOrNull()?.takeIf { it >= 0 } ?: throw ProtocolException()
                }
                "transfer-encoding" -> {
                    if (size != null || chunked || !value.equals("chunked", true)) throw ProtocolException()
                    chunked = true
                }
            }
        }
        val state = try {
            when {
                code !in 200..299 -> State.HTTP_ERROR
                code == 204 -> State.COMPLETE
                chunked -> chunks()
                size != null -> readBytes(size)
                else -> readBytes(Long.MAX_VALUE, untilClose = true)
            }
        } catch (_: IOException) {
            State.INCOMPLETE
        }
        return Result(code, total, state)
    }
}
