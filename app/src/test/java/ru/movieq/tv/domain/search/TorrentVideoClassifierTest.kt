package ru.movieq.tv.domain.search

import org.junit.Assert.*
import org.junit.Test
import ru.movieq.tv.domain.search.TorrentVideoClassifier.Kind.*

class TorrentVideoClassifierTest {
    @Test fun videoForumProtectsAmbiguousTitleAndAudioCodec() {
        assertEquals(VIDEO, TorrentVideoClassifier.classify("Anime BDRip FLAC", "Аниме", 1105))
        assertEquals(VIDEO, TorrentVideoClassifier.classify("Windows (1980)", "Зарубежное кино", 7))
        assertEquals(VIDEO, TorrentVideoClassifier.classify("Фильм MP3", "Кино", 22))
    }

    @Test fun animeExtrasAndProgramsCannotMasqueradeAsVideo() {
        for (id in listOf(185, 809, 2484, 1386, 1332, 900, 1085, 831)) {
            assertEquals("forum $id", NON_VIDEO, TorrentVideoClassifier.classify("Anime WEB-DL 1080p", "Аниме", id))
        }
    }

    @Test fun unknownContentRequiresEvidence() {
        assertEquals(UNKNOWN, TorrentVideoClassifier.classify("Набор текстур 2026", "Материалы"))
        assertEquals(NON_VIDEO, TorrentVideoClassifier.classify("Радиоспектакль", "Аудиоспектакли"))
        assertEquals(NON_VIDEO, TorrentVideoClassifier.classify("Anime Soundtrack", "Аниме"))
        assertEquals(VIDEO, TorrentVideoClassifier.classify("Название WEB-DL 1080p", "Новый раздел", 99999))
    }

    @Test fun mixedTutorialForumRequiresActualVideoFormat() {
        assertEquals(UNKNOWN, TorrentVideoClassifier.classify("Курс", "Видеоуроки", 1556))
        assertEquals(NON_VIDEO, TorrentVideoClassifier.classify("Курс интерактивный DVD", "Видеоуроки", 1556))
        assertEquals(VIDEO, TorrentVideoClassifier.classify("Курс MKV 1080p", "Видеоуроки", 1556))
        assertEquals(VIDEO, TorrentVideoClassifier.classify("Курс MKV 1080p", "ОС и серверные программы Microsoft", 1561))
        assertEquals(VIDEO, TorrentVideoClassifier.classify("Курс PcRec", "Рисование", 1553))
        assertEquals(VIDEO, TorrentVideoClassifier.classify("Курс (Видеоурок)", "Образование", 614))
        assertEquals(UNKNOWN, TorrentVideoClassifier.classify("Курс", "Образование", 614))
        assertEquals(NON_VIDEO, TorrentVideoClassifier.classify("Программа EXE (Видеоурок)", "Образование", 614))
        assertEquals(NON_VIDEO, TorrentVideoClassifier.classify("Книга (Видеоурок)", "Учебники", 2046))
    }

    @Test fun showsSportsMusicAndAnimationRemainVideo() {
        for (id in listOf(24, 404, 1390, 2544, 1277, 255, 413, 2400, 1980, 1167, 1784)) {
            assertEquals("forum $id", VIDEO, TorrentVideoClassifier.classify("Название", "Раздел", id))
        }
    }
}
