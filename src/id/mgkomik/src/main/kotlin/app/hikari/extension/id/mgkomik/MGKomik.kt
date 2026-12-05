package app.hikari.extension.id.mgkomik

import app.hikari.extension.core.KeiSource
import app.hikari.extension.core.UriFilter
import app.hikari.extension.core.asJsoup
import app.hikari.extension.core.get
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
    override val baseUrl: String = "https://web1.mgkomik.cc"
    override val versionId: Int = 2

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

    override suspend fun getPopularManga(page: Int): MangasPage {
        val url = baseUrl.toHttpUrl().newBuilder()
            .addPathSegment("komik")
            .addPathSegment("")
            .addQueryParameter("filter", "")
            .addQueryParameter("order_by", "trending")
            .addQueryParameter("page", page.toString())
            .build()
        val document = client.get(url).asJsoup()
        return parseMangaListing(document)
    }

    // =============================== Latest ===============================

    override suspend fun getLatestUpdates(page: Int): MangasPage {
        val url = baseUrl.toHttpUrl().newBuilder()
            .addPathSegment("komik")
            .addPathSegment("")
            .addQueryParameter("filter", "")
            .addQueryParameter("order_by", "latest")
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
        GenreFilter(),
    )

    override suspend fun getMangaByUrl(url: HttpUrl): SManga? {
        if (url.host != baseUrl.toHttpUrl().host && !url.host.contains("mgkomik")) return null
        val document = client.get(url).asJsoup()
        return parseMangaDetails(document, SManga.create().apply { this.url = url.encodedPath })
    }

    private fun parseMangaListing(document: Document): MangasPage {
        val mangaCards = document.select(".manga-card")
        val mangas = mangaCards.mapNotNull { element ->
            val link =
                element.selectFirst("a[href]") ?: element.takeIf { it.tagName() == "a" } ?: return@mapNotNull null
            val href = link.attr("href").takeIf { it.isNotBlank() } ?: return@mapNotNull null
            val path = if (href.startsWith("http")) href.toHttpUrl().encodedPath else href

            SManga.create().apply {
                url = path
                title = element.selectFirst("img.manga-cover")?.attr("alt")
                    ?: element.selectFirst(".manga-title")?.text()!!
                thumbnail_url = element.selectFirst("img.manga-cover")?.attr("abs:src")
            }
        }.distinctBy { it.url }

        val hasNextPage = document.select(".pagination a.page-link").any {
            it.text().contains("Next", ignoreCase = true)
        }
        return MangasPage(mangas, hasNextPage)
    }

    // =========================== Manga Details ============================

    private fun parseMangaDetails(document: Document, manga: SManga): SManga = SManga.create().apply {
        url = manga.url
        val mangaTitle = document.selectFirst(".manga-title")?.text()?.trim()?.takeIf { it.isNotBlank() } ?: manga.title
        title = mangaTitle
        thumbnail_url = document.selectFirst("img.manga-cover-large")?.attr("abs:src") ?: manga.thumbnail_url

        val synopsis = document.selectFirst("#sinopsisContainer p, .manga-description .sinopsis-wrapper p")
            ?.clone()
            ?.apply {
                select("button.read-more-btn, #readMoreBtn, .sinopsis-dots").remove()
            }
            ?.text()
            ?.trim()
            ?.takeIf { it.isNotBlank() }

        val altTitles = extractAlternativeTitles(document, mangaTitle)

        description = buildString {
            synopsis?.let { append(it) }
            if (altTitles.isNotEmpty()) {
                if (isNotEmpty()) append("\n\n")
                append("Alternative Titles:\n")
                altTitles.joinTo(this, "\n") { "- $it" }
            }
        }.ifBlank { null }

        genre = document.select(".genre-tag").joinToString { it.text().trim() }
        status = when {
            document.selectFirst(".status-Ongoing, .status-ongoing") != null -> SManga.ONGOING
            document.selectFirst(".status-Completed, .status-completed") != null -> SManga.COMPLETED
            else -> SManga.UNKNOWN
        }
        initialized = true
    }

    private fun extractAlternativeTitles(document: Document, mainTitle: String): List<String> {
        val raw = document.selectFirst("#altModalText")?.text()?.trim()?.takeIf { it.isNotBlank() }
            ?: document.selectFirst("#altPreview span, .manga-title-alt span, .manga-title-alt")
                ?.text()
                ?.trim()
                ?.takeIf { it.isNotBlank() }
            ?: return emptyList()

        return Parser.unescapeEntities(raw, false)
            .split(ALT_TITLE_SEPARATOR)
            .map { it.trim() }
            .filter { title ->
                title.isNotBlank() &&
                    title.lowercase() !in EMPTY_PLACEHOLDERS &&
                    !title.equals(mainTitle, ignoreCase = true)
            }
            .distinctBy { it.lowercase() }
    }

    private fun parseChapterList(document: Document): List<SChapter> {
        return document.select("#chapterList .chapter-list-item").mapNotNull { element ->
            val link = element.selectFirst("a.chapter-link") ?: return@mapNotNull null
            val href = link.attr("href").takeIf { it.isNotBlank() } ?: return@mapNotNull null
            val path = if (href.startsWith("http")) href.toHttpUrl().encodedPath else href

            SChapter.create().apply {
                url = path
                name = link.selectFirst(".chapter-number")?.text() ?: link.text()
                date_upload = parseRelativeDate(link.selectFirst(".chapter-date")?.text().orEmpty())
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
        return document.select(".reading-content img[src]").mapIndexed { index, img ->
            val imageUrl = img.attr("abs:src")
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

