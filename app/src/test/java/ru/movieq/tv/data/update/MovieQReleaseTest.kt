package ru.movieq.tv.data.update

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test

class MovieQReleaseTest {
    @Test fun comparesVersionComponentsAsNumbers() {
        val release = release("1.10.0")
        val update = MovieQRelease.selectAsset(release, "1.9.9-debug")
        assertEquals("1.10.0", update?.version)
        assertEquals("movieQ-1.10.0.apk", update?.url?.pathSegments?.last())
        assertNull(MovieQRelease.selectAsset(release, "1.10.0"))
        assertNull(MovieQRelease.selectAsset(release, "2.0.0"))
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
