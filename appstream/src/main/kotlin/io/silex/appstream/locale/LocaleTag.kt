package io.silex.appstream.locale

import java.util.Locale

/**
 * Normalized representation of a locale tag supporting both POSIX (`zh_CN.UTF-8@variant`, `ca@valencia`)
 * and BCP 47 (`zh-Hans-CN`, `ca-valencia`, `sr-Latn`) conventions used across AppStream XML catalogs
 * and MetaInfo files.
 */
data class LocaleTag(
    val language: String,
    val script: String? = null,
    val region: String? = null,
    val variant: String? = null,
) {
    /** Canonical tag form (`""` for default/C, otherwise `lang[-Script][-REGION][-variant]`). */
    val canonical: String = buildString {
        if (language.isEmpty()) return@buildString
        append(language)
        if (!script.isNullOrEmpty()) {
            append('-')
            append(script)
        }
        if (!region.isNullOrEmpty()) {
            append('-')
            append(region)
        }
        if (!variant.isNullOrEmpty()) {
            append('-')
            append(variant)
        }
    }

    val isDefault: Boolean get() = language.isEmpty()

    /**
     * Generates the ordered fallback chain for this locale tag, from most specific to least specific,
     * excluding the untranslated default `""` (handled at the preference list level).
     */
    fun fallbackChain(): List<String> {
        if (language.isEmpty()) return emptyList()
        val out = LinkedHashSet<String>(6)
        out.add(canonical)

        // Include script-region aliases (e.g., zh-CN <-> zh-Hans-CN / zh-Hans, zh-TW <-> zh-Hant-TW / zh-Hant)
        if (language == "zh") {
            val inferredScript = script ?: when (region) {
                "CN", "SG" -> "Hans"
                "TW", "HK", "MO" -> "Hant"
                else -> null
            }
            if (inferredScript != null && region != null) {
                out.add("zh-$inferredScript-$region")
                out.add("zh-$region")
                out.add("zh-$inferredScript")
            } else if (inferredScript != null) {
                out.add("zh-$inferredScript")
                when (inferredScript) {
                    "Hans" -> out.add("zh-CN")
                    "Hant" -> out.add("zh-TW")
                }
            }
        }

        // Drop variant first
        if (variant != null) {
            if (script != null && region != null) out.add("$language-$script-$region")
            if (region != null) out.add("$language-$region")
            if (script != null) out.add("$language-$script")
        }
        // Drop region next
        if (region != null && script != null) {
            out.add("$language-$script")
            out.add("$language-$region")
        }
        // Base language
        out.add(language)
        return out.toList()
    }

    override fun toString(): String = canonical

    companion object {
        val DEFAULT = LocaleTag("")

        /**
         * Parses a POSIX or BCP 47 locale tag into a normalized [LocaleTag].
         * `"C"`, `"POSIX"`, `""`, and whitespace normalize to [DEFAULT].
         */
        fun parse(raw: String?): LocaleTag {
            if (raw.isNullOrBlank()) return DEFAULT
            val trimmed = raw.trim()
            if (trimmed.equals("C", ignoreCase = true) || trimmed.equals("POSIX", ignoreCase = true)) {
                return DEFAULT
            }

            // Strip POSIX encoding suffix (e.g., .UTF-8) while preserving @variant
            var variantFromAt: String? = null
            val atIdx = trimmed.indexOf('@')
            val mainPart = if (atIdx >= 0) {
                variantFromAt = trimmed.substring(atIdx + 1).trim().ifEmpty { null }
                trimmed.substring(0, atIdx)
            } else {
                trimmed
            }

            val dotIdx = mainPart.indexOf('.')
            val cleanMain = if (dotIdx >= 0) mainPart.substring(0, dotIdx) else mainPart
            if (cleanMain.isEmpty() || cleanMain.equals("C", ignoreCase = true) || cleanMain.equals("POSIX", ignoreCase = true)) {
                return DEFAULT
            }

            val parts = cleanMain.split('-', '_').filter { it.isNotEmpty() }
            if (parts.isEmpty()) return DEFAULT

            val lang = parts[0].lowercase(Locale.ROOT)
            var script: String? = null
            var region: String? = null
            var variant: String? = null

            for (idx in 1 until parts.size) {
                val p = parts[idx]
                when {
                    script == null && p.length == 4 && p.all { it.isLetter() } -> {
                        script = p.substring(0, 1).uppercase(Locale.ROOT) + p.substring(1).lowercase(Locale.ROOT)
                    }
                    region == null && ((p.length == 2 && p.all { it.isLetter() }) || (p.length == 3 && p.all { it.isDigit() })) -> {
                        region = p.uppercase(Locale.ROOT)
                    }
                    variant == null -> {
                        variant = p.lowercase(Locale.ROOT)
                    }
                }
            }

            if (variantFromAt != null) {
                val lowerAt = variantFromAt.lowercase(Locale.ROOT)
                if (lowerAt == "latin" && script == null) {
                    script = "Latn"
                } else if (lowerAt == "cyrillic" && script == null) {
                    script = "Cyrl"
                } else if (variant == null) {
                    variant = lowerAt
                }
            }

            return LocaleTag(
                language = lang,
                script = script,
                region = region,
                variant = variant,
            )
        }

        fun normalize(raw: String?): String = parse(raw).canonical
    }
}

/**
 * Ordered list of preferred locales with AppStream fallback semantics.
 */
data class LocalePreference(
    val preferred: List<LocaleTag>,
    val fallbackToDefault: Boolean = true,
    val fallbackToEnglish: Boolean = true,
    val fallbackToAny: Boolean = true,
) {
    /** Precomputed ordered lookup keys for O(1) map probes during resolution. */
    val lookupChain: List<String> = buildList {
        val seen = HashSet<String>()
        for (tag in preferred) {
            for (candidate in tag.fallbackChain()) {
                if (seen.add(candidate)) add(candidate)
            }
        }
        if (fallbackToDefault && seen.add("")) add("")
        if (fallbackToEnglish) {
            if (seen.add("en-US")) add("en-US")
            if (seen.add("en")) add("en")
        }
    }

    /** Set of normalized keys that should be retained during streaming parse if filtering is active. */
    fun acceptedCanonicalTags(): Set<String> {
        val set = HashSet<String>(lookupChain.size + 4)
        set.addAll(lookupChain)
        set.add("")
        return set
    }

    companion object {
        val DEFAULT = LocalePreference(emptyList())

        fun of(vararg tags: String): LocalePreference =
            LocalePreference(tags.map { LocaleTag.parse(it) }.filterNot { it.isDefault })

        fun fromJvmLocale(locale: Locale = Locale.getDefault()): LocalePreference {
            val tag = locale.toLanguageTag()
            if (tag.isNullOrBlank() || tag == "und") return DEFAULT
            return of(tag)
        }

        /**
         * Reads standard POSIX environment variables (`LANGUAGE`, `LC_ALL`, `LC_MESSAGES`, `LANG`)
         * in freedesktop.org priority order.
         */
        fun fromEnvironment(env: Map<String, String> = System.getenv()): LocalePreference {
            val tags = mutableListOf<LocaleTag>()
            val languageEnv = env["LANGUAGE"]
            if (!languageEnv.isNullOrBlank()) {
                for (part in languageEnv.split(':')) {
                    val parsed = LocaleTag.parse(part)
                    if (!parsed.isDefault) tags.add(parsed)
                }
            }
            val primary = env["LC_ALL"]?.takeIf { it.isNotBlank() }
                ?: env["LC_MESSAGES"]?.takeIf { it.isNotBlank() }
                ?: env["LANG"]?.takeIf { it.isNotBlank() }
            if (primary != null) {
                val parsed = LocaleTag.parse(primary)
                if (!parsed.isDefault && parsed !in tags) tags.add(parsed)
            }
            return LocalePreference(tags)
        }
    }
}

/**
 * Parse-time filter allowing the streaming parser to discard unneeded translations immediately,
 * dramatically cutting heap usage on catalogs with 70+ languages.
 */
fun interface LocaleFilter {
    /** Returns true if an entry with the given [canonicalLocale] (`""` for default) should be retained. */
    fun accept(canonicalLocale: String): Boolean

    companion object {
        val ALL = LocaleFilter { true }
        val DEFAULT_ONLY = LocaleFilter { it.isEmpty() }

        fun forPreference(preference: LocalePreference): LocaleFilter {
            val accepted = preference.acceptedCanonicalTags()
            return LocaleFilter { locale ->
                locale.isEmpty() || locale in accepted
            }
        }
    }
}
