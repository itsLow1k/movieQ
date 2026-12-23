package ru.movieq.tv.data.torrserver

import ru.movieq.tv.config.TorrServerDefaults
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.runBlocking
import okhttp3.MediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import okio.BufferedSource
import okio.Source
import okio.Timeout
import okio.buffer
import org.junit.Assert.*
import org.junit.Test

class TorrServerConnectionTest {
    @Test fun normalizedUrlsPreserveSchemePortAndBasePath() {
        assertEquals(TorrServerDefaults.URL, TorrServerDefaults.normalizeUrl("  "))
        assertEquals("http://localhost:8090", TorrServerDefaults.normalizeUrl(" localhost:8090/// "))
        assertEquals("https://[::1]:8090/base", TorrServerDefaults.normalizeUrl("https://[::1]:8090/base/"))
        assertEquals("HTTP://a", TorrServerDefaults.normalizeUrl("HTTP://a/"))
        assertEquals("https://[::1]:8090/a%23b", TorrServerDefaults.normalizeUrl("https://[::1]:8090/a%23b/?lang=ru#/"))
    }

    @Test fun copiedWebUiAddressesStillProbeTheServerApi() = runBlocking {
        val paths = mutableListOf<String>()
        val http = OkHttpClient.Builder().addInterceptor { chain ->
            paths += chain.request().url.toString()
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1)
                .code(200).message("OK").body("MatriX.135".toResponseBody()).build()
        }.build()
        val client = TorrServerClient(object : TorrServerClient.BaseUrlProvider {
            override fun getTorrServerUrl() = "http://127.0.0.1:8090/#/"
        }, object : TorrServerClient.TimeoutProvider {
            override fun getConnectTimeoutMs() = 1000L
            override fun getReadTimeoutMs() = 1000L
        }) { _, _ -> http }
        try {
            assertEquals("MatriX.135", client.testConnection(null))
            assertEquals("MatriX.135", client.testConnection("127.0.0.1:8090/?lang=ru"))
            assertEquals("MatriX.135", client.testConnection("https://server.example/base/?lang=ru#/"))
            assertEquals(listOf("http://127.0.0.1:8090/echo", "http://127.0.0.1:8090/echo",
                "https://server.example/base/echo"), paths)
        } finally {
            http.dispatcher.executorService.shutdownNow()
            http.connectionPool.evictAll()
        }
    }

    @Test fun siloVersionEndpointConfirmsAvailability() = runBlocking {
        val paths = mutableListOf<String>()
        val http = OkHttpClient.Builder().addInterceptor { chain ->
            val path = chain.request().url.encodedPath
            paths += path
            val isVersion = path == "/api/system/version"
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1)
                .code(if (isVersion) 200 else 404).message("Fixture")
                .body((if (isVersion) """{"version":"Silo.2"}""" else "").toResponseBody()).build()
        }.build()
        val client = TorrServerClient(object : TorrServerClient.BaseUrlProvider {
            override fun getTorrServerUrl() = "http://127.0.0.1:8090"
        }, object : TorrServerClient.TimeoutProvider {
            override fun getConnectTimeoutMs() = 1000L
            override fun getReadTimeoutMs() = 1000L
        }) { _, _ -> http }
        try {
            assertEquals("Silo.2", client.testConnection(null))
            assertEquals(listOf("/echo", "/api/system/version"), paths)
        } finally {
            http.dispatcher.executorService.shutdownNow()
            http.connectionPool.evictAll()
        }
    }

    @Test fun htmlFromAnInterceptingProxyIsNotReportedAsAnAvailableServer() = runBlocking {
        val http = OkHttpClient.Builder().addInterceptor { chain ->
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                .body("<html>Proxy login</html>".toResponseBody()).build()
        }.build()
        val client = TorrServerClient(object : TorrServerClient.BaseUrlProvider {
            override fun getTorrServerUrl() = "http://127.0.0.1:8090"
        }, object : TorrServerClient.TimeoutProvider {
            override fun getConnectTimeoutMs() = 1000L
            override fun getReadTimeoutMs() = 1000L
        }) { _, _ -> http }
        try {
            try {
                client.testConnection(null)
                fail("HTML was accepted as TorrServer")
            } catch (error: IllegalStateException) {
                assertTrue(error.message.orEmpty().contains("HTML"))
            }
        } finally {
            http.dispatcher.executorService.shutdownNow()
            http.connectionPool.evictAll()
        }
    }

    @Test fun configuredAddressIsUsedAndTimeoutChangesReuseTheHttpClient() = runBlocking {
        var factories = 0
        var readTimeout = 1000L
        var bytesRead = 0L
        val paths = mutableListOf<String>()
        lateinit var initialHttp: OkHttpClient
        val client = TorrServerClient(object : TorrServerClient.BaseUrlProvider {
            override fun getTorrServerUrl() = "http://127.0.0.1:9090/base"
        }, object : TorrServerClient.TimeoutProvider {
            override fun getConnectTimeoutMs() = 1000L
            override fun getReadTimeoutMs() = readTimeout
        }) { connect, read ->
            factories++
            OkHttpClient.Builder().connectTimeout(connect, TimeUnit.MILLISECONDS).readTimeout(read, TimeUnit.MILLISECONDS)
                .addInterceptor { chain ->
                    paths.add(chain.request().url.toString())
                    if (chain.request().method == "GET") {
                        return@addInterceptor Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1)
                            .code(404).message("Not Found").body("".toResponseBody()).build()
                    }
                    val source = object : Source {
                        override fun read(sink: Buffer, byteCount: Long): Long {
                            val count = minOf(byteCount, 8192).toInt()
                            sink.writeUtf8("[").write(ByteArray(count - 1) { ' '.code.toByte() })
                            bytesRead += count
                            return count.toLong()
                        }
                        override fun timeout() = Timeout.NONE
                        override fun close() = Unit
                    }.buffer()
                    val body = object : ResponseBody() {
                        override fun contentType(): MediaType? = null
                        override fun contentLength() = Long.MAX_VALUE
                        override fun source(): BufferedSource = source
                    }
                    Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(200).message("OK").body(body).build()
                }.build().also { initialHttp = it }
        }
        try {
            repeat(2) { assertEquals(" (ответ получен)", client.testConnection(null)) }
            readTimeout = 2000
            client.testConnection(null)
            assertEquals(1, factories)
            assertEquals(List(3) { listOf("http://127.0.0.1:9090/base/echo",
                "http://127.0.0.1:9090/base/api/system/version",
                "http://127.0.0.1:9090/base/torrents") }.flatten(), paths)
            assertTrue("Availability downloaded the full list", bytesRead <= 3 * 8192)
        } finally {
            initialHttp.dispatcher.executorService.shutdownNow()
            initialHttp.connectionPool.evictAll()
        }
    }
}
