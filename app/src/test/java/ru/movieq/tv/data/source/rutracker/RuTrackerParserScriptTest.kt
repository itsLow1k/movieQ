package ru.movieq.tv.data.source.rutracker

import ru.movieq.tv.config.RuTrackerSite
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RuTrackerParserScriptTest {
    @Test
    fun extractionScriptSelectsTopicFromDownloadRowsWithoutRequiringTorTopicClass() {
        val script = RuTrackerParser().buildCombinedExtractionScript()

        assertTrue(script.contains("var rows=doc.querySelectorAll('tr')"))
        assertTrue(script.contains("tr.querySelector('a[href*=\"dl.php?t=\"]')"))
        assertTrue(script.contains("candidateMatch[1]!==topicId"))
        assertTrue(script.contains("candidate.classList.contains('torTopic')"))
        assertTrue(script.contains("candidateTitle.length"))
        assertFalse(script.contains("doc.querySelectorAll('a.torTopic"))
    }

    @Test
    fun paginatedScriptUsesBridgeFetchDomParserAndBoundedWorkers() {
        val script = RuTrackerParser().buildPaginatedFetchScript(
            runId = "run-1",
            pageUrls = listOf(RuTrackerSite.DEFAULT.searchUrlPrefix + "x&start=50"),
            totalPages = 2,
            maxConcurrentRequests = 9,
            pageTimeoutMs = 12345
        )
        assertTrue(script.contains("window.RuTrackerSearchBridge"))
        assertTrue(script.contains("if(!bridge){return;}"))
        assertTrue(script.contains("credentials:'same-origin'"))
        assertTrue(script.contains("await r.arrayBuffer()"))
        assertTrue(script.contains("new TextDecoder('windows-1251')"))
        assertTrue(script.contains("new Uint8Array(bytes)"))
        assertFalse(script.contains("await r.text()"))
        assertFalse(script.contains("readAsText"))
        assertTrue(script.contains("new DOMParser()"))
        assertTrue(script.contains("r.headers.get('cf-mitigated')==='challenge'"))
        assertTrue(script.indexOf("r.headers.get('cf-mitigated')") < script.indexOf("if(!r.ok)"))
        assertTrue(script.indexOf("var state=inspect(doc)") < script.indexOf("var items=extract(doc,r.url)"))
        assertTrue(script.contains("bridge.onPageResults(runId,url,payload"))
        assertTrue(script.contains("var bytes=await r.arrayBuffer();var networkMs=now()-started;if(!active())return"))
        assertTrue(script.contains("bridge.onPageError(runId,url,"))
        assertTrue(script.contains("bridge.onChallenge(runId,url,p)"))
        assertTrue(script.contains("Math.min(3,urls.length)"))
        assertTrue(script.contains("setTimeout(function(){c.abort();},12345)"))
    }

    @Test
    fun exportsRuntimeLifecycleScriptWhenRequested() {
        if (System.getenv("RUTORRENT_EXPORT_FETCH_SCRIPT") != "1") return
        val site = RuTrackerSite.DEFAULT
        val script = RuTrackerParser(site).buildPaginatedFetchScript(
            "run-A", listOf(50, 100).map { site.searchUrlPrefix + "x&start=$it" },
            3, 1, 30000
        )
        java.io.File("build/test-fixtures/fetch-lifecycle.js").apply {
            requireNotNull(parentFile).mkdirs()
            writeText("// Origin: ${site.origin}\n$script")
            resolveSibling("auth-lifecycle.js").writeText(RuTrackerPagePolicy.authInspectionScript(true, site))
        }
    }
}
