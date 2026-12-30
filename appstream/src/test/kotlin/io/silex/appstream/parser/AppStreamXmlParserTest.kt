package io.silex.appstream.parser

import io.silex.appstream.locale.LocaleFilter
import io.silex.appstream.locale.LocalePreference
import io.silex.appstream.model.*
import org.junit.jupiter.api.Test
import java.io.ByteArrayInputStream
import java.nio.charset.StandardCharsets
import kotlin.test.*

class AppStreamXmlParserTest {

    private val parser = AppStreamXmlParser()

    @Test
    fun `parses real Fedora catalog sample covering all 11 component types and Cyrillic p quirk`() {
        val doc = parser.parseStream(
            javaClass.getResourceAsStream("/fedora/fedora-catalog-sample.xml.gz")!!,
            filenameHint = "fedora-catalog-sample.xml.gz",
        )

        assertEquals("fedora", doc.metadata.origin)
        assertEquals("0.8", doc.metadata.catalogVersion)
        assertEquals(MetadataFormat.CATALOG, doc.metadata.format)
        assertEquals(18, doc.components.size)
        assertTrue(doc.diagnostics.none { it.severity == DiagnosticSeverity.ERROR })

        val types = doc.components.map { it.type }.toSet()
        assertTrue(ComponentType.DESKTOP_APPLICATION in types)
        assertTrue(ComponentType.FONT in types)
        assertTrue(ComponentType.ADDON in types)
        assertTrue(ComponentType.CODEC in types)
        assertTrue(ComponentType.INPUT_METHOD in types)
        assertTrue(ComponentType.SHELL_EXTENSION in types)
        assertTrue(ComponentType.LOCALIZATION in types)
        assertTrue(ComponentType.CONSOLE_APPLICATION in types)
        assertTrue(ComponentType.DRIVER in types)
        assertTrue(ComponentType.WEB_APPLICATION in types)
        assertTrue(ComponentType.GENERIC in types)

        val obs = doc.components.first { it.id == "com.obsproject.Studio" }
        assertEquals("OBS Studio", obs.name.defaultValue)
        assertEquals(listOf("obs-studio"), obs.packageNames)
        assertTrue(obs.icons.any { it.type == IconType.CACHED && it.value == "com.obsproject.Studio.png" })
        assertTrue(obs.categories.contains("AudioVideo"))
        assertNotNull(obs.localizedSummary(LocalePreference.of("de-DE")))
        assertNotNull(obs.url(UrlType.HOMEPAGE))
    }

    @Test
    fun `parses real Fedora Flatpak catalog with flatpak bundles, runtime, and sdk`() {
        val doc = parser.parseStream(
            javaClass.getResourceAsStream("/fedora/flatpak-sample.xml.gz")!!,
            filenameHint = "flatpak-sample.xml.gz",
        )

        assertEquals("flatpak", doc.metadata.origin)
        assertEquals(8, doc.components.size)
        val desktopWithBundle = doc.components.first { it.bundles.isNotEmpty() }
        val bundle = desktopWithBundle.bundles.first()
        assertEquals(BundleType.FLATPAK, bundle.type)
        assertTrue(bundle.id.isNotBlank())
        assertTrue(doc.components.any { it.type == ComponentType.RUNTIME })
    }

    @Test
    fun `parses real Fedora KDE Konsole MetaInfo XML with inline localized descriptions, screenshots, and releases`() {
        val doc = parser.parseStream(
            javaClass.getResourceAsStream("/fedora/org.kde.konsole.appdata.xml")!!,
            autoDecompress = false,
        )

        assertEquals(MetadataFormat.METAINFO, doc.metadata.format)
        assertEquals(1, doc.components.size)
        val konsole = doc.components[0]
        assertEquals("org.kde.konsole.desktop", konsole.id)
        assertEquals(ComponentType.DESKTOP_APPLICATION, konsole.type)
        assertEquals("Konsole", konsole.name.defaultValue)
        assertEquals("Konsole 命令行终端", konsole.localizedName(LocalePreference.of("zh_CN")))
        assertEquals("GPL-2.0+", konsole.projectLicense)
        assertEquals("CC0-1.0", konsole.metadataLicense)

        // MetaInfo-style per-<p xml:lang="..."> description localization
        val defaultDesc = konsole.localizedDescription(LocalePreference.DEFAULT)
        val zhDesc = konsole.localizedDescription(LocalePreference.of("zh-CN"))
        assertNotNull(defaultDesc)
        assertNotNull(zhDesc)
        assertFalse(defaultDesc.blocks.isEmpty())
        assertNotEquals(defaultDesc.toPlainText(), zhDesc.toPlainText())
        assertTrue(defaultDesc.blocks.any { it is RichTextBlock.UnorderedList })

        assertTrue(konsole.screenshots.isNotEmpty())
        assertTrue(konsole.releases.isNotEmpty())
        assertNotNull(konsole.latestRelease()?.version)
    }

    @Test
    fun `parses real Fedora namespaced MetaInfo XML (xmlns freedesktop metainfo)`() {
        val doc = parser.parseStream(
            javaClass.getResourceAsStream("/fedora/namespaced.metainfo.xml")!!,
            autoDecompress = false,
        )

        assertEquals(1, doc.components.size)
        val comp = doc.components[0]
        assertTrue(comp.id.isNotBlank())
        assertNotNull(comp.name.defaultValue)
        assertTrue(doc.diagnostics.none { it.severity == DiagnosticSeverity.ERROR })
    }

    @Test
    fun `parses full AppStream 1_0 rich text, releases, artifacts, relations, branding, agreements, and unknown tags`() {
        val xml = """
            <?xml version="1.0" encoding="UTF-8"?>
            <component type="desktop-application" date_eol="2030-01-01">
              <id>org.silex.FullSpecApp</id>
              <metadata_license>FSFAP</metadata_license>
              <project_license>Apache-2.0</project_license>
              <name>Silex App</name>
              <name xml:lang="zh_CN">Silex 应用</name>
              <summary>Full spec test</summary>
              <developer id="org.silex">
                <name>Silex Team</name>
                <name xml:lang="zh-CN">Silex 团队</name>
              </developer>
              <description>
                <p>Run <code>silex --help</code> for <em>fast</em> parsing and see <a href="https://example.org">docs</a>.</p>
                <p xml:lang="zh-CN">运行 <code>silex</code> 查看帮助。</p>
                <ol>
                  <li>First item</li>
                  <li xml:lang="zh-CN">第一项</li>
                </ol>
              </description>
              <branding>
                <color type="primary" scheme_preference="light">#aabbcc</color>
                <color type="primary" scheme_preference="dark">#112233</color>
              </branding>
              <launchable type="desktop-id">org.silex.FullSpecApp.desktop</launchable>
              <provides>
                <binary>silex</binary>
                <library>libsilex.so.1</library>
                <mediatype>application/x-silex</mediatype>
                <dbus type="user">org.silex.Daemon</dbus>
                <python3>silex_py</python3>
                <firmware type="flashed">guid-1234</firmware>
              </provides>
              <requires>
                <id version="1.0" compare="ge">org.freedesktop.Platform</id>
                <memory>2048</memory>
                <kernel version="6.1" compare="ge">Linux</kernel>
              </requires>
              <recommends>
                <control>keyboard</control>
                <display_length compare="ge" side="shortest">768</display_length>
                <internet bandwidth_mbitps="10">first-run</internet>
              </recommends>
              <supports>
                <control>touch</control>
              </supports>
              <replaces>
                <id>org.silex.LegacyApp</id>
              </replaces>
              <suggests type="upstream">
                <id>org.silex.Companion</id>
              </suggests>
              <content_rating type="oars-1.1">
                <content_attribute id="social-chat">mild</content_attribute>
              </content_rating>
              <translation type="gettext" source_locale="en_US">silex-app</translation>
              <languages>
                <lang percentage="95">zh_CN</lang>
              </languages>
              <tags>
                <tag namespace="lvfs">vendor-2026</tag>
              </tags>
              <agreements>
                <agreement type="privacy" version_id="1.0">
                  <agreement_section id="telemetry">
                    <name>Telemetry</name>
                    <description><p>None collected.</p></description>
                  </agreement_section>
                </agreement>
              </agreements>
              <releases>
                <release version="2.0.0" type="stable" date="2026-06-01" urgency="high">
                  <url>https://example.org/releases/2.0.0</url>
                  <description><p>Major release.</p></description>
                  <issues>
                    <issue type="cve" url="https://cve.example/CVE-2026-0001">CVE-2026-0001</issue>
                  </issues>
                  <artifacts>
                    <artifact type="binary" platform="aarch64-linux-gnu" bundle="tarball">
                      <location>https://example.org/silex-2.0.0.tar.xz</location>
                      <checksum type="sha256">deadbeef</checksum>
                      <size type="download">102400</size>
                      <filename>silex-2.0.0.tar.xz</filename>
                    </artifact>
                  </artifacts>
                </release>
              </releases>
              <screenshots>
                <screenshot type="default" environment="plasma:dark">
                  <caption>Main view</caption>
                  <image type="source" width="1920" height="1080" scale="2">https://example.org/main.png</image>
                  <video container="matroska" codec="av1" width="1280" height="720">https://example.org/demo.mkv</video>
                </screenshot>
              </screenshots>
              <custom>
                <value key="X-Silex::Tier">gold</value>
              </custom>
              <x_future_field foo="bar">future-data</x_future_field>
            </component>
        """.trimIndent()

        val doc = parser.parseStream(
            ByteArrayInputStream(xml.toByteArray(StandardCharsets.UTF_8)),
            options = ParserOptions(captureUnknownElements = true),
            autoDecompress = false,
        )

        assertEquals(1, doc.components.size)
        val c = doc.components[0]
        assertEquals("org.silex.FullSpecApp", c.id)
        assertEquals("2030-01-01", c.dateEol)
        assertEquals("org.silex", c.developer.id)
        assertEquals("Silex 团队", c.localizedDeveloperName(LocalePreference.of("zh-CN")))

        // Rich text AST & Markdown rendering
        val descEn = c.localizedDescription(LocalePreference.DEFAULT)!!
        assertEquals(2, descEn.blocks.size)
        assertEquals(
            "Run `silex --help` for *fast* parsing and see [docs](https://example.org).\n\n1. First item",
            descEn.toMarkdown()
        )
        val descZh = c.localizedDescription(LocalePreference.of("zh-CN"))!!
        assertEquals("运行 silex 查看帮助。\n\n1. 第一项", descZh.toPlainText())

        // Branding
        assertEquals(2, c.branding?.colors?.size)
        assertEquals(SchemePreference.DARK, c.branding?.colors?.get(1)?.schemePreference)

        // Provides & Relations
        assertEquals(listOf("silex"), c.providedBinaries())
        assertEquals(listOf("application/x-silex"), c.providedMediaTypes())
        assertTrue(c.provides.any { it is Provide.DBus && it.busName == "org.silex.Daemon" })
        assertTrue(c.requires().any { it is RelationItem.Memory && it.mebibytes == 2048L })
        assertTrue(c.recommends().any { it is RelationItem.Internet && it.bandwidthMbitps == 10 })
        assertTrue(c.supports().any { it is RelationItem.Control && it.control == "touch" })
        assertEquals(listOf("org.silex.LegacyApp"), c.replaces)
        assertEquals(listOf("org.silex.Companion"), c.suggests.first().componentIds)

        // Content rating, translations, languages, tags, agreements, custom, unknown
        assertEquals(RatingIntensity.MILD, c.contentRatings.first().attributes["social-chat"])
        assertEquals("silex-app", c.translations.first().id)
        assertEquals(95, c.languages.first().percentage)
        assertEquals(Tag("lvfs", "vendor-2026"), c.tags.first())
        assertEquals("telemetry", c.agreements.first().sections.first().id)
        assertEquals("gold", c.custom["X-Silex::Tier"])
        assertEquals(1, c.unknownElements.size)
        assertEquals("x_future_field", c.unknownElements[0].name)
        assertEquals("bar", c.unknownElements[0].attributes["foo"])

        // Releases & artifacts
        val rel = c.releases.single()
        assertEquals("2.0.0", rel.version)
        assertEquals(ReleaseUrgency.HIGH, rel.urgency)
        assertEquals("CVE-2026-0001", rel.issues.single().id)
        assertEquals("deadbeef", rel.artifacts.single().checksums.single().value)
        assertEquals(102400L, rel.artifacts.single().sizes.single().bytes)

        // Screenshots (images + video)
        val shot = c.screenshots.single()
        assertTrue(shot.isDefault)
        assertEquals("plasma:dark", shot.environment)
        assertEquals(2, shot.images.single().scale)
        assertEquals("av1", shot.videos.single().codec)
    }

    @Test
    fun `handles legacy application root, missing id, invalid numbers, and parse-time locale filtering`() {
        val xml = """
            <?xml version="1.0" encoding="UTF-8"?>
            <components origin="quirky">
              <component type="desktop" priority="not-a-number">
                <!-- missing id should emit warning and be skipped -->
                <name>Nameless</name>
              </component>
              <application>
                <id type="desktop">legacy.app.desktop</id>
                <licence>MIT</licence>
                <updatecontact>dev@example.org</updatecontact>
                <name>Legacy</name>
                <name xml:lang="zh_CN">旧版</name>
                <name xml:lang="fr">Ancien</name>
                <mimetypes><mimetype>text/plain</mimetype></mimetypes>
                <screenshots><screenshot width="800" height="600">https://example.org/legacy.png</screenshot></screenshots>
                <releases><release version="1.0" timestamp="bad-ts"/></releases>
              </application>
            </components>
        """.trimIndent()

        val doc = parser.parseStream(
            ByteArrayInputStream(xml.toByteArray(StandardCharsets.UTF_8)),
            options = ParserOptions(localeFilter = LocaleFilter.forPreference(LocalePreference.of("zh-CN"))),
            autoDecompress = false,
        )

        assertEquals(1, doc.components.size)
        val c = doc.components[0]
        assertEquals("legacy.app.desktop", c.id)
        assertEquals(ComponentType.DESKTOP_APPLICATION, c.type)
        assertEquals("MIT", c.projectLicense)
        assertEquals("dev@example.org", c.updateContact)
        assertEquals(listOf("text/plain"), c.providedMediaTypes())
        assertEquals("https://example.org/legacy.png", c.screenshots.single().images.single().url)
        assertEquals("旧版", c.name["zh-CN"])
        // French was discarded at parse time by LocaleFilter!
        assertNull(c.name["fr"])
        assertTrue(doc.diagnostics.size >= 3) // invalid priority, missing id, invalid timestamp
    }

    @Test
    fun `SUMMARY_ONLY and targetComponentIds skip heavy subtrees and non-matching components`() {
        val summaryDoc = parser.parseStream(
            javaClass.getResourceAsStream("/fedora/fedora-catalog-sample.xml.gz")!!,
            options = ParserOptions(parseMode = ParseMode.SUMMARY_ONLY),
            filenameHint = "fedora-catalog-sample.xml.gz",
        )
        assertEquals(18, summaryDoc.components.size)
        assertTrue(summaryDoc.components.all { it.description.isEmpty && it.screenshots.isEmpty() && it.releases.isEmpty() })

        val targetedDoc = parser.parseStream(
            javaClass.getResourceAsStream("/fedora/fedora-catalog-sample.xml.gz")!!,
            options = ParserOptions(
                parseMode = ParseMode.FULL,
                targetComponentIds = setOf("com.obsproject.Studio"),
            ),
            filenameHint = "fedora-catalog-sample.xml.gz",
        )
        assertEquals(1, targetedDoc.components.size)
        val obs = targetedDoc.components.single()
        assertEquals("com.obsproject.Studio", obs.id)
        assertFalse(obs.description.isEmpty)
    }
}
