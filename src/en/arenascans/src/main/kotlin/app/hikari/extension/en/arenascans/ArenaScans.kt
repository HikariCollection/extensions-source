package app.hikari.extension.en.arenascans

import app.hikari.extension.core.parseAs
import app.hikari.multisrc.mangathemesia.MangaThemesia
import app.hikari.source.model.Filter
import app.hikari.source.model.FilterList
import app.hikari.source.model.SManga
import kotlinx.serialization.json.JsonElement
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient

class ArenaScans : MangaThemesia(
    name = "Arena Scans",
    baseUrl = "https://arenascan.com",
    lang = "en",
) {
    override fun OkHttpClient.Builder.configureClient(): OkHttpClient.Builder = rateLimit(3)

    override fun getFilterList(data: JsonElement?): FilterList {
        val genrelist = data?.parseAs<List<GenreData>>()?.map { Genre(it.name, it.value, it.state) }
            ?: STATIC_GENRES.map { Genre(it.first, it.second, Filter.TriState.STATE_IGNORE) }

        val filters = mutableListOf<Filter<*>>(
            Filter.Separator(),
            AuthorFilter(intl["author_filter_title"]),
            YearFilter(intl["year_filter_title"]),
            StatusFilter(intl["status_filter_title"], statusOptions),
            TypeFilter(intl["type_filter_title"], typeFilterOptions),
            OrderByFilter(intl["order_by_filter_title"], orderByFilterOptions),
        )

        if (genrelist.isNotEmpty()) {
            filters.addAll(
                listOf(
                    Filter.Header(intl["genre_exclusion_warning"]),
                    GenreListFilter(intl["genre_filter_title"], genrelist),
                ),
            )
        }

        return FilterList(filters)
    }

    override suspend fun getMangaByUrl(url: HttpUrl): SManga? {
        val baseHost = baseUrl.toHttpUrl().host
        if (url.host != baseHost && url.host != "www.$baseHost") return null
        if (url.pathSegments.firstOrNull() != "manga") return null
        return getMangaDetails(
            SManga.create().apply { this.url = url.encodedPath },
        ).takeIf { it.title.isNotEmpty() }
    }
}

