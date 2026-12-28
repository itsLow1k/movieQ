package ru.movieq.tv.data.network

import org.junit.Assert.*
import org.junit.Test

class NetworkSettingsTest {
    @Test fun unreadableCredentialsNeverBecomeAnAnonymousEnabledProxy() {
        val blocked = NetworkSettings.restore(true, "proxy.example:8080", "ciphertext") {
            throw java.security.KeyStoreException("unavailable")
        }
        assertTrue(blocked.blocked)
        assertTrue(blocked.credentialsUnavailable)
        assertNull(blocked.proxyRoute)
        val disabled = blocked.copy(proxyEnabled = false)
        assertFalse(disabled.blocked)
        assertTrue(disabled.credentialsUnavailable)
        assertFalse(blocked.copy(credentialsUnavailable = false).blocked)
        assertTrue(NetworkSettings.restore(true, "proxy.example:8080", "bad") { "bad" }.blocked)
        assertFalse(NetworkSettings.restore(true, "proxy.example:8080", null) { error("unexpected") }.blocked)
        val restored = NetworkSettings.restore(true, "proxy.example:8080", "saved") { "user:pass:word" }
        assertEquals(ProxyCredentials("user", "pass:word"), restored.proxyRoute?.credentials)
    }

    @Test fun proxyRequiresAnExplicitPortAndRejectsEmbeddedCredentials() {
        assertEquals(NetworkEndpoint("proxy.example", 8080), NetworkSettings.parseProxy("http://Proxy.Example:8080"))
        assertEquals(NetworkEndpoint("::1", 8080), NetworkSettings.parseProxy("[::1]:8080"))
        assertNull(NetworkSettings.parseProxy("proxy.example"))
        assertNull(NetworkSettings.parseProxy("https://proxy.example:8080"))
        assertNull(NetworkSettings.parseProxy("user:password@proxy.example:8080"))
        assertNull(NetworkSettings.parseProxy("proxy.example:8080/path"))
        assertNull(NetworkSettings.parseProxy("proxy.example:65536"))
    }

    @Test fun changingTheEndpointClearsCredentialsForTheOldServer() {
        val credentials = ProxyCredentials("tv-user", "fixture:password")
        val settings = NetworkSettings(true, "proxy.example:8080", credentials)
        val same = settings.withProxyAddress(NetworkEndpoint("proxy.example", 8080), false)
        val changed = settings.withProxyAddress(NetworkEndpoint("proxy.example", 8888), false)

        assertEquals(credentials, same.proxyRoute?.credentials)
        assertNull(changed.proxyRoute?.credentials)
        assertEquals(credentials, settings.copy(proxyEnabled = false).proxyCredentials)
        assertNull(settings.copy(proxyEnabled = false).proxyRoute)
    }

    @Test fun basicCredentialsAllowColonsInPasswordsAndRejectControlCharacters() {
        val credentials = ProxyCredentials("user", "pass:word")
        assertEquals("Basic dXNlcjpwYXNzOndvcmQ=", credentials.authorization)
        assertFalse(credentials.toString().contains("pass:word"))
        assertFalse(ProxyCredentials.validUsername("user:name"))
        assertFalse(ProxyCredentials.validPassword("a\r\nb"))
    }
}
