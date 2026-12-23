package ru.movieq.tv.data.network

import org.junit.Assert.*
import org.junit.Test

class NetworkSettingsTest {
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
