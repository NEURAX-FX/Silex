package io.silex.appstream.model

import io.silex.appstream.locale.LocalizedMap

enum class IconType(val specName: String) {
    STOCK("stock"),
    CACHED("cached"),
    LOCAL("local"),
    REMOTE("remote"),
    UNKNOWN("unknown");

    companion object {
        fun parse(raw: String?): IconType = when (raw?.trim()?.lowercase()) {
            "stock" -> STOCK
            "cached" -> CACHED
            "local" -> LOCAL
            "remote" -> REMOTE
            else -> UNKNOWN
        }
    }
}

data class Icon(
    val type: IconType,
    val value: String,
    val width: Int? = null,
    val height: Int? = null,
    val scale: Int = 1,
    val rawType: String? = null,
)

enum class ImageType(val specName: String) {
    SOURCE("source"),
    THUMBNAIL("thumbnail"),
    UNKNOWN("unknown");

    companion object {
        fun parse(raw: String?): ImageType = when (raw?.trim()?.lowercase()) {
            null, "", "source" -> SOURCE
            "thumbnail" -> THUMBNAIL
            else -> UNKNOWN
        }
    }
}

data class ScreenshotImage(
    val type: ImageType,
    val url: String,
    val width: Int? = null,
    val height: Int? = null,
    val scale: Int = 1,
    val locale: String? = null,
)

data class ScreenshotVideo(
    val url: String,
    val container: String? = null,
    val codec: String? = null,
    val width: Int? = null,
    val height: Int? = null,
    val locale: String? = null,
)

data class Screenshot(
    val isDefault: Boolean = false,
    val environment: String? = null,
    val caption: LocalizedMap<String> = LocalizedMap.empty(),
    val images: List<ScreenshotImage> = emptyList(),
    val videos: List<ScreenshotVideo> = emptyList(),
) {
    /** Returns the highest-resolution source image, falling back to any image if no source image is declared. */
    fun preferredSourceImage(): ScreenshotImage? =
        images.filter { it.type == ImageType.SOURCE }.maxByOrNull { (it.width ?: 0) * (it.height ?: 0) }
            ?: images.firstOrNull()
}
