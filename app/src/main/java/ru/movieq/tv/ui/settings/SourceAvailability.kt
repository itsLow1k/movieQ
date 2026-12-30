package ru.movieq.tv.ui.settings

import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.withTimeoutOrNull
import ru.movieq.tv.data.source.rutracker.RuTrackerAvailabilityPolicy
import ru.movieq.tv.data.source.hdrezka.HdRezkaClient
import ru.movieq.tv.data.source.hdrezka.HdRezkaSite
import ru.movieq.tv.data.source.hdrezka.HdRezkaAccessException
import ru.movieq.tv.data.source.hdrezka.HdRezkaBrowserSession
import ru.movieq.tv.data.source.hdrezka.HdRezkaRedirect
import ru.movieq.tv.data.source.hdrezka.HdRezkaRenderedPage
import ru.movieq.tv.data.source.hdrezka.HdRezkaSession
import okhttp3.HttpUrl

internal data class AvailabilityResult(val available: Boolean?, val problem: String?, val error: Throwable? = null)

internal data class AddressAvailability<T>(val address: T?, val status: AvailabilityResult)

internal suspend fun checkHdRezkaDomain(
    address: String,
    inspectBrowser: suspend (HttpUrl) -> HdRezkaRenderedPage? = HdRezkaBrowserSession::inspectPage,
    createClient: (HttpUrl) -> HdRezkaClient = { HdRezkaClient(it) }
): AddressAvailability<String> {
    val page = HdRezkaSite.origin(address)
        ?: return AddressAvailability(null, AvailabilityResult(false, "Некорректный адрес"))
    return checkHdRezkaPage(page, inspectBrowser, createClient)
}

internal suspend fun checkHdRezkaAfterLogin(
    page: HttpUrl,
    inspectBrowser: suspend (HttpUrl) -> HdRezkaRenderedPage? = HdRezkaBrowserSession::inspectPage,
    createClient: (HttpUrl) -> HdRezkaClient = { HdRezkaClient(it) }
): AddressAvailability<String> = checkHdRezkaPage(page, inspectBrowser, createClient)

private suspend fun checkHdRezkaPage(
    page: HttpUrl,
    inspectBrowser: suspend (HttpUrl) -> HdRezkaRenderedPage?,
    createClient: (HttpUrl) -> HdRezkaClient
): AddressAvailability<String> =
    withTimeoutOrNull(9_000) {
        var target = page
        var browserChecked = false
        val searchRedirects = mutableSetOf<HttpUrl>()
        try {
            repeat(6) {
                val origin = HdRezkaSite.pageOrigin(target.toString())
                    ?: return@withTimeoutOrNull AddressAvailability(null, AvailabilityResult(false, "Некорректный адрес"))
                val client = createClient(origin)
                val landing = client.checkLanding(target)
                val mirror = checkNotNull(HdRezkaSite.pageOrigin(landing.url.toString()))
                val landingProblem = (landing.error as? HdRezkaAccessException)?.problem
                val status = try {
                    checkHdRezkaSearch(if (mirror == origin) client else createClient(mirror))
                } catch (redirect: HdRezkaRedirect) {
                    if (!searchRedirects.add(redirect.target)) throw IOException("Цикл перенаправлений HDRezka")
                    target = redirect.target
                    return@repeat
                }
                if (status == AvailabilityResult(true, null) || status.problem == HdRezkaSite.LOGIN_REQUIRED) {
                    return@withTimeoutOrNull AddressAvailability(mirror.toString(), status)
                }
                if (landingProblem == HdRezkaSite.LOGIN_REQUIRED && status.problem != HdRezkaSite.BROWSER_REQUIRED) {
                    return@withTimeoutOrNull AddressAvailability(mirror.toString(), AvailabilityResult(true, landingProblem))
                }
                if (!browserChecked) {
                    browserChecked = true
                    val rendered = try {
                        inspectBrowser(landing.url)
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (_: RuntimeException) {
                        null
                    }
                    if (rendered?.problem == HdRezkaSite.LOGIN_REQUIRED) {
                        val renderedOrigin = HdRezkaSite.pageOrigin(rendered.url.toString())?.toString()
                        return@withTimeoutOrNull AddressAvailability(renderedOrigin, AvailabilityResult(true, rendered.problem))
                    }
                    if (rendered != null && rendered.problem == null) {
                        target = rendered.url
                        searchRedirects.clear()
                        return@repeat
                    }
                    if (rendered?.problem == HdRezkaSite.BROWSER_REQUIRED) {
                        return@withTimeoutOrNull AddressAvailability(mirror.toString(), AvailabilityResult(true, rendered.problem))
                    }
                }
                return@withTimeoutOrNull AddressAvailability(mirror.toString(), status)
            }
            throw IOException("Слишком много перенаправлений HDRezka")
        } catch (error: IOException) {
            AddressAvailability(null, AvailabilityResult(false, error.message ?: "Ошибка соединения", error))
        }
    } ?: AddressAvailability(null, AvailabilityResult(false, "Нет ответа за 9 с", java.net.SocketTimeoutException()))

private suspend fun checkHdRezkaSearch(client: HdRezkaClient): AvailabilityResult = try {
    val matches = client.search("Матрица").firstOrNull()
    if (matches != null) AvailabilityResult(true, null)
    else AvailabilityResult(false, "Сайт не вернул результаты контрольного поиска")
} catch (access: HdRezkaAccessException) {
    AvailabilityResult(true, access.problem)
} catch (redirect: HdRezkaRedirect) {
    throw redirect
} catch (error: IOException) {
    AvailabilityResult(false, error.message ?: "Ошибка соединения", error)
}

internal suspend fun findAvailableHdRezkaDomain(
    current: String,
    addresses: List<String>,
    budgetMs: Long = 15_000L,
    check: suspend (String) -> AddressAvailability<String> = { address ->
        val session = HdRezkaSession(shareBrowserCookies = false)
        checkHdRezkaDomain(address, inspectBrowser = { null }) { HdRezkaClient(it, session = session) }
            .also { ru.movieq.tv.data.network.ServerHealth.rezka.record(address, it.status.available == true) }
    }
): AddressAvailability<String> {
    var restricted: AddressAvailability<String>? = null
    var firstFailure: AvailabilityResult? = null
    // Bound guest probes as a group. The selected site's session has its own 9 s check.
    val publicMirror = withTimeoutOrNull(budgetMs) {
        for (address in (listOf(current) + addresses).distinct()) {
            currentCoroutineContext().ensureActive()
            val checked = check(address)
            currentCoroutineContext().ensureActive()
            val status = checked.status
            if (status.available == true && status.problem == null) return@withTimeoutOrNull checked
            if (status.available == true && restricted == null) restricted = AddressAvailability(address, status)
            if (firstFailure == null) firstFailure = status
        }
        null
    }
    return publicMirror ?: restricted ?: AddressAvailability(
        null, firstFailure ?: AvailabilityResult(false, "Таймаут проверки HDRezka")
    )
}

internal suspend fun checkRuTrackerAddresses(
    hosts: List<String>,
    check: suspend (String) -> AvailabilityResult
): AddressAvailability<String> {
    val current = hosts.firstOrNull() ?: return AddressAvailability(null, AvailabilityResult(false, "Нет доменов RuTracker"))
    val status = check(current)
    // The verification and cookies belong to this host. Switching mirrors would hide the prompt.
    if (status.available == true || status.problem == RuTrackerAvailabilityPolicy.CLOUDFLARE) {
        return AddressAvailability(current, status)
    }
    val fallback = withTimeoutOrNull(6_000L) { firstAvailableAddress(hosts.drop(1), status, check) }
    return fallback?.takeIf { it.address != null } ?: AddressAvailability(null, status)
}

internal suspend fun <T> checkJacRedAddresses(
    profiles: List<T>,
    budgetMs: Long = 15_000L,
    attemptMs: Long = 5_000L,
    onChecked: (T, AvailabilityResult) -> Unit = { _, _ -> },
    check: suspend (T) -> AvailabilityResult
): AddressAvailability<T> {
    val timeout = AvailabilityResult(false, "Таймаут проверки JacRed", java.net.SocketTimeoutException())
    return withTimeoutOrNull(budgetMs) {
        firstAvailableAddress(profiles, AvailabilityResult(false, "Задайте адрес сервера в настройках")) { profile ->
            (withTimeoutOrNull(attemptMs) { check(profile) } ?: timeout).also { onChecked(profile, it) }
        }
    } ?: AddressAvailability(null, timeout)
}

internal suspend fun <T> firstAvailableAddress(
    addresses: List<T>,
    emptyStatus: AvailabilityResult,
    check: suspend (T) -> AvailabilityResult
): AddressAvailability<T> {
    var firstFailure: AvailabilityResult? = null
    for (address in addresses) {
        currentCoroutineContext().ensureActive()
        val status = check(address)
        currentCoroutineContext().ensureActive()
        if (status.available == true) return AddressAvailability(address, status)
        if (firstFailure == null) firstFailure = status
    }
    return AddressAvailability(null, firstFailure ?: emptyStatus)
}
