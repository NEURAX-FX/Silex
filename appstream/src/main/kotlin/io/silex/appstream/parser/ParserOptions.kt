package io.silex.appstream.parser

import io.silex.appstream.locale.LocaleFilter

/**
 * Controls how deeply each `<component>` subtree is materialized during streaming XML parsing.
 */
enum class ParseMode {
    /** Parse every AppStream field including rich-text descriptions, screenshots, releases, relations, etc. */
    FULL,

    /**
     * Fast low-memory indexing mode: parses identifying, search, packaging, icon, category,
     * and relationship header fields while skipping heavy subtrees (`<description>`, `<screenshots>`,
     * `<releases>`, `<content_rating>`, `<agreements>`, `<custom>`) directly in the XML pull stream.
     */
    SUMMARY_ONLY,
}

/**
 * Configuration options for [AppStreamXmlParser].
 */
data class ParserOptions(
    /** Filter applied to `xml:lang` attributes during streaming parse to discard unused translations early. */
    val localeFilter: LocaleFilter = LocaleFilter.ALL,
    /** Controls full materialization vs fast low-memory summary indexing. */
    val parseMode: ParseMode = ParseMode.FULL,
    /**
     * When non-null, only components whose `<id>` (or normalized alias when matched by caller)
     * belongs to this set are fully materialized; all other `<component>` subtrees are skipped in O(1) memory.
     */
    val targetComponentIds: Set<String>? = null,
    /** When true, unknown direct child tags of `<component>` are retained in `Component.unknownElements`. */
    val captureUnknownElements: Boolean = false,
    /** Enables bounded per-parse string deduplication for repeated values (locales, categories, licenses). */
    val deduplicateStrings: Boolean = true,
) {
    companion object {
        val DEFAULT = ParserOptions()
    }
}
