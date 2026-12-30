package ru.movieq.tv.ui.settings

import ru.movieq.tv.FailureAt
import ru.movieq.tv.Metrics
import android.app.Activity
import android.widget.Toast
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import ru.movieq.tv.core.logging.AppErrorLogger
import ru.movieq.tv.data.AppPreferences
import ru.movieq.tv.data.settings.CursorSettings
import ru.movieq.tv.data.settings.SearchSettings
import ru.movieq.tv.data.settings.TorrServerSettings
import ru.movieq.tv.ui.state.MovieQViewModel

internal class SettingsDrafts(
    private val activity: Activity,
    private val scope: CoroutineScope,
    private val viewModel: MovieQViewModel,
    private val cursorPreferences: AppPreferences,
    private val onTorrServerAddressSaved: () -> Unit
) {
    var draftSearchSettings by mutableStateOf(SearchSettings())
        private set
    var draftTorrServerSettings by mutableStateOf(TorrServerSettings())
        private set
    var torrServerUrl by mutableStateOf("")
        private set
    var externalPackage by mutableStateOf("")
        private set
    private var searchSettingsRevision = 0
    private var searchSettingsSave: Job? = null
    private var torrServerSettingsRevision = 0

    fun load() {
        torrServerSettingsRevision++
        val settings = viewModel.settingsState.value
        if (searchSettingsSave?.isActive != true) draftSearchSettings = settings.search
        draftTorrServerSettings = settings.torrServer
        torrServerUrl = settings.torrServer.url
        externalPackage = settings.torrServer.externalPackage
    }

    fun applySearchSettings(updated: SearchSettings) {
        val revision = ++searchSettingsRevision
        val normalized = updated.normalized()
        draftSearchSettings = normalized
        searchSettingsSave = viewModel.saveSearchSettings(normalized, onFailure = {
            if (revision == searchSettingsRevision) draftSearchSettings = viewModel.settingsState.value.search
        }) { saved -> if (revision == searchSettingsRevision) draftSearchSettings = saved }
    }

    fun saveCursorSettings(settings: CursorSettings) {
        scope.launch {
            try {
                cursorPreferences.saveCursorSettingsAsync(settings)
            } catch (error: Exception) {
                if (error is CancellationException) throw error
                Metrics.failure(FailureAt.PREFERENCES, error, point = "write")
                AppErrorLogger.log("SettingsController", "Cannot save cursor settings", error)
                Toast.makeText(activity, "Не удалось сохранить настройки курсора", Toast.LENGTH_SHORT).show()
            }
        }
    }

    fun applyTorrServerSettings(updated: TorrServerSettings) {
        val revision = ++torrServerSettingsRevision
        val normalized = updated.normalized(viewModel::normalizeTorrServerUrl)
        draftTorrServerSettings = normalized
        torrServerUrl = normalized.url
        externalPackage = normalized.externalPackage
        viewModel.saveTorrServerSettings(normalized, onAddressChanged = onTorrServerAddressSaved, onFailure = {
            if (revision == torrServerSettingsRevision) {
                draftTorrServerSettings = viewModel.settingsState.value.torrServer
                torrServerUrl = draftTorrServerSettings.url
                externalPackage = draftTorrServerSettings.externalPackage
            }
        }) { saved ->
            if (revision != torrServerSettingsRevision) return@saveTorrServerSettings
            draftTorrServerSettings = saved
            torrServerUrl = saved.url
            externalPackage = saved.externalPackage
        }
    }

}
