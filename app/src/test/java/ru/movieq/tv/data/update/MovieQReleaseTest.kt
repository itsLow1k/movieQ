package ru.movieq.tv.data.update

import kotlinx.coroutines.runBlocking
import okio.Buffer
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class MovieQReleaseTest {
    @Test fun copyReportsBytesAndVerifiesTheExactFile() {
        val input = Buffer().write(ByteArray(32768))
        val asset = requireNotNull(MovieQRelease.selectAsset(release("2.0.0"), "1.0.0"))
            .copy(size = input.size, sha256 = input.sha256().hex())
        val progress = mutableListOf<MovieQRelease.Progress>()
        val output = Buffer()
        MovieQRelease.copyApk(input.clone(), output, asset) { progress.add(it) }
        assertEquals(input, output)
        val bytes = progress.filterIsInstance<MovieQRelease.Progress.Downloading>().map { it.bytes }
        assertEquals(0L, bytes.first())
        assertTrue(bytes.size > 2 && bytes.zipWithNext().all { (a, b) -> a < b })
        assertEquals(asset.size, bytes.last())
        assertEquals(MovieQRelease.Progress.Verifying, progress.last())
        assertThrows(IllegalStateException::class.java) {
            MovieQRelease.copyApk(input.clone(), Buffer(), asset.copy(sha256 = "bad")) {}
        }
        assertThrows(IllegalStateException::class.java) {
            MovieQRelease.copyApk(input.clone().writeByte(1), Buffer(), asset) {}
        }
        assertThrows(java.io.EOFException::class.java) {
            MovieQRelease.copyApk(Buffer(), Buffer(), asset) {}
        }
    }

    @Test fun comparesVersionComponentsAsNumbers() {
        val release = release("1.10.0")
        val update = MovieQRelease.selectAsset(release, "1.9.9-debug")
        assertEquals("1.10.0", update?.version)
        assertEquals("movieQ-1.10.0.apk", update?.url?.pathSegments?.last())
        assertNull(MovieQRelease.selectAsset(release, "1.10.0"))
        assertNull(MovieQRelease.selectAsset(release, "2.0.0"))
    }

    @Test fun offersNumericReleaseToBothPreviousVersions() {
        val update = release("1.2.3")
        for (installed in listOf("1.2.2", "1.2.2a")) {
            assertEquals("1.2.3", MovieQRelease.selectAsset(update, installed, "1.2.2a")?.version)
        }
        assertEquals("1.2.3a", MovieQRelease.selectAsset(release("1.2.3a"), "1.2.3")?.version)
    }

    @Test fun ordersLetterFixesAfterTheirBaseAndBeforeTheNextPatch() {
        assertEquals("1.2.2a", MovieQRelease.selectAsset(release("1.2.2a"), "1.2.2")?.version)
        assertNull(MovieQRelease.selectAsset(release("1.2.2"), "1.2.2a"))
        assertNull(MovieQRelease.selectAsset(release("1.2.2a"), "1.2.2a-debug"))
        assertNull(MovieQRelease.selectAsset(release("1.2.2a"), "1.2.2", "1.2.2a"))
        assertTrue(MovieQRelease.isNewerThanDeclined("1.2.2b", "1.2.2a"))
        assertEquals("1.2.3", MovieQRelease.selectAsset(release("1.2.3"), "1.2.2a")?.version)
        assertThrows(IllegalStateException::class.java) { MovieQRelease.selectAsset(release("1.2.3rc"), "1.2.2a") }
    }

    @Test fun requiresTheOfficialApkAndItsDigestForANewVersion() {
        val release = release("1.1.0")
        val apk = release.getJSONArray("assets").getJSONObject(0)
        val expectedUrl = apk.getString("browser_download_url")
        apk.put("browser_download_url", expectedUrl.replace("itsLow1k", "another-owner"))
        assertThrows(IllegalStateException::class.java) { MovieQRelease.selectAsset(release, "1.0.0") }
        apk.put("browser_download_url", expectedUrl).remove("digest")
        assertThrows(IllegalStateException::class.java) { MovieQRelease.selectAsset(release, "1.0.0") }
        release.put("assets", JSONArray())
        assertThrows(IllegalStateException::class.java) { MovieQRelease.selectAsset(release, "1.0.0") }
    }

    @Test fun onlyOffersVersionsAboveTheDeclinedVersionDuringStartup() {
        assertNull(MovieQRelease.selectAsset(release("1.9.9"), "1.0.0", "1.10.0"))
        assertNull(MovieQRelease.selectAsset(release("1.10.0"), "1.0.0", "1.10.0"))
        assertEquals("1.10.1", MovieQRelease.selectAsset(release("1.10.1"), "1.0.0", "1.10.0")?.version)
        assertEquals("1.10.0", MovieQRelease.selectAsset(release("1.10.0"), "1.0.0")?.version)
    }

    @Test fun extractsReadableNotesFromReleaseBody() {
        val release = release("1.1.0").put("body", """
            ## Что нового
            - **Новые фильтры** для поиска
            - Исправлена [ошибка](https://example.com/issue)
            **Full Changelog**: https://example.com/compare
        """.trimIndent())
        assertEquals("Что нового\n• Новые фильтры для поиска\n• Исправлена ошибка",
            MovieQRelease.selectAsset(release, "1.0.0")?.fullNotes)
        val longLine = "Изменения ".repeat(100).trimEnd()
        assertEquals(longLine, MovieQRelease.selectAsset(release.put("body", longLine), "1.0.0")?.fullNotes)
    }

    @Test fun fullNotesKeepHeadingsAndAllChanges() {
        val changes = (1..40).map { "Изменение $it" }
        val body = "## Новое\n" + changes.joinToString("\n") { "- **$it**" }
        val asset = requireNotNull(MovieQRelease.selectAsset(release("1.1.0").put("body", body), "1.0.0"))
        assertEquals("Новое\n" + changes.joinToString("\n") { "• $it" }, asset.fullNotes)
        assertEquals("", MovieQRelease.selectAsset(release("1.1.0").put("body", JSONObject.NULL), "1.0.0")?.fullNotes)
    }

    @Test fun combinesStableReleasesAcrossPagesWithoutChangingTheApk() = runBlocking {
        val latest = requireNotNull(MovieQRelease.selectAsset(release("1.10.0").put("body", "- Поиск"), "1.2.3-debug"))
        val first = JSONArray().put(release("1.2.3")).put(release("1.2.3a").put("body", "Вход"))
            .put(release("1.8.0").put("draft", true)).put(release("1.9.0").put("prerelease", true))
            .put(release("1.11.0")).put(release("1.10.0")).put(release("1.0.0"))
        while (first.length() < 100) first.put(JSONObject().put("tag_name", "invalid"))
        val result = MovieQRelease.withReleaseHistory(latest, "1.2.3-debug") { page ->
            when (page) {
                1 -> first
                2 -> JSONArray().put(release("1.2.3a")).put(JSONObject().put("tag_name", "v1.2.4").put("body", "**Пульт**"))
                else -> error("Unexpected page")
            }
        }
        assertEquals(latest.copy(fullNotes = "Версия 1.10.0\n• Поиск\n\nВерсия 1.2.4\nПульт\n\nВерсия 1.2.3a\nВход"), result)
    }

    @Test fun missingHistoryDoesNotBlockTheUpdate() = runBlocking {
        val latest = requireNotNull(MovieQRelease.selectAsset(release("1.2.5").put("body", "Поиск"), "1.2.4"))
        assertEquals(latest, MovieQRelease.withReleaseHistory(latest, "1.2.4") { JSONArray() })
        val fallback = MovieQRelease.withReleaseHistory(latest, "1.2.2") { throw java.io.IOException() }
        assertTrue(fallback.fullNotes.contains("Не удалось загрузить"))
        assertTrue(fallback.fullNotes.endsWith("Версия 1.2.5\nПоиск"))
    }

    @Test fun rejectsPrereleases() {
        val release = release("2.0.0").put("prerelease", true)
        assertThrows(IllegalStateException::class.java) { MovieQRelease.selectAsset(release, "1.0.0") }
    }

    private fun release(version: String): JSONObject {
        val name = "movieQ-$version.apk"
        val asset = JSONObject().put("name", name).put("state", "uploaded")
            .put("browser_download_url", "https://github.com/itsLow1k/movieQ/releases/download/v$version/$name")
            .put("size", 42).put("digest", "sha256:${"a".repeat(64)}")
        return JSONObject().put("tag_name", "v$version").put("assets", JSONArray().put(asset))
    }
}
