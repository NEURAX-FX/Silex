package io.silex.desktop

import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.rememberWindowState
import dev.nucleusframework.application.DecoratedWindow
import dev.nucleusframework.application.nucleusApplication
import dev.nucleusframework.darkmodedetector.isSystemInDarkMode
import dev.nucleusframework.window.DecoratedWindowDefaults
import dev.nucleusframework.window.NucleusDecoratedWindowTheme
import dev.nucleusframework.window.TitleBar
import dev.nucleusframework.window.WindowAppearance
import dev.nucleusframework.window.WindowAppearanceMode
import io.silex.backend.NativeTransactions
import io.silex.desktop.daemon.SilexCatalogDaemon
import io.silex.desktop.media.StoreMediaLoader
import io.silex.desktop.state.DesktopPreferencesStore
import io.silex.desktop.theme.StoreTokens
import io.silex.desktop.ui.SilexStoreShell
import io.silex.desktop.ui.SilexTheme
import io.silex.desktop.ui.resolveDarkTheme
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.jetbrains.skia.Graphics
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.theme.MiuixTheme
import java.util.concurrent.CountDownLatch

/**
 * Silex Desktop entry point built on Nucleus Framework 3.0.10 (no-AWT Tao backend) + Miuix 0.9.5-rc07.
 *
 * Modes:
 * - Default: Launches the modern KDE HIG + Miuix desktop software store with live AppStream daemon.
 * - `--daemon-smoke`: Headless verification of [SilexCatalogDaemon] (initial index, incremental refresh,
 *   Nucleus FsWatcher startup, featured curation, search, and lazy detail loading) then exits cleanly.
 * - `--daemon`: Headless resident AppStream watcher daemon logging live filesystem-triggered refreshes
 *   until SIGINT/SIGTERM.
 */
fun main(args: Array<String>) {
    when {
        "--daemon-smoke" in args -> runDaemonSmoke()
        "--daemon" in args -> runHeadlessDaemon()
        else -> runDesktopUi(args)
    }
}

private fun runDesktopUi(args: Array<String>) = nucleusApplication(args = args) {
    val prefsStore = remember { DesktopPreferencesStore() }
    var preferences by remember { mutableStateOf(prefsStore.load()) }
    val daemon = remember { SilexCatalogDaemon() }
    val mediaLoader = remember {
        // These Skia CPU caches are separate from the Compose bitmap LRUs.
        Graphics.fontCacheLimit = 2 * 1024 * 1024
        Graphics.resourceCacheTotalLimit = 4 * 1024 * 1024
        Graphics.resourceCacheSingleAllocationByteLimit = 1024 * 1024
        StoreMediaLoader()
    }
    val transactions = remember { NativeTransactions() }
    var closeBlocked by remember { mutableStateOf(false) }

    DisposableEffect(daemon) {
        daemon.start(enableAutoWatch = preferences.autoWatchDaemon)
        onDispose {
            daemon.close()
            mediaLoader.clearCaches()
            transactions.close()
        }
    }

    LaunchedEffect(preferences.autoWatchDaemon) {
        daemon.setAutoWatch(preferences.autoWatchDaemon)
    }

    val windowState = rememberWindowState(
        size = DpSize(preferences.windowWidthDp.dp, preferences.windowHeightDp.dp),
    )

    val systemDark = isSystemInDarkMode()
    val darkTheme = resolveDarkTheme(preferences.colorSchemeMode, systemDark)

    SilexTheme(preferences = preferences) {
        val storeColors = StoreTokens.colors()
        val baseWindowStyle = if (darkTheme) {
            DecoratedWindowDefaults.darkWindowStyle()
        } else {
            DecoratedWindowDefaults.lightWindowStyle()
        }
        val baseTitleBarStyle = if (darkTheme) {
            DecoratedWindowDefaults.darkTitleBarStyle()
        } else {
            DecoratedWindowDefaults.lightTitleBarStyle()
        }
        val windowStyle = remember(baseWindowStyle, storeColors) {
            baseWindowStyle.copy(
                colors = baseWindowStyle.colors.copy(
                    background = storeColors.canvas,
                    border = storeColors.divider,
                    borderInactive = storeColors.divider,
                ),
            )
        }
        val titleBarStyle = remember(baseTitleBarStyle, storeColors) {
            baseTitleBarStyle.copy(
                colors = baseTitleBarStyle.colors.copy(
                    background = storeColors.titleBarBackground,
                    inactiveBackground = storeColors.titleBarBackground,
                    content = storeColors.textPrimary,
                    border = storeColors.divider,
                    iconButtonHoveredBackground = storeColors.sidebarItemHover,
                    iconButtonPressedBackground = storeColors.sidebarItemSelected,
                    controlButtonIconColor = storeColors.textSecondary,
                    controlButtonIconHoverColor = storeColors.textPrimary,
                ),
            )
        }

        NucleusDecoratedWindowTheme(
            isDark = darkTheme,
            windowStyle = windowStyle,
            titleBarStyle = titleBarStyle,
        ) {
            DecoratedWindow(
                onCloseRequest = close@{
                    if (transactions.state.value.busy) {
                        closeBlocked = true
                        return@close
                    }
                    val w = windowState.size.width.value.toInt().coerceIn(720, 3840)
                    val h = windowState.size.height.value.toInt().coerceIn(520, 2160)
                    prefsStore.save(preferences.copy(windowWidthDp = w, windowHeightDp = h))
                    daemon.close()
                    exitApplication()
                },
                state = windowState,
                title = "Silex",
            ) {
                WindowAppearance(
                    mode = if (darkTheme) WindowAppearanceMode.Dark else WindowAppearanceMode.Light,
                )
                TitleBar {
                    Text(
                        text = "Silex",
                        color = storeColors.textSecondary,
                        style = MiuixTheme.textStyles.body2,
                        modifier = Modifier
                            .align(Alignment.CenterHorizontally)
                            .padding(horizontal = 12.dp),
                    )
                }
                SilexStoreShell(
                    transactions = transactions,
                    closeBlocked = closeBlocked,
                    onCloseNotice = { closeBlocked = false },
                    daemon = daemon,
                    mediaLoader = mediaLoader,
                    preferences = preferences,
                    onPreferencesChange = { update ->
                        val next = update(preferences)
                        preferences = next
                        prefsStore.save(next)
                    },
                )
            }
        }
    }
}

private fun runDaemonSmoke() = runBlocking {
    SilexCatalogDaemon().use { daemon ->
        val initial = daemon.startAndAwaitInitialIndex(enableAutoWatch = true)
        delay(200)
        val snap1 = daemon.snapshot.value
        println("=== Silex AppStream Daemon Smoke (GraalVM ${Runtime.version()}) ===")
        println("Status            : ${snap1.status}")
        println("Sources           : ${snap1.sourceCount} (added=${initial.addedSources.size}, origins=${snap1.availableOrigins.take(6)})")
        println("Merged components : ${snap1.totalComponents} (desktop/console apps=${snap1.desktopAppCount})")
        println("Initial index ms  : ${initial.durationMillis} ms")
        println("Watched dirs      : ${snap1.watchedDirectories.size}")
        snap1.watchedDirectories.forEach { println("  - $it") }

        val featured = daemon.featuredApps(limit = 5)
        println("Featured spotlight: ${featured.map { "${it.localizedName(daemon.localePreference)} (${it.id})" }}")

        val noop = daemon.refreshNow("smoke-noop")
        println("Incremental no-op : ${noop.durationMillis} ms (unchanged=${noop.unchangedSources.size}, affected=${noop.affectedKeys.size})")

        val search = daemon.query(text = "konsole", limit = 5)
        println("Search 'konsole'  : ${search.totalMatches} matches")
        val first = search.values.firstOrNull()
        if (first != null) {
            val detail = daemon.loadComponentDetail(first.id)
            println("Lazy detail load  : ${detail?.id} -> ${detail?.localizedName(daemon.localePreference)} (releases=${detail?.releases?.size ?: 0})")
            daemon.loadComponentDetail(first.id)
            println("LRU cache stats   : ${daemon.snapshot.value.cacheStats}")
        }
    }
}

private fun runHeadlessDaemon() = runBlocking {
    val latch = CountDownLatch(1)
    SilexCatalogDaemon().use { daemon ->
        Runtime.getRuntime().addShutdownHook(Thread {
            daemon.close()
            latch.countDown()
        })
        val report = daemon.startAndAwaitInitialIndex(enableAutoWatch = true)
        val snap = daemon.snapshot.value
        println("Silex AppStream Daemon started: ${snap.totalComponents} components across ${snap.sourceCount} sources (${report.durationMillis} ms)")
        println("Watching ${snap.watchedDirectories.size} directories. Press Ctrl+C to stop.")
        latch.await()
    }
}
