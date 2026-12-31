package io.silex.appstream.pool

import io.silex.appstream.cache.CacheStats
import io.silex.appstream.cache.LruCache
import io.silex.appstream.discovery.AppStreamDiscovery
import io.silex.appstream.discovery.DiscoveredSource
import io.silex.appstream.discovery.DiscoveryOptions
import io.silex.appstream.discovery.SourceFingerprint
import io.silex.appstream.locale.LocaleFilter
import io.silex.appstream.locale.LocalePreference
import io.silex.appstream.merge.ComponentMerger
import io.silex.appstream.merge.MergeStrategy
import io.silex.appstream.model.*
import io.silex.appstream.parser.AppStreamXmlParser
import io.silex.appstream.parser.ParseMode
import io.silex.appstream.parser.ParserOptions
import java.nio.file.Path
import java.util.Locale
import java.util.concurrent.locks.ReentrantReadWriteLock
import kotlin.concurrent.read
import kotlin.concurrent.write

enum class LoadingMode {
    /**
     * Indexes lightweight [ComponentSummary] objects in a single streaming pass (`SUMMARY_ONLY`),
     * and lazily streams full [Component] details on demand into a bounded LRU cache.
     */
    LAZY,

    /**
     * Parses and merges full [Component] objects upfront into memory.
     */
    EAGER,
}

data class PoolOptions(
    val discoveryOptions: DiscoveryOptions = DiscoveryOptions.SYSTEM_DEFAULT,
    val loadingMode: LoadingMode = LoadingMode.LAZY,
    val mergeStrategy: MergeStrategy = MergeStrategy.UNIFY_BY_ID,
    val normalizeDesktopIds: Boolean = false,
    /**
     * Parse-time locale filter; set to `LocaleFilter.forPreference(...)` to drop unused translations
     * during XML streaming for minimal heap footprint.
     */
    val localeFilter: LocaleFilter = LocaleFilter.ALL,
    /** Bounded LRU capacity for lazily materialized full [Component] objects. */
    val detailCacheCapacity: Int = 256,
    val captureUnknownElements: Boolean = false,
)

data class RefreshReport(
    val addedSources: List<Path>,
    val modifiedSources: List<Path>,
    val removedSources: List<Path>,
    val unchangedSources: List<Path>,
    val affectedKeys: Set<String>,
    val totalComponents: Int,
    val durationMillis: Long,
)

/**
 * Thread-safe, standalone Linux AppStream metadata pool supporting:
 * - Automatic system/user/Flatpak/MetaInfo directory discovery
 * - Multi-source merging with priority and `<component merge="...">` rules
 * - Incremental refresh (only re-parses added/modified files and re-merges affected keys)
 * - Lazy detail loading backed by a bounded LRU cache
 * - Fast inverted-index search, category filtering, package/bundle mapping, and related-component queries
 */
class AppStreamPool(
    val options: PoolOptions = PoolOptions(),
    private val parser: AppStreamXmlParser = AppStreamXmlParser(),
) {
    private val lock = ReentrantReadWriteLock()
    private val detailCache = LruCache<String, Component>(options.detailCacheCapacity)

    // Per-source cached state for incremental refresh
    private val sourceRecords = LinkedHashMap<Path, SourceRecord>()

    // Merged repository state (rebuilt incrementally for affected keys)
    private val mergedSummaries = LinkedHashMap<String, ComponentSummary>()
    private val mergedFullComponents = LinkedHashMap<String, Component>() // populated in EAGER mode

    // Secondary lookup & inverted indexes (mapping normalized token -> set of canonical pool keys)
    private val idToKeys = HashMap<String, LinkedHashSet<String>>()
    private val packageIndex = HashMap<String, LinkedHashSet<String>>()
    private val categoryIndex = HashMap<String, LinkedHashSet<String>>()
    private val mediaTypeIndex = HashMap<String, LinkedHashSet<String>>()
    private val binaryIndex = HashMap<String, LinkedHashSet<String>>()
    private val extendsIndex = HashMap<String, LinkedHashSet<String>>()
    private val replacesIndex = HashMap<String, LinkedHashSet<String>>()

    // Reverse map: canonical key -> paths that contributed to it (for targeted lazy re-streaming)
    private val keyToSources = HashMap<String, LinkedHashSet<Path>>()

    private data class SourceRecord(
        val discovered: DiscoveredSource,
        val enrichedMetadata: SourceMetadata,
        val summariesByKey: Map<String, List<ComponentSummary>>,
        val fullByKey: Map<String, List<Component>>?, // non-null in EAGER mode
        val diagnostics: List<ParseDiagnostic>,
    )

    /**
     * Loads or incrementally refreshes all discovered AppStream metadata sources.
     * Unchanged files (same path, mtime, and byte size) are skipped without re-parsing.
     */
    fun refresh(): RefreshReport {
        val startNanos = System.nanoTime()
        val discoveredList = AppStreamDiscovery.discover(options.discoveryOptions)
        val discoveredByPath = LinkedHashMap<Path, DiscoveredSource>(discoveredList.size)
        for (src in discoveredList) {
            discoveredByPath[src.path] = src
        }

        // Snapshot existing fingerprints under read lock
        val existingFingerprints: Map<Path, SourceFingerprint> = lock.read {
            sourceRecords.mapValues { it.value.discovered.fingerprint }
        }

        val added = mutableListOf<Path>()
        val modified = mutableListOf<Path>()
        val removed = mutableListOf<Path>()
        val unchanged = mutableListOf<Path>()

        for ((path, src) in discoveredByPath) {
            val prevFp = existingFingerprints[path]
            when {
                prevFp == null -> added.add(path)
                prevFp != src.fingerprint -> modified.add(path)
                else -> unchanged.add(path)
            }
        }
        for (oldPath in existingFingerprints.keys) {
            if (oldPath !in discoveredByPath) {
                removed.add(oldPath)
            }
        }

        // Parse ONLY added and modified files outside the write lock!
        val parseMode = if (options.loadingMode == LoadingMode.EAGER) ParseMode.FULL else ParseMode.SUMMARY_ONLY
        val parserOpts = ParserOptions(
            localeFilter = options.localeFilter,
            parseMode = parseMode,
            captureUnknownElements = options.captureUnknownElements,
        )

        val newlyParsed = LinkedHashMap<Path, SourceRecord>(added.size + modified.size)
        for (path in added + modified) {
            val src = discoveredByPath.getValue(path)
            newlyParsed[path] = parseSource(src, parserOpts)
        }

        // Commit changes incrementally under write lock
        val affectedKeys = LinkedHashSet<String>()
        val totalComponents = lock.write {
            for (path in removed) {
                val old = sourceRecords.remove(path) ?: continue
                for (key in old.summariesByKey.keys) {
                    affectedKeys.add(key)
                    keyToSources[key]?.remove(path)
                }
            }
            for ((path, newRec) in newlyParsed) {
                val old = sourceRecords.put(path, newRec)
                if (old != null) {
                    for (key in old.summariesByKey.keys) {
                        affectedKeys.add(key)
                        keyToSources[key]?.remove(path)
                    }
                }
                for (key in newRec.summariesByKey.keys) {
                    affectedKeys.add(key)
                    keyToSources.getOrPut(key) { LinkedHashSet() }.add(path)
                }
            }

            // Re-merge ONLY affected keys and update inverted indexes for them
            for (key in affectedKeys) {
                removeFromIndexes(key)
                mergedSummaries.remove(key)
                mergedFullComponents.remove(key)

                val contributingPaths = keyToSources[key]
                if (contributingPaths.isNullOrEmpty()) {
                    keyToSources.remove(key)
                    continue
                }

                val contributingRecords = contributingPaths
                    .mapNotNull { sourceRecords[it] }
                    .sortedBy { it.discovered.discoveryOrder }

                val summaryEntries = contributingRecords.flatMap { it.summariesByKey[key].orEmpty() }
                val mergedSummary = ComponentMerger.mergeSummaries(summaryEntries)
                if (mergedSummary != null) {
                    mergedSummaries[key] = mergedSummary
                    addToIndexes(key, mergedSummary)
                }

                if (options.loadingMode == LoadingMode.EAGER) {
                    val fullEntries = contributingRecords.flatMap { it.fullByKey?.get(key).orEmpty() }
                    val mergedFull = ComponentMerger.mergeComponents(fullEntries)
                    if (mergedFull != null) {
                        mergedFullComponents[key] = mergedFull
                    }
                }
            }

            detailCache.invalidateAll(affectedKeys)
            mergedSummaries.size
        }

        val elapsedMs = (System.nanoTime() - startNanos) / 1_000_000L
        return RefreshReport(
            addedSources = added,
            modifiedSources = modified,
            removedSources = removed,
            unchangedSources = unchanged,
            affectedKeys = affectedKeys,
            totalComponents = totalComponents,
            durationMillis = elapsedMs,
        )
    }

    /** Total number of merged components currently indexed in this pool. */
    val size: Int get() = lock.read { mergedSummaries.size }

    fun allSummaries(): List<ComponentSummary> = lock.read { mergedSummaries.values.toList() }

    /**
     * Looks up a component summary by exact canonical key or component ID (also checks `.desktop` alias).
     */
    fun getSummary(idOrKey: String): ComponentSummary? = lock.read {
        resolveKeysForId(idOrKey).firstOrNull()?.let { mergedSummaries[it] }
    }

    /**
     * Returns all merged summaries matching [componentId] (multiple entries possible under
     * [MergeStrategy.SEPARATE_BY_BUNDLE_KIND] or [MergeStrategy.SEPARATE_BY_ORIGIN]).
     */
    fun getSummariesById(componentId: String): List<ComponentSummary> = lock.read {
        resolveKeysForId(componentId).mapNotNull { mergedSummaries[it] }
    }

    /**
     * Returns the full strongly-typed [Component] for [idOrKey].
     * In [LoadingMode.LAZY], checks the bounded LRU cache first and on miss streams ONLY the
     * contributing source files with `targetComponentIds` filtering before caching the merged result.
     */
    fun getComponent(idOrKey: String): Component? = getComponents(listOf(idOrKey)).single()

    private class PendingDetail(val summary: ComponentSummary) {
        val positions = mutableListOf<Int>()
        val entries = mutableListOf<Component>()
    }

    private class DetailSource(val record: SourceRecord) {
        val ids = HashSet<String>()
    }

    /** Resolves IDs or pool keys in request order, preserving duplicates and nulls for missing IDs.
     * Each source needed by uncached components is streamed at most once per batch. */
    fun getComponents(idsOrKeys: List<String>): List<Component?> {
        if (idsOrKeys.isEmpty()) return emptyList()
        val results = ArrayList<Component?>(idsOrKeys.size)
        val pending = LinkedHashMap<String, PendingDetail>()
        val sources = LinkedHashMap<Path, DetailSource>()
        lock.read {
            for ((index, id) in idsOrKeys.withIndex()) {
                val key = resolveKeysForId(id).firstOrNull()
                if (key == null || options.loadingMode == LoadingMode.EAGER) {
                    results.add(key?.let { mergedFullComponents[it] })
                    continue
                }
                val cached = detailCache[key]
                results.add(cached)
                if (cached != null) continue
                val request = pending.getOrPut(key) {
                    for (path in keyToSources.getValue(key)) {
                        val source = sources.getOrPut(path) { DetailSource(sourceRecords.getValue(path)) }
                        source.record.summariesByKey.getValue(key).mapTo(source.ids) { it.id }
                    }
                    PendingDetail(mergedSummaries.getValue(key))
                }
                request.positions.add(index)
            }
        }
        if (pending.isEmpty()) return results

        // Do not hold the index lock while decompressing or parsing a catalog.
        for (source in sources.values.sortedBy { it.record.discovered.discoveryOrder }) {
            parser.streamFile(
                path = source.record.discovered.path,
                sourceMetadata = source.record.enrichedMetadata,
                options = ParserOptions(
                    localeFilter = options.localeFilter,
                    targetComponentIds = source.ids,
                    captureUnknownElements = options.captureUnknownElements,
                ),
            ) { component ->
                pending[canonicalKey(component)]?.entries?.add(component)
            }
        }
        for ((key, request) in pending) {
            val merged = ComponentMerger.mergeComponents(request.entries) ?: continue
            for (index in request.positions) results[index] = merged
            lock.read {
                // A refresh during the scan must not repopulate an invalidated cache entry.
                if (mergedSummaries[key] === request.summary) detailCache.put(key, merged)
            }
        }
        return results
    }

    /**
     * Queries indexed component summaries with full-text relevance scoring, category filtering,
     * package/bundle/type/origin filtering, sorting, and pagination.
     */
    fun query(query: AppStreamQuery): QueryResult<ComponentSummary> = lock.read {
        val candidateKeys = narrowCandidates(query)
        val tokens = tokenizeQuery(query.text)
        val scored = mutableListOf<ScoredItem<ComponentSummary>>()

        for (key in candidateKeys) {
            val summary = mergedSummaries[key] ?: continue
            if (!matchesFilters(summary, query)) continue
            val score = if (tokens.isEmpty()) 1 else scoreTextMatch(summary, tokens, query.locale)
            if (score > 0) {
                scored.add(ScoredItem(summary, score))
            }
        }

        val comparator: Comparator<ScoredItem<ComponentSummary>> = when (query.sortBy) {
            SortOrder.RELEVANCE -> compareByDescending<ScoredItem<ComponentSummary>> { it.score }
                .thenBy { it.item.localizedName(query.locale).lowercase(Locale.ROOT) }
            SortOrder.NAME_ASC -> compareBy { it.item.localizedName(query.locale).lowercase(Locale.ROOT) }
            SortOrder.NAME_DESC -> compareByDescending { it.item.localizedName(query.locale).lowercase(Locale.ROOT) }
            SortOrder.ID_ASC -> compareBy { it.item.id.lowercase(Locale.ROOT) }
        }
        scored.sortWith(comparator)

        val total = scored.size
        val safeOffset = query.offset.coerceAtLeast(0)
        val page = if (safeOffset >= total || query.limit <= 0) {
            emptyList()
        } else {
            val end = minOf(total.toLong(), safeOffset.toLong() + query.limit.toLong()).toInt()
            scored.subList(safeOffset, end)
        }

        QueryResult(
            items = page,
            totalMatches = total,
            offset = safeOffset,
            limit = query.limit,
        )
    }

    /**
     * Convenience wrapper around [query] that lazily resolves full [Component] details ONLY for
     * the returned page slice.
     */
    fun queryComponents(query: AppStreamQuery): QueryResult<Component> {
        val summaryResult = query(query)
        val keys = summaryResult.items.map { (item) ->
            ComponentMerger.canonicalKey(item.id, item.bundles, item.origin, options.mergeStrategy, options.normalizeDesktopIds)
        }
        val materialized = getComponents(keys).mapIndexedNotNull { index, component ->
            component?.let { ScoredItem(it, summaryResult.items[index].score) }
        }
        return QueryResult(
            items = materialized,
            totalMatches = summaryResult.totalMatches,
            offset = summaryResult.offset,
            limit = summaryResult.limit,
        )
    }

    // --- Fast O(1) inverted-index lookups & related-component navigation ---

    fun getComponentsByPackage(packageName: String): List<ComponentSummary> = lock.read {
        packageIndex[packageName.lowercase(Locale.ROOT)]?.mapNotNull { mergedSummaries[it] }.orEmpty()
    }

    fun getComponentsByCategory(category: String): List<ComponentSummary> = lock.read {
        categoryIndex[category.lowercase(Locale.ROOT)]?.mapNotNull { mergedSummaries[it] }.orEmpty()
    }

    fun getComponentsByMediaType(mimeType: String): List<ComponentSummary> = lock.read {
        mediaTypeIndex[mimeType.lowercase(Locale.ROOT)]?.mapNotNull { mergedSummaries[it] }.orEmpty()
    }

    fun getComponentsByBinary(binaryName: String): List<ComponentSummary> = lock.read {
        binaryIndex[binaryName.lowercase(Locale.ROOT)]?.mapNotNull { mergedSummaries[it] }.orEmpty()
    }

    /** Returns all addon/plugin components that declare `<extends>` pointing to [componentId]. */
    fun getAddonsFor(componentId: String): List<ComponentSummary> = lock.read {
        val keys = LinkedHashSet<String>()
        extendsIndex[componentId.lowercase(Locale.ROOT)]?.let { keys.addAll(it) }
        val stripped = ComponentMerger.stripDesktopSuffix(componentId).lowercase(Locale.ROOT)
        extendsIndex[stripped]?.let { keys.addAll(it) }
        extendsIndex["$stripped.desktop"]?.let { keys.addAll(it) }
        keys.mapNotNull { mergedSummaries[it] }
    }

    /** Returns the parent components extended by an addon [componentId]. */
    fun getExtendedTargetsOf(componentId: String): List<ComponentSummary> = lock.read {
        val summary = getSummary(componentId) ?: return@read emptyList()
        summary.extends.mapNotNull { targetId -> getSummary(targetId) }.distinctBy { it.id }
    }

    /** Returns components suggested by [componentId] via `<suggests>`. */
    fun getSuggestedFor(componentId: String): List<ComponentSummary> = lock.read {
        val summary = getSummary(componentId) ?: return@read emptyList()
        summary.suggests.flatMap { it.componentIds }.mapNotNull { getSummary(it) }.distinctBy { it.id }
    }

    /** Returns components that declare `<replaces><id>oldComponentId</id></replaces>`. */
    fun getReplacedBy(oldComponentId: String): List<ComponentSummary> = lock.read {
        replacesIndex[oldComponentId.lowercase(Locale.ROOT)]?.mapNotNull { mergedSummaries[it] }.orEmpty()
    }

    /** Returns a map of category name (canonical lowercase) -> component count. */
    fun categoryCounts(): Map<String, Int> = lock.read {
        categoryIndex.entries.associate { it.key to it.value.size }
    }

    /** All non-fatal parse diagnostics recorded across loaded metadata sources. */
    fun diagnostics(): List<ParseDiagnostic> = lock.read {
        sourceRecords.values.flatMap { it.diagnostics }
    }

    fun loadedSources(): List<SourceMetadata> = lock.read {
        sourceRecords.values.map { it.enrichedMetadata }
    }

    fun cacheStats(): CacheStats = detailCache.stats()

    fun clearDetailCache() = detailCache.clear()

    // --- Internal helpers ---

    private fun canonicalKey(component: Component): String = ComponentMerger.canonicalKey(
        component.id, component.bundles, component.origin, options.mergeStrategy, options.normalizeDesktopIds,
    )

    private fun parseSource(discovered: DiscoveredSource, parserOpts: ParserOptions): SourceRecord {
        val summaries = LinkedHashMap<String, MutableList<ComponentSummary>>()
        val fulls = if (options.loadingMode == LoadingMode.EAGER) {
            LinkedHashMap<String, MutableList<Component>>()
        } else {
            null
        }
        val diagnostics = mutableListOf<ParseDiagnostic>()

        val enrichedMeta = parser.streamFile(
            path = discovered.path,
            sourceMetadata = discovered.metadata,
            options = parserOpts,
            onDiagnostic = { diagnostics.add(it) },
        ) { component ->
            val key = canonicalKey(component)
            summaries.getOrPut(key) { mutableListOf() }.add(component.toSummary())
            fulls?.getOrPut(key) { mutableListOf() }?.add(component)
        }

        return SourceRecord(
            discovered = discovered,
            enrichedMetadata = enrichedMeta,
            summariesByKey = summaries,
            fullByKey = fulls,
            diagnostics = diagnostics,
        )
    }

    private fun resolveKeysForId(idOrKey: String): Set<String> {
        if (idOrKey in mergedSummaries) return setOf(idOrKey)
        idToKeys[idOrKey]?.let { if (it.isNotEmpty()) return it }
        val stripped = ComponentMerger.stripDesktopSuffix(idOrKey)
        idToKeys[stripped]?.let { if (it.isNotEmpty()) return it }
        idToKeys["$stripped.desktop"]?.let { if (it.isNotEmpty()) return it }
        return emptySet()
    }

    private fun addToIndexes(key: String, summary: ComponentSummary) {
        idToKeys.getOrPut(summary.id) { LinkedHashSet() }.add(key)
        val stripped = ComponentMerger.stripDesktopSuffix(summary.id)
        if (stripped != summary.id) {
            idToKeys.getOrPut(stripped) { LinkedHashSet() }.add(key)
        }
        for (pkg in summary.packageNames) {
            packageIndex.getOrPut(pkg.lowercase(Locale.ROOT)) { LinkedHashSet() }.add(key)
        }
        for (cat in summary.categories) {
            categoryIndex.getOrPut(cat.lowercase(Locale.ROOT)) { LinkedHashSet() }.add(key)
        }
        for (mime in summary.providedMediaTypes) {
            mediaTypeIndex.getOrPut(mime.lowercase(Locale.ROOT)) { LinkedHashSet() }.add(key)
        }
        for (bin in summary.providedBinaries) {
            binaryIndex.getOrPut(bin.lowercase(Locale.ROOT)) { LinkedHashSet() }.add(key)
        }
        for (ext in summary.extends) {
            extendsIndex.getOrPut(ext.lowercase(Locale.ROOT)) { LinkedHashSet() }.add(key)
        }
        for (rep in summary.replaces) {
            replacesIndex.getOrPut(rep.lowercase(Locale.ROOT)) { LinkedHashSet() }.add(key)
        }
    }

    private fun removeFromIndexes(key: String) {
        val prev = mergedSummaries[key] ?: return
        removeKeyFromBucket(idToKeys, prev.id, key)
        val stripped = ComponentMerger.stripDesktopSuffix(prev.id)
        if (stripped != prev.id) removeKeyFromBucket(idToKeys, stripped, key)
        for (pkg in prev.packageNames) removeKeyFromBucket(packageIndex, pkg.lowercase(Locale.ROOT), key)
        for (cat in prev.categories) removeKeyFromBucket(categoryIndex, cat.lowercase(Locale.ROOT), key)
        for (mime in prev.providedMediaTypes) removeKeyFromBucket(mediaTypeIndex, mime.lowercase(Locale.ROOT), key)
        for (bin in prev.providedBinaries) removeKeyFromBucket(binaryIndex, bin.lowercase(Locale.ROOT), key)
        for (ext in prev.extends) removeKeyFromBucket(extendsIndex, ext.lowercase(Locale.ROOT), key)
        for (rep in prev.replaces) removeKeyFromBucket(replacesIndex, rep.lowercase(Locale.ROOT), key)
    }

    private fun removeKeyFromBucket(index: HashMap<String, LinkedHashSet<String>>, token: String, key: String) {
        val bucket = index[token] ?: return
        bucket.remove(key)
        if (bucket.isEmpty()) index.remove(token)
    }

    private fun narrowCandidates(query: AppStreamQuery): Collection<String> {
        var narrowed: Set<String>? = null

        fun intersect(next: Set<String>?) {
            val s = next ?: emptySet()
            narrowed = if (narrowed == null) s else narrowed!!.intersect(s)
        }

        if (query.packageName != null) {
            intersect(packageIndex[query.packageName.lowercase(Locale.ROOT)])
        }
        if (query.providesMediaType != null) {
            intersect(mediaTypeIndex[query.providesMediaType.lowercase(Locale.ROOT)])
        }
        if (query.providesBinary != null) {
            intersect(binaryIndex[query.providesBinary.lowercase(Locale.ROOT)])
        }
        if (query.extendsId != null) {
            val extLower = query.extendsId.lowercase(Locale.ROOT)
            val stripped = ComponentMerger.stripDesktopSuffix(extLower)
            val matches = LinkedHashSet<String>()
            extendsIndex[extLower]?.let { matches.addAll(it) }
            extendsIndex[stripped]?.let { matches.addAll(it) }
            extendsIndex["$stripped.desktop"]?.let { matches.addAll(it) }
            intersect(matches)
        }
        if (query.categories.isNotEmpty()) {
            val catKeys = when (query.categoryMatchMode) {
                CategoryMatchMode.ANY -> {
                    val union = LinkedHashSet<String>()
                    for (cat in query.categories) {
                        categoryIndex[cat.lowercase(Locale.ROOT)]?.let { union.addAll(it) }
                    }
                    union
                }
                CategoryMatchMode.ALL -> {
                    var acc: Set<String>? = null
                    for (cat in query.categories) {
                        val bucket = categoryIndex[cat.lowercase(Locale.ROOT)] ?: emptySet()
                        acc = if (acc == null) bucket else acc.intersect(bucket)
                    }
                    acc ?: emptySet()
                }
            }
            intersect(catKeys)
        }

        return narrowed ?: mergedSummaries.keys
    }

    private fun matchesFilters(summary: ComponentSummary, query: AppStreamQuery): Boolean {
        if (query.types.isNotEmpty() && summary.type !in query.types) return false
        if (query.scopes.isNotEmpty() && summary.scope !in query.scopes) return false
        if (query.origins.isNotEmpty() && summary.origins.none { it in query.origins } && summary.origin !in query.origins) {
            return false
        }
        if (query.bundleTypes.isNotEmpty() && summary.bundles.none { it.type in query.bundleTypes }) {
            return false
        }
        if (query.licenseContains != null) {
            val lic = summary.projectLicense ?: return false
            if (!lic.contains(query.licenseContains, ignoreCase = true)) return false
        }
        return true
    }

    private fun tokenizeQuery(text: String?): List<String> {
        if (text.isNullOrBlank()) return emptyList()
        return text.trim().lowercase(Locale.ROOT).split(WHITESPACE_REGEX).filter { it.isNotEmpty() }
    }

    private fun scoreTextMatch(
        summary: ComponentSummary,
        tokens: List<String>,
        locale: LocalePreference,
    ): Int {
        val localizedName = summary.localizedName(locale).lowercase(Locale.ROOT)
        val defaultName = summary.name.defaultValue?.lowercase(Locale.ROOT).orEmpty()
        val idLower = summary.id.lowercase(Locale.ROOT)
        val localizedSummary = summary.localizedSummary(locale)?.lowercase(Locale.ROOT).orEmpty()
        val defaultSummary = summary.summary.defaultValue?.lowercase(Locale.ROOT).orEmpty()
        val keywords = (summary.localizedKeywords(locale) + summary.keywords.defaultValue.orEmpty())
            .map { it.lowercase(Locale.ROOT) }
        val pkgs = summary.packageNames.map { it.lowercase(Locale.ROOT) }
        val bundles = summary.bundles.map { it.id.lowercase(Locale.ROOT) }

        var totalScore = 0
        for (token in tokens) {
            var tokenScore = 0
            when {
                localizedName == token || defaultName == token -> tokenScore = maxOf(tokenScore, 100)
                idLower == token -> tokenScore = maxOf(tokenScore, 95)
                localizedName.startsWith(token) || defaultName.startsWith(token) -> tokenScore = maxOf(tokenScore, 75)
                localizedName.contains(token) || defaultName.contains(token) -> tokenScore = maxOf(tokenScore, 55)
                keywords.any { it == token } -> tokenScore = maxOf(tokenScore, 50)
                pkgs.any { it == token } -> tokenScore = maxOf(tokenScore, 48)
                keywords.any { it.contains(token) } -> tokenScore = maxOf(tokenScore, 35)
                idLower.contains(token) -> tokenScore = maxOf(tokenScore, 30)
                pkgs.any { it.contains(token) } -> tokenScore = maxOf(tokenScore, 28)
                bundles.any { it.contains(token) } -> tokenScore = maxOf(tokenScore, 25)
                localizedSummary.contains(token) || defaultSummary.contains(token) -> tokenScore = maxOf(tokenScore, 20)
            }
            if (tokenScore == 0) return 0 // All query tokens must match (AND semantics)
            totalScore += tokenScore
        }
        return totalScore
    }

    companion object {
        private val WHITESPACE_REGEX = Regex("\\s+")
    }
}
