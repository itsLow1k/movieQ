package ru.movieq.tv.data.network

import java.net.URI
import okhttp3.Credentials

internal data class NetworkSettings(
    val proxyEnabled: Boolean = false,
    val proxyAddress: String = "",
    val proxyCredentials: ProxyCredentials? = null,
    val credentialsUnavailable: Boolean = false
) {
    val blocked: Boolean get() = proxyEnabled && credentialsUnavailable
    val proxy: NetworkEndpoint? get() = if (proxyEnabled) parseProxy(proxyAddress) else null
    val proxyRoute: ProxyRoute? get() = if (blocked) null else proxy?.let { ProxyRoute(it, proxyCredentials) }

    fun withProxyAddress(endpoint: NetworkEndpoint, enableOnSave: Boolean): NetworkSettings = copy(
        proxyEnabled = enableOnSave || proxyEnabled,
        proxyAddress = endpoint.authority,
        proxyCredentials = proxyCredentials.takeIf { endpoint == parseProxy(proxyAddress) },
        credentialsUnavailable = credentialsUnavailable && endpoint == parseProxy(proxyAddress)
    )

    companion object {
        const val CREDENTIALS_ERROR = "Не удалось прочитать авторизацию прокси. Введите её заново или отключите прокси."

        fun restore(enabled: Boolean, address: String, stored: String?, decrypt: (String) -> String): NetworkSettings {
            val settings = NetworkSettings(enabled && parseProxy(address) != null, address)
            if (stored == null) return settings
            return try {
                val decoded = decrypt(stored)
                require(':' in decoded)
                settings.copy(proxyCredentials = ProxyCredentials(decoded.substringBefore(':'), decoded.substringAfter(':')))
            } catch (_: Exception) {
                settings.copy(credentialsUnavailable = true)
            }
        }

        fun parseProxy(value: String): NetworkEndpoint? =
            NetworkEndpoint.parse(value.trim().removePrefix("http://"))
    }
}

internal data class ProxyCredentials(val username: String, val password: String) {
    init {
        require(validUsername(username) && validPassword(password))
    }

    val authorization: String get() = Credentials.basic(username, password, Charsets.UTF_8)

    override fun toString(): String = "ProxyCredentials(••••)"

    companion object {
        fun validUsername(value: String): Boolean =
            value.isNotBlank() && ':' !in value && validPassword(value)

        fun validPassword(value: String): Boolean =
            value.length <= 512 && value.none(Char::isISOControl)
    }
}

internal data class ProxyRoute(val endpoint: NetworkEndpoint, val credentials: ProxyCredentials?)

internal data class NetworkEndpoint(val host: String, val port: Int) {
    val authority: String get() = if (':' in host) "[$host]:$port" else "$host:$port"

    companion object {
        fun parse(input: String): NetworkEndpoint? {
            val value = input.trim()
            if (value.isEmpty() || value.length > 300 || value.any { it in "/?#@" } || value.endsWith(':')) return null
            val uri = runCatching { URI("http://$value") }.getOrNull() ?: return null
            val host = uri.host?.removeSurrounding("[", "]")?.lowercase() ?: return null
            return NetworkEndpoint(host, uri.port).takeIf { it.port in 1..65535 }
        }
    }
}
