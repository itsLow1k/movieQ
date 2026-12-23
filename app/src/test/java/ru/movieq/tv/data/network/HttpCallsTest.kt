package ru.movieq.tv.data.network

import java.io.IOException
import okhttp3.ResponseBody.Companion.asResponseBody
import okio.Buffer
import org.junit.Assert.*
import org.junit.Test

class HttpCallsTest {
    @Test fun boundsKnownAndUnknownLengths() {
        fun read(bytes: Int, reported: Long) =
            Buffer().write(ByteArray(bytes)).asResponseBody(contentLength = reported).use {
                it.readLimitedBytes(4) { IOException("too large") }
            }
        assertEquals(4, read(4, -1).size)
        assertEquals(0, read(0, 0).size)
        for (size in listOf(-1L, 3L, 5L)) {
            assertThrows(IOException::class.java) { read(5, size) }
        }
    }
}
