package io.silex.appstream.io

import io.airlift.compress.zstd.ZstdOutputStream
import io.silex.appstream.model.DiagnosticSeverity
import io.silex.appstream.parser.AppStreamXmlParser
import org.apache.commons.compress.compressors.bzip2.BZip2CompressorOutputStream
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.tukaani.xz.LZMA2Options
import org.tukaani.xz.XZOutputStream
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.Path
import java.util.zip.GZIPOutputStream
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class CompressionAndSanitizerTest {

    private val sampleXml = """
        <?xml version="1.0" encoding="UTF-8"?>
        <components origin="test-compressed" version="1.0">
          <component type="desktop-application">
            <id>org.example.CompressedApp</id>
            <name>Compressed App</name>
            <summary>Verifies streaming decompression</summary>
            <pkgname>compressed-app</pkgname>
          </component>
        </components>
    """.trimIndent().toByteArray(StandardCharsets.UTF_8)

    private val parser = AppStreamXmlParser()

    @Test
    fun `parses gzip, xz, bzip2, and zstd compressed catalogs including magic-byte detection`(@TempDir tmp: Path) {
        val formats: List<Pair<String, (ByteArray) -> ByteArray>> = listOf(
            "catalog.xml" to { it },
            "catalog.xml.gz" to { bytes ->
                ByteArrayOutputStream().also { out ->
                    GZIPOutputStream(out).use { it.write(bytes) }
                }.toByteArray()
            },
            "catalog.xml.xz" to { bytes ->
                ByteArrayOutputStream().also { out ->
                    XZOutputStream(out, LZMA2Options(1)).use { it.write(bytes) }
                }.toByteArray()
            },
            "catalog.xml.bz2" to { bytes ->
                ByteArrayOutputStream().also { out ->
                    BZip2CompressorOutputStream(out).use { it.write(bytes) }
                }.toByteArray()
            },
            "catalog.xml.zst" to { bytes ->
                ByteArrayOutputStream().also { out ->
                    ZstdOutputStream(out).use { it.write(bytes) }
                }.toByteArray()
            },
        )

        for ((name, compress) in formats) {
            val compressed = compress(sampleXml)
            val file = tmp.resolve(name)
            Files.write(file, compressed)

            val doc = parser.parseFile(file)
            assertEquals(1, doc.components.size, "Failed for $name")
            assertEquals("org.example.CompressedApp", doc.components[0].id)
            assertEquals("test-compressed", doc.metadata.origin)

            // Also verify magic-byte detection when filename has no compression suffix
            val disguised = tmp.resolve("disguised-$name.dat")
            Files.write(disguised, compressed)
            val docMagic = parser.parseFile(disguised)
            assertEquals(1, docMagic.components.size, "Failed magic detection for $name")
            assertEquals("org.example.CompressedApp", docMagic.components[0].id)
        }
    }

    @Test
    fun `repairs real Fedora chromium-browser appdata with comment before xml declaration`() {
        val stream = javaClass.getResourceAsStream("/fedora/chromium-browser.appdata.xml")!!
        val doc = parser.parseStream(stream, autoDecompress = false)

        assertEquals(1, doc.components.size)
        val chromium = doc.components[0]
        assertEquals("chromium-browser.desktop", chromium.id)
        assertEquals("Chromium Web Browser", chromium.name.defaultValue)
        assertTrue(doc.diagnostics.any { it.severity == DiagnosticSeverity.INFO && it.message.contains("Repaired misplaced XML declaration") })
    }

    @Test
    fun `handles empty zero-byte xml gracefully with warning diagnostic`() {
        val stream = javaClass.getResourceAsStream("/fedora/empty.xml")!!
        val doc = parser.parseStream(stream, autoDecompress = false)

        assertTrue(doc.components.isEmpty())
        assertTrue(doc.diagnostics.any { it.severity == DiagnosticSeverity.WARNING && it.message.contains("Empty XML") })
    }

    @Test
    fun `strips UTF-8 BOM and illegal C0 control characters while streaming`() {
        val bom = byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte())
        val xmlWithControl = "<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n" +
            "<component type=\"console-application\"><id>org.example.Bom</id><name>Bom\u0007App</name></component>"
        val payload = bom + xmlWithControl.toByteArray(StandardCharsets.UTF_8)

        val doc = parser.parseStream(ByteArrayInputStream(payload), autoDecompress = false)
        assertEquals(1, doc.components.size)
        assertEquals("org.example.Bom", doc.components[0].id)
        assertEquals("Bom App", doc.components[0].name.defaultValue)
    }
}
