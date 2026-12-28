package ru.movieq.tv.ui.settings

import android.app.Activity
import android.widget.Toast
import androidx.compose.runtime.Composable
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import ru.movieq.tv.data.poster.PosterServices
import ru.movieq.tv.domain.poster.PosterProvider
import ru.movieq.tv.domain.poster.PosterSettings

internal class PosterSettingsSection(
    private val activity: Activity,
    private val scope: CoroutineScope
) {
    private val posters = PosterServices.get(activity)
    var posterSaving by mutableStateOf(false)
        private set
    var posterFocusRevision by mutableIntStateOf(0)
        private set

    @Composable
    fun Content(rows: SettingsRows, showChoice: (ChoiceRequest) -> Unit, showEditor: (EditorRequest) -> Unit) {
        val posterSettings by posters.settings.collectAsStateWithLifecycle()
        val posterProblem = posters.problem.collectAsStateWithLifecycle().value
        val posterStorageProblem = posters.store.problem.collectAsStateWithLifecycle().value
        rows.Group("Постеры раздач", "posterEnabled") {
            rows.SettingRow("posterEnabled", "Показывать постеры",
                enabled = !posterSaving, checked = posterSettings.isEnabled) {
                savePosterSettings { it.copy(enabled = !it.isEnabled) }
            }
            rows.SettingRow("posterProvider", "Источник постеров", posterSettings.provider.label, enabled = !posterSaving) {
                showChoice(ChoiceRequest("Источник постеров", "Выбранный сервис получает название и год фильма для поиска постера.", posterSettings.provider.name,
                    PosterProvider.entries.filter { it != PosterProvider.OFF }.map { Choice(it.label, it.name) }) { selected ->
                    savePosterSettings { it.copy(provider = PosterProvider.valueOf(selected)) }
                })
            }
            if (posterSettings.provider == PosterProvider.TMDB) rows.SettingRow("posterTmdb", "TMDB: Read Access Token", if (posterSettings.tmdbToken.isBlank()) "Не задан" else "Токен сохранён", enabled = !posterSaving) {
                showEditor(EditorRequest("Токен TMDB", "API Read Access Token из themoviedb.org/settings/api. Вставьте токен, не API Key v3. Хранится на устройстве в зашифрованном виде. Пустое поле удалит токен.", posterSettings.tmdbToken,
                    password = true, validate = { validatePosterCredential(it.trim().removePrefix("Bearer ").trim()) }) { raw ->
                    savePosterSettings { it.copy(tmdbToken = raw.trim().removePrefix("Bearer ").trim()) }
                })
            }
            if (posterSettings.provider == PosterProvider.KINOPOISK) rows.SettingRow("posterKinopoisk", "Кинопоиск: API-ключ", when {
                posterSettings.kinopoiskKey.isBlank() -> "Не задан"
                posters.store.usesDefaultKinopoiskKey -> "Встроенный ключ"
                else -> "Ключ сохранён"
            }, enabled = !posterSaving) {
                showEditor(EditorRequest("Ключ Кинопоиска", "Ключ после регистрации на kinopoiskapiunofficial.tech. Это сторонний Unofficial API; ключи других сервисов не подходят. Хранится на устройстве в зашифрованном виде. Пустое поле удалит ключ.", posterSettings.kinopoiskKey,
                    password = true, validate = ::validatePosterCredential) { raw ->
                    savePosterSettings { it.copy(kinopoiskKey = raw.trim()) }
                })
            }
            if (posterSettings.provider == PosterProvider.CINEMETA) {
                SettingsText("Резерв для сериалов — TVmaze (tvmaze.com), CC BY-SA 4.0.")
            }
            val problem = posterStorageProblem ?: when {
                !posterSettings.isEnabled -> null
                !posterSettings.isConfigured -> "Введите ключ сервиса или выберите Cinemeta."
                else -> posterProblem
            }
            if (problem != null) SettingsText(problem)
        }
    }

    private fun validatePosterCredential(raw: String): String? =
        if (PosterSettings.validCredential(raw.trim())) null else "Ключ должен содержать только печатные латинские символы без пробелов"

    private fun savePosterSettings(transform: (PosterSettings) -> PosterSettings) {
        if (posterSaving) return
        posterSaving = true
        scope.launch {
            try { posters.store.update(transform) }
            catch (error: CancellationException) { throw error }
            catch (_: Exception) {
                Toast.makeText(activity, "Не удалось сохранить настройки постеров", Toast.LENGTH_LONG).show()
            } finally {
                posterSaving = false
                posterFocusRevision++
            }
        }
    }
}
