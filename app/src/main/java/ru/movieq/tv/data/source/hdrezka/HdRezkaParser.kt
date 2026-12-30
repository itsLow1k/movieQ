package ru.movieq.tv.data.source.hdrezka

import java.io.IOException
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okio.ByteString.Companion.decodeBase64
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element
import org.jsoup.select.Selector

internal data class HdRezkaTitle(
    val url: HttpUrl, val title: String, val metadata: String, val type: String, val posterUrls: List<HttpUrl> = emptyList(),
    val genres: String = "",
    val rating: String = ""
)
internal data class HdRezkaTranslation(val id: Int, val title: String, val requiresPremium: Boolean = false)
internal data class HdRezkaEpisode(val season: Int, val number: Int)
internal data class HdRezkaSubtitle(val title: String, val url: HttpUrl)
internal data class HdRezkaQuality(
    val title: String, val url: HttpUrl, val requiresPremium: Boolean = false,
    val subtitles: List<HdRezkaSubtitle> = emptyList(),
    val alternatives: List<HttpUrl> = emptyList()
)

internal fun List<HdRezkaQuality>.preferredQuality(title: String?): HdRezkaQuality =
    firstOrNull { !it.requiresPremium && it.title == title }
        ?: firstOrNull { !it.requiresPremium } ?: firstOrNull { it.title == title } ?: first()

internal data class HdRezkaActor(val name: String, val photo: HttpUrl? = null, val profile: HttpUrl? = null)

internal data class HdRezkaInlineEpisodes(val translationId: Int, val episodes: List<HdRezkaEpisode>)

internal data class HdRezkaDetails(
    val title: HdRezkaTitle,
    val id: Int,
    val isSeries: Boolean,
    val translations: List<HdRezkaTranslation>,
    val description: String = "",
    val actors: List<HdRezkaActor> = emptyList(),
    val extraPosters: List<HttpUrl> = emptyList(),
    val inlineEpisodes: HdRezkaInlineEpisodes? = null
)

internal data class HdRezkaComment(val id: String, val author: String, val date: String, val text: String)
internal data class HdRezkaCommentPage(val comments: List<HdRezkaComment>, val hasMore: Boolean)

internal object HdRezkaParser {
    fun renderedAccessProblem(document: Document, passwordVisible: Boolean, catalogueVisible: Boolean): String? =
        if (passwordVisible && !catalogueVisible) HdRezkaSite.LOGIN_REQUIRED else accessProblem(document)

    fun accessProblem(document: Document): String? {
        if (document.selectFirst(".b-content__inline_item, .b-post__title, .b-search__live_section li a[href]") != null) return null
        val password = document.selectFirst("input[type=password]") != null
        val content = document.clone().apply {
            select("[hidden], [aria-hidden=true], [role=dialog], .modal, #login-popup, #login_form").remove()
        }
        val heading = content.title() + " " + content.select("h1, h2").text()
        val loginHeading = Regex("вход|авторизаци|sign\\s*in|log\\s*in", RegexOption.IGNORE_CASE).containsMatchIn(heading)
        val required = Regex(
            "требуется (?:вход|авторизация)|необходим[ао] (?:войти|авторизация)|авторизуйтесь|войдите в (?:свой )?аккаунт|доступ[^.]{0,80}(?:зарегистрирован|авторизован)|(?:sign|log) in to (?:continue|access)",
            RegexOption.IGNORE_CASE
        ).containsMatchIn(content.body().text())
        val search = content.selectFirst("#search-link, input[name=q], input[name=story]") != null || isEmptySearch(content)
        val pagePassword = content.selectFirst("input[type=password]") != null
        if (required || password && loginHeading || pagePassword && !search) return HdRezkaSite.LOGIN_REQUIRED
        val challenge = document.selectFirst("#challenge-form, #cf-challenge-running") != null ||
            document.selectFirst(".g-recaptcha, .h-captcha") != null && !password && !search ||
            Regex("just a moment|проверка браузера|проверка безопасности", RegexOption.IGNORE_CASE)
                .containsMatchIn(heading)
        return HdRezkaSite.BROWSER_REQUIRED.takeIf { challenge }
    }

    private val playerInit = Regex("""\binitCDN(Series|Movies)Events\(\s*(\d+)\s*,\s*(\d+)""")
    private val titleId = Regex("""^(\d+)(?:-|\.html$)""")
    private val noMatches = Regex(
        """ничего не найдено|не удалось ничего найти|нет результатов|результатов не найдено|поиск не дал результатов|совпадений не найдено""",
        RegexOption.IGNORE_CASE
    )
    private val qualityEntry = Regex("""\[(.*?)\](.*?)(?=,\s*\[|$)""", RegexOption.DOT_MATCHES_ALL)
    private val pixels = Regex("""\d+(?=p)""", RegexOption.IGNORE_CASE)
    private val legacyMarkers = Regex("""//_//(?:IyMjI14hISMjIUBA|QEBAQEAhIyMhXl5e|JCQhIUAkJEBeIUAjJCRA|JCQjISFAIyFAIyM=|Xl5eIUAjIyEhIyM=)""")

    private val scorePattern = Regex("""(?<![\d.,])(?:10(?:[.,]0+)?|[0-9](?:[.,]\d+)?)(?![\d.,])""")

    private val placeholderFiles = setOf("blank.gif", "spacer.gif", "loading.gif", "no-poster.png")
    private val ratingFields = Selector.evaluatorOf("[itemprop=ratingValue], .b-post__info_rates .bold, .b-post__info_rates .num, .b-content__inline_item-rating, .rating")
    private val cardLabel = Selector.evaluatorOf(".b-content__inline_item-link")
    private val cardLink = Selector.evaluatorOf("a[href]")
    private val cardImage = Selector.evaluatorOf(".b-content__inline_item-cover img, img[itemprop=image]")
    private val cardMetadata = Selector.evaluatorOf(".b-content__inline_item-link div")

    fun rating(container: Element): String {
        val fields = container.select(ratingFields)
        for (field in fields) {
            val raw = field.attr("content").ifBlank { field.text() }
            val score = scorePattern.find(raw)?.value?.replace(',', '.') ?: continue
            if (score.toDouble() > 0) return score
        }
        return ""
    }

    fun titles(document: Document, origin: HttpUrl): List<HdRezkaTitle> {
        val cards = document.select("#dle-content .b-content__inline_item").ifEmpty {
            document.select(".b-content__inline_item")
        }
        val base = document.baseUri().toHttpUrlOrNull() ?: origin
        val titles = cards.mapNotNull { card ->
            val label = card.selectFirst(cardLabel)
            val link = label?.takeIf { it.hasAttr("href") } ?: label?.selectFirst(cardLink)
            val name = link?.text().orEmpty().ifBlank { label?.ownText().orEmpty() }
                .ifBlank { card.selectFirst("img[alt]")?.attr("alt").orEmpty() }
            val address = link?.titleUrl(base)
                ?: card.attr("data-url").takeIf { it.isNotBlank() }?.let(origin::resolve)
                ?: return@mapNotNull null
            val posters = posterImages(card.selectFirst(cardImage), origin)
            title(origin, address, name, card.selectFirst(cardMetadata)?.text().orEmpty(), posters)?.copy(rating = rating(card))
        }
        if (cards.isNotEmpty() && titles.isEmpty()) throw IOException("HDRezka вернула карточки в неизвестном формате")
        return titles.distinctBy { it.url }
    }

    // Resolve the original href once. Jsoup absUrl can strip userinfo before the origin check.
    private fun Element.titleUrl(base: HttpUrl): HttpUrl? =
        attr("href").takeIf { it.isNotBlank() }?.let(base::resolve)

    fun quickTitles(document: Document, origin: HttpUrl): List<HdRezkaTitle> {
        val base = document.baseUri().toHttpUrlOrNull() ?: origin
        return document.select(".b-search__live_section li a[href]").mapNotNull { link ->
            val name = link.selectFirst(".enty")?.text().orEmpty().ifBlank { link.ownText() }
            val description = link.clone().apply { select(".enty, .rating").remove() }.text()
            val posters = posterImages(link.selectFirst("img"), origin)
            val url = link.titleUrl(base) ?: return@mapNotNull null
            title(origin, url, name, description.takeIf { it != name }.orEmpty(), posters)
        }.distinctBy { it.url }
    }

    fun isEmptySearch(document: Document): Boolean =
        noMatches.containsMatchIn((document.getElementById("dle-content") ?: document.body()).text())

    fun detailPosters(document: Document, page: HttpUrl): List<HttpUrl> {
        val images = posterImages(document.selectFirst(".b-sidecover img") ?: document.select("img[itemprop=image]").firstOrNull {
            it.closest("[itemprop=actor], [itemprop=actors], .person-name-item") == null
        }, page)
        val socialImage = posterUrl(document.selectFirst("meta[property=og:image]")?.attr("content").orEmpty(), page)
        return (images + listOfNotNull(socialImage)).distinct()
            .sortedBy { !HdRezkaSite.isSameOrigin(page, it) }
    }

    private fun posterImages(image: Element?, page: HttpUrl): List<HttpUrl> {
        if (image == null) return emptyList()
        return listOf("data-src", "data-original", "src").mapNotNull { name ->
            posterUrl(image.attr(name), page)
        }.distinct().sortedBy { !HdRezkaSite.isSameOrigin(page, it) }
    }

    private fun posterUrl(address: String, page: HttpUrl): HttpUrl? {
        if (address.isBlank()) return null
        val url = page.resolve(address) ?: return null
        if (url.username.isNotEmpty() || url.password.isNotEmpty()) return null
        val file = url.pathSegments.last().lowercase()
        if (file.isBlank() || file in placeholderFiles) return null
        return if (url.isHttps || HdRezkaSite.isCleartextPoster(url)) url
            else url.newBuilder().scheme("https").build()
    }

    private fun title(
        origin: HttpUrl, url: HttpUrl, name: String, description: String, posters: List<HttpUrl>
    ): HdRezkaTitle? {
        if (name.isBlank()) return null
        if (!HdRezkaSite.isSameOrigin(origin, url) || titleId.find(url.pathSegments.last()) == null) return null
        val type = when (url.pathSegments.first()) {
            "films" -> "Фильм"
            "series" -> "Сериал"
            "cartoons", "animation" -> "Мультфильм"
            "anime" -> "Аниме"
            else -> ""
        }
        val canonical = if (url.query == null && url.fragment == null) url
            else url.newBuilder().query(null).fragment(null).build()
        return HdRezkaTitle(canonical, name, description, type, posters)
    }

    fun details(document: Document, title: HdRezkaTitle): HdRezkaDetails {
        val init = document.select("script").firstNotNullOfOrNull { playerInit.find(it.data()) }
        val id = init?.groupValues?.get(2)?.toIntOrNull()
            ?: titleId(title.url)
            ?: throw IOException("Не удалось определить ID карточки HDRezka")
        val voices = document.select("#translators-list [data-translator_id], .b-translator__item[data-translator_id]")
        val translations = voices
            .mapNotNull {
                val translatorId = it.attr("data-translator_id").toIntOrNull() ?: return@mapNotNull null
                val name = it.text().ifBlank { it.attr("title").ifBlank { "Озвучка $translatorId" } }
                val premium = it.attr("data-premium") in setOf("1", "true") ||
                    it.hasClass("b-translator__item_premium") ||
                    it.selectFirst("img[src*=prem-icon], img[data-src*=prem-icon]") != null
                HdRezkaTranslation(translatorId, name, premium)
            }.distinctBy { it.id }.ifEmpty {
                val defaultId = init?.groupValues?.get(3)?.toIntOrNull()
                    ?: throw IOException("Для этого названия HDRezka не показала плеер")
                listOf(HdRezkaTranslation(defaultId, "Озвучка сайта"))
            }
        val series = init?.groupValues?.get(1)?.let { it == "Series" }
            ?: (title.url.pathSegments.first() == "series" || document.selectFirst(".b-simple_season__item") != null)
        val genres = document.select("[itemprop=genre]").eachText().distinct().joinToString(", ").take(240)
        val description = document.select(".b-post__description_text, [itemprop=description]")
            .map { it.text().ifBlank { it.attr("content") }.trim() }
            .maxByOrNull { it.length }.orEmpty()
            .ifBlank { document.selectFirst("meta[property=og:description], meta[name=description]")?.attr("content").orEmpty().trim() }
        val inline = if (series && init != null && id == titleId(title.url)) {
            init.groupValues[3].toIntOrNull()?.let { inlineEpisodes(document, id, it, voices) }
        } else null
        return HdRezkaDetails(title.copy(genres = genres.ifBlank { title.genres }), id, series, translations,
            description, actors(document, title.url), detailPosters(document, title.url).filterNot(title.posterUrls::contains),
            inlineEpisodes = inline)
    }

    // The page contains only the initially selected voice. Ambiguous or partial markup needs AJAX.
    private fun inlineEpisodes(document: Document, id: Int, voice: Int, voices: List<Element>): HdRezkaInlineEpisodes? {
        if (voices.isNotEmpty()) {
            val active = voices.singleOrNull { it.hasClass("active") } ?: return null
            if (active.attr("data-translator_id").toIntOrNull() != voice) return null
        }
        val tabs = document.select("#simple-seasons-tabs .b-simple_season__item")
        val lists = document.getElementsByClass("b-simple_episodes__list")
        if (tabs.isEmpty() || tabs.size != lists.size) return null
        val episodes = mutableListOf<HdRezkaEpisode>()
        var activeCount = 0
        for ((index, tab) in tabs.withIndex()) {
            val season = tab.attr("data-tab_id").toIntOrNull() ?: return null
            val list = lists[index]
            if (season != index + 1 || list.id() != "simple-episodes-list-$season" || list.childrenSize() == 0) return null
            for ((offset, item) in list.children().withIndex()) {
                if (!item.hasClass("b-simple_episode__item") || item.attr("data-id").toIntOrNull() != id ||
                    item.attr("data-season_id").toIntOrNull() != season ||
                    item.attr("data-episode_id").toIntOrNull() != offset + 1
                ) return null
                if (item.hasClass("active")) activeCount++
                episodes.add(HdRezkaEpisode(season, offset + 1))
            }
        }
        return if (activeCount == 1) HdRezkaInlineEpisodes(voice, episodes) else null
    }

    private fun actors(document: Document, page: HttpUrl): List<HdRezkaActor> {
        val people = document.select("[itemprop=actor], [itemprop=actors]").ifEmpty {
            document.select(".b-post__info tr").firstOrNull {
                it.selectFirst("td, th")?.text()?.trimEnd(':', ' ') in setOf("В ролях", "Актеры", "Актёры")
            }?.select(".person-name-item, a[href*=/person/], a[href*=/persons/]") ?: return emptyList()
        }
        return people.mapNotNull { person ->
            val container = person.closest(".person-name-item") ?: person
            val label = container.selectFirst("[itemprop=name], a[href]") ?: person
            val name = label.text().ifBlank { label.attr("content") }.trim()
            if (name.isBlank()) return@mapNotNull null
            val profile = container.selectFirst("a[href]")?.attr("href")?.let(page::resolve)
                ?.takeIf { it.pathSegments.first() in setOf("person", "persons") &&
                    HdRezkaSite.isSameOrigin(page, it) }
            HdRezkaActor(name, actorPhoto(container, page), profile)
        }.distinctBy { it.name }
    }

    fun actorPhoto(container: Element, page: HttpUrl): HttpUrl? {
        val scope = if (container is Document) container.selectFirst("[itemtype$=/Person], .b-sidecover, .b-person__photo")
            else container
        val image = scope?.selectFirst("img")
        return posterImages(image, page).firstOrNull()
            ?: scope?.selectFirst("[itemprop=image][content], [itemprop=image][href], [data-photo]")
                ?.let { posterUrl(it.attr("data-photo").ifBlank { it.attr("content") }.ifBlank { it.attr("href") }, page) }
            ?: if (container is Document) posterUrl(
                container.selectFirst("meta[property=og:image]")?.attr("content").orEmpty(), page
            ) else null
    }

    fun titleId(url: HttpUrl): Int? =
        titleId.find(url.pathSegments.last())?.groupValues?.get(1)?.toIntOrNull()

    fun comments(document: Element): List<HdRezkaComment> =
        document.select(".b-comment").mapNotNull { item ->
            val text = item.selectFirst(".message > .text, .b-comment__text")?.clone()?.apply {
                select("script, style, .b-comment").remove()
            }?.wholeText()?.lineSequence()?.map(String::trim)?.filter(String::isNotEmpty)
                ?.joinToString("\n").orEmpty()
            if (text.isBlank()) return@mapNotNull null
            val author = item.selectFirst(".b-comment__user, .b-comment__author, .name, [itemprop=author]")
                ?.text().orEmpty()
            val date = item.selectFirst(".b-comment__time, .b-comment__date, .date, time")?.text().orEmpty()
            val id = item.id().ifBlank { item.attr("data-id") }.ifBlank {
                item.closest("[id^=comment-id-]")?.id().orEmpty()
            }
            HdRezkaComment(id, author, date, text)
        }.distinctBy { it.id.ifBlank { "${it.author}\n${it.date}\n${it.text}" } }

    fun episodes(html: String): List<HdRezkaEpisode> =
        Jsoup.parseBodyFragment(html).select(".b-simple_episode__item[data-season_id][data-episode_id]")
            .mapNotNull {
                val season = it.attr("data-season_id").toIntOrNull() ?: return@mapNotNull null
                val episode = it.attr("data-episode_id").toIntOrNull() ?: return@mapNotNull null
                HdRezkaEpisode(season, episode)
            }.distinct().sortedWith(compareBy(HdRezkaEpisode::season, HdRezkaEpisode::number))

    fun qualities(payload: String): List<HdRezkaQuality> {
        val raw = payload.trim()
        val streams = if (raw.startsWith("#h")) {
            raw.removePrefix("#h").replace(legacyMarkers, "").decodeBase64()?.utf8().orEmpty()
        } else raw
        val entries = qualityEntry.findAll(streams).mapNotNull { match ->
            val labelHtml = Jsoup.parseBodyFragment(match.groupValues[1])
            val label = labelHtml.text()
            if (label.isBlank()) return@mapNotNull null
            val urls = match.groupValues[2].split(" or ").mapNotNull { streamUrl(it) }
            val url = urls.firstOrNull { it.encodedPath.endsWith(".m3u8", ignoreCase = true) }
                ?: urls.firstOrNull() ?: return@mapNotNull null
            val requiresPremium = labelHtml.selectFirst(
                ".pjs-prem-quality, .prem-quality, img[src*=prem-icon], img[data-src*=prem-icon]"
            ) != null
            HdRezkaQuality(label, url, requiresPremium, alternatives = urls.distinct() - url)
        }.groupBy { it.title }.values.map { variants ->
            val primary = variants.firstOrNull { !it.requiresPremium } ?: variants.first()
            val urls = variants.filter { it.requiresPremium == primary.requiresPremium }
                .flatMap { listOf(it.url) + it.alternatives }
            primary.copy(alternatives = urls.distinct() - primary.url)
        }
        return entries.sortedByDescending { pixels.find(it.title)?.value?.toIntOrNull() ?: 0 }.ifEmpty {
            streamUrl(streams)?.let { listOf(HdRezkaQuality("Качество источника", it)) }.orEmpty()
        }
    }

    fun subtitles(payload: String): List<HdRezkaSubtitle> =
        qualityEntry.findAll(payload).mapNotNull { match ->
            val url = streamUrl(match.groupValues[2]) ?: return@mapNotNull null
            HdRezkaSubtitle(Jsoup.parseBodyFragment(match.groupValues[1]).text().ifBlank { "Субтитры" }, url)
        }.distinctBy { it.url }.toList()

    private fun streamUrl(value: String): HttpUrl? {
        val address = value.trim().trimEnd(',')
        val url = (if (address.startsWith("//")) "https:$address" else address).toHttpUrlOrNull()
        return url?.takeIf { it.isHttps && it.username.isEmpty() && it.password.isEmpty() }
    }
}
