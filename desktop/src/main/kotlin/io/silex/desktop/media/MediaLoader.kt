package io.silex.desktop.media

import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.toComposeImageBitmap
import io.silex.appstream.cache.CacheStats
import io.silex.appstream.cache.LruCache
import io.silex.appstream.media.IconResolver
import io.silex.appstream.media.ResolvedIcon
import io.silex.appstream.model.Component
import io.silex.appstream.model.ComponentSummary
import io.silex.appstream.model.ImageType
import io.silex.appstream.model.Screenshot
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.jetbrains.skia.Data
import org.jetbrains.skia.Image
import org.jetbrains.skia.Rect
import org.jetbrains.skia.SamplingMode
import org.jetbrains.skia.Surface
import org.jetbrains.skia.svg.SVGDOM
import org.jetbrains.skiko.Library
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.Paths
import java.time.Duration

/**
 * Pure-Skiko, zero-AWT async media & icon loader backed by bounded LRU caches.
 *
 * Resolution order for app icons:
 * 1. AppStream `cached` / `local` files resolved via [IconResolver] (PNG/WebP/JPG/SVG).
 * 2. AppStream `stock` theme names resolved across standard Linux Freedesktop icon themes
 *    (`/usr/share/icons/hicolor`, `breeze`, `Adwaita`, `/usr/share/pixmaps`).
 * 3. Optional remote icon URLs (`IconType.REMOTE`) fetched with strict timeout & byte cap.
 */
class StoreMediaLoader(
    iconCacheCapacity: Int = 256,
    screenshotCacheCapacity: Int = 36,
    private val enableRemoteImages: Boolean = true,
) {
    private sealed interface CacheEntry {
        data class Loaded(val bitmap: ImageBitmap) : CacheEntry
        data object Missing : CacheEntry
    }

    private fun decodedBytes(entry: CacheEntry): Long = when (entry) {
        is CacheEntry.Loaded -> 4L * entry.bitmap.width * entry.bitmap.height
        CacheEntry.Missing -> 0L
    }

    private val iconCache = LruCache<String, CacheEntry>(iconCacheCapacity, 3L * 1024 * 1024, ::decodedBytes)
    private val screenshotCache = LruCache<String, CacheEntry>(screenshotCacheCapacity, 8L * 1024 * 1024, ::decodedBytes)
    private val stockPathCache = LruCache<String, Path>(512)
    private val stockMissCache = LruCache<String, Boolean>(512)
    private val mediaIO = Dispatchers.IO.limitedParallelism(2)
    private val screenshotIO = mediaIO.limitedParallelism(1)

    private val httpClient: HttpClient by lazy {
        HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(4))
            .followRedirects(HttpClient.Redirect.NORMAL)
            .build()
    }

    fun iconCacheStats(): CacheStats = iconCache.stats()
    fun screenshotCacheStats(): CacheStats = screenshotCache.stats()

    fun clearCaches() {
        iconCache.clear()
        screenshotCache.clear()
        stockPathCache.clear()
        stockMissCache.clear()
    }

    /** Fast non-blocking peek for already-decoded icons to prevent flicker during scroll. */
    fun peekIcon(componentId: String, sizePx: Int = 64): ImageBitmap? {
        val key = "$componentId@$sizePx"
        return (iconCache[key] as? CacheEntry.Loaded)?.bitmap
    }

    suspend fun loadIcon(summary: ComponentSummary, sizePx: Int = 64): ImageBitmap? {
        val key = "${summary.id}@$sizePx"
        iconCache[key]?.let { return (it as? CacheEntry.Loaded)?.bitmap }
        return withContext(mediaIO) {
            iconCache[key]?.let { return@withContext (it as? CacheEntry.Loaded)?.bitmap }
            val candidates = IconResolver.resolveAll(summary, preferredSizePx = sizePx)
            val bitmap = decodeFirstCandidate(candidates, targetSizePx = sizePx)
            iconCache.put(key, if (bitmap != null) CacheEntry.Loaded(bitmap) else CacheEntry.Missing)
            bitmap
        }
    }

    suspend fun loadIcon(component: Component, sizePx: Int = 96): ImageBitmap? {
        val key = "${component.id}@$sizePx"
        iconCache[key]?.let { return (it as? CacheEntry.Loaded)?.bitmap }
        return withContext(mediaIO) {
            iconCache[key]?.let { return@withContext (it as? CacheEntry.Loaded)?.bitmap }
            val candidates = IconResolver.resolveAll(component, preferredSizePx = sizePx)
            val bitmap = decodeFirstCandidate(candidates, targetSizePx = sizePx)
            iconCache.put(key, if (bitmap != null) CacheEntry.Loaded(bitmap) else CacheEntry.Missing)
            bitmap
        }
    }

    suspend fun loadScreenshot(url: String): ImageBitmap? = screenshot(url, preview = false)

    internal suspend fun loadBanner(shot: Screenshot): ImageBitmap? {
        val source = shot.preferredSourceImage()?.url ?: return null
        val thumbnail = shot.images.asSequence()
            .filter { it.type == ImageType.THUMBNAIL && (it.width ?: 0) >= 400 }
            .minByOrNull { it.width ?: Int.MAX_VALUE }?.url
        if (thumbnail != null && thumbnail != source) screenshot(thumbnail, preview = true)?.let { return it }
        return screenshot(source, preview = true)
    }

    private suspend fun screenshot(url: String, preview: Boolean): ImageBitmap? {
        if (!enableRemoteImages || url.isBlank()) return null
        val key = if (preview) "preview:$url" else url
        screenshotCache[key]?.let { return (it as? CacheEntry.Loaded)?.bitmap }
        return withContext(screenshotIO) {
            screenshotCache[key]?.let { return@withContext (it as? CacheEntry.Loaded)?.bitmap }
            val bitmap = fetchRemoteBitmap(url, maxBytes = MAX_SCREENSHOT_BYTES, svgSizePx = 640, preview = preview)
            screenshotCache.put(key, if (bitmap != null) CacheEntry.Loaded(bitmap) else CacheEntry.Missing)
            bitmap
        }
    }

    /**
     * Resolves a Freedesktop icon theme name on local Linux icon directories.
     * Exposed internally for unit testing and diagnostics.
     */
    internal fun resolveStockThemeIconPath(themeIconName: String): Path? {
        if (themeIconName.isBlank()) return null
        stockPathCache[themeIconName]?.let { return it }
        if (stockMissCache[themeIconName] == true) return null

        val direct = runCatching { Paths.get(themeIconName) }.getOrNull()
        if (direct != null && direct.isAbsolute && Files.isRegularFile(direct)) {
            stockPathCache.put(themeIconName, direct)
            return direct
        }

        val cleanName = themeIconName.removeSuffix(".png").removeSuffix(".svg")
        val found = searchIconDirectories(cleanName)
        if (found != null) {
            stockPathCache.put(themeIconName, found)
        } else {
            stockMissCache.put(themeIconName, true)
        }
        return found
    }

    private fun decodeFirstCandidate(candidates: List<ResolvedIcon>, targetSizePx: Int): ImageBitmap? {
        for (candidate in candidates) {
            val decoded = when (candidate) {
                is ResolvedIcon.LocalFile -> decodePath(candidate.path, targetSizePx)
                is ResolvedIcon.StockThemeName -> resolveStockThemeIconPath(candidate.themeIconName)
                    ?.let { decodePath(it, targetSizePx) }
                is ResolvedIcon.RemoteUrl -> if (enableRemoteImages) {
                    fetchRemoteBitmap(candidate.url, maxBytes = MAX_ICON_BYTES, svgSizePx = targetSizePx)
                } else {
                    null
                }
            }
            if (decoded != null) return decoded
        }
        return null
    }

    internal fun decodePath(path: Path, svgTargetSizePx: Int = 96): ImageBitmap? = runCatching {
        if (!Files.isRegularFile(path)) return null
        val size = Files.size(path)
        if (size <= 0L || size > MAX_ICON_BYTES) return null
        val bytes = Files.readAllBytes(path)
        decodeBytes(bytes, isSvgHint = path.fileName.toString().endsWith(".svg", ignoreCase = true), svgTargetSizePx)
    }.getOrNull()

    private fun fetchRemoteBitmap(url: String, maxBytes: Long, svgSizePx: Int, preview: Boolean = false): ImageBitmap? = runCatching {
        val uri = URI.create(url)
        if (uri.scheme != "https" && uri.scheme != "http") return null
        val request = HttpRequest.newBuilder(uri)
            .timeout(Duration.ofSeconds(6))
            .header("User-Agent", "Silex-AppStream-Store/0.1")
            .GET()
            .build()
        val response = httpClient.send(request, HttpResponse.BodyHandlers.ofInputStream())
        if (response.statusCode() !in 200..299) {
            response.body().close()
            return null
        }
        val bytes = response.body().use { input ->
            val length = response.headers().firstValueAsLong("content-length").orElse(-1)
            when {
                length > maxBytes -> null
                length >= 0 -> ByteArray(length.toInt()).takeIf { input.readNBytes(it, 0, it.size) == it.size }
                else -> readBounded(input, maxBytes)
            }
        } ?: return null
        val isSvg = url.endsWith(".svg", ignoreCase = true) ||
            response.headers().firstValue("content-type").orElse("").contains("svg", ignoreCase = true)
        decode(bytes, isSvg, svgSizePx, preview)
    }.getOrNull()

    internal fun decodeBytes(bytes: ByteArray, isSvgHint: Boolean, svgTargetSizePx: Int): ImageBitmap? =
        decode(bytes, isSvgHint, svgTargetSizePx, preview = false)

    private fun decode(bytes: ByteArray, isSvgHint: Boolean, svgTargetSizePx: Int, preview: Boolean): ImageBitmap? {
        if (bytes.isEmpty()) return null
        if (isSvgHint || looksLikeSvg(bytes)) {
            return renderSvgToImageBitmap(bytes, svgTargetSizePx.coerceIn(32, 512))
        }
        return runCatching {
            Library.load()
            val skiaImage = Image.makeFromEncoded(bytes)
            try {
                if (skiaImage.width.toLong() * skiaImage.height > 8_388_608L) return null
                val longEdge = maxOf(skiaImage.width, skiaImage.height)
                if (!preview || longEdge <= 640) return skiaImage.toComposeImageBitmap()
                val width = (skiaImage.width * 640L / longEdge).toInt().coerceAtLeast(1)
                val height = (skiaImage.height * 640L / longEdge).toInt().coerceAtLeast(1)
                Surface.makeRasterN32Premul(width, height).use { surface ->
                    surface.canvas.drawImageRect(skiaImage,
                        Rect.makeWH(skiaImage.width.toFloat(), skiaImage.height.toFloat()),
                        Rect.makeWH(width.toFloat(), height.toFloat()), SamplingMode.LINEAR, null, false)
                    surface.makeImageSnapshot().use { it.toComposeImageBitmap() }
                }
            } finally {
                skiaImage.close()
            }
        }.getOrNull()
    }

    private fun renderSvgToImageBitmap(svgBytes: ByteArray, sizePx: Int): ImageBitmap? = runCatching {
        Library.load()
        val data = Data.makeFromBytes(svgBytes)
        try {
            val dom = SVGDOM(data)
            try {
                dom.setContainerSize(sizePx.toFloat(), sizePx.toFloat())
                val surface = Surface.makeRasterN32Premul(sizePx, sizePx)
                try {
                    dom.render(surface.canvas)
                    val snapshot = surface.makeImageSnapshot()
                    try {
                        snapshot.toComposeImageBitmap()
                    } finally {
                        snapshot.close()
                    }
                } finally {
                    surface.close()
                }
            } finally {
                dom.close()
            }
        } finally {
            data.close()
        }
    }.getOrNull()

    private fun looksLikeSvg(bytes: ByteArray): Boolean {
        val prefixLen = minOf(bytes.size, 256)
        val head = String(bytes, 0, prefixLen, Charsets.UTF_8).trimStart()
        return head.startsWith("<svg", ignoreCase = true) ||
            (head.startsWith("<?xml", ignoreCase = true) && head.contains("<svg", ignoreCase = true))
    }

    private fun readBounded(input: java.io.InputStream, maxBytes: Long): ByteArray? {
        val buffer = ByteArray(16 * 1024)
        val out = java.io.ByteArrayOutputStream()
        var total = 0L
        while (true) {
            val n = input.read(buffer)
            if (n < 0) break
            total += n
            if (total > maxBytes) return null
            out.write(buffer, 0, n)
        }
        return out.toByteArray()
    }

    private fun searchIconDirectories(iconName: String): Path? {
        for (root in ICON_THEME_ROOTS) {
            if (!Files.isDirectory(root)) continue
            for (theme in THEME_SEARCH_ORDER) {
                val themeDir = root.resolve(theme)
                if (!Files.isDirectory(themeDir)) continue
                for (sub in SIZE_SUBDIRS) {
                    val dir = themeDir.resolve(sub)
                    if (!Files.isDirectory(dir)) continue
                    for (ext in ICON_EXTENSIONS) {
                        val candidate = dir.resolve("$iconName$ext")
                        if (Files.isRegularFile(candidate)) return candidate
                    }
                }
            }
        }
        val pixmaps = Paths.get("/usr/share/pixmaps")
        if (Files.isDirectory(pixmaps)) {
            for (ext in ICON_EXTENSIONS) {
                val candidate = pixmaps.resolve("$iconName$ext")
                if (Files.isRegularFile(candidate)) return candidate
            }
        }
        return null
    }

    companion object {
        private const val MAX_ICON_BYTES = 2L * 1024 * 1024
        private const val MAX_SCREENSHOT_BYTES = 8L * 1024 * 1024

        private val ICON_EXTENSIONS = listOf(".png", ".svg")
        private val THEME_SEARCH_ORDER = listOf("hicolor", "breeze", "breeze-dark", "Adwaita")
        private val SIZE_SUBDIRS = listOf(
            "128x128/apps",
            "64x64/apps",
            "scalable/apps",
            "apps/64",
            "apps/48",
            "48x48/apps",
            "256x256/apps",
            "96x96/apps",
        )
        private val ICON_THEME_ROOTS: List<Path> = buildList {
            System.getProperty("user.home")?.let { add(Paths.get(it, ".local/share/icons")) }
            add(Paths.get("/usr/share/icons"))
            add(Paths.get("/var/lib/flatpak/exports/share/icons"))
        }
    }
}
