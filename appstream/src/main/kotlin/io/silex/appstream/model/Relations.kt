package io.silex.appstream.model

enum class BundleType(val specName: String) {
    FLATPAK("flatpak"),
    SNAP("snap"),
    LIMBA("limba"),
    APPIMAGE("appimage"),
    PACKAGE("package"),
    CABINET("cabinet"),
    TARBALL("tarball"),
    SYSUPDATE("sysupdate"),
    UNKNOWN("unknown");

    companion object {
        fun parse(raw: String?): BundleType = when (raw?.trim()?.lowercase()) {
            "flatpak" -> FLATPAK
            "snap" -> SNAP
            "limba" -> LIMBA
            "appimage" -> APPIMAGE
            "package" -> PACKAGE
            "cabinet" -> CABINET
            "tarball" -> TARBALL
            "sysupdate" -> SYSUPDATE
            else -> UNKNOWN
        }
    }
}

data class Bundle(
    val type: BundleType,
    val id: String,
    val runtime: String? = null,
    val sdk: String? = null,
    val rawType: String? = null,
)

enum class LaunchableType(val specName: String) {
    DESKTOP_ID("desktop-id"),
    SERVICE("service"),
    COCKPIT_MANIFEST("cockpit-manifest"),
    URL("url"),
    UNKNOWN("unknown");

    companion object {
        fun parse(raw: String?): LaunchableType = when (raw?.trim()?.lowercase()) {
            "desktop-id" -> DESKTOP_ID
            "service" -> SERVICE
            "cockpit-manifest" -> COCKPIT_MANIFEST
            "url" -> URL
            else -> UNKNOWN
        }
    }
}

data class Launchable(
    val type: LaunchableType,
    val value: String,
    val rawType: String? = null,
)

enum class SuggestionType(val specName: String) {
    UPSTREAM("upstream"),
    HEURISTIC("heuristic"),
    UNKNOWN("unknown");

    companion object {
        fun parse(raw: String?): SuggestionType = when (raw?.trim()?.lowercase()) {
            null, "", "upstream" -> UPSTREAM
            "heuristic" -> HEURISTIC
            else -> UNKNOWN
        }
    }
}

data class SuggestionGroup(
    val type: SuggestionType = SuggestionType.UPSTREAM,
    val componentIds: List<String> = emptyList(),
)

/**
 * Typed items inside `<provides>` per AppStream specification.
 */
sealed interface Provide {
    data class Binary(val name: String) : Provide
    data class Library(val name: String) : Provide
    data class MediaType(val mimeType: String) : Provide
    data class Font(val name: String) : Provide
    data class Modalias(val pattern: String) : Provide
    data class Firmware(val type: String?, val value: String) : Provide
    data class Python2(val module: String) : Provide
    data class Python3(val module: String) : Provide
    data class DBus(val type: String?, val busName: String) : Provide
    data class ComponentId(val id: String) : Provide
    data class Unknown(val kind: String, val value: String, val attributes: Map<String, String> = emptyMap()) : Provide
}

enum class RelationKind(val specName: String) {
    REQUIRES("requires"),
    RECOMMENDS("recommends"),
    SUPPORTS("supports"),
}

enum class VersionCompare(val specName: String) {
    EQ("eq"),
    NE("ne"),
    LT("lt"),
    GT("gt"),
    LE("le"),
    GE("ge"),
    UNKNOWN("unknown");

    companion object {
        fun parse(raw: String?): VersionCompare? = when (raw?.trim()?.lowercase()) {
            null, "" -> null
            "eq" -> EQ
            "ne" -> NE
            "lt" -> LT
            "gt" -> GT
            "le" -> LE
            "ge" -> GE
            else -> UNKNOWN
        }
    }
}

/**
 * Typed items inside `<requires>`, `<recommends>`, and `<supports>`.
 */
sealed interface RelationItem {
    data class ComponentId(
        val id: String,
        val version: String? = null,
        val compare: VersionCompare? = null,
    ) : RelationItem

    data class Modalias(val pattern: String) : RelationItem

    data class Kernel(
        val name: String,
        val version: String? = null,
        val compare: VersionCompare? = null,
    ) : RelationItem

    data class Memory(val mebibytes: Long) : RelationItem

    data class Firmware(
        val type: String?,
        val value: String,
        val version: String? = null,
        val compare: VersionCompare? = null,
    ) : RelationItem

    data class Control(val control: String) : RelationItem

    data class DisplayLength(
        val value: String,
        val side: String? = null,
        val compare: VersionCompare? = null,
    ) : RelationItem

    data class Internet(
        val connectivity: String,
        val bandwidthMbitps: Int? = null,
    ) : RelationItem

    data class Unknown(
        val tag: String,
        val value: String,
        val attributes: Map<String, String> = emptyMap(),
    ) : RelationItem
}

data class Relation(
    val kind: RelationKind,
    val item: RelationItem,
)
