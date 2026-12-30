package io.silex.appstream.locale

/**
 * Compact immutable container of localized values keyed by canonical locale tag
 * (`""` denotes the untranslated default `C` locale).
 */
class LocalizedMap<T> private constructor(
    private val entries: Map<String, T>,
) {
    val isEmpty: Boolean get() = entries.isEmpty()
    val size: Int get() = entries.size
    val locales: Set<String> get() = entries.keys

    /** Returns the untranslated default (`""`) value, if present. */
    val defaultValue: T? get() = entries[""]

    /** Direct lookup by raw or canonical locale tag. */
    operator fun get(locale: String?): T? {
        if (entries.isEmpty()) return null
        if (locale.isNullOrEmpty()) return entries[""]
        return entries[locale] ?: entries[LocaleTag.normalize(locale)]
    }

    /**
     * Resolves the best matching value according to [preference] fallback chain.
     */
    fun resolve(preference: LocalePreference = LocalePreference.DEFAULT): T? {
        if (entries.isEmpty()) return null
        if (entries.size == 1) {
            val onlyKey = entries.keys.first()
            if (onlyKey.isEmpty() || preference.fallbackToAny || onlyKey in preference.lookupChain) {
                return entries.values.first()
            }
        }
        for (candidate in preference.lookupChain) {
            entries[candidate]?.let { return it }
        }
        return if (preference.fallbackToAny) entries.values.firstOrNull() else null
    }

    fun resolve(vararg locales: String): T? = resolve(LocalePreference.of(*locales))

    fun asMap(): Map<String, T> = entries

    fun <R> mapValues(transform: (T) -> R): LocalizedMap<R> {
        if (entries.isEmpty()) return empty()
        val mapped = LinkedHashMap<String, R>(entries.size)
        for ((k, v) in entries) {
            mapped[k] = transform(v)
        }
        return LocalizedMap(mapped)
    }

    fun filterLocales(filter: LocaleFilter): LocalizedMap<T> {
        if (entries.isEmpty() || filter === LocaleFilter.ALL) return this
        var filtered: MutableMap<String, T>? = null
        for ((k, v) in entries) {
            if (filter.accept(k)) {
                if (filtered != null) filtered[k] = v
            } else if (filtered == null) {
                filtered = LinkedHashMap(entries.size)
                for ((pk, pv) in entries) {
                    if (pk == k) break
                    filtered[pk] = pv
                }
            }
        }
        return when {
            filtered == null -> this
            filtered.isEmpty() -> empty()
            else -> LocalizedMap(filtered)
        }
    }

    /**
     * Merges two localized maps per locale. When [preferOther] is true, keys present in [other]
     * overwrite existing keys; otherwise existing keys win while missing locales are filled from [other].
     */
    fun merge(other: LocalizedMap<T>, preferOther: Boolean = true): LocalizedMap<T> {
        if (other.isEmpty) return this
        if (this.isEmpty) return other
        val merged = LinkedHashMap<String, T>(entries.size + other.entries.size)
        if (preferOther) {
            merged.putAll(entries)
            merged.putAll(other.entries)
        } else {
            merged.putAll(other.entries)
            merged.putAll(entries)
        }
        return LocalizedMap(merged)
    }

    override fun equals(other: Any?): Boolean =
        this === other || (other is LocalizedMap<*> && entries == other.entries)

    override fun hashCode(): Int = entries.hashCode()

    override fun toString(): String = entries.toString()

    companion object {
        private val EMPTY = LocalizedMap<Any?>(emptyMap())

        @Suppress("UNCHECKED_CAST")
        fun <T> empty(): LocalizedMap<T> = EMPTY as LocalizedMap<T>

        fun <T> of(defaultValue: T): LocalizedMap<T> = LocalizedMap(mapOf("" to defaultValue))

        fun <T> fromMap(map: Map<String, T>, normalizeKeys: Boolean = false): LocalizedMap<T> {
            if (map.isEmpty()) return empty()
            if (!normalizeKeys) {
                return if (map.size == 1) {
                    val e = map.entries.first()
                    LocalizedMap(mapOf(e.key to e.value))
                } else {
                    LocalizedMap(LinkedHashMap(map))
                }
            }
            val normalized = LinkedHashMap<String, T>(map.size)
            for ((k, v) in map) {
                normalized[LocaleTag.normalize(k)] = v
            }
            return LocalizedMap(normalized)
        }
    }
}
