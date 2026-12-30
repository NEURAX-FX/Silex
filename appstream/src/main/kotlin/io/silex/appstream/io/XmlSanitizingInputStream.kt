package io.silex.appstream.io

import java.io.FilterInputStream
import java.io.InputStream
import java.nio.charset.StandardCharsets

/**
 * Streaming XML prolog & control-character sanitizer that fixes common real-world defects
 * found in distribution AppStream/MetaInfo XML files without buffering the full document:
 *
 * 1. Strips UTF-8 BOM (`EF BB BF`).
 * 2. Detects leading whitespace or XML comments before `<?xml ...?>` (e.g., Fedora's
 *    `chromium-browser.appdata.xml`, which has a copyright comment on line 1 before the XML
 *    declaration on line 2) and relocates `<?xml ...?>` to byte 0.
 * 3. Replaces illegal XML 1.0 C0 control bytes (`0x00..0x08`, `0x0B`, `0x0C`, `0x0E..0x1F`)
 *    with spaces so streaming StAX does not abort mid-catalog.
 */
class XmlSanitizingInputStream(
    delegate: InputStream,
) : FilterInputStream(delegate) {
    private var prefix: ByteArray? = null
    private var prefixPos: Int = 0
    private var initialized: Boolean = false

    /** True if the underlying stream contained zero non-whitespace bytes (e.g., 0-byte catalog file). */
    var isEmptyDocument: Boolean = false
        private set

    /** True if the XML prolog had to be repaired (e.g., comment before `<?xml ...?>`). */
    var prologRepaired: Boolean = false
        private set

    fun ensureInitialized() {
        if (initialized) return
        initialized = true
        val buf = ByteArray(PROLOG_PROBE_SIZE)
        var len = 0
        while (len < buf.size) {
            val n = `in`.read(buf, len, buf.size - len)
            if (n < 0) break
            len += n
        }
        if (len == 0) {
            isEmptyDocument = true
            prefix = ByteArray(0)
            return
        }

        // Strip UTF-8 BOM if present
        var start = 0
        if (len >= 3 &&
            (buf[0].toInt() and 0xFF) == 0xEF &&
            (buf[1].toInt() and 0xFF) == 0xBB &&
            (buf[2].toInt() and 0xFF) == 0xBF
        ) {
            start = 3
        }

        sanitizeControlBytes(buf, start, len)

        // Check if the entire probe (and if short, entire file) is whitespace
        var firstNonWs = start
        while (firstNonWs < len && isAsciiWhitespace(buf[firstNonWs])) {
            firstNonWs++
        }
        if (firstNonWs == len && len < buf.size) {
            isEmptyDocument = true
            prefix = ByteArray(0)
            return
        }

        val probeBytes = buf.copyOfRange(start, len)
        val fixed = repairMisplacedXmlDeclaration(probeBytes)
        prefix = fixed
        prefixPos = 0
    }

    override fun read(): Int {
        ensureInitialized()
        val p = prefix
        if (p != null && prefixPos < p.size) {
            return p[prefixPos++].toInt() and 0xFF
        }
        val b = `in`.read()
        if (b < 0) return -1
        return sanitizeSingleByte(b)
    }

    override fun read(b: ByteArray, off: Int, len: Int): Int {
        if (len == 0) return 0
        ensureInitialized()
        val p = prefix
        if (p != null && prefixPos < p.size) {
            val count = minOf(len, p.size - prefixPos)
            System.arraycopy(p, prefixPos, b, off, count)
            prefixPos += count
            if (prefixPos >= p.size) {
                prefix = null
            }
            return count
        }
        val n = `in`.read(b, off, len)
        if (n > 0) {
            sanitizeControlBytes(b, off, off + n)
        }
        return n
    }

    private fun repairMisplacedXmlDeclaration(bytes: ByteArray): ByteArray {
        val text = String(bytes, StandardCharsets.ISO_8859_1)
        // Scan past leading whitespace and XML comments to see if <?xml ...?> appears after them
        var idx = 0
        val n = text.length
        var sawLeadingJunk = false
        while (idx < n) {
            when {
                text[idx].isWhitespace() -> {
                    sawLeadingJunk = true
                    idx++
                }
                text.startsWith("<!--", idx) -> {
                    sawLeadingJunk = true
                    val end = text.indexOf("-->", idx + 4)
                    if (end < 0) return bytes
                    idx = end + 3
                }
                else -> break
            }
        }
        if (!sawLeadingJunk || !text.startsWith("<?xml", idx)) {
            return bytes
        }
        val declEnd = text.indexOf("?>", idx + 5)
        if (declEnd < 0) return bytes
        val declSliceEnd = declEnd + 2

        // Move <?xml ...?> to the very front, followed by the leading comments/whitespace and rest
        prologRepaired = true
        val out = ByteArray(bytes.size)
        val declLen = declSliceEnd - idx
        System.arraycopy(bytes, idx, out, 0, declLen)
        System.arraycopy(bytes, 0, out, declLen, idx)
        System.arraycopy(bytes, declSliceEnd, out, declLen + idx, bytes.size - declSliceEnd)
        return out
    }

    companion object {
        private const val PROLOG_PROBE_SIZE = 8192

        private fun isAsciiWhitespace(b: Byte): Boolean =
            b == ' '.code.toByte() || b == '\n'.code.toByte() || b == '\r'.code.toByte() || b == '\t'.code.toByte()

        private fun sanitizeSingleByte(v: Int): Int =
            if (v < 0x20 && v != 0x09 && v != 0x0A && v != 0x0D) 0x20 else v

        private fun sanitizeControlBytes(buf: ByteArray, from: Int, to: Int) {
            for (i in from until to) {
                val v = buf[i].toInt() and 0xFF
                if (v < 0x20 && v != 0x09 && v != 0x0A && v != 0x0D) {
                    buf[i] = 0x20
                }
            }
        }
    }
}
