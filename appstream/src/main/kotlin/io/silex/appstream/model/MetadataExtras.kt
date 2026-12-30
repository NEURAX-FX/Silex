package io.silex.appstream.model

import io.silex.appstream.locale.LocalizedMap
import java.nio.file.Path

data class Developer(
    val id: String? = null,
    val name: LocalizedMap<String> = LocalizedMap.empty(),
) {
    val isEmpty: Boolean get() = id.isNullOrBlank() && name.isEmpty
}

enum class UrlType(val specName: String) {
    HOMEPAGE("homepage"),
    BUGTRACKER("bugtracker"),
    FAQ("faq"),
    HELP("help"),
    DONATION("donation"),
    TRANSLATE("translate"),
    CONTACT("contact"),
    VCS_BROWSER("vcs-browser"),
    CONTRIBUTE("contribute"),
    UNKNOWN("unknown");

    companion object {
        fun parse(raw: String?): UrlType = when (raw?.trim()?.lowercase()) {
            "homepage" -> HOMEPAGE
            "bugtracker" -> BUGTRACKER
            "faq" -> FAQ
            "help" -> HELP
            "donation" -> DONATION
            "translate" -> TRANSLATE
            "contact" -> CONTACT
            "vcs-browser" -> VCS_BROWSER
            "contribute" -> CONTRIBUTE
            else -> UNKNOWN
        }
    }
}

data class ComponentUrl(
    val type: UrlType,
    val url: String,
    val rawType: String? = null,
)

enum class RatingIntensity(val specName: String) {
    NONE("none"),
    MILD("mild"),
    MODERATE("moderate"),
    INTENSE("intense"),
    UNKNOWN("unknown");

    companion object {
        fun parse(raw: String?): RatingIntensity = when (raw?.trim()?.lowercase()) {
            "none" -> NONE
            "mild" -> MILD
            "moderate" -> MODERATE
            "intense" -> INTENSE
            else -> UNKNOWN
        }
    }
}

data class ContentRating(
    val type: String,
    val attributes: Map<String, RatingIntensity> = emptyMap(),
)

enum class TranslationType(val specName: String) {
    GETTEXT("gettext"),
    QT("qt"),
    UNKNOWN("unknown");

    companion object {
        fun parse(raw: String?): TranslationType = when (raw?.trim()?.lowercase()) {
            "gettext" -> GETTEXT
            "qt" -> QT
            else -> UNKNOWN
        }
    }
}

data class Translation(
    val type: TranslationType,
    val id: String,
    val sourceLocale: String? = null,
    val rawType: String? = null,
)

data class LanguageStatus(
    val locale: String,
    val percentage: Int? = null,
)

enum class BrandColorType(val specName: String) {
    PRIMARY("primary"),
    UNKNOWN("unknown");

    companion object {
        fun parse(raw: String?): BrandColorType = when (raw?.trim()?.lowercase()) {
            "primary" -> PRIMARY
            else -> UNKNOWN
        }
    }
}

enum class SchemePreference(val specName: String) {
    LIGHT("light"),
    DARK("dark"),
    ANY("any");

    companion object {
        fun parse(raw: String?): SchemePreference = when (raw?.trim()?.lowercase()) {
            "light" -> LIGHT
            "dark" -> DARK
            else -> ANY
        }
    }
}

data class BrandColor(
    val type: BrandColorType,
    val value: String,
    val schemePreference: SchemePreference = SchemePreference.ANY,
    val rawType: String? = null,
)

data class Branding(
    val colors: List<BrandColor> = emptyList(),
)

data class Tag(
    val namespace: String,
    val value: String,
)

data class AgreementSection(
    val id: String,
    val name: LocalizedMap<String> = LocalizedMap.empty(),
    val description: LocalizedMap<RichText> = LocalizedMap.empty(),
)

data class Agreement(
    val type: String,
    val versionId: String? = null,
    val sections: List<AgreementSection> = emptyList(),
)

data class UnknownElement(
    val name: String,
    val attributes: Map<String, String> = emptyMap(),
    val text: String? = null,
)

enum class DiagnosticSeverity {
    INFO,
    WARNING,
    ERROR,
}

data class ParseDiagnostic(
    val severity: DiagnosticSeverity,
    val source: String,
    val message: String,
    val line: Int? = null,
    val column: Int? = null,
    val componentId: String? = null,
)

data class SourceMetadata(
    val sourcePath: Path? = null,
    val sourceLabel: String = "<stream>",
    val format: MetadataFormat = MetadataFormat.CATALOG,
    val scope: MetadataScope = MetadataScope.CUSTOM,
    val origin: String? = null,
    val catalogVersion: String? = null,
    val catalogPriority: Int = 0,
    val architecture: String? = null,
    val iconRootDirs: List<Path> = emptyList(),
)
