package io.github.invayt61.zapretcontrol.core

import io.github.invayt61.zapretcontrol.core.DownloadCheck.State
import java.net.ProtocolException
import org.junit.Assert.*
import org.junit.Test

class DownloadCheckTest {
    private fun read(response: String) = DownloadCheck(response.byteInputStream()).read()
    private fun ok(body: String) = read("HTTP/1.1 200 OK\r\n$body")

    @Test fun noContent() {
        assertEquals(DownloadCheck.Result(204, 0, State.COMPLETE), read("HTTP/1.1 204 No Content\r\n\r\n"))
    }

    @Test fun shortTransferIsIncompleteEvenWithStatus200() {
        val partial = ok("Content-Length: 100000\r\n\r\n" + "X".repeat(16312))
        assertEquals(DownloadCheck.Result(200, 16312, State.INCOMPLETE), partial)
    }

    @Test fun chunkedMustReachTerminalChunk() {
        val b = "Transfer-Encoding: chunked\r\n\r\n2;arg=test\r\nAB\r\n3\r\n123\r\n"
        assertEquals(DownloadCheck.Result(200, 5, State.INCOMPLETE), ok(b))
        assertEquals(DownloadCheck.Result(200, 5, State.COMPLETE), ok(b + "0\r\nFoo: x\r\n\r\n"))
        assertEquals(State.INCOMPLETE, ok(b + "0\r\n").state)
    }

    @Test fun streamedDataWithoutLengthIsDistinguished() {
        assertEquals(DownloadCheck.Result(200, 4, State.END_OF_STREAM), ok("\r\ntext"))
    }

    @Test fun fixedSizeBodyAndBoundedSampleAreDistinct() {
        val body = "X".repeat(65536)
        assertEquals(State.COMPLETE, ok("Content-Length: 65536\r\n\r\n$body").state)
        assertEquals(DownloadCheck.Result(200, 65536, State.SAMPLE), ok("Content-Length: 90000\r\n\r\n$body"))
        assertEquals(State.SAMPLE, ok("Transfer-Encoding: chunked\r\n\r\n20000\r\n$body").state)
    }

    @Test fun redirectsAndErrorsAreNotSuccessfulDownloads() {
        assertEquals(State.HTTP_ERROR, read("HTTP/1.1 302 Moved\r\nLocation: /\r\n\r\n").state)
        assertEquals(State.HTTP_ERROR, read("HTTP/1.1 403 Forbidden\r\n\r\n").state)
    }

    @Test(expected = ProtocolException::class) fun conflictingLengthIsRejected() {
        ok("Transfer-Encoding: chunked\r\nContent-Length: 0\r\n\r\n")
    }

    @Test(expected = ProtocolException::class) fun oversizedHeaderIsRejected() {
        ok("X-Long: " + "x".repeat(8200) + "\r\n\r\n")
    }

    @Test fun slowBodyCannotHoldTheProbeForever() {
        var time = 0L
        val b = "HTTP/1.1 200 OK\r\nContent-Length: 10\r\n\r\n1234567890".byteInputStream()
        val check = DownloadCheck(b) { time.also { time += 2100 } }
        assertEquals(State.INCOMPLETE, check.read().state)
    }
}
