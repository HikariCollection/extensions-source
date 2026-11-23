package app.hikari.extension.id.komikcast

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

@Serializable
class InertiaPageDto<T>(
    val props: T,
)

@Serializable
class CatalogPropsDto(
    val mangas: PaginatedMangasDto,
)

@Serializable
class PaginatedMangasDto(
    val data: List<MangaDto> = emptyList(),
    @SerialName("current_page") val currentPage: Int = 1,
    @SerialName("last_page") val lastPage: Int = 1,
    @SerialName("next_page_url") val nextPageUrl: String? = null,
)

@Serializable
class MangaPropsDto(
    val manga: MangaDto,
)

@Serializable
class ReaderPropsDto(
    val chapter: ChapterDetailDto,
)

@Serializable
class MangaDto(
    val title: String,
    @SerialName("alternative_titles") val alternativeTitles: String? = null,
    val slug: String,
    val synopsis: String? = null,
    val status: String? = null,
    val poster: String? = null,
    val type: String? = null,
    val author: String? = null,
    val artist: String? = null,
    val genres: List<GenreDto> = emptyList(),
    val chapters: List<ChapterDto> = emptyList(),
)

@Serializable
class GenreDto(
    val name: String,
    val slug: String = "",
)

@Serializable
class ChapterDto(
    val title: String,
    @SerialName("chapter_number") val chapterNumber: Double,
    @SerialName("created_at") val createdAt: String? = null,
)

@Serializable
class ChapterDetailDto(
    val images: List<ChapterImageDto> = emptyList(),
)

@Serializable
class ChapterImageDto(
    val order: Int = 0,
    @SerialName("r2_url") val r2Url: String? = null,
    @SerialName("image_path") val imagePath: String? = null,
)
