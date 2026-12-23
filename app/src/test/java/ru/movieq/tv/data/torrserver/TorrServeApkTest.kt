package ru.movieq.tv.data.torrserver

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class TorrServeApkTest {
    @Test fun selectsTheFirstPublishedStableMatrixClient() {
        val releases = JSONArray()
            .put(release("Silo.3.Client"))
            .put(release("MatriX.153.Client", prerelease = true))
            .put(release("MatriX.152.Client", draft = true))
            .put(release("MatriX.151"))
            .put(release("MatriX.150.Client"))
            .put(release("MatriX.149.Client"))

        assertEquals("TorrServe_MatriX.150.Client.apk", TorrServeApk.selectMatrixAsset(releases)?.url?.pathSegments?.last())
    }

    @Test fun leavesPagesWithOnlySiloOrPreviewReleasesToTheNextPage() {
        val releases = JSONArray().put(release("Silo.3.Client")).put(release("MatriX.150.Client", prerelease = true))
        assertNull(TorrServeApk.selectMatrixAsset(releases))
    }

    private fun release(tag: String, prerelease: Boolean = false, draft: Boolean = false): JSONObject {
        val name = "TorrServe_$tag.apk"
        val apk = JSONObject()
            .put("name", name)
            .put("state", "uploaded")
            .put("browser_download_url", "https://github.com/YouROK/TorrServe/releases/download/$tag/$name")
            .put("size", 1024)
            .put("digest", "sha256:" + "a".repeat(64))
        return JSONObject().put("tag_name", tag).put("prerelease", prerelease).put("draft", draft)
            .put("assets", JSONArray().put(apk))
    }
}
