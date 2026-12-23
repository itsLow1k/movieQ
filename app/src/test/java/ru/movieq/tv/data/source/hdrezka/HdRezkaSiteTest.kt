package ru.movieq.tv.data.source.hdrezka

import org.junit.Assert.*
import org.junit.Test

class HdRezkaSiteTest {
    @Test fun searchPreservesTitleWithoutCreatingExtraParameters() {
        val origin = requireNotNull(HdRezkaSite.origin("HDREZKAVKTEST.ORG"))
        val title = "Война и мир + фильм & #1"
        val search = HdRezkaSite.startUrl(origin, " $title ")
        assertEquals("/search/", search.encodedPath)
        assertEquals(setOf("do", "subaction", "q"), search.queryParameterNames)
        assertEquals(title, search.queryParameter("q"))
        assertEquals(origin, HdRezkaSite.startUrl(origin, " "))
    }

    @Test fun mirrorSettingsOnlyAcceptHttpsOrigins() {
        listOf("", "http://example.org", "https://user@example.org", "https://example.org/path",
            "https://example.org/?q=a", "https://example.org/#a").forEach {
            assertNull(it, HdRezkaSite.origin(it))
        }
        val origin = requireNotNull(HdRezkaSite.origin("example.org:8443"))
        assertTrue(HdRezkaSite.isSameOrigin(origin, "https://example.org:8443/search/"))
        assertFalse(HdRezkaSite.isSameOrigin(origin, "https://example.org/search/"))
        assertFalse(HdRezkaSite.isSameOrigin(origin, "https://example.org.evil.test:8443/search/"))
        assertFalse(HdRezkaSite.isSameOrigin(origin, "intent://example.org/"))
    }

    @Test fun removedLibraryMirrorUsesOnlyTheOriginalPathOnTheActiveMirror() {
        val current = "https://active.example:8443/"
        val saved = "https://old.example/films/1-%D0%90.html?old=token#player"
        val allowed = listOf(current)
        assertEquals(current + "films/1-%D0%90.html", HdRezkaSite.libraryUrl(saved, current, allowed).toString())
        assertEquals(saved, HdRezkaSite.libraryUrl(saved, current, allowed + "https://old.example/").toString())
        assertNull(HdRezkaSite.libraryUrl(saved, current, emptyList()))
        assertNull(HdRezkaSite.libraryUrl("http://old.example/film", current, allowed))
        assertNull(HdRezkaSite.libraryUrl("https://user@old.example/film", current, allowed))
    }

    @Test fun redirectedLoginPageUsesTheMirrorOrigin() {
        assertEquals(
            "https://mirror.example:8443/",
            HdRezkaSite.pageOrigin("https://mirror.example:8443/login/?from=rezka#form").toString()
        )
        assertNull(HdRezkaSite.pageOrigin("http://mirror.example/login/"))
        assertNull(HdRezkaSite.pageOrigin("https://rezka.ag@mirror.example/login/"))
    }
}
