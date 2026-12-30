package io.silex.appstream.model

/**
 * Software component types defined in the freedesktop.org AppStream 1.0 specification,
 * including legacy aliases (`desktop` -> [DESKTOP_APPLICATION], `webapp` -> [WEB_APPLICATION]).
 */
enum class ComponentType(val specName: String) {
    GENERIC("generic"),
    DESKTOP_APPLICATION("desktop-application"),
    CONSOLE_APPLICATION("console-application"),
    WEB_APPLICATION("web-application"),
    SERVICE("service"),
    ADDON("addon"),
    FONT("font"),
    CODEC("codec"),
    INPUT_METHOD("inputmethod"),
    FIRMWARE("firmware"),
    DRIVER("driver"),
    LOCALIZATION("localization"),
    REPOSITORY("repository"),
    OPERATING_SYSTEM("operating-system"),
    ICON_THEME("icon-theme"),
    RUNTIME("runtime"),
    SHELL_EXTENSION("shell-extension"),
    UNKNOWN("unknown");

    companion object {
        fun parse(raw: String?): ComponentType = when (raw?.trim()?.lowercase()) {
            null, "", "generic" -> GENERIC
            "desktop", "desktop-application", "desktop-app" -> DESKTOP_APPLICATION
            "console-application", "console" -> CONSOLE_APPLICATION
            "webapp", "web-application" -> WEB_APPLICATION
            "service" -> SERVICE
            "addon" -> ADDON
            "font" -> FONT
            "codec" -> CODEC
            "inputmethod", "input-method" -> INPUT_METHOD
            "firmware" -> FIRMWARE
            "driver" -> DRIVER
            "localization" -> LOCALIZATION
            "repository" -> REPOSITORY
            "operating-system" -> OPERATING_SYSTEM
            "icon-theme" -> ICON_THEME
            "runtime" -> RUNTIME
            "shell-extension" -> SHELL_EXTENSION
            else -> UNKNOWN
        }
    }
}

/**
 * Catalog `<component merge="...">` directive per AppStream Catalog XML specification.
 */
enum class MergeKind(val specName: String) {
    NONE("none"),
    REPLACE("replace"),
    APPEND("append"),
    REMOVE_COMPONENT("remove-component");

    companion object {
        fun parse(raw: String?): MergeKind = when (raw?.trim()?.lowercase()) {
            null, "", "none" -> NONE
            "replace" -> REPLACE
            "append" -> APPEND
            "remove-component" -> REMOVE_COMPONENT
            else -> NONE
        }
    }
}

/**
 * Input AppStream XML document flavor.
 */
enum class MetadataFormat {
    CATALOG,
    METAINFO,
}

/**
 * Scope where an AppStream metadata source was discovered.
 */
enum class MetadataScope {
    SYSTEM,
    USER,
    FLATPAK_SYSTEM,
    FLATPAK_USER,
    CUSTOM,
}
