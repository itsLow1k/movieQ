package ru.movieq.tv.ui.settings

import ru.movieq.tv.FailureAt
import ru.movieq.tv.Metrics
import ru.movieq.tv.data.network.ServerHealth
import android.app.Activity
import android.os.SystemClock
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.TextView
import android.widget.Toast
import androidx.compose.ui.graphics.toArgb
import java.net.ConnectException
import java.net.SocketTimeoutException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import ru.movieq.tv.config.RuTrackerSite
import ru.movieq.tv.core.logging.AppErrorLogger
import ru.movieq.tv.data.AppPreferences
import ru.movieq.tv.data.SessionRepository
import ru.movieq.tv.data.settings.JacRedServerProfile
import ru.movieq.tv.data.settings.RuTrackerDomains
import ru.movieq.tv.data.settings.SourceSearchMode
import ru.movieq.tv.data.source.hdrezka.HdRezkaBrowserSession
import ru.movieq.tv.data.source.hdrezka.HdRezkaSite
import ru.movieq.tv.data.source.jacred.JacRedClient
import ru.movieq.tv.data.source.rutor.RutorClient
import ru.movieq.tv.data.source.rutor.withRutorFallback
import ru.movieq.tv.data.source.rutracker.RuTrackerAvailabilityPolicy
import ru.movieq.tv.data.source.rutracker.RuTrackerDomainStatus
import ru.movieq.tv.data.source.rutracker.RuTrackerDomainStatus.Kind
import ru.movieq.tv.data.torrserver.TorrServerClient
import ru.movieq.tv.ui.common.UiUtils
import ru.movieq.tv.ui.state.MovieQViewModel
import ru.movieq.tv.ui.theme.AppColors
import ru.movieq.tv.ui.theme.TvLayout
import ru.movieq.tv.ui.theme.TvScreenColors

internal data class JacRedProbeResult(val status: AvailabilityResult, val elapsedMs: Long)

internal class ConnectionChecks(
    private val activity: Activity,
    private val root: FrameLayout,
    private val scope: CoroutineScope,
    private val viewModel: MovieQViewModel,
    sessionRepository: SessionRepository,
    private val torrServerClient: TorrServerClient,
    private val preferences: AppPreferences,
    private val onApiFallback: (SourceSearchMode) -> Unit,
    private val onDomainFallback: (RuTrackerSite) -> Unit,
    private val onHdRezkaFallback: () -> Unit
) {
    private val sourceJobs = mutableMapOf<SourceSearchMode, Job>()
    private val webViewProbe = RuTrackerWebViewProbe(activity, root, sessionRepository)
    private val currentDomain = sessionRepository.ruTrackerSite
    private var hdRezkaLoginRequiredAt: String? = null
    private var torrServerCheckJob: Job? = null
    private var torrServerCheckUrl: String? = null
    private var torrServerCheckGeneration = 0L
    private val stopObservingRutorOrigin = preferences.observeRutorOrigin {
        val source = SourceSearchMode.RUTOR
        if (viewModel.selectedSource == source || viewModel.hasSourceCheck(source)) {
            checkSource(showToast = false, restart = true, source = source)
        }
    }

    fun checkTorrServer(showToast: Boolean = true, restart: Boolean = false, retryLocal: Boolean = false) {
        val url = viewModel.normalizeTorrServerUrl(viewModel.torrServerState.value.url)
        val local = url.toHttpUrlOrNull()?.host in setOf("127.0.0.1", "localhost", "::1")
        if (!restart && torrServerCheckJob?.isActive == true && torrServerCheckUrl == url) return
        val generation = ++torrServerCheckGeneration
        torrServerCheckJob?.cancel()
        torrServerCheckUrl = url
        torrServerCheckJob = scope.launch {
            viewModel.setTorrServerTesting(true)
            try {
                val failure = checkTorrServerEndpoint(url, retryLocal && local)
                if (generation != torrServerCheckGeneration) return@launch
                if (url != viewModel.normalizeTorrServerUrl(viewModel.torrServerState.value.url)) {
                    viewModel.setTorrServerTesting(false, null)
                    return@launch
                }
                failure?.let { error ->
                    // A local service may be intentionally stopped until a torrent is selected.
                    if (showToast || !local) Metrics.failure(FailureAt.PROBE, error,
                        point = if (local) "local" else "remote")
                    AppErrorLogger.log(
                        "ConnectionChecks",
                        "TorrServer availability check failed",
                        error
                    )
                }
                val localServerNotResponding = local && failure is ConnectException
                viewModel.setTorrServerTesting(false, failure == null, localServerNotResponding)
                if (showToast) {
                    Toast.makeText(
                        activity,
                        when {
                            failure == null -> "TorrServer доступен"
                            localServerNotResponding -> "Локальный TorrServer не отвечает"
                            else -> "TorrServer недоступен: ${failure.message}"
                        },
                        Toast.LENGTH_LONG
                    ).show()
                }
            } finally {
                if (generation == torrServerCheckGeneration) {
                    viewModel.setTorrServerTesting(false)
                    torrServerCheckJob = null
                }
            }
        }
    }

    private suspend fun checkTorrServerEndpoint(url: String, retryLocal: Boolean): Exception? {
        var retries = 0
        while (true) {
            try {
                torrServerClient.testConnection(url)
                return null
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                if (!retryLocal || error !is ConnectException || retries == 2) return error
                retries++
                delay(700L * retries)
            }
        }
    }

    fun checkSource(showToast: Boolean = true, restart: Boolean = false,
        source: SourceSearchMode = viewModel.selectedSource, hdRezkaLoginPage: HttpUrl? = null) {
        if (sourceJobs[source]?.isActive == true && !restart) return
        cancelSourceCheck(source)
        val keepHdRezkaGate = source == SourceSearchMode.HD_REZKA && hdRezkaLoginPage == null &&
            hdRezkaLoginRequiredAt == preferences.hdRezkaOrigin
        val rutorOrigin = preferences.rutorOrigin
        viewModel.setRuTrackerSiteCheckState(checking = true, available = true.takeIf { keepHdRezkaGate },
            problem = HdRezkaSite.LOGIN_REQUIRED.takeIf { keepHdRezkaGate }, source = source)
        sourceJobs[source] = scope.launch {
            val checked = when (source) {
                SourceSearchMode.HTML -> checkDomains() ?: return@launch
                SourceSearchMode.JACRED -> try {
                    checkJacRedServers()
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    jacRedStorageError
                }
                SourceSearchMode.RUTOR -> probeRutor(rutorOrigin, allowFallback = true).also {
                    if (rutorOrigin != preferences.rutorOrigin) return@launch
                }
                SourceSearchMode.HD_REZKA -> if (hdRezkaLoginPage == null) checkHdRezkaDomains()
                    else checkHdRezkaLoginResult(hdRezkaLoginPage)
            }
            val result = if (keepHdRezkaGate && checked.available != true &&
                hdRezkaLoginRequiredAt == preferences.hdRezkaOrigin) {
                AvailabilityResult(true, HdRezkaSite.LOGIN_REQUIRED)
            } else checked
            if (source == SourceSearchMode.HD_REZKA) {
                hdRezkaLoginRequiredAt = preferences.hdRezkaOrigin.takeIf { result.problem == HdRezkaSite.LOGIN_REQUIRED }
            }
            if (result.available != true && (result.available == false || result.error != null) &&
                result.problem != RuTrackerAvailabilityPolicy.CLOUDFLARE &&
                result != noJacRedServer) {
                val point = when (source) {
                    SourceSearchMode.HTML -> "tracker"
                    SourceSearchMode.JACRED -> "jacred"
                    SourceSearchMode.RUTOR -> "rutor"
                    SourceSearchMode.HD_REZKA -> "rezka"
                }
                Metrics.failure(FailureAt.PROBE, result.error, point = point)
            }
            viewModel.setRuTrackerSiteCheckState(false, result.available, result.problem, source)
            if (hdRezkaLoginPage != null) {
                val message = when {
                    result.available == true && result.problem == null -> {
                        val searchPage = HdRezkaSite.origin(preferences.hdRezkaOrigin)?.resolve("/search/")
                        if (searchPage != null && HdRezkaBrowserSession.hasAccountCookies(searchPage)) {
                            "Вход успешен, поиск доступен"
                        } else {
                            "Поиск доступен. Сохранение входа не подтверждено. Можно войти через браузер."
                        }
                    }
                    result.problem == HdRezkaSite.LOGIN_REQUIRED -> "Не удалось подтвердить вход. Сайт снова запросил авторизацию."
                    else -> "Не удалось подтвердить доступ к поиску. ${result.problem ?: "Попробуйте ещё раз."}"
                }
                showHdRezkaLoginMessage(message)
            } else if (showToast && source == viewModel.selectedSource) {
                Toast.makeText(activity, viewModel.authState.value.ruTrackerSiteStatus, Toast.LENGTH_LONG).show()
            }
        }
    }

    private fun showHdRezkaLoginMessage(message: String) {
        root.findViewWithTag<View>("hdrezka-login-result")?.let(root::removeView)
        val popup = TextView(activity).apply {
            tag = "hdrezka-login-result"
            text = message
            textSize = 18f
            setTextColor(AppColors.TEXT_PRIMARY)
            gravity = Gravity.CENTER
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
            background = UiUtils.roundedDrawable(activity, TvScreenColors.panelTop.toArgb(), TvLayout.controlRadius, TvScreenColors.divider.toArgb(), 1)
            val horizontal = UiUtils.dp(activity, 24)
            val vertical = UiUtils.dp(activity, 14)
            setPadding(horizontal, vertical, horizontal, vertical)
        }
        val params = FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT,
            Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
        ).apply {
            val margin = UiUtils.dp(activity, 32)
            setMargins(margin, 0, margin, margin)
        }
        root.addView(popup, params)
        popup.postDelayed({ root.removeView(popup) }, 5_000)
    }

    fun requireHdRezkaLogin(address: String) {
        if (address != preferences.hdRezkaOrigin) return
        cancelSourceCheck(SourceSearchMode.HD_REZKA)
        hdRezkaLoginRequiredAt = address
        viewModel.setRuTrackerSiteCheckState(false, true, HdRezkaSite.LOGIN_REQUIRED, SourceSearchMode.HD_REZKA)
    }

    private suspend fun checkHdRezkaLoginResult(page: HttpUrl): AvailabilityResult {
        val previous = preferences.hdRezkaOrigin
        val result = checkHdRezkaAfterLogin(page)
        if (preferences.hdRezkaOrigin != previous) return AvailabilityResult(null, "Домен изменился")
        val mirror = result.address
        if (mirror != null && mirror != previous && result.status == AvailabilityResult(true, null)) {
            preferences.selectHdRezkaOrigin(mirror, preferences.isHdRezkaOriginManuallySelected)
            onHdRezkaFallback()
        }
        return result.status
    }

    private suspend fun checkHdRezkaDomains(): AvailabilityResult {
        val current = preferences.hdRezkaOrigin
        val manual = preferences.isHdRezkaOriginManuallySelected
        val result = if (manual) {
            checkHdRezkaDomain(current)
        } else {
            val addresses = ServerHealth.rezka.ordered((listOf(current) + preferences.hdRezkaOrigins).distinct()) { it }
            val guest = findAvailableHdRezkaDomain(addresses.first(), addresses)
            if (guest.status == AvailabilityResult(true, null)) guest
            else {
                val withSession = checkHdRezkaDomain(current)
                when {
                    withSession.status == AvailabilityResult(true, null) -> withSession
                    guest.status.available == true -> guest
                    withSession.status.available == true -> AddressAvailability(current, withSession.status)
                    else -> guest
                }
            }
        }
        if (current != preferences.hdRezkaOrigin || manual != preferences.isHdRezkaOriginManuallySelected) {
            return AvailabilityResult(null, "Домен изменился")
        }
        val address = result.address ?: return result.status
        if (address != current) {
            if (result.status == AvailabilityResult(true, null) && (manual || address !in preferences.hdRezkaOrigins)) {
                preferences.selectHdRezkaOrigin(address, manual)
            } else if (manual) {
                return result.status
            } else if (!preferences.selectCheckedHdRezkaOrigin(current, address)) {
                return AvailabilityResult(null, "Список доменов изменился")
            }
            onHdRezkaFallback()
        }
        return result.status
    }

    suspend fun findTrackerBackup(excluded: Set<String>): RuTrackerSite? {
        fun choices() = RuTrackerDomains.choices(
            preferences.getRuTrackerDomains(), currentDomain.host, preferences.getHiddenRuTrackerDomains()
        ).filterNot { it == currentDomain.host || it in excluded }
        ServerHealth.tracker.record(currentDomain.host, false)
        val candidates = ServerHealth.tracker.ordered(choices()) { it }
        return kotlinx.coroutines.withTimeoutOrNull(9_000L) {
            for (host in candidates) {
                val site = RuTrackerSite.fromInput(host) ?: continue
                val result = webViewProbe.check(site, 3_000L, viewModel.authState.value.userAgent, restrictRedirects = true)
                ServerHealth.tracker.record(host, result.available == true)
                if (result.available == true && result.problem == null && host in choices()) {
                    return@withTimeoutOrNull site
                }
            }
            null
        }
    }

    private suspend fun checkDomains(): AvailabilityResult? {
        viewModel.awaitAuthRestore()
        val hosts = if (viewModel.selectedSource != SourceSearchMode.HTML) listOf(currentDomain.host)
        else RuTrackerDomains.choices(
            preferences.getRuTrackerDomains(), currentDomain.host, preferences.getHiddenRuTrackerDomains()
        )
        val userAgent = viewModel.authState.value.userAgent
        val ordered = hosts.take(1) + ServerHealth.tracker.ordered(hosts.drop(1)) { it }
        val result = checkRuTrackerAddresses(ordered) { host ->
            val current = host == currentDomain.host
            val checked = webViewProbe.check(
                requireNotNull(RuTrackerSite.fromInput(host)),
                if (current) 8_000L else 3_000L,
                userAgent = userAgent,
                restrictRedirects = !current
            )
            ServerHealth.tracker.record(host, checked.available == true || checked.problem == RuTrackerAvailabilityPolicy.CLOUDFLARE)
            AvailabilityResult(checked.available, checked.problem, checked.error)
        }
        val host = result.address
        if (host != null && host != currentDomain.host) {
            if (viewModel.selectedSource != SourceSearchMode.HTML) {
                viewModel.forgetBackgroundSourceCheck(SourceSearchMode.HTML)
                return null
            }
            if (host !in RuTrackerDomains.choices(preferences.getRuTrackerDomains(), currentDomain.host,
                    preferences.getHiddenRuTrackerDomains())) {
                return AvailabilityResult(null, "Список доменов изменился")
            }
            onDomainFallback(requireNotNull(RuTrackerSite.fromInput(host)))
            return null
        }
        return result.status
    }

    // The active row and home share one request. A dialog can close before the reply.
    // An explicit choice or retry checks only that server and never selects a different one.
    fun checkSelectedJacRedServer(): Deferred<JacRedProbeResult> {
        val source = SourceSearchMode.JACRED
        cancelSourceCheck(source)
        viewModel.setRuTrackerSiteCheckState(checking = true, source = source)
        return scope.async {
            val start = SystemClock.elapsedRealtime()
            val status = try {
                val current = withContext(Dispatchers.IO) { preferences.ruTrackerInteraction }
                val profile = JacRedServerProfile(current.jacRedUrl, current.jacRedApiKey)
                val result = if (profile.url.isBlank()) noJacRedServer
                    else checkJacRedAddresses(listOf(profile), check = ::probeJacRed).status
                ServerHealth.jacRed.record(profile.url, result.available == true)
                val latest = withContext(Dispatchers.IO) { preferences.ruTrackerInteraction }
                if (latest.jacRedUrl != profile.url || latest.jacRedApiKey != profile.apiKey) {
                    return@async JacRedProbeResult(result, SystemClock.elapsedRealtime() - start)
                }
                result
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                jacRedStorageError
            }
            viewModel.setRuTrackerSiteCheckState(false, status.available, status.problem, source)
            JacRedProbeResult(status, SystemClock.elapsedRealtime() - start)
        }.also { sourceJobs[source] = it }
    }

    private suspend fun probeJacRed(profile: JacRedServerProfile): AvailabilityResult = try {
        val available = JacRedClient(profile.url, profile.apiKey).checkAvailability()
        AvailabilityResult(available, if (available) null else "Поиск недоступен серверу")
    } catch (error: CancellationException) {
        throw error
    } catch (error: Exception) {
        AvailabilityResult(false, error.message ?: "Ошибка соединения с API", error)
    }

    suspend fun probeRutor(address: String, allowFallback: Boolean = false): AvailabilityResult = try {
        if (allowFallback) {
            val response = withRutorFallback(address, preferences.rutorOrigins) { it.checkAvailability() }
            AvailabilityResult(true, response.fallbackHost?.let { "Поиск через $it" })
        } else {
            RutorClient(address).checkAvailability()
            AvailabilityResult(true, null)
        }
    } catch (error: CancellationException) {
        throw error
    } catch (error: Exception) {
        val problem = if (error is SocketTimeoutException) "Rutor: зеркало не ответило вовремя."
            else error.message ?: "Rutor: ошибка соединения"
        AvailabilityResult(false, problem, error)
    }

    private suspend fun checkJacRedServers(): AvailabilityResult {
        val current = withContext(Dispatchers.IO) { preferences.ruTrackerInteraction }.copy(mode = SourceSearchMode.JACRED)
        if (current.jacRedUrl.isBlank()) return noJacRedServer
        val profiles = JacRedServerProfile.choices(
            withContext(Dispatchers.IO) { preferences.getJacRedServers() }, current, preferences.getHiddenJacRedServers()
        )
        val result = checkJacRedAddresses(ServerHealth.jacRed.ordered(profiles) { it.url },
            onChecked = { profile, status -> ServerHealth.jacRed.record(profile.url, status.available == true) },
            check = ::probeJacRed)
        val profile = result.address ?: return result.status
        val latest = withContext(Dispatchers.IO) { preferences.ruTrackerInteraction }
        val active = JacRedServerProfile(latest.jacRedUrl, latest.jacRedApiKey)
        if (profile == active) return result.status
        if (withContext(Dispatchers.IO) { preferences.selectCheckedApiServer(current, profile) }) {
            onApiFallback(SourceSearchMode.JACRED)
            return result.status
        }
        return AvailabilityResult(null, "Список серверов изменился")
    }

    fun recheckConfiguredSources() {
        SourceSearchMode.entries
            .filter { it == viewModel.selectedSource || viewModel.hasSourceCheck(it) }
            .forEach { checkSource(showToast = false, restart = true, source = it) }
    }

    suspend fun checkRuTrackerDomain(site: RuTrackerSite): RuTrackerDomainStatus {
        viewModel.awaitAuthRestore()
        val result = webViewProbe.check(site, DOMAIN_CHECK_TIMEOUT_MS, restrictRedirects = true)
        return when (result.problem) {
            null -> RuTrackerDomainStatus(Kind.AVAILABLE, "Доступен")
            RuTrackerAvailabilityPolicy.LOGIN_REQUIRED -> RuTrackerDomainStatus(Kind.AVAILABLE, "Доступен · требуется вход")
            RuTrackerAvailabilityPolicy.CLOUDFLARE -> RuTrackerDomainStatus(Kind.CHALLENGE, "Cloudflare · требуется проверка")
            else -> RuTrackerDomainStatus(Kind.UNAVAILABLE, result.problem)
        }
    }

    fun cancelSourceCheck(source: SourceSearchMode = viewModel.selectedSource) {
        sourceJobs.remove(source)?.cancel()
    }

    fun destroy() {
        stopObservingRutorOrigin()
        sourceJobs.values.forEach { it.cancel() }
        sourceJobs.clear()
    }

    private companion object {
        private const val DOMAIN_CHECK_TIMEOUT_MS = 9_000L
        private val jacRedStorageError = AvailabilityResult(false, "Не удалось прочитать или сохранить профили JacRed")
        private val noJacRedServer = AvailabilityResult(false, "Выберите сервер JacRed в настройках")
    }
}
