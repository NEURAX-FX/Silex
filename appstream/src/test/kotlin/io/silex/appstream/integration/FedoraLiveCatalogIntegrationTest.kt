package io.silex.appstream.integration

import io.silex.appstream.discovery.DiscoveryOptions
import io.silex.appstream.locale.LocaleFilter
import io.silex.appstream.locale.LocalePreference
import io.silex.appstream.media.IconResolver
import io.silex.appstream.media.ResolvedIcon
import io.silex.appstream.model.ComponentType
import io.silex.appstream.model.DiagnosticSeverity
import io.silex.appstream.pool.AppStreamPool
import io.silex.appstream.pool.AppStreamQuery
import io.silex.appstream.pool.LoadingMode
import io.silex.appstream.pool.PoolOptions
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import java.nio.file.Files
import java.nio.file.Paths
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * Live integration test exercising the complete real Fedora system AppStream dataset
 * (`/usr/share/swcatalog/xml/fedora.xml.gz`, RPM Fusion, Flatpak AppStream, `/usr/share/metainfo`,
 * `/usr/share/appdata`) when running on a Fedora host.
 */
class FedoraLiveCatalogIntegrationTest {

    @Test
    fun `indexes full live Fedora system catalog, Flatpak catalog, and all local MetaInfo files`() {
        val fedoraCatalog = Paths.get("/usr/share/swcatalog/xml/fedora.xml.gz")
        assumeTrue(Files.isRegularFile(fedoraCatalog), "Skipping live Fedora test: $fedoraCatalog not present")

        val zhPref = LocalePreference.of("zh-CN", "en-US")
        val pool = AppStreamPool(
            PoolOptions(
                discoveryOptions = DiscoveryOptions.SYSTEM_DEFAULT,
                loadingMode = LoadingMode.LAZY,
                normalizeDesktopIds = true,
                localeFilter = LocaleFilter.forPreference(zhPref),
                detailCacheCapacity = 64,
            )
        )

        val initial = pool.refresh()
        assertTrue(initial.addedSources.size >= 5, "Expected Fedora catalogs and metainfo files")
        assertTrue(pool.size > 2000, "Expected > 2000 Fedora components, got ${pool.size}")
        assertTrue(
            pool.diagnostics().none { it.severity == DiagnosticSeverity.ERROR },
            "Unexpected fatal XML errors across live Fedora metadata: ${pool.diagnostics().filter { it.severity == DiagnosticSeverity.ERROR }}"
        )

        // Incremental refresh should detect 0 modifications and finish almost instantly
        val second = pool.refresh()
        assertTrue(second.addedSources.isEmpty())
        assertTrue(second.modifiedSources.isEmpty())
        assertTrue(second.removedSources.isEmpty())
        assertEquals(initial.addedSources.size, second.unchangedSources.size)

        // Verify Konsole parsed from local KDE MetaInfo with zh-CN localization
        val konsole = pool.getComponent("org.kde.konsole.desktop")
        assertNotNull(konsole)
        assertEquals("Konsole 命令行终端", konsole.localizedName(zhPref))
        assertTrue(konsole.releases.isNotEmpty())

        // Verify 3-way merge (Fedora RPM catalog + Flatpak bundle catalog + local MetaInfo) on OBS Studio
        val obsMerged = pool.getComponent("com.obsproject.Studio")
        assertNotNull(obsMerged)
        assertTrue("obs-studio" in obsMerged.packageNames)
        assertTrue(obsMerged.bundles.any { it.id.contains("com.obsproject.Studio") })
        assertTrue(obsMerged.sources.size >= 2)

        // Verify Chromium (which has malformed XML comment before <?xml?>) parsed cleanly
        val chromium = pool.getComponent("chromium-browser.desktop")
        assertNotNull(chromium)
        assertEquals("Chromium Web Browser", chromium.name.defaultValue)

        // Verify search & category filtering work across real Fedora desktop apps
        val audioVideo = pool.query(
            AppStreamQuery(
                categories = setOf("AudioVideo"),
                types = setOf(ComponentType.DESKTOP_APPLICATION),
                locale = zhPref,
                limit = 20,
            )
        )
        assertTrue(audioVideo.totalMatches > 20)

        // Verify cached icon resolution on disk for OBS Studio
        val obs = pool.getComponent("com.obsproject.Studio")
        assertNotNull(obs)
        val icon = IconResolver.resolveBest(obs, preferredSizePx = 128)
        assertTrue(icon is ResolvedIcon.LocalFile && Files.isRegularFile(icon.path))
    }
}
