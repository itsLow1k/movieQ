package ru.movieq.tv.data.network

import android.content.Context
import androidx.webkit.ProxyConfig
import androidx.webkit.ProxyController
import androidx.webkit.WebViewFeature
import java.io.IOException
import java.net.InetSocketAddress
import java.net.Proxy
import java.util.concurrent.Executor
import kotlin.coroutines.resume
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.OkHttpClient
import okhttp3.Request
import ru.movieq.tv.data.security.CredentialCipher
import ru.movieq.tv.data.settings.RuTrackerDomains
import ru.movieq.tv.data.settings.SearchSourcePreferences
import ru.movieq.tv.data.source.hdrezka.HdRezkaSite
import ru.movieq.tv.data.source.rutracker.RuTrackerResourcePolicy

internal object ExternalNetwork {
    private const val PREFERENCES = "external_network"
    private const val PROXY_CREDENTIALS = "proxy_credentials"
    private const val PROXY_AUTHORIZATION = "Proxy-Authorization"
    private val cipher = CredentialCipher("rutorrent.proxy.credentials.v1")
    private val obsoleteDnsSettings = listOf("dns_mode", "doh_url", "dot_address", "webview_dns_enabled")
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val applyLock = Mutex()
    private val mutableSettings = MutableStateFlow(NetworkSettings())
    val settings = mutableSettings.asStateFlow()
    private var webViewReady: Deferred<Unit> = CompletableDeferred(Unit)
    private var webViewProxyTunnel: WebViewProxyTunnel? = null
    private val systemClient by lazy { OkHttpClient() }
    @Volatile private var overrideClient: OkHttpClient? = null

    fun calls(
        injectedClient: OkHttpClient? = null,
        configure: OkHttpClient.Builder.() -> Unit
    ): Call.Factory = object : Call.Factory {
        @Volatile private var cached: Pair<OkHttpClient, OkHttpClient>? = null

        override fun newCall(request: Request): Call {
            val base = injectedClient ?: overrideClient ?: systemClient
            val configured = cached?.takeIf { it.first === base }?.second
                ?: base.newBuilder().apply(configure).build().also { cached = base to it }
            return configured.newCall(request)
        }
    }

    fun initialize(context: Context) {
        val saved = context.getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE)
        val checked = NetworkSettings.restore(
            saved.getBoolean("proxy_enabled", false), saved.getString("proxy_address", "").orEmpty(),
            saved.getString(PROXY_CREDENTIALS, null), cipher::decrypt
        )
        val route = checked.proxyRoute
        overrideClient = clientFor(checked)
        mutableSettings.value = checked
        webViewReady = when {
            checked.blocked -> CompletableDeferred<Unit>().apply {
                completeExceptionally(IOException(NetworkSettings.CREDENTIALS_ERROR))
            }
            route != null -> scope.async { applyWebViewRoute(context, route) }
            else -> CompletableDeferred(Unit)
        }
        if (obsoleteDnsSettings.any(saved::contains)) {
            saved.edit().apply { obsoleteDnsSettings.forEach(::remove) }.apply()
        }
    }

    suspend fun awaitWebViewProxy() = webViewReady.await()

    fun save(context: Context, next: NetworkSettings): Deferred<Unit> {
        val appContext = context.applicationContext
        val preferences = appContext.getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE)
        return scope.async {
            applyLock.withLock {
                val previous = settings.value
                val route = next.proxyRoute
                require(!next.blocked) { NetworkSettings.CREDENTIALS_ERROR }
                val routeChanged = route != previous.proxyRoute || previous.blocked
                val encrypted = if (next.proxyCredentials == previous.proxyCredentials) null else {
                    withContext(Dispatchers.IO) {
                        next.proxyCredentials?.let { cipher.encryptVerified("${it.username}:${it.password}") }.orEmpty()
                    }
                }
                val nextClient = if (routeChanged) clientFor(next) else overrideClient
                val previousReady = webViewReady
                val completion = if (routeChanged || previousReady.isCancelled) {
                    CompletableDeferred<Unit>().also { webViewReady = it }
                } else null
                try {
                    if (completion != null) {
                        runCatching { previousReady.await() }
                        applyWebViewRoute(appContext, route)
                    }
                    preferences.edit()
                        .putBoolean("proxy_enabled", next.proxyEnabled)
                        .putString("proxy_address", next.proxyAddress)
                        .apply {
                            when {
                                next.credentialsUnavailable -> Unit
                                next.proxyCredentials == null -> remove(PROXY_CREDENTIALS)
                                encrypted != null -> putString(PROXY_CREDENTIALS, encrypted)
                            }
                        }.apply()
                    val previousClient = overrideClient
                    overrideClient = nextClient
                    mutableSettings.value = next
                    completion?.complete(Unit)
                    if (routeChanged) withContext(Dispatchers.IO) { previousClient?.connectionPool?.evictAll() }
                } catch (error: Exception) {
                    if (completion?.isCompleted == false) {
                        webViewReady = previousReady
                        completion.completeExceptionally(error)
                    }
                    throw error
                }
            }
        }
    }

    private suspend fun applyWebViewRoute(context: Context, route: ProxyRoute?) {
        val tunnel = route?.credentials?.let { credentials ->
            val sources = SearchSourcePreferences(context)
            withContext(Dispatchers.IO) {
                WebViewProxyTunnel(route.endpoint, credentials) { target -> allowsWebViewTarget(sources, target) }
            }
        }
        try {
            setWebViewProxy(tunnel?.endpoint ?: route?.endpoint)
        } catch (error: Exception) {
            if (tunnel != null) withContext(Dispatchers.IO) { tunnel.close() }
            throw error
        }
        val previous = webViewProxyTunnel
        webViewProxyTunnel = tunnel
        if (previous != null) withContext(Dispatchers.IO) { previous.close() }
    }

    internal fun allowsWebViewTarget(sources: SearchSourcePreferences, target: NetworkEndpoint): Boolean {
        val host = target.host
        if (target.port == 443) {
            if (host == RuTrackerResourcePolicy.STATIC_HOST || host == "challenges.cloudflare.com") return true
            val domains = RuTrackerDomains.choices(
                sources.getRuTrackerDomains(), sources.readRuTrackerSite().host, sources.getHiddenRuTrackerDomains()
            )
            if (domains.any { host == it || host.endsWith(".$it") }) return true
        }
        // Check the current list on every CONNECT so removing a mirror takes effect immediately.
        return HdRezkaSite.origin(target.authority)?.toString() in sources.hdRezkaOrigins
    }

    private suspend fun setWebViewProxy(proxy: NetworkEndpoint?) {
        if (!WebViewFeature.isFeatureSupported(WebViewFeature.PROXY_OVERRIDE)) {
            if (proxy == null) return
            throw IOException("На этом устройстве WebView не поддерживает прокси приложения")
        }
        suspendCancellableCoroutine<Unit> { continuation ->
            val controller = ProxyController.getInstance()
            val applied = Runnable { continuation.resume(Unit) }
            val executor = Executor { it.run() }
            if (proxy == null) {
                controller.clearProxyOverride(executor, applied)
            } else {
                val config = ProxyConfig.Builder().addProxyRule("http://${proxy.authority}").build()
                controller.setProxyOverride(config, executor, applied)
            }
        }
    }

    private fun clientFor(settings: NetworkSettings): OkHttpClient? {
        if (settings.blocked) return OkHttpClient.Builder()
            .addInterceptor { throw IOException(NetworkSettings.CREDENTIALS_ERROR) }
            .build()
        val route = settings.proxyRoute ?: return null
        val endpoint = route.endpoint
        val proxy = Proxy(Proxy.Type.HTTP, InetSocketAddress.createUnresolved(endpoint.host, endpoint.port))
        val builder = OkHttpClient.Builder().proxy(proxy)
        val authorization = route.credentials?.authorization ?: return builder.build()
        builder.proxyAuthenticator { connection, response ->
            val request = response.request
            if (connection?.proxy == proxy && request.method == "CONNECT" &&
                request.header(PROXY_AUTHORIZATION) == null &&
                response.challenges().any { it.scheme.equals("Basic", true) || it.scheme == "OkHttp-Preemptive" }
            ) request.newBuilder().header(PROXY_AUTHORIZATION, authorization).build() else null
        }
        builder.addNetworkInterceptor { chain ->
            val request = chain.request()
            if (request.url.isHttps || chain.connection()?.route()?.proxy != proxy) {
                chain.proceed(request)
            } else {
                val authorized = request.newBuilder().header(PROXY_AUTHORIZATION, authorization).build()
                // Keep proxy credentials out of redirects and responses visible to callers.
                chain.proceed(authorized).newBuilder().request(request).build()
            }
        }
        return builder.build()
    }
}
