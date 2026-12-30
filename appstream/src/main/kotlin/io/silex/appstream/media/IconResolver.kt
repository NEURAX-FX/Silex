package io.silex.appstream.media

import io.silex.appstream.model.Component
import io.silex.appstream.model.ComponentSummary
import io.silex.appstream.model.Icon
import io.silex.appstream.model.IconType
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.Paths

sealed interface ResolvedIcon {
    val icon: Icon

    data class LocalFile(override val icon: Icon, val path: Path) : ResolvedIcon
    data class RemoteUrl(override val icon: Icon, val url: String) : ResolvedIcon
    data class StockThemeName(override val icon: Icon, val themeIconName: String) : ResolvedIcon
}

/**
 * Resolves AppStream [Icon] entries (cached, local, remote, stock) to concrete local file paths,
 * remote URLs, or Freedesktop icon theme names without coupling to any UI toolkit.
 */
object IconResolver {

    /**
     * Resolves all usable icon candidates for a [Component], ordered by preference for [preferredSizePx].
     */
    fun resolveAll(
        component: Component,
        preferredSizePx: Int = 64,
        preferredScale: Int = 1,
    ): List<ResolvedIcon> = resolveAll(
        icons = component.icons,
        origins = component.origins,
        iconRootDirs = component.sources.flatMap { it.iconRootDirs }.distinct(),
        preferredSizePx = preferredSizePx,
        preferredScale = preferredScale,
    )

    fun resolveAll(
        summary: ComponentSummary,
        preferredSizePx: Int = 64,
        preferredScale: Int = 1,
    ): List<ResolvedIcon> = resolveAll(
        icons = summary.icons,
        origins = summary.origins,
        iconRootDirs = summary.iconRootDirs,
        preferredSizePx = preferredSizePx,
        preferredScale = preferredScale,
    )

    fun resolveBest(
        component: Component,
        preferredSizePx: Int = 64,
        preferredScale: Int = 1,
    ): ResolvedIcon? = resolveAll(component, preferredSizePx, preferredScale).firstOrNull()

    fun resolveBest(
        summary: ComponentSummary,
        preferredSizePx: Int = 64,
        preferredScale: Int = 1,
    ): ResolvedIcon? = resolveAll(summary, preferredSizePx, preferredScale).firstOrNull()

    fun resolveAll(
        icons: List<Icon>,
        origins: List<String>,
        iconRootDirs: List<Path>,
        preferredSizePx: Int = 64,
        preferredScale: Int = 1,
    ): List<ResolvedIcon> {
        if (icons.isEmpty()) return emptyList()

        val sortedIcons = icons.sortedWith(
            compareBy<Icon>(
                { iconTypePriority(it.type) },
                { kotlin.math.abs((it.width ?: preferredSizePx) - preferredSizePx) },
                { kotlin.math.abs(it.scale - preferredScale) },
            )
        )

        val resolved = mutableListOf<ResolvedIcon>()
        for (icon in sortedIcons) {
            when (icon.type) {
                IconType.CACHED -> {
                    findCachedIconPath(icon, origins, iconRootDirs)?.let { path ->
                        resolved.add(ResolvedIcon.LocalFile(icon, path))
                    }
                }
                IconType.LOCAL -> {
                    val path = runCatching { Paths.get(icon.value) }.getOrNull()
                    if (path != null && Files.isRegularFile(path)) {
                        resolved.add(ResolvedIcon.LocalFile(icon, path))
                    }
                }
                IconType.STOCK -> {
                    resolved.add(ResolvedIcon.StockThemeName(icon, icon.value))
                }
                IconType.REMOTE -> {
                    resolved.add(ResolvedIcon.RemoteUrl(icon, icon.value))
                }
                IconType.UNKNOWN -> Unit
            }
        }
        return resolved
    }

    private fun findCachedIconPath(
        icon: Icon,
        origins: List<String>,
        iconRootDirs: List<Path>,
    ): Path? {
        val sizeDirNames = buildList {
            val w = icon.width
            val h = icon.height
            if (w != null && h != null) {
                if (icon.scale > 1) add("${w}x${h}@${icon.scale}")
                add("${w}x${h}")
            }
            add("128x128")
            add("64x64")
            add("48x48")
        }.distinct()

        for (root in iconRootDirs) {
            // Standard swcatalog layout: <root>/<origin>/<size>/<filename>
            for (origin in origins) {
                val originDir = root.resolve(origin)
                if (!Files.isDirectory(originDir)) continue
                for (sizeDir in sizeDirNames) {
                    val candidate = originDir.resolve(sizeDir).resolve(icon.value)
                    if (Files.isRegularFile(candidate)) return candidate
                }
            }
            // Flatpak layout: <root>/<size>/<filename>
            for (sizeDir in sizeDirNames) {
                val candidate = root.resolve(sizeDir).resolve(icon.value)
                if (Files.isRegularFile(candidate)) return candidate
            }
            val direct = root.resolve(icon.value)
            if (Files.isRegularFile(direct)) return direct
        }
        return null
    }

    private fun iconTypePriority(type: IconType): Int = when (type) {
        IconType.CACHED -> 0
        IconType.LOCAL -> 1
        IconType.STOCK -> 2
        IconType.REMOTE -> 3
        IconType.UNKNOWN -> 4
    }
}
