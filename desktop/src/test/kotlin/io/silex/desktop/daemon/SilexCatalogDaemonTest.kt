package io.silex.desktop.daemon

import com.sun.net.httpserver.HttpServer
import dev.nucleusframework.fswatcher.FsWatchBackendStrategy
import io.silex.appstream.discovery.DiscoveryOptions
import io.silex.appstream.locale.LocalePreference
import io.silex.appstream.model.ImageType
import io.silex.appstream.model.Screenshot
import io.silex.appstream.model.ScreenshotImage
import io.silex.desktop.media.StoreMediaLoader
import io.silex.desktop.state.CatalogViewMode
import io.silex.desktop.state.DesktopPreferences
import io.silex.desktop.state.DesktopPreferencesStore
import io.silex.desktop.state.StoreNavigator
import io.silex.desktop.state.StoreRoute
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import top.yukonga.miuix.kmp.theme.ColorSchemeMode
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import java.net.InetSocketAddress
import java.nio.file.Files
import java.nio.file.Path
import java.time.Duration
import javax.imageio.ImageIO
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class SilexCatalogDaemonTest {

    @Test
    fun `indexes catalog, curates featured apps, watches filesystem via Nucleus FsWatcher, and incrementally refreshes`(@TempDir dir: Path) = runBlocking {
        val cat1 = dir.resolve("base.xml")
        Files.writeString(
            cat1,
            """
            <?xml version="1.0" encoding="UTF-8"?>
            <components origin="test-repo">
              <component type="desktop-application">
                <id>org.silex.DemoApp</id>
                <pkgname>silex-demo</pkgname>
                <name>Silex Demo</name>
                <name xml:lang="zh-CN">Silex 演示</name>
                <summary>Demo desktop application</summary>
                <categories><category>Utility</category></categories>
                <description><p>Streaming parsed description.</p></description>
                <screenshots><screenshot type="default"><image>https://example.org/demo.png</image></screenshot></screenshots>
              </component>
            </components>
            """.trimIndent(),
        )

        SilexCatalogDaemon(
            localePreference = LocalePreference.of("zh-CN", "en-US"),
            discoveryOptions = DiscoveryOptions.customOnly(catalogDirs = listOf(dir)),
            debounceWindow = Duration.ofMillis(100),
            watcherBackend = FsWatchBackendStrategy.Auto,
        ).use { daemon ->
            val initial = daemon.startAndAwaitInitialIndex(enableAutoWatch = true)
            assertEquals(1, initial.totalComponents)
            assertEquals(DaemonStatus.WATCHING, daemon.snapshot.value.status)
            assertEquals(1, daemon.snapshot.value.desktopAppCount)
            assertTrue(daemon.snapshot.value.availableOrigins.contains("test-repo"))
            assertTrue(daemon.snapshot.value.watchedDirectories.contains(dir.toAbsolutePath().normalize()))

            val featured = daemon.featuredApps(limit = 5)
            assertEquals(listOf("org.silex.DemoApp"), featured.map { it.id })

            val search = daemon.query(text = "演示")
            assertEquals(listOf("org.silex.DemoApp"), search.values.map { it.id })

            val detail = daemon.loadComponentDetail("org.silex.DemoApp")
            assertNotNull(detail)
            assertEquals("Streaming parsed description.", detail.localizedDescription()?.toPlainText())
            // Second load hits LRU cache
            daemon.loadComponentDetail("org.silex.DemoApp")
            assertEquals(1L, daemon.snapshot.value.cacheStats.hits)
            val shots = daemon.loadBannerScreenshots(featured)
            assertEquals("https://example.org/demo.png", shots["org.silex.DemoApp"]?.preferredSourceImage()?.url)

            // Drop a second catalog file and wait for Nucleus FsWatcher to auto-refresh the pool
            val cat2 = dir.resolve("extra.xml")
            Files.writeString(
                cat2,
                """
                <?xml version="1.0" encoding="UTF-8"?>
                <components origin="extra-repo">
                  <component type="addon">
                    <id>org.silex.DemoAddon</id>
                    <extends>org.silex.DemoApp</extends>
                    <name>Silex Addon</name>
                  </component>
                </components>
                """.trimIndent(),
            )

            var refreshed = false
            repeat(30) {
                if (daemon.snapshot.value.totalComponents == 2) {
                    refreshed = true
                    return@repeat
                }
                delay(100)
            }
            assertTrue(refreshed, "Expected Nucleus FsWatcher to trigger incremental refresh, snapshot=${daemon.snapshot.value}")
            assertEquals(listOf("org.silex.DemoAddon"), daemon.getAddonsFor("org.silex.DemoApp").map { it.id })
        }
    }

    @Test
    fun `persists and reloads DesktopPreferences including workflow viewMode and window bounds`(@TempDir dir: Path) {
        val store = DesktopPreferencesStore(dir.resolve("desktop.properties"))
        val custom = DesktopPreferences(
            colorSchemeMode = ColorSchemeMode.MonetDark,
            smoothCorners = false,
            blurEnabled = true,
            useSystemAccent = false,
            autoWatchDaemon = false,
            defaultViewMode = CatalogViewMode.LIST,
            desktopAppsOnlyByDefault = false,
            loadRemoteScreenshots = false,
            windowWidthDp = 1440,
            windowHeightDp = 900,
        )
        store.save(custom)
        assertEquals(custom, store.load())
    }

    @Test
    fun `StoreNavigator maintains KDE PageStack history, forward stack, search replacement, and breadcrumbs`() {
        val nav = StoreNavigator()
        assertEquals(StoreRoute.Discover, nav.currentRoute)
        assertFalse(nav.canGoBack)

        nav.selectSection(StoreRoute.Category("Development", "开发工具"))
        nav.openAppDetail("org.kde.konsole.desktop", "Konsole")
        nav.openAppDetail("org.kde.konsole.addon", "Konsole Plugin")

        assertEquals(3, nav.breadcrumbs.size)
        assertEquals(StoreRoute.Category("Development", "开发工具"), nav.breadcrumbs[0])
        assertTrue(nav.canGoBack)

        // Breadcrumb jump back to Category pops detail pages cleanly
        nav.navigateToBreadcrumb(0)
        assertEquals(StoreRoute.Category("Development", "开发工具"), nav.currentRoute)
        assertTrue(nav.canGoForward)

        // Forward restores detail page
        assertTrue(nav.goForward())
        assertEquals(StoreRoute.AppDetail("org.kde.konsole.desktop", "Konsole"), nav.currentRoute)

        // Search updates replace active search route without polluting back stack
        nav.updateSearch("obs")
        nav.updateSearch("obs studio")
        assertEquals(StoreRoute.Search("obs studio"), nav.currentRoute)
        nav.updateSearch("")
        assertEquals(StoreRoute.AppDetail("org.kde.konsole.desktop", "Konsole"), nav.currentRoute)

        // L3 Diagnostics nests cleanly under Settings with Settings -> Diagnostics breadcrumb
        nav.openDiagnostics()
        assertEquals(StoreRoute.Diagnostics, nav.currentRoute)
        assertEquals(listOf(StoreRoute.Settings, StoreRoute.Diagnostics), nav.breadcrumbs)
        nav.navigateToBreadcrumb(0)
        assertEquals(StoreRoute.Settings, nav.currentRoute)
    }

    @Test
    fun `missing thumbnail falls back to bounded banner without shrinking gallery images`() = runBlocking {
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        val png = ByteArrayOutputStream().apply {
            ImageIO.write(BufferedImage(1600, 900, BufferedImage.TYPE_INT_RGB), "png", this)
        }.toByteArray()
        val paths = mutableListOf<String>()
        server.createContext("/") { exchange ->
            paths += exchange.requestURI.path
            if (exchange.requestURI.path == "/thumb") {
                exchange.sendResponseHeaders(404, -1)
            } else {
                exchange.sendResponseHeaders(200, png.size.toLong())
                exchange.responseBody.use { it.write(png) }
            }
            exchange.close()
        }
        server.start()
        try {
            val root = "http://127.0.0.1:${server.address.port}"
            val loader = StoreMediaLoader()
            val shot = Screenshot(images = listOf(
                ScreenshotImage(ImageType.SOURCE, "$root/full", 1600, 900),
                ScreenshotImage(ImageType.THUMBNAIL, "$root/thumb", 624, 351),
            ))
            val preview = assertNotNull(loader.loadBanner(shot))
            assertEquals(640, preview.width)
            assertEquals(360, preview.height)
            assertEquals(1600, assertNotNull(loader.loadScreenshot("$root/full")).width)
            assertEquals(listOf("/thumb", "/full", "/full"), paths)
        } finally {
            server.stop(0)
        }
    }

    @Test
    fun `StoreMediaLoader renders SVG and decodes real Fedora PNG icon into Compose ImageBitmap`() {
        val loader = StoreMediaLoader(enableRemoteImages = false)
        val svg = """
            <svg xmlns="http://www.w3.org/2000/svg" width="64" height="64" viewBox="0 0 64 64">
              <rect width="64" height="64" rx="12" fill="#2563EB"/>
              <circle cx="32" cy="32" r="16" fill="#FFFFFF"/>
            </svg>
        """.trimIndent().toByteArray(Charsets.UTF_8)

        val svgBitmap = loader.decodeBytes(svg, isSvgHint = true, svgTargetSizePx = 64)
        assertNotNull(svgBitmap)
        assertEquals(64, svgBitmap.width)
        assertEquals(64, svgBitmap.height)

        // If running on Fedora with cached AppStream icons, verify real PNG decode too
        val obsIcon = Path.of("/usr/share/swcatalog/icons/fedora/128x128/com.obsproject.Studio.png")
        if (Files.isRegularFile(obsIcon)) {
            val pngBitmap = loader.decodePath(obsIcon)
            assertNotNull(pngBitmap)
            assertTrue(pngBitmap.width > 0 && pngBitmap.height > 0)
        }
    }
}
