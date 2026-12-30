package io.silex.desktop.state

import top.yukonga.miuix.kmp.theme.ColorSchemeMode
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.Paths
import java.util.Properties

/**
 * Preferred presentation mode for catalog browsing (KDE HIG Displaying Content:
 * Grid for visual discovery, List for high-density technical scanning).
 */
enum class CatalogViewMode {
    GRID,
    LIST,
}

/**
 * App-level preferences owned at the application boundary (persisted outside pages/dialogs).
 * Smooth corners and blur are stored independently per Miuix design guidelines.
 * Window size is remembered across sessions per KDE HIG "Remember history".
 */
data class DesktopPreferences(
    val colorSchemeMode: ColorSchemeMode = ColorSchemeMode.System,
    val smoothCorners: Boolean = true,
    val blurEnabled: Boolean = true,
    val useSystemAccent: Boolean = true,
    val autoWatchDaemon: Boolean = true,
    val defaultViewMode: CatalogViewMode = CatalogViewMode.GRID,
    val desktopAppsOnlyByDefault: Boolean = true,
    val loadRemoteScreenshots: Boolean = true,
    val windowWidthDp: Int = 1240,
    val windowHeightDp: Int = 820,
)

typealias PreferencesUpdate = (DesktopPreferences) -> DesktopPreferences

/**
 * Lightweight, reflection-free preferences store (GraalVM Native Image compatible)
 * persisting under `$XDG_CONFIG_HOME/silex/desktop.properties`.
 */
class DesktopPreferencesStore(
    private val file: Path = defaultConfigPath(),
) {
    fun load(): DesktopPreferences {
        if (!Files.isRegularFile(file)) return DesktopPreferences()
        return runCatching {
            val props = Properties()
            Files.newInputStream(file).use { props.load(it) }
            val modeName = props.getProperty("colorSchemeMode")
            val mode = ColorSchemeMode.entries.firstOrNull { it.name == modeName }
                ?: ColorSchemeMode.System
            val viewModeName = props.getProperty("defaultViewMode")
            val viewMode = CatalogViewMode.entries.firstOrNull { it.name == viewModeName }
                ?: CatalogViewMode.GRID
            DesktopPreferences(
                colorSchemeMode = mode,
                smoothCorners = props.getProperty("smoothCorners")?.toBooleanStrictOrNull() ?: true,
                blurEnabled = props.getProperty("blurEnabled")?.toBooleanStrictOrNull() ?: true,
                useSystemAccent = props.getProperty("useSystemAccent")?.toBooleanStrictOrNull() ?: true,
                autoWatchDaemon = props.getProperty("autoWatchDaemon")?.toBooleanStrictOrNull() ?: true,
                defaultViewMode = viewMode,
                desktopAppsOnlyByDefault = props.getProperty("desktopAppsOnlyByDefault")?.toBooleanStrictOrNull() ?: true,
                loadRemoteScreenshots = props.getProperty("loadRemoteScreenshots")?.toBooleanStrictOrNull() ?: true,
                windowWidthDp = props.getProperty("windowWidthDp")?.toIntOrNull()?.coerceIn(720, 3840) ?: 1240,
                windowHeightDp = props.getProperty("windowHeightDp")?.toIntOrNull()?.coerceIn(520, 2160) ?: 820,
            )
        }.getOrElse { DesktopPreferences() }
    }

    fun save(prefs: DesktopPreferences) {
        try {
            file.parent?.let { Files.createDirectories(it) }
            val props = Properties().apply {
                setProperty("colorSchemeMode", prefs.colorSchemeMode.name)
                setProperty("smoothCorners", prefs.smoothCorners.toString())
                setProperty("blurEnabled", prefs.blurEnabled.toString())
                setProperty("useSystemAccent", prefs.useSystemAccent.toString())
                setProperty("autoWatchDaemon", prefs.autoWatchDaemon.toString())
                setProperty("defaultViewMode", prefs.defaultViewMode.name)
                setProperty("desktopAppsOnlyByDefault", prefs.desktopAppsOnlyByDefault.toString())
                setProperty("loadRemoteScreenshots", prefs.loadRemoteScreenshots.toString())
                setProperty("windowWidthDp", prefs.windowWidthDp.toString())
                setProperty("windowHeightDp", prefs.windowHeightDp.toString())
            }
            Files.newOutputStream(file).use { props.store(it, "Silex Desktop Preferences") }
        } catch (_: Throwable) {
            // Non-fatal persistence error
        }
    }

    companion object {
        fun defaultConfigPath(): Path {
            val xdgConfig = System.getenv("XDG_CONFIG_HOME")?.takeIf { it.isNotBlank() }
            val base = if (xdgConfig != null) {
                Paths.get(xdgConfig)
            } else {
                Paths.get(System.getProperty("user.home", "/tmp"), ".config")
            }
            return base.resolve("silex").resolve("desktop.properties")
        }
    }
}
