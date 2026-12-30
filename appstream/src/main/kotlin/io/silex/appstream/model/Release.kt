package io.silex.appstream.model

import io.silex.appstream.locale.LocalizedMap
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset

enum class ReleaseType(val specName: String) {
    STABLE("stable"),
    DEVELOPMENT("development"),
    SNAPSHOT("snapshot"),
    UNKNOWN("unknown");

    companion object {
        fun parse(raw: String?): ReleaseType = when (raw?.trim()?.lowercase()) {
            null, "", "stable" -> STABLE
            "development" -> DEVELOPMENT
            "snapshot" -> SNAPSHOT
            else -> UNKNOWN
        }
    }
}

enum class ReleaseUrgency(val specName: String) {
    LOW("low"),
    MEDIUM("medium"),
    HIGH("high"),
    CRITICAL("critical"),
    UNKNOWN("unknown");

    companion object {
        fun parse(raw: String?): ReleaseUrgency = when (raw?.trim()?.lowercase()) {
            null, "" -> MEDIUM
            "low" -> LOW
            "medium" -> MEDIUM
            "high" -> HIGH
            "critical" -> CRITICAL
            else -> UNKNOWN
        }
    }
}

enum class ArtifactType(val specName: String) {
    SOURCE("source"),
    BINARY("binary"),
    UNKNOWN("unknown");

    companion object {
        fun parse(raw: String?): ArtifactType = when (raw?.trim()?.lowercase()) {
            "source" -> SOURCE
            "binary" -> BINARY
            else -> UNKNOWN
        }
    }
}

data class Checksum(
    val type: String,
    val value: String,
)

data class ArtifactSize(
    val type: String,
    val bytes: Long,
)

data class ReleaseArtifact(
    val type: ArtifactType,
    val platform: String? = null,
    val bundleType: String? = null,
    val locations: List<String> = emptyList(),
    val checksums: List<Checksum> = emptyList(),
    val sizes: List<ArtifactSize> = emptyList(),
    val filename: String? = null,
)

data class ReleaseIssue(
    val type: String,
    val id: String,
    val url: String? = null,
)

data class Release(
    val version: String,
    val type: ReleaseType = ReleaseType.STABLE,
    val date: String? = null,
    val dateEol: String? = null,
    val timestamp: Long? = null,
    val urgency: ReleaseUrgency = ReleaseUrgency.MEDIUM,
    val url: String? = null,
    val description: LocalizedMap<RichText> = LocalizedMap.empty(),
    val issues: List<ReleaseIssue> = emptyList(),
    val artifacts: List<ReleaseArtifact> = emptyList(),
    val tags: List<Tag> = emptyList(),
) {
    /** Best-effort UTC epoch seconds derived from [timestamp] or ISO-8601 [date]. */
    fun resolvedEpochSeconds(): Long? {
        if (timestamp != null) return timestamp
        val d = date?.trim().orEmpty()
        if (d.isEmpty()) return null
        return runCatching { Instant.parse(d).epochSecond }
            .recoverCatching { LocalDate.parse(d.take(10)).atStartOfDay(ZoneOffset.UTC).toEpochSecond() }
            .getOrNull()
    }
}
