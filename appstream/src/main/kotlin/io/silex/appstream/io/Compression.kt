package io.silex.appstream.io

import io.airlift.compress.zstd.ZstdInputStream
import org.apache.commons.compress.compressors.bzip2.BZip2CompressorInputStream
import org.tukaani.xz.XZInputStream
import java.io.BufferedInputStream
import java.io.InputStream
import java.io.PushbackInputStream
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.ConcurrentHashMap
import java.util.zip.GZIPInputStream

enum class CompressionFormat {
    NONE,
    GZIP,
    XZ,
    BZIP2,
    ZSTD,
}

fun interface StreamDecompressor {
    fun wrap(input: InputStream): InputStream
}

/**
 * Registry of pure-Java stream decompressors (zero JNI, GraalVM Native Image compatible).
 * Supports automatic detection via magic bytes with filename extension fallback.
 */
class DecompressorRegistry(
    defaults: Map<CompressionFormat, StreamDecompressor> = defaultDecompressors(),
) {
    private val codecs = ConcurrentHashMap<CompressionFormat, StreamDecompressor>(defaults)

    fun register(format: CompressionFormat, decompressor: StreamDecompressor) {
        codecs[format] = decompressor
    }

    fun open(path: Path, bufferSize: Int = DEFAULT_BUFFER_SIZE): InputStream {
        val raw = BufferedInputStream(Files.newInputStream(path), bufferSize)
        return try {
            open(raw, path.fileName?.toString(), bufferSize)
        } catch (t: Throwable) {
            runCatching { raw.close() }
            throw t
        }
    }

    fun open(
        input: InputStream,
        filenameHint: String? = null,
        bufferSize: Int = DEFAULT_BUFFER_SIZE,
    ): InputStream {
        val pb = PushbackInputStream(input, MAGIC_PROBE_BYTES)
        val header = ByteArray(MAGIC_PROBE_BYTES)
        val read = readFullyUpTo(pb, header)
        if (read > 0) {
            pb.unread(header, 0, read)
        }

        val detected = detectByMagic(header, read)
            ?: detectByFilename(filenameHint)
            ?: CompressionFormat.NONE

        if (detected == CompressionFormat.NONE) {
            return pb
        }
        val decompressor = codecs[detected]
            ?: throw UnsupportedOperationException("No decompressor registered for format $detected")
        return BufferedInputStream(decompressor.wrap(pb), bufferSize)
    }

    companion object {
        const val DEFAULT_BUFFER_SIZE: Int = 32 * 1024
        private const val MAGIC_PROBE_BYTES: Int = 6

        val DEFAULT = DecompressorRegistry()

        fun defaultDecompressors(): Map<CompressionFormat, StreamDecompressor> = mapOf(
            CompressionFormat.GZIP to StreamDecompressor { GZIPInputStream(it, DEFAULT_BUFFER_SIZE) },
            CompressionFormat.XZ to StreamDecompressor { XZInputStream(it) },
            CompressionFormat.BZIP2 to StreamDecompressor { BZip2CompressorInputStream(it, true) },
            CompressionFormat.ZSTD to StreamDecompressor { ZstdInputStream(it) },
        )

        fun detectByMagic(header: ByteArray, length: Int): CompressionFormat? {
            if (length >= 2 &&
                (header[0].toInt() and 0xFF) == 0x1F &&
                (header[1].toInt() and 0xFF) == 0x8B
            ) {
                return CompressionFormat.GZIP
            }
            if (length >= 6 &&
                (header[0].toInt() and 0xFF) == 0xFD &&
                header[1] == 0x37.toByte() &&
                header[2] == 0x7A.toByte() &&
                header[3] == 0x58.toByte() &&
                header[4] == 0x5A.toByte() &&
                header[5] == 0x00.toByte()
            ) {
                return CompressionFormat.XZ
            }
            if (length >= 3 &&
                header[0] == 'B'.code.toByte() &&
                header[1] == 'Z'.code.toByte() &&
                header[2] == 'h'.code.toByte()
            ) {
                return CompressionFormat.BZIP2
            }
            if (length >= 4 &&
                (header[0].toInt() and 0xFF) == 0x28 &&
                (header[1].toInt() and 0xFF) == 0xB5 &&
                (header[2].toInt() and 0xFF) == 0x2F &&
                (header[3].toInt() and 0xFF) == 0xFD
            ) {
                return CompressionFormat.ZSTD
            }
            return null
        }

        fun detectByFilename(filename: String?): CompressionFormat? {
            val lower = filename?.lowercase() ?: return null
            return when {
                lower.endsWith(".gz") || lower.endsWith(".gzip") -> CompressionFormat.GZIP
                lower.endsWith(".xz") -> CompressionFormat.XZ
                lower.endsWith(".bz2") || lower.endsWith(".bzip2") -> CompressionFormat.BZIP2
                lower.endsWith(".zst") || lower.endsWith(".zstd") -> CompressionFormat.ZSTD
                else -> null
            }
        }

        private fun readFullyUpTo(input: InputStream, buf: ByteArray): Int {
            var total = 0
            while (total < buf.size) {
                val n = input.read(buf, total, buf.size - total)
                if (n <= 0) break
                total += n
            }
            return total
        }
    }
}
