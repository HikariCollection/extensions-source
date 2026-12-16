package app.hikari.extension.id.mgkomik

import app.hikari.extension.core.KeiSource
import app.hikari.extension.core.UriFilter
import app.hikari.extension.core.asJsoup
import app.hikari.extension.core.get
import app.hikari.extension.core.imgAttr
import app.hikari.extension.core.tryParseInstant
import app.hikari.network.GET
import app.hikari.source.model.FilterList
import app.hikari.source.model.MangasPage
import app.hikari.source.model.Page
import app.hikari.source.model.SChapter
import app.hikari.source.model.SManga
import app.hikari.source.model.SMangaUpdate
import okhttp3.Headers
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import org.jsoup.nodes.Document
import org.jsoup.parser.Parser
import java.util.Calendar

class MGKomik : KeiSource() {

    override val name: String = "MG Komik"
    override val lang: String = "id"
    override val baseUrl: String = "https://one.mgkomik.to"
    override val versionId: Int = 3

    override val supportsLatest: Boolean = true

    override fun OkHttpClient.Builder.configureClient(): OkHttpClient.Builder = rateLimit(3)

    override fun headersBuilder(): Headers.Builder = super.headersBuilder().apply {
        add("Referer", "$baseUrl/")
    }

    override fun imageRequest(page: Page): Request {
        val imageHeaders = headers.newBuilder()
            .set("Referer", "$baseUrl/")
            .build()
        return GET(page.imageUrl!!, imageHeaders)
    }

    // ============================== Popular ===============================

    override suspend fun getPopularManga(page: Int): MangasPage = fetchSearchPage("trending", page)

    // =============================== Latest ===============================

    override suspend fun getLatestUpdates(page: Int): MangasPage = fetchSearchPage("latest", page)

    private suspend fun fetchSearchPage(order: String, page: Int): MangasPage {
        val url = baseUrl.toHttpUrl().newBuilder()
            .addPathSegment("search")
            .addPathSegment("")
            .addQueryParameter("order", order)
            .addQueryParameter("page", page.toString())
            .build()
        val document = client.get(url).asJsoup()
        return parseMangaListing(document)
    }

    // =============================== Search ===============================

    override suspend fun getSearchManga(page: Int, query: String, filters: FilterList): MangasPage {
        val url = baseUrl.toHttpUrl().newBuilder().apply {
            addPathSegment("search")
            addPathSegment("")
            if (query.isNotBlank()) {
                addQueryParameter("q", query)
            }
            filters.filterIsInstance<UriFilter>().forEach {
                it.addToUri(this)
            }
            addQueryParameter("page", page.toString())
        }.build()

        val document = client.get(url).asJsoup()
        return parseMangaListing(document)
    }

    override fun getFilterList(): FilterList = FilterList(
        SortFilter(),
        StatusFilter(),
        TypeFilter(),
        OperatorFilter(),
        ProjectFilter(),
        GenreFilter(),
    )

    override suspend fun getMangaByUrl(url: HttpUrl): SManga? {
        if (url.host != baseUrl.toHttpUrl().host && !url.host.contains("mgkomik")) return null
        if (url.pathSegments.getOrNull(0) != "komik") return null
        val slug = url.pathSegments.getOrNull(1)?.takeIf { it.isNotBlank() } ?: return null
        val mangaPath = "/komik/$slug/"
        val document = client.get(getUrl(mangaPath)).asJsoup()
        return parseMangaDetails(document, SManga.create().apply { this.url = mangaPath })
    }

    private fun parseMangaListing(document: Document): MangasPage {
        val mangaCards = document.select("article.card")
        val mangas = mangaCards.mapNotNull { element ->
            val link = element.selectFirst("h3.card-title a[href], a.card-cover[href]")
                ?: return@mapNotNull null
            val href = link.attr("href").takeIf { it.isNotBlank() } ?: return@mapNotNull null
            val path = if (href.startsWith("http")) href.toHttpUrl().encodedPath else href
            val coverImg = element.selectFirst("a.card-cover img")
            val mangaTitle = element.selectFirst("h3.card-title")?.text()?.trim()?.takeIf { it.isNotBlank() }
                ?: coverImg?.attr("alt")?.trim()?.takeIf { it.isNotBlank() }
                ?: return@mapNotNull null

            SManga.create().apply {
                url = path
                title = mangaTitle
                thumbnail_url = coverImg?.imgAttr()
            }
        }.distinctBy { it.url }

        val hasNextPage = document.selectFirst("nav.pager a[rel=next]") != null
        return MangasPage(mangas, hasNextPage)
    }

    // =========================== Manga Details ============================

    private fun parseMangaDetails(document: Document, manga: SManga): SManga = SManga.create().apply {
        url = manga.url
        val mangaTitle = document.selectFirst("h1.d-title")?.text()?.trim()?.takeIf { it.isNotBlank() } ?: manga.title
        title = mangaTitle
        thumbnail_url = document.selectFirst(".d-cover img")?.imgAttr() ?: manga.thumbnail_url

        val synopsisParagraphs = document.select(".info-syn .syn-body p")
            .mapNotNull { it.text().trim().takeIf(String::isNotBlank) }
        val synopsis = when {
            synopsisParagraphs.isNotEmpty() -> synopsisParagraphs.joinToString("\n\n")
            else -> document.selectFirst(".info-syn .syn-body")?.text()?.trim()?.takeIf(String::isNotBlank)
                ?: document.selectFirst(".d-syn-short")
                    ?.clone()
                    ?.apply { select(".link-btn").remove() }
                    ?.text()
                    ?.trim()
                    ?.takeIf(String::isNotBlank)
        }

        val altTitles = extractAlternativeTitles(document, mangaTitle)

        description = buildString {
            synopsis?.let { append(it) }
            if (altTitles.isNotEmpty()) {
                if (isNotEmpty()) append("\n\n")
                append("Alternative Titles:\n")
                altTitles.joinTo(this, "\n") { "- $it" }
            }
        }.ifBlank { null }

        genre = document.select(".d-genres a.chip")
            .ifEmpty { document.select(".info-genres a.chip") }
            .map { it.text().trim() }
            .filter { it.isNotBlank() }
            .distinct()
            .joinToString()

        status = when {
            document.selectFirst(".d-badges .st-txt-ongoing, .info-stats .st-txt-ongoing") != null -> SManga.ONGOING
            document.selectFirst(".d-badges .st-txt-completed, .info-stats .st-txt-completed") != null -> SManga.COMPLETED
            document.selectFirst(".d-badges .st-txt-hiatus, .info-stats .st-txt-hiatus") != null -> SManga.ON_HIATUS
            else -> SManga.UNKNOWN
        }
        initialized = true
    }

    private fun extractAlternativeTitles(document: Document, mainTitle: String): List<String> {
        val rawTitles = document.select(".info-alts li")
            .mapNotNull { it.text().trim().takeIf(String::isNotBlank) }
            .ifEmpty {
                val fallback = document.selectFirst(".d-alt")?.text()?.trim()?.takeIf(String::isNotBlank)
                    ?: return emptyList()
                Parser.unescapeEntities(fallback, false)
                    .split(ALT_TITLE_SEPARATOR)
                    .map { it.trim() }
            }

        return rawTitles
            .filter { alt ->
                alt.isNotBlank() &&
                    alt.lowercase() !in EMPTY_PLACEHOLDERS &&
                    !alt.equals(mainTitle, ignoreCase = true)
            }
            .distinctBy { it.lowercase() }
    }

    private fun parseChapterList(document: Document): List<SChapter> {
        return document.select("#chList li").mapNotNull { element ->
            val link = element.selectFirst("a[href]") ?: return@mapNotNull null
            val href = link.attr("href").takeIf { it.isNotBlank() } ?: return@mapNotNull null
            val path = if (href.startsWith("http")) href.toHttpUrl().encodedPath else href
            val timeEl = link.selectFirst("time")
            val timestamp = tryParseInstant(timeEl?.attr("datetime")?.takeIf { it.isNotBlank() })
                .takeIf { it > 0L }
                ?: parseRelativeDate(timeEl?.text().orEmpty())

            SChapter.create().apply {
                url = path
                name = link.selectFirst(".ch-name")?.text()?.trim()?.takeIf { it.isNotBlank() } ?: link.text().trim()
                date_upload = timestamp
            }
        }
    }

    private fun getUrl(path: String): String = "$baseUrl/${path.removePrefix("/")}"

    override fun getMangaUrl(manga: SManga): String = getUrl(manga.url)

    override fun getChapterUrl(chapter: SChapter): String = getUrl(chapter.url)

    override suspend fun getMangaUpdate(
        manga: SManga,
        chapters: List<SChapter>,
        fetchDetails: Boolean,
        fetchChapters: Boolean,
    ): SMangaUpdate {
        val document = client.get(getUrl(manga.url)).asJsoup()
        return SMangaUpdate(parseMangaDetails(document, manga), parseChapterList(document))
    }

    // =============================== Pages ================================

    override suspend fun getPageList(chapter: SChapter): List<Page> {
        val document = client.get(getUrl(chapter.url)).asJsoup()
        val images = document.select("#rdPages .rd-page img").ifEmpty {
            document.select("#rdPages img")
        }
        return images.mapIndexedNotNull { index, img ->
            val imageUrl = img.imgAttr() ?: return@mapIndexedNotNull null
            Page(index, imageUrl = imageUrl)
        }
    }

    private fun parseRelativeDate(dateStr: String): Long {
        val number = Regex("""(\d+)""").find(dateStr)?.value?.toIntOrNull() ?: return 0L
        val now = Calendar.getInstance()
        when {
            dateStr.contains(
                "second",
                ignoreCase = true,
            ) || dateStr.contains("detik", ignoreCase = true) -> now.add(Calendar.SECOND, -number)
            dateStr.contains(
                "minute",
                ignoreCase = true,
            ) || dateStr.contains("menit", ignoreCase = true) -> now.add(Calendar.MINUTE, -number)
            dateStr.contains(
                "hour",
                ignoreCase = true,
            ) || dateStr.contains("jam", ignoreCase = true) -> now.add(Calendar.HOUR_OF_DAY, -number)
            dateStr.contains(
                "day",
                ignoreCase = true,
            ) || dateStr.contains("hari", ignoreCase = true) -> now.add(Calendar.DAY_OF_MONTH, -number)
            dateStr.contains(
                "week",
                ignoreCase = true,
            ) || dateStr.contains("minggu", ignoreCase = true) -> now.add(Calendar.WEEK_OF_MONTH, -number)
            dateStr.contains(
                "month",
                ignoreCase = true,
            ) || dateStr.contains("bulan", ignoreCase = true) -> now.add(Calendar.MONTH, -number)
            dateStr.contains(
                "year",
                ignoreCase = true,
            ) || dateStr.contains("tahun", ignoreCase = true) -> now.add(Calendar.YEAR, -number)
            else -> return 0L
        }
        return now.timeInMillis
    }

    companion object {
        private val ALT_TITLE_SEPARATOR = Regex("""\s+/\s+|\s*[•|;\n]\s*""")
        private val EMPTY_PLACEHOLDERS = setOf("-", "n/a", "unknown")
    }
}

