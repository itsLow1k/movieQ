package ru.movieq.tv.data.network

import java.net.SocketTimeoutException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class ServerHealthTest {
    @Test fun cooldownExpiresAndSuccessClearsIt() {
        var time = 0L
        val health = ServerHealth { time }
        val hosts = listOf("a", "b")
        health.record("a", false)
        assertEquals(hosts.reversed(), health.ordered(hosts) { it })
        time = 60_000
        assertEquals(hosts, health.ordered(hosts) { it })
        health.record("a", false)
        health.record("a", true)
        assertEquals(hosts, health.ordered(hosts) { it })
    }

    @Test fun timeoutAndServiceFailureReachBackupAndEmptyResultStopsSearch() = runBlocking {
        val calls = mutableListOf<String>()
        val result = requestWithFallback(listOf("a", "b", "c", "d"), ServerHealth(), { it }, 2000, 100) {
            calls.add(it)
            when (it) {
                "a" -> delay(500)
                "b" -> throw ApiHttpException(503, "busy")
            }
            emptyList<String>()
        }
        assertEquals(listOf("a", "b", "c"), calls)
        assertEquals("c", result.first)
    }

    @Test fun loginAndCancellationStopImmediately() = runBlocking {
        for (error in listOf(ApiHttpException(401, "login"), CancellationException())) {
            val calls = mutableListOf<String>()
            val caught = runCatching {
                requestWithFallback(listOf("a", "b"), ServerHealth(), { it }, 1000, 500) {
                    calls.add(it)
                    throw error
                }
            }.exceptionOrNull()
            assertEquals(error.javaClass, caught?.javaClass)
            assertEquals(listOf("a"), calls)
        }
    }

    @Test fun retriesDeferredAddressAsLastResort() = runBlocking {
        val health = ServerHealth()
        health.record("a", false)
        val calls = mutableListOf<String>()
        val result = requestWithFallback(listOf("a", "b"), health, { it }, 1000, 500) {
            calls.add(it)
            if (it == "b") throw SocketTimeoutException()
            "ok"
        }
        assertEquals(listOf("b", "a"), calls)
        assertEquals("ok", result.second)
    }
}
