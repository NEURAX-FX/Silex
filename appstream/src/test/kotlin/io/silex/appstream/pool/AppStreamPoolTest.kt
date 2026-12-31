package io.silex.appstream.pool

import io.silex.appstream.discovery.AppStreamDiscovery
import io.silex.appstream.discovery.DiscoveryOptions
import io.silex.appstream.io.CompressionFormat
import io.silex.appstream.io.DecompressorRegistry
import io.silex.appstream.locale.LocalePreference
import io.silex.appstream.media.IconResolver
import io.silex.appstream.media.ResolvedIcon
import io.silex.appstream.merge.MergeStrategy
import io.silex.appstream.model.BundleType
import io.silex.appstream.model.ComponentType
import io.silex.appstream.model.MetadataScope
import io.silex.appstream.parser.AppStreamXmlParser
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.FileTime
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream
import kotlin.test.*

class AppStreamPoolTest {

    @Test
    fun `discovers system catalogs, flatpak catalogs, local metainfo, and companion icon roots`(@TempDir root: Path) {
        val swXml = Files.createDirectories(root.resolve("usr/share/swcatalog/xml"))
        val swIcons = Files.createDirectories(root.resolve("usr/share/swcatalog/icons/fedora/128x128"))
        val metaDir = Files.createDirectories(root.resolve("usr/share/metainfo"))
        val fpDir = Files.createDirectories(root.resolve("var/lib/flatpak/appstream/fedora/aarch64"))
        val fpIcons = Files.createDirectories(fpDir.resolve("icons/128x128"))

        copyResource("/fedora/fedora-catalog-sample.xml.gz", swXml.resolve("fedora.xml.gz"))
        copyResource("/fedora/rpmfusion-free-45.xml.gz", swXml.resolve("rpmfusion-free-45.xml.gz"))
        copyResource("/fedora/gstreamer-non-free.xml", swXml.resolve("gstreamer-non-free.xml"))
        copyResource("/fedora/org.kde.konsole.appdata.xml", metaDir.resolve("org.kde.konsole.appdata.xml"))
        copyResource("/fedora/flatpak-sample.xml.gz", fpDir.resolve("appstream.xml.gz"))
        Files.write(swIcons.resolve("com.obsproject.Studio.png"), byteArrayOf(1, 2, 3, 4))
        Files.write(fpIcons.resolve("com.obsproject.Studio.png"), byteArrayOf(5, 6, 7, 8))

        val discoveryOptions = DiscoveryOptions(
            sysRoot = root,
            environment = emptyMap(),
            userHome = root.resolve("home/tester"),
        )
        val discovered = AppStreamDiscovery.discover(discoveryOptions)
        assertEquals(5, discovered.size)
        assertTrue(discovered.any { it.metadata.scope == MetadataScope.FLATPAK_SYSTEM })
        assertTrue(discovered.any { it.path.endsWith("org.kde.konsole.appdata.xml") })

        val pool = AppStreamPool(
            PoolOptions(
                discoveryOptions = discoveryOptions,
                loadingMode = LoadingMode.LAZY,
                mergeStrategy = MergeStrategy.UNIFY_BY_ID,
                detailCacheCapacity = 16,
            )
        )
        val report = pool.refresh()
        assertEquals(5, report.addedSources.size)
        assertTrue(pool.size >= 20)

        // Konsole local MetaInfo provides zh-CN name + rich releases
        val konsole = pool.getComponent("org.kde.konsole.desktop")
        assertNotNull(konsole)
        assertEquals("Konsole 命令行终端", konsole.localizedName(LocalePreference.of("zh-CN")))
        assertTrue(konsole.releases.isNotEmpty())

        // OBS Studio merges Fedora RPM catalog (obs-studio) + Flatpak bundle catalog + cached icon on disk!
        val obs = pool.getComponent("com.obsproject.Studio")
        assertNotNull(obs)
        assertTrue("obs-studio" in obs.packageNames)
        assertTrue(obs.bundles.any { it.type == BundleType.FLATPAK && it.id.contains("com.obsproject.Studio") })
        val resolvedIcon = IconResolver.resolveBest(obs, preferredSizePx = 128)
        assertIs<ResolvedIcon.LocalFile>(resolvedIcon)
        assertTrue(Files.isRegularFile(resolvedIcon.path))

        // Verify LRU cache hit on second getComponent call
        val beforeHits = pool.cacheStats().hits
        val obsAgain = pool.getComponent("com.obsproject.Studio")
        assertSame(obs, obsAgain)
        assertEquals(beforeHits + 1, pool.cacheStats().hits)
    }

    @Test
    fun `batch reads one gzip stream and preserves aliases, missing positions and cache hits`(@TempDir dir: Path) {
        val xml = """
            <components origin="demo">
              <component type="desktop-application"><id>a.desktop</id><name>A</name>
                <screenshots><screenshot type="default"><image>https://example.org/a.png</image></screenshot></screenshots>
              </component>
              <component type="desktop-application"><id>b</id><name>B</name></component>
              <component type="desktop-application"><id>c</id><name>C</name></component>
              <component type="desktop-application"><id>d</id><name>D</name></component>
            </components>
        """.trimIndent()
        GZIPOutputStream(Files.newOutputStream(dir.resolve("apps.xml.gz"))).use { it.write(xml.toByteArray()) }
        var opens = 0
        val codecs = DecompressorRegistry().apply {
            register(CompressionFormat.GZIP) { input ->
                opens++
                GZIPInputStream(input)
            }
        }
        val pool = AppStreamPool(
            PoolOptions(discoveryOptions = DiscoveryOptions.customOnly(catalogDirs = listOf(dir)), normalizeDesktopIds = true),
            AppStreamXmlParser(codecs),
        )
        pool.refresh()
        opens = 0
        val details = pool.getComponents(listOf("d", "a", "missing", "c", "a.desktop", "b"))
        assertEquals(listOf("D", "A", null, "C", "A", "B"), details.map { it?.name?.defaultValue })
        assertEquals("https://example.org/a.png", details[1]?.defaultScreenshot()?.preferredSourceImage()?.url)
        assertSame(details[1], details[4])
        assertEquals(1, opens)
        assertSame(details[1], pool.getComponent("a.desktop"))
        assertEquals(listOf(details[5], details[0]), pool.getComponents(listOf("b", "d")))
        assertEquals(1, opens)
    }

    @Test
    fun `handles priority merging, append, replace, remove-component, and merge strategies`(@TempDir dir: Path) {
        val baseCatalog = dir.resolve("01-base.xml")
        val overlayCatalog = dir.resolve("02-overlay.xml")

        Files.writeString(
            baseCatalog,
            """
            <?xml version="1.0" encoding="UTF-8"?>
            <components origin="base" priority="0">
              <component type="desktop-application">
                <id>org.example.AppA</id>
                <pkgname>app-a-rpm</pkgname>
                <name>App A Base</name>
                <name xml:lang="de">App A Basis</name>
                <summary>Base summary</summary>
                <categories><category>Utility</category></categories>
              </component>
              <component type="desktop-application">
                <id>org.example.ToRemove</id>
                <name>Temporary App</name>
              </component>
              <component type="desktop-application">
                <id>org.example.ToReplace</id>
                <pkgname>old-pkg</pkgname>
                <name>Old Name</name>
              </component>
            </components>
            """.trimIndent()
        )

        Files.writeString(
            overlayCatalog,
            """
            <?xml version="1.0" encoding="UTF-8"?>
            <components origin="overlay" priority="10">
              <component type="desktop-application" merge="append">
                <id>org.example.AppA</id>
                <bundle type="flatpak">app/org.example.AppA/aarch64/stable</bundle>
                <name xml:lang="zh-CN">应用 A</name>
                <categories><category>Development</category></categories>
              </component>
              <component merge="remove-component">
                <id>org.example.ToRemove</id>
              </component>
              <component type="console-application" merge="replace">
                <id>org.example.ToReplace</id>
                <pkgname>new-pkg</pkgname>
                <name>Replaced Name</name>
              </component>
            </components>
            """.trimIndent()
        )

        // 1. UNIFY_BY_ID
        val unifiedPool = AppStreamPool(
            PoolOptions(
                discoveryOptions = DiscoveryOptions.customOnly(catalogDirs = listOf(dir)),
                loadingMode = LoadingMode.EAGER,
                mergeStrategy = MergeStrategy.UNIFY_BY_ID,
            )
        ).apply { refresh() }

        assertNull(unifiedPool.getSummary("org.example.ToRemove"))

        val appA = unifiedPool.getComponent("org.example.AppA")!!
        assertEquals(listOf("app-a-rpm"), appA.packageNames)
        assertEquals(1, appA.bundles.size)
        assertEquals(BundleType.FLATPAK, appA.bundles[0].type)
        assertEquals("App A Base", appA.name.defaultValue)
        assertEquals("App A Basis", appA.name["de"])
        assertEquals("应用 A", appA.name["zh-CN"])
        assertEquals(setOf("Utility", "Development"), appA.categories.toSet())

        val replaced = unifiedPool.getComponent("org.example.ToReplace")!!
        assertEquals(ComponentType.CONSOLE_APPLICATION, replaced.type)
        assertEquals("Replaced Name", replaced.name.defaultValue)
        assertEquals(listOf("new-pkg"), replaced.packageNames)

        // 2. SEPARATE_BY_BUNDLE_KIND keeps native & flatpak distinct
        val separatedPool = AppStreamPool(
            PoolOptions(
                discoveryOptions = DiscoveryOptions.customOnly(catalogDirs = listOf(dir)),
                loadingMode = LoadingMode.EAGER,
                mergeStrategy = MergeStrategy.SEPARATE_BY_BUNDLE_KIND,
            )
        ).apply { refresh() }
        assertEquals(2, separatedPool.getSummariesById("org.example.AppA").size)
        val variants = separatedPool.queryComponents(AppStreamQuery()).values.filter { it.id == "org.example.AppA" }
        assertEquals(2, variants.size)
        assertEquals(listOf("app-a-rpm"), variants.single { it.bundles.isEmpty() }.packageNames)
        assertEquals(BundleType.FLATPAK, variants.single { it.bundles.isNotEmpty() }.bundles.single().type)
    }

    @Test
    fun `supports incremental refresh on file add, modify, and delete with selective cache invalidation`(@TempDir dir: Path) {
        val cat1 = dir.resolve("cat1.xml")
        val cat2 = dir.resolve("cat2.xml")

        Files.writeString(
            cat1,
            """
            <components origin="c1">
              <component type="desktop-application">
                <id>org.example.Stable</id>
                <pkgname>stable-pkg</pkgname>
                <name>Stable App</name>
                <categories><category>Office</category></categories>
              </component>
            </components>
            """.trimIndent()
        )

        val pool = AppStreamPool(
            PoolOptions(
                discoveryOptions = DiscoveryOptions.customOnly(catalogDirs = listOf(dir)),
                loadingMode = LoadingMode.LAZY,
                detailCacheCapacity = 8,
            )
        )

        val r1 = pool.refresh()
        assertEquals(1, r1.addedSources.size)
        assertEquals(1, pool.size)

        // Populate detail cache for Stable
        val stableBefore = pool.getComponent("org.example.Stable")!!
        assertEquals("Stable App", stableBefore.name.defaultValue)

        // Add second catalog file; cat1 is unchanged so Stable stays cached!
        Files.writeString(
            cat2,
            """
            <components origin="c2">
              <component type="addon">
                <id>org.example.StablePlugin</id>
                <extends>org.example.Stable</extends>
                <name>Stable Plugin</name>
                <summary>Adds export support</summary>
              </component>
            </components>
            """.trimIndent()
        )
        val r2 = pool.refresh()
        assertEquals(listOf(cat2.toAbsolutePath().normalize()), r2.addedSources)
        assertEquals(listOf(cat1.toAbsolutePath().normalize()), r2.unchangedSources)
        assertEquals(setOf("org.example.StablePlugin"), r2.affectedKeys)
        assertEquals(2, pool.size)
        // Stable must still be a cache hit
        val hitsBefore = pool.cacheStats().hits
        assertSame(stableBefore, pool.getComponent("org.example.Stable"))
        assertEquals(hitsBefore + 1, pool.cacheStats().hits)
        // Related addon index works
        assertEquals(listOf("org.example.StablePlugin"), pool.getAddonsFor("org.example.Stable").map { it.id })
        assertEquals(listOf("org.example.Stable"), pool.getExtendedTargetsOf("org.example.StablePlugin").map { it.id })

        // Modify cat1 (bump mtime and size) -> Stable must be re-parsed and invalidated in cache!
        Files.writeString(
            cat1,
            """
            <components origin="c1">
              <component type="desktop-application">
                <id>org.example.Stable</id>
                <pkgname>stable-pkg</pkgname>
                <name>Stable App v2</name>
                <categories><category>Office</category><category>Network</category></categories>
              </component>
            </components>
            """.trimIndent()
        )
        Files.setLastModifiedTime(cat1, FileTime.fromMillis(System.currentTimeMillis() + 5000L))

        val r3 = pool.refresh()
        assertEquals(listOf(cat1.toAbsolutePath().normalize()), r3.modifiedSources)
        assertEquals(listOf(cat2.toAbsolutePath().normalize()), r3.unchangedSources)
        assertEquals("Stable App v2", pool.getComponent("org.example.Stable")!!.name.defaultValue)
        assertEquals(1, pool.getComponentsByCategory("Network").size)

        // Delete cat2 -> plugin removed cleanly from pool and extends index
        Files.delete(cat2)
        val r4 = pool.refresh()
        assertEquals(listOf(cat2.toAbsolutePath().normalize()), r4.removedSources)
        assertEquals(1, pool.size)
        assertTrue(pool.getAddonsFor("org.example.Stable").isEmpty())
    }

    @Test
    fun `supports full-text search ranking, category filters, and inverted-index queries`(@TempDir dir: Path) {
        val cat = dir.resolve("apps.xml")
        Files.writeString(
            cat,
            """
            <components origin="repo">
              <component type="desktop-application">
                <id>org.example.VideoStudio</id>
                <pkgname>video-studio</pkgname>
                <name>Video Studio</name>
                <name xml:lang="zh-CN">视频工作室</name>
                <summary>Professional non-linear video editor</summary>
                <project_license>GPL-3.0-or-later</project_license>
                <categories><category>AudioVideo</category><category>Video</category></categories>
                <keywords><keyword>ffmpeg</keyword><keyword>editing</keyword></keywords>
                <provides><mediatype>video/mp4</mediatype><binary>vstudio</binary></provides>
                <replaces><id>org.example.OldVideoEditor</id></replaces>
                <suggests><id>org.example.AudioMixer</id></suggests>
              </component>
              <component type="desktop-application">
                <id>org.example.AudioMixer</id>
                <pkgname>audio-mixer</pkgname>
                <name>Audio Mixer</name>
                <summary>Mix audio tracks for video streams</summary>
                <project_license>MIT</project_license>
                <categories><category>AudioVideo</category><category>Audio</category></categories>
              </component>
            </components>
            """.trimIndent()
        )

        val pool = AppStreamPool(
            PoolOptions(
                discoveryOptions = DiscoveryOptions.customOnly(catalogDirs = listOf(dir)),
                loadingMode = LoadingMode.LAZY,
            )
        ).apply { refresh() }

        // Relevance ranking: "video" matches Video Studio in name (> summary in Audio Mixer)
        val search = pool.query(AppStreamQuery(text = "video"))
        assertEquals(2, search.totalMatches)
        assertEquals("org.example.VideoStudio", search.values[0].id)
        assertTrue(search.items[0].score > search.items[1].score)

        // Localized search in Chinese
        val zhSearch = pool.query(AppStreamQuery(text = "视频", locale = LocalePreference.of("zh-CN")))
        assertEquals(listOf("org.example.VideoStudio"), zhSearch.values.map { it.id })

        // Category ALL vs ANY
        val catAll = pool.query(AppStreamQuery(categories = setOf("AudioVideo", "Video"), categoryMatchMode = CategoryMatchMode.ALL))
        assertEquals(listOf("org.example.VideoStudio"), catAll.values.map { it.id })

        val catAny = pool.query(AppStreamQuery(categories = setOf("Video", "Audio"), categoryMatchMode = CategoryMatchMode.ANY))
        assertEquals(2, catAny.totalMatches)

        // Inverted indexes & relations
        assertEquals(listOf("org.example.VideoStudio"), pool.getComponentsByPackage("video-studio").map { it.id })
        assertEquals(listOf("org.example.VideoStudio"), pool.getComponentsByMediaType("video/mp4").map { it.id })
        assertEquals(listOf("org.example.VideoStudio"), pool.getComponentsByBinary("vstudio").map { it.id })
        assertEquals(listOf("org.example.VideoStudio"), pool.getReplacedBy("org.example.OldVideoEditor").map { it.id })
        assertEquals(listOf("org.example.AudioMixer"), pool.getSuggestedFor("org.example.VideoStudio").map { it.id })
    }

    private fun copyResource(resourcePath: String, target: Path) {
        javaClass.getResourceAsStream(resourcePath)!!.use { input ->
            Files.copy(input, target)
        }
    }
}
