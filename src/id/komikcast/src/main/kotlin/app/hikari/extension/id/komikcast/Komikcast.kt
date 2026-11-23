package app.hikari.extension.id.komikcast

import app.hikari.extension.core.KeiSource
import app.hikari.extension.core.UriFilter
import app.hikari.extension.core.asJsoup
import app.hikari.extension.core.get
import app.hikari.extension.core.parseAs
import app.hikari.extension.core.tryParseInstant
import app.hikari.source.model.FilterList
import app.hikari.source.model.MangasPage
import app.hikari.source.model.Page
import app.hikari.source.model.SChapter
import app.hikari.source.model.SManga
import app.hikari.source.model.SMangaUpdate
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Response
import java.math.BigDecimal

class Komikcast : KeiSource() {

    override val name: String = "Komikcast"
    override val baseUrl: String = "https://komikcast.info"
    override val lang: String = "id"
    override val supportsLatest: Boolean = true

    override fun OkHttpClient.Builder.configureClient(): OkHttpClient.Builder = rateLimit(3)

    // ============================== Browse & Search ==============================

    override suspend fun getPopularManga(page: Int): MangasPage =
        getSearchManga(page, "", FilterList(SortFilter("popular")))

    override suspend fun getLatestUpdates(page: Int): MangasPage =
        getSearchManga(page, "", FilterList(SortFilter("latest_update")))

    override suspend fun getSearchManga(page: Int, query: String, filters: FilterList): MangasPage {
        val url = "$baseUrl/manga".toHttpUrl().newBuilder()
            .addQueryParameter("page", page.toString())

        if (query.isNotBlank()) {
            url.addQueryParameter("search", query.trim())
        }

        val filterList = filters.ifEmpty { getFilterList() }
        filterList.filterIsInstance<UriFilter>().forEach { it.addToUri(url) }

        val response = client.get(url.build())
        val props = extractInertiaProps<CatalogPropsDto>(response)
        val mangas = props.mangas.data.map { it.toSManga() }
        val hasNextPage = props.mangas.nextPageUrl != null || props.mangas.currentPage < props.mangas.lastPage
        return MangasPage(mangas, hasNextPage)
    }

    // ============================== Deep Link ==============================

    override suspend fun getMangaByUrl(url: HttpUrl): SManga? {
        if (url.host != baseUrl.toHttpUrl().host) return null
        if (url.pathSegments.getOrNull(0) != "manga") return null
        val slug = url.pathSegments.getOrNull(1)?.takeIf { it.isNotBlank() } ?: return null
        val manga = SManga.create().apply { setUrlWithoutDomain("/manga/$slug") }
        return getMangaUpdate(manga, emptyList(), fetchDetails = true, fetchChapters = false).manga
    }

    // ============================== Details & Chapters ==============================

    override suspend fun getMangaUpdate(
        manga: SManga,
        chapters: List<SChapter>,
        fetchDetails: Boolean,
        fetchChapters: Boolean,
    ): SMangaUpdate = coroutineScope {
        val dto = if (fetchDetails || fetchChapters) {
            val response = client.get(getMangaUrl(manga))
            extractInertiaProps<MangaPropsDto>(response).manga
        } else {
            null
        }

        val mangaDeferred = async {
            if (fetchDetails && dto != null) {
                dto.toSMangaDetails()
            } else {
                manga
            }
        }

        val chaptersDeferred = async {
            if (fetchChapters && dto != null) {
                dto.chapters
                    .sortedByDescending { it.chapterNumber }
                    .map { ch ->
                        SChapter.create().apply {
                            name = ch.title.trim()
                            chapter_number = ch.chapterNumber.toFloat()
                            date_upload = tryParseInstant(ch.createdAt)
                            setUrlWithoutDomain("/manga/${dto.slug}/chapter/${formatChapterNumber(ch.chapterNumber)}")
                        }
                    }
            } else {
                chapters
            }
        }

        SMangaUpdate(
            manga = mangaDeferred.await(),
            chapters = chaptersDeferred.await(),
        )
    }

    // ============================== Reader Pages ==============================

    override suspend fun getPageList(chapter: SChapter): List<Page> {
        val response = client.get(getChapterUrl(chapter))
        val props = extractInertiaProps<ReaderPropsDto>(response)

        return props.chapter.images
            .sortedBy { it.order }
            .mapNotNull { image ->
                image.r2Url?.takeIf { it.isNotBlank() }
                    ?: image.imagePath?.takeIf { it.isNotBlank() }
            }
            .mapIndexed { index, imageUrl ->
                Page(index, imageUrl = imageUrl)
            }
    }

    // ============================== Filters ==============================

    override fun getFilterList(): FilterList = FilterList(
        SortFilter(),
        StatusFilter(),
        TypeFilter(),
        GenreFilter(),
    )

    // ============================== Helpers ==============================

    private inline fun <reified T> extractInertiaProps(response: Response): T {
        val dataPage = response.use { it.asJsoup() }
            .selectFirst("#app")
            ?.attr("data-page")
            ?.takeIf { it.isNotBlank() }
            ?: error("Inertia data-page payload not found")
        return dataPage.parseAs<InertiaPageDto<T>>().props
    }

    private fun MangaDto.toSManga(): SManga = SManga.create().apply {
        title = this@toSManga.title.trim()
        thumbnail_url = poster
        setUrlWithoutDomain("/manga/$slug")
    }

    private fun MangaDto.toSMangaDetails(): SManga = SManga.create().apply {
        setUrlWithoutDomain("/manga/$slug")
        title = this@toSMangaDetails.title.trim()
        thumbnail_url = poster
        author = this@toSMangaDetails.author?.removeEmptyPlaceholder()
        artist = this@toSMangaDetails.artist?.removeEmptyPlaceholder()
        status = when (this@toSMangaDetails.status?.lowercase()) {
            "ongoing" -> SManga.ONGOING
            "completed" -> SManga.COMPLETED
            "hiatus" -> SManga.ON_HIATUS
            else -> SManga.UNKNOWN
        }
        val cleanSynopsis = synopsis?.trim()?.takeIf { it.isNotBlank() }
        val cleanAlt = alternativeTitles?.removeEmptyPlaceholder()
        description = when {
            cleanAlt != null && cleanSynopsis != null -> "$cleanSynopsis\n\nJudul Alternatif: $cleanAlt"
            cleanAlt != null -> "Judul Alternatif: $cleanAlt"
            else -> cleanSynopsis
        }
        genre = genres.asSequence()
            .map { it.name.trim() }
            .plus(listOfNotNull(type?.removeEmptyPlaceholder()))
            .filter { it.isNotEmpty() }
            .distinct()
            .joinToString(", ")
    }

    private fun String.removeEmptyPlaceholder(): String? =
        trim().takeIf { it.isNotEmpty() && it != "-" && !it.equals("N/A", ignoreCase = true) && !it.equals("Unknown", ignoreCase = true) }

    private fun formatChapterNumber(number: Double): String =
        BigDecimal.valueOf(number).stripTrailingZeros().toPlainString()
}
