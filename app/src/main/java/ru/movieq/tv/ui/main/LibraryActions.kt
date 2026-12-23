package ru.movieq.tv.ui.main

import android.content.Context
import android.widget.Toast
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import ru.movieq.tv.core.logging.AppErrorLogger
import ru.movieq.tv.data.AppPreferences
import ru.movieq.tv.data.LibraryFolder
import ru.movieq.tv.data.TorrentHistoryStore
import ru.movieq.tv.data.TorrentLibrary
import ru.movieq.tv.data.WatchStatus
import ru.movieq.tv.domain.model.TorrentItem
import ru.movieq.tv.ui.settings.Choice
import ru.movieq.tv.ui.settings.ChoiceRequest
import ru.movieq.tv.ui.settings.EditorRequest
import ru.movieq.tv.ui.settings.SettingsChoiceDialog
import ru.movieq.tv.ui.settings.SettingsEditorDialog

internal suspend fun <T> libraryOperation(context: Context, message: String, action: suspend () -> T): T? {
    return try {
        withContext(Dispatchers.IO) { action() }
    } catch (error: CancellationException) {
        throw error
    } catch (error: Exception) {
        AppErrorLogger.log("Library", message, error)
        Toast.makeText(context, message, Toast.LENGTH_SHORT).show()
        null
    }
}

@Composable
internal fun LibraryItemDialog(item: TorrentItem, scope: CoroutineScope, changed: () -> Unit, close: () -> Unit) {
    val context = LocalContext.current
    val library = remember { AppPreferences(context.applicationContext) }
    val snapshot by produceState<TorrentLibrary?>(null, item) {
        value = libraryOperation(context, "Не удалось загрузить библиотеку", library::getLibrary)
        if (value == null) close()
    }
    val saved = snapshot ?: return
    val entry = saved.entries.firstOrNull { it.id == TorrentHistoryStore.libraryKey(item) }
    val statuses = WatchStatus.entries.associateBy { it.name }
    val statusOptions = statuses.values.map { Choice(it.label, it.name) }
    val favorite = entry?.favorite == true
    val favoriteOption = Choice(if (favorite) "Убрать из избранного" else "В избранное", "favorite")
    val options = statusOptions + listOfNotNull(Choice("Снять отметку", "none").takeIf { entry?.watchStatus != null }) +
        favoriteOption +
        saved.folders.map {
            val label = if (it.id in entry?.folderIds.orEmpty()) "Убрать из папки «${it.name}»"
                else "В папку «${it.name}»"
            Choice(label, it.id)
        }
    // The parent owns the scope so closing the picker does not cancel the write.
    LibraryChoices("В библиотеку", item.title, entry?.watchStatus?.name.orEmpty(), options, close) { value ->
        scope.launch {
            val savedChange = libraryOperation(context, "Не удалось изменить запись") {
                when (value) {
                    "none" -> library.setWatchStatus(item, null)
                    "favorite" -> library.setTorrentFavoriteAsync(item, !favorite)
                    in statuses -> library.setWatchStatus(item, statuses.getValue(value))
                    else -> library.toggleFolderMembership(item, value)
                }
            }
            if (savedChange != null) changed()
        }
    }
}

@Composable
internal fun LibraryFolderEditor(
    folder: LibraryFolder?, folders: List<LibraryFolder>, close: () -> Unit, save: (String) -> Unit
) {
    val onSave by rememberUpdatedState(save)
    val request = remember(folder, folders) {
        EditorRequest(if (folder == null) "Создать папку" else "Переименовать папку",
            "Название папки", folder?.name.orEmpty(), validate = { input ->
                val name = input.trim()
                when {
                    name.isBlank() || name.length > 60 -> "Введите название до 60 символов"
                    folders.any { it.id != folder?.id && it.name.equals(name, ignoreCase = true) } ->
                        "Папка с таким названием уже есть"
                    else -> null
                }
            }, save = { onSave(it) })
    }
    SettingsEditorDialog(request, close)
}

@Composable
internal fun LibraryChoices(
    title: String, description: String, selected: String, choices: List<Choice>,
    close: () -> Unit, select: (String) -> Unit
) {
    val onSelect by rememberUpdatedState(select)
    val request = remember(title, description, selected, choices) {
        ChoiceRequest(title, description, selected, choices) { onSelect(it) }
    }
    SettingsChoiceDialog(request, close)
}
