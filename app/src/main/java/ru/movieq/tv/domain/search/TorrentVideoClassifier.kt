package ru.movieq.tv.domain.search

import ru.movieq.tv.domain.search.RuTrackerVideoForums
import java.util.Locale

object TorrentVideoClassifier {
    enum class Kind { VIDEO, NON_VIDEO, UNKNOWN }

    fun classify(title: String, forum: String, forumId: Int = 0): Kind {
        // Forum identity overrides ambiguous words in titles (Windows, FLAC audio tracks, etc.).
        if (forumId in RuTrackerVideoForums.videoIds) return Kind.VIDEO
        if (RuTrackerVideoForums.isKnownNonVideo(forumId)) return Kind.NON_VIDEO
        val name = normalize(forum)
        val text = normalize(title)
        if (nonVideoRelease.containsMatchIn(text) || softwareProduct.containsMatchIn(text)) return Kind.NON_VIDEO
        if (forumId in RuTrackerVideoForums.mixedIds) {
            return if (videoFormat.containsMatchIn(text) || tutorialLabel.containsMatchIn(text)) Kind.VIDEO else Kind.UNKNOWN
        }
        if (nonVideoForum.containsMatchIn(name)) return Kind.NON_VIDEO
        if (videoForum.containsMatchIn(name) || videoFormat.containsMatchIn(text)) return Kind.VIDEO
        return Kind.UNKNOWN
    }

    private fun normalize(text: String) = text.lowercase(Locale.ROOT).replace('ё', 'е')
        .replace(nonAlphanumeric, " ").trim()

    private val nonAlphanumeric = Regex("[^a-zа-я0-9]+")
    private val softwareProduct = Regex("(?:^| )jetbrains (?:intellij idea|pycharm|webstorm|phpstorm|rider|datagrip|clion|goland|rubymine)(?: |$)")
    // Explicit release labels found in the supplied tutorial results; a generic "курс" is insufficient.
    private val tutorialLabel = Regex("(?:^| )видеоурок(?:и)?(?: |$)")

    private val nonVideoForum = Regex("(?:^| )(?:аудио\\p{L}*|радиоспектак\\p{L}*|саундтрек\\p{L}*|soundtracks?|манга|ранобэ|артбук\\p{L}*|обои|сканы|книг\\p{L}*|программ\\p{L}*|софт|игры|визуальные новеллы|звуковые дорожки)(?: |$)")
    private val nonVideoRelease = Regex("(?:^| )(?:repack|portable|аудиокнига|саундтрек|soundtrack|артбук|манга|epub|fb2|pdf|apk|exe|msi|интерактив\\p{L}*)(?: |$)")
    private val videoForum = Regex("(?:^| )(?:аниме|кино|фильмы?|сериалы?|мульт\\p{L}*|дорамы?|документальн\\p{L}*|телепередачи|видеоуроки|видеоклипы|видео|video)(?: |$)")
    private val videoFormat = Regex("(?:^| )(?:480[pi]|576[pi]|720[pi]|1080[pi]|2160[pi]|4320[pi]|webrip|web rip|web dl|webdl|bdrip|bdremux|bd remux|bluray|blu ray|dvdrip|dvd video|hdrip|hdtv|pcrec|x264|x265|h 264|h 265|hevc|avc|mkv|mp4|avi|m2ts|vob|webm|mov)(?: |$)")
}
