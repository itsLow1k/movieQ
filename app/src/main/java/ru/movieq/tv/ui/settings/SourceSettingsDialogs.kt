package ru.movieq.tv.ui.settings

import android.app.Activity
import android.widget.Toast
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import ru.movieq.tv.config.RuTrackerSite
import ru.movieq.tv.core.logging.AppErrorLogger
import ru.movieq.tv.data.AppPreferences
import ru.movieq.tv.data.settings.JacRedServerProfile
import ru.movieq.tv.data.settings.RuTrackerInteraction
import ru.movieq.tv.data.settings.SourceSearchMode
import ru.movieq.tv.data.source.rutracker.RuTrackerDomainStatus
import ru.movieq.tv.ui.state.AuthUiState

internal class SourceSettingsDialogs(
    private val activity: Activity,
    private val scope: CoroutineScope,
    private val preferences: AppPreferences,
    private val site: RuTrackerSite,
    private val readInteraction: () -> RuTrackerInteraction,
    private val checkRuTrackerDomain: suspend (RuTrackerSite) -> RuTrackerDomainStatus,
    private val checkSelectedJacRedServer: () -> Deferred<JacRedProbeResult>,
    private val retryCurrentDomain: () -> Unit,
    private val cancelAvailabilityCheck: () -> Unit,
    private val restoreAccountFocus: (String) -> Unit,
    private val onSiteChanged: (RuTrackerSite, Boolean) -> Unit,
    private val onDomainChallenge: (RuTrackerSite) -> Unit,
    private val onApiServerChanged: (SourceSearchMode, Boolean) -> Unit
) {
    private val interaction: RuTrackerInteraction get() = readInteraction()
    var interactionSaving by mutableStateOf(false)
        private set
    private var recoveryOpen by mutableStateOf(false)
    private var openingServers: kotlinx.coroutines.Job? = null
    private var selectedServer by mutableStateOf<RuTrackerInteraction?>(null)
    private var jacRedServersOpen by mutableStateOf(false)
    private var ruTrackerDomainsOpen by mutableStateOf(false)
    val isRuTrackerDomainsOpen: Boolean get() = ruTrackerDomainsOpen
    private var ruTrackerDomains by mutableStateOf<List<String>>(emptyList())
    private var hiddenRuTrackerDomains by mutableStateOf<Set<String>>(emptySet())
    private var jacRedServers by mutableStateOf<List<JacRedServerProfile>>(emptyList())
    private var hiddenJacRedServers by mutableStateOf<Set<String>>(emptySet())
    private var activeJacRedCheck by mutableStateOf<Deferred<JacRedProbeResult>?>(null)

    fun showJacRedServers() {
        if (interaction.mode != SourceSearchMode.JACRED) return
        openingServers?.cancel()
        openingServers = scope.launch {
            val loaded = try {
                withContext(Dispatchers.IO) {
                    preferences.ruTrackerInteraction.copy(mode = SourceSearchMode.JACRED) to preferences.getJacRedServers()
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                if (withContext(Dispatchers.IO) { preferences.canResetJacRed() }) {
                    recoveryOpen = true
                } else {
                    Toast.makeText(activity, "Не удалось перенести профили JacRed. Исходные данные сохранены.",
                        Toast.LENGTH_LONG).show()
                }
                return@launch
            }
            if (interaction.mode != SourceSearchMode.JACRED) return@launch
            selectedServer = loaded.first
            jacRedServers = loaded.second
            hiddenJacRedServers = preferences.getHiddenJacRedServers()
            activeJacRedCheck = checkSelectedJacRedServer()
            jacRedServersOpen = true
        }
    }

    fun showSourceServers() {
        when (interaction.mode) {
            SourceSearchMode.HD_REZKA, SourceSearchMode.RUTOR -> Unit
            SourceSearchMode.HTML -> editRuTrackerSite()
            SourceSearchMode.JACRED -> showJacRedServers()
        }
    }

    fun closeIfOpen(): Boolean = when {
        ruTrackerDomainsOpen -> { ruTrackerDomainsOpen = false; true }
        openingServers?.isActive == true -> { openingServers?.cancel(); true }
        recoveryOpen || jacRedServersOpen -> { reset(); true }
        else -> false
    }

    fun reset() {
        openingServers?.cancel()
        recoveryOpen = false
        selectedServer = null
        jacRedServers = emptyList()
        jacRedServersOpen = false
        ruTrackerDomainsOpen = false
    }

    @Composable
    fun Content(auth: AuthUiState) {
        val current = selectedServer ?: interaction
        if (ruTrackerDomainsOpen) RuTrackerDomainsDialog(site, ruTrackerDomains, hiddenRuTrackerDomains,
            check = checkRuTrackerDomain,
            auth = auth,
            onRetryCurrent = retryCurrentDomain,
            onSave = { host ->
                withContext(Dispatchers.IO) { preferences.saveRuTrackerDomain(host) }
                ruTrackerDomains = preferences.getRuTrackerDomains()
                hiddenRuTrackerDomains = preferences.getHiddenRuTrackerDomains()
            },
            onDelete = { host ->
                val replacement = withContext(Dispatchers.IO) { preferences.deleteRuTrackerDomain(host) }
                if (replacement != null) {
                    ruTrackerDomainsOpen = false
                    cancelAvailabilityCheck()
                    onSiteChanged(replacement, false)
                } else {
                    ruTrackerDomains = preferences.getRuTrackerDomains()
                    hiddenRuTrackerDomains = preferences.getHiddenRuTrackerDomains()
                }
                replacement != null
            },
            onSelect = { selected ->
                if (selected.host != site.host) {
                    cancelAvailabilityCheck()
                    onSiteChanged(selected, false)
                }
            },
            onAdded = { site ->
                cancelAvailabilityCheck()
                onSiteChanged(site, true)
            },
            onChallenge = onDomainChallenge,
            onDismiss = {
                ruTrackerDomainsOpen = false
                restoreAccountFocus("domain")
            })
        if (recoveryOpen) SourceDeleteWindow(
            "Не удалось прочитать профили JacRed", "Сохранённые адреса и ключи недоступны.",
            "Вернитесь назад и повторите попытку. Если ключ устройства утрачен, можно сбросить профили JacRed.",
            "При сбросе все сохранённые серверы JacRed и их ключи будут удалены.", interactionSaving, "Сбросить",
            onDismiss = { recoveryOpen = false; restoreAccountFocus("jacRedUrl") },
            onDelete = {
                interactionSaving = true
                scope.launch {
                    try {
                        withContext(Dispatchers.IO) { preferences.resetUnreadableJacRed() }
                        recoveryOpen = false
                        onApiServerChanged(SourceSearchMode.JACRED, true)
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (_: Exception) {
                        Toast.makeText(activity, "Не удалось сбросить профили JacRed", Toast.LENGTH_LONG).show()
                    } finally {
                        interactionSaving = false
                    }
                }
            }
        )
        if (jacRedServersOpen) JacRedServersDialog(current, jacRedServers, hiddenJacRedServers,
            activeCheck = activeJacRedCheck,
            onRetryCurrent = { activeJacRedCheck = checkSelectedJacRedServer() },
            onSave = { profiles ->
                withContext(Dispatchers.IO) { preferences.saveJacRedServers(profiles) }
                jacRedServers = profiles
            },
            onDelete = { profile ->
                val activeDeleted = withContext(Dispatchers.IO) { preferences.deleteJacRedServer(profile.url) }
                if (activeDeleted) {
                    jacRedServersOpen = false
                    onApiServerChanged(SourceSearchMode.JACRED, false)
                } else {
                    jacRedServers = withContext(Dispatchers.IO) { preferences.getJacRedServers() }
                    hiddenJacRedServers = preferences.getHiddenJacRedServers()
                }
                activeDeleted
            },
            onSelect = { profile ->
                if (profile.url == current.jacRedUrl && profile.apiKey == current.jacRedApiKey) {
                    if (!auth.ruTrackerSiteChecking && auth.ruTrackerSiteAvailable != true) checkSelectedJacRedServer()
                } else saveInteraction(current.copy(jacRedUrl = profile.url, jacRedApiKey = profile.apiKey))
            },
            onAdded = { profile -> saveInteraction(current.copy(jacRedUrl = profile.url, jacRedApiKey = profile.apiKey), showServers = true) },
            onDismiss = {
                reset()
                if (!interactionSaving) restoreAccountFocus("jacRedUrl")
            })
    }

    private fun editRuTrackerSite() {
        ruTrackerDomains = preferences.getRuTrackerDomains()
        hiddenRuTrackerDomains = preferences.getHiddenRuTrackerDomains()
        ruTrackerDomainsOpen = true
    }

    private fun saveInteraction(settings: RuTrackerInteraction, showServers: Boolean = false) {
        if (settings == selectedServer || interactionSaving) return
        interactionSaving = true
        scope.launch {
            try {
                withContext(Dispatchers.IO) { preferences.saveApiServer(settings) }
                onApiServerChanged(settings.mode, showServers)
            } catch (error: CancellationException) { throw error }
            catch (error: Exception) {
                Toast.makeText(activity, "Не удалось сохранить сервер", Toast.LENGTH_LONG).show()
                AppErrorLogger.log("SettingsController", "Cannot save RuTracker interaction", error)
            } finally { interactionSaving = false }
        }
    }

}
