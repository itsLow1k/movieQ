package ru.movieq.tv.data.source.hdrezka

import android.content.Context
import ru.movieq.tv.data.TorrentHistoryStore
import ru.movieq.tv.domain.model.LibraryEpisode
import ru.movieq.tv.domain.model.TorrentItem
import ru.movieq.tv.domain.model.TorrentSource

internal data class SavedViewing(val item: TorrentItem, val position: Long, val duration: Long)

internal class HdRezkaProgress(context: Context) {
    private val preferences = context.applicationContext.getSharedPreferences("hdrezka_progress", Context.MODE_PRIVATE)

    fun position(key: String): Long = preferences.getLong(key, 0)
    fun completed(key: String): Boolean = preferences.getBoolean("$key.completed", false)

    fun unfinished(item: TorrentItem): SavedViewing? {
        if (item.source != TorrentSource.HD_REZKA) return null
        val titleKey = TorrentHistoryStore.libraryKey(item)
        val episode = item.episode ?: lastEpisode(titleKey)
            ?.let { LibraryEpisode(it.season, it.number) }
        val target = item.copy(episode = episode)
        val key = TorrentHistoryStore.itemKey(target)
        if (position(key) > 0) return viewing(target, key)
        if (episode == null || !completed(key)) return null
        val next = lastEpisode("$key.next") ?: return null
        val nextItem = item.copy(episode = LibraryEpisode(next.season, next.number))
        val nextKey = TorrentHistoryStore.itemKey(nextItem)
        return if (completed(nextKey)) null else viewing(nextItem, nextKey)
    }

    private fun viewing(item: TorrentItem, key: String) =
        SavedViewing(item, position(key), preferences.getLong("$key.duration", 0))

    fun rememberNext(key: String, next: HdRezkaEpisode?) {
        preferences.edit().apply {
            if (next == null) {
                remove("$key.next.season")
                remove("$key.next.episode")
            } else {
                putInt("$key.next.season", next.season)
                putInt("$key.next.episode", next.number)
            }
        }.apply()
    }

    fun lastEpisode(titleKey: String): HdRezkaEpisode? {
        val season = preferences.getInt("$titleKey.season", -1)
        val episode = preferences.getInt("$titleKey.episode", -1)
        return if (season >= 0 && episode >= 0) HdRezkaEpisode(season, episode) else null
    }

    fun translation(titleKey: String): Int = preferences.getInt("$titleKey.translation", -1)
    fun quality(titleKey: String): String? = preferences.getString("$titleKey.quality", null)

    fun rememberSelection(titleKey: String, episode: HdRezkaEpisode?, translation: HdRezkaTranslation, quality: String) {
        preferences.edit().apply {
            if (episode != null) {
                putInt("$titleKey.season", episode.season)
                putInt("$titleKey.episode", episode.number)
            }
            putInt("$titleKey.translation", translation.id)
            putString("$titleKey.quality", quality)
        }.apply()
    }

    fun save(key: String, position: Long, duration: Long) {
        if (duration <= 0) return
        val saved = position.takeIf { it >= 5_000 && it < duration - minOf(30_000, duration / 10) } ?: 0L
        val isCompleted = position >= duration - minOf(30_000, duration / 10)
        val savedDuration = duration.takeIf { saved > 0 } ?: 0L
        if (saved == position(key) && isCompleted == completed(key) &&
            savedDuration == preferences.getLong("$key.duration", 0)) return
        preferences.edit().apply {
            if (saved == 0L) {
                remove(key)
                remove("$key.duration")
            } else {
                putLong(key, saved)
                putLong("$key.duration", savedDuration)
            }
            putBoolean("$key.completed", isCompleted)
        }.apply()
    }
}
