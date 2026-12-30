package ru.movieq.tv

import okio.Buffer
import org.junit.Assert.assertEquals
import org.junit.Test

class MetricsTest {
    @Test fun onlyKnownCountersLeaveTheQueue() {
        val values = mapOf("actions:library" to 3, "errors:crash" to 1, "errors:private" to 2,
            "source:HTML" to 5, "region:US" to 1, "version" to 15, "search_time:slow" to -1,
            "actions:search" to 10001, "errors:player" to "details", "load_time:fast" to 7)
        assertEquals(mapOf("region:US" to 1, "actions:library" to 3, "errors:crash" to 1, "source:HTML" to 5,
            "load_time:fast" to 7), queuedCounters(values))
    }

    @Test fun installationCategories() {
        assertEquals(InstallationDevice.PHONE, installationDevice(false, true, 599, false, true))
        assertEquals(InstallationDevice.TABLET, installationDevice(false, true, 600, false, false))
        assertEquals(InstallationDevice.TV, installationDevice(true, false, 720, true, true))
        assertEquals(InstallationDevice.BOX, installationDevice(false, false, 720, false, true))
        assertEquals(InstallationDevice.TV_UNKNOWN, installationDevice(true, true, 720, false, false))
        assertEquals(InstallationDevice.OTHER, installationDevice(false, false, 720, false, false))
        assertEquals(mapOf("device:phone" to 1), queuedCounters(mapOf("device:phone" to 1, "device:model" to 1)))
    }

    @Test fun onlyFixedCategoriesAndVersionNumbersAreAccepted() {
        val accepted = listOf("playback:open.recovered.1.3.4", "version:1.3.1b", "upgrade:1.3.1b", "stage:done.1.3.1b", "source:HD_REZKA",
            "duration:HDREZKA.fast", "result:RUTOR.cancel", "frame_time:long", "actions:handoff")
        val rejected = listOf("playback:user.recovered.1.3.4", "playback:open.secret.1.3.4", "upgrade:private", "result:HTML.query", "stage:upgraded.1.2.3",
            "device:secret", "duration:user.long", "delivery_upgrade:1.3.1b")
        assertEquals(accepted.toSet(), queuedCounters((accepted + rejected).associateWith { 1 }).keys)
    }

    @Test fun durationBuckets() {
        assertEquals(listOf("fast", "medium", "medium", "slow", "slow", "long"),
            listOf(999L, 1000L, 2999L, 3000L, 9999L, 10000L).map(::durationBand))
    }

    @Test fun singleBinaryCounterWithoutCharsetOrMetadata() {
        val request = counterRequest(Metric.LIBRARY.code, 3, "00".repeat(32))
        val body = requireNotNull(request.body)
        assertEquals("application/octet-stream", body.contentType().toString())
        assertEquals("actions:library:3", Buffer().apply { body.writeTo(this) }.readUtf8())
        assertEquals(setOf("User-Agent", "X-MovieQ-Report"), request.headers.names())
        val nonce = "a".repeat(32)
        assertEquals("v1.30000000.$nonce.f593443900ed049ab599113bcac6d3224b8f7efe706e8450a0b1b3b3738a30ac",
            ru.movieq.tv.data.network.VpsSecurity.report("actions:library:3".toByteArray(), "00".repeat(32), 30000000L, nonce))
        assertEquals("https", request.url.scheme)
        assertEquals(null, request.url.query)
    }
}
