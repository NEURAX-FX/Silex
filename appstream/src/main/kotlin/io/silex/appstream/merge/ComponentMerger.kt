package io.silex.appstream.merge

import io.silex.appstream.model.*

/**
 * Controls how components sharing an ID across multiple sources are keyed and merged.
 */
enum class MergeStrategy {
    /**
     * Merges all sources sharing the same canonical component ID into one unified [Component],
     * accumulating `packageNames`, `bundles`, `origins`, and localized translations across sources.
     */
    UNIFY_BY_ID,

    /**
     * Keeps native package components and distinct bundle kinds (e.g. Flatpak vs native RPM)
     * as separate pool entries while merging sources of the same kind.
     */
    SEPARATE_BY_BUNDLE_KIND,

    /**
     * Keeps components from different catalog origins separate.
     */
    SEPARATE_BY_ORIGIN,
}

/**
 * Spec-compliant merger for AppStream [Component] and [ComponentSummary] instances coming from
 * multiple catalogs and local MetaInfo files.
 *
 * Merge semantics:
 * - Entries are applied in ascending `(priority, order)` order so higher-priority entries win conflicts.
 * - `MergeKind.REMOVE_COMPONENT` deletes the accumulated component.
 * - `MergeKind.REPLACE` replaces the accumulated component wholesale.
 * - `MergeKind.APPEND` / `MergeKind.NONE` merges non-empty scalar fields from the incoming entry
 *   while combining translations per-locale and deduplicating collections (packages, bundles,
 *   categories, icons, screenshots, releases, provides, relations, URLs).
 */
object ComponentMerger {

    /**
     * Computes the canonical lookup key for a component according to [strategy] and optional
     * legacy `.desktop` ID normalization.
     */
    fun canonicalKey(
        id: String,
        bundles: List<Bundle>,
        origin: String?,
        strategy: MergeStrategy,
        normalizeDesktopId: Boolean = false,
    ): String {
        val baseId = if (normalizeDesktopId) stripDesktopSuffix(id) else id
        return when (strategy) {
            MergeStrategy.UNIFY_BY_ID -> baseId
            MergeStrategy.SEPARATE_BY_BUNDLE_KIND -> {
                val bundleTag = bundles.firstOrNull()?.type?.specName ?: "native"
                "$baseId#$bundleTag"
            }
            MergeStrategy.SEPARATE_BY_ORIGIN -> {
                val orig = origin?.takeIf { it.isNotBlank() } ?: "local"
                "$baseId@$orig"
            }
        }
    }

    fun stripDesktopSuffix(id: String): String =
        if (id.endsWith(".desktop", ignoreCase = true) && id.length > ".desktop".length) {
            id.substring(0, id.length - ".desktop".length)
        } else {
            id
        }

    /**
     * Merges an ordered sequence of full [Component] entries for the same logical component.
     * Returns `null` if the list is empty or the component was removed by `merge="remove-component"`.
     */
    fun mergeComponents(entries: List<Component>): Component? {
        if (entries.isEmpty()) return null
        if (entries.size == 1) {
            return if (entries[0].mergeKind == MergeKind.REMOVE_COMPONENT) null else entries[0]
        }

        val sorted = entries.sortedWith(compareBy<Component> { it.priority })
        var acc: Component? = null
        for (incoming in sorted) {
            when (incoming.mergeKind) {
                MergeKind.REMOVE_COMPONENT -> acc = null
                MergeKind.REPLACE -> acc = incoming
                MergeKind.NONE, MergeKind.APPEND -> {
                    acc = if (acc == null) incoming else mergeTwoComponents(acc, incoming)
                }
            }
        }
        return acc
    }

    /**
     * Merges an ordered sequence of lightweight [ComponentSummary] entries for the same logical component.
     */
    fun mergeSummaries(entries: List<ComponentSummary>): ComponentSummary? {
        if (entries.isEmpty()) return null
        if (entries.size == 1) {
            return if (entries[0].mergeKind == MergeKind.REMOVE_COMPONENT) null else entries[0]
        }

        val sorted = entries.sortedWith(compareBy<ComponentSummary> { it.priority })
        var acc: ComponentSummary? = null
        for (incoming in sorted) {
            when (incoming.mergeKind) {
                MergeKind.REMOVE_COMPONENT -> acc = null
                MergeKind.REPLACE -> acc = incoming
                MergeKind.NONE, MergeKind.APPEND -> {
                    acc = if (acc == null) incoming else mergeTwoSummaries(acc, incoming)
                }
            }
        }
        return acc
    }

    private fun mergeTwoComponents(base: Component, overlay: Component): Component {
        val mergedType = if (overlay.type != ComponentType.GENERIC && overlay.type != ComponentType.UNKNOWN) {
            overlay.type
        } else if (base.type != ComponentType.GENERIC && base.type != ComponentType.UNKNOWN) {
            base.type
        } else {
            overlay.type
        }

        val mergedKeywords = mergeKeywordMaps(base.keywords, overlay.keywords)
        val mergedCustom = if (base.custom.isEmpty()) overlay.custom
        else if (overlay.custom.isEmpty()) base.custom
        else LinkedHashMap<String, String>(base.custom.size + overlay.custom.size).apply {
            putAll(base.custom)
            putAll(overlay.custom)
        }

        val mergedOrigins = (base.origins + overlay.origins).filter { it.isNotBlank() }.distinct()

        return Component(
            id = if (overlay.id.length >= base.id.length) overlay.id else base.id,
            type = mergedType,
            rawType = overlay.rawType ?: base.rawType,
            mergeKind = MergeKind.NONE,
            priority = maxOf(base.priority, overlay.priority),
            dateEol = overlay.dateEol ?: base.dateEol,
            name = base.name.merge(overlay.name, preferOther = true),
            summary = base.summary.merge(overlay.summary, preferOther = true),
            description = base.description.merge(overlay.description, preferOther = true),
            developer = Developer(
                id = overlay.developer.id ?: base.developer.id,
                name = base.developer.name.merge(overlay.developer.name, preferOther = true),
            ),
            projectGroup = overlay.projectGroup ?: base.projectGroup,
            metadataLicense = overlay.metadataLicense ?: base.metadataLicense,
            projectLicense = overlay.projectLicense ?: base.projectLicense,
            updateContact = overlay.updateContact ?: base.updateContact,
            packageNames = mergeDistinct(base.packageNames, overlay.packageNames),
            sourcePackageName = overlay.sourcePackageName ?: base.sourcePackageName,
            bundles = mergeDistinct(base.bundles, overlay.bundles),
            launchables = mergeDistinct(base.launchables, overlay.launchables),
            categories = mergeDistinct(base.categories, overlay.categories),
            keywords = mergedKeywords,
            compulsoryForDesktops = mergeDistinct(base.compulsoryForDesktops, overlay.compulsoryForDesktops),
            kudos = mergeDistinct(base.kudos, overlay.kudos),
            vetos = mergeDistinct(base.vetos, overlay.vetos),
            tags = mergeDistinct(base.tags, overlay.tags),
            icons = mergeDistinct(base.icons, overlay.icons),
            screenshots = if (overlay.screenshots.isNotEmpty() && base.screenshots.isEmpty()) {
                overlay.screenshots
            } else if (base.screenshots.isNotEmpty() && overlay.screenshots.isEmpty()) {
                base.screenshots
            } else {
                mergeScreenshots(base.screenshots, overlay.screenshots)
            },
            branding = overlay.branding ?: base.branding,
            releases = mergeReleases(base.releases, overlay.releases),
            externalReleasesUrl = overlay.externalReleasesUrl ?: base.externalReleasesUrl,
            urls = mergeUrls(base.urls, overlay.urls),
            provides = mergeDistinct(base.provides, overlay.provides),
            relations = mergeDistinct(base.relations, overlay.relations),
            extends = mergeDistinct(base.extends, overlay.extends),
            replaces = mergeDistinct(base.replaces, overlay.replaces),
            suggests = mergeDistinct(base.suggests, overlay.suggests),
            translations = mergeDistinct(base.translations, overlay.translations),
            languages = mergeLanguages(base.languages, overlay.languages),
            contentRatings = if (overlay.contentRatings.isNotEmpty()) overlay.contentRatings else base.contentRatings,
            agreements = mergeDistinct(base.agreements, overlay.agreements),
            custom = mergedCustom,
            unknownElements = mergeDistinct(base.unknownElements, overlay.unknownElements),
            origin = overlay.origin ?: base.origin,
            origins = mergedOrigins,
            scope = overlay.scope,
            format = overlay.format,
            sources = mergeDistinct(base.sources, overlay.sources),
        )
    }

    private fun mergeTwoSummaries(base: ComponentSummary, overlay: ComponentSummary): ComponentSummary {
        val mergedType = if (overlay.type != ComponentType.GENERIC && overlay.type != ComponentType.UNKNOWN) {
            overlay.type
        } else if (base.type != ComponentType.GENERIC && base.type != ComponentType.UNKNOWN) {
            base.type
        } else {
            overlay.type
        }
        val mergedOrigins = (base.origins + overlay.origins).filter { it.isNotBlank() }.distinct()
        return ComponentSummary(
            id = if (overlay.id.length >= base.id.length) overlay.id else base.id,
            type = mergedType,
            rawType = overlay.rawType ?: base.rawType,
            mergeKind = MergeKind.NONE,
            priority = maxOf(base.priority, overlay.priority),
            name = base.name.merge(overlay.name, preferOther = true),
            summary = base.summary.merge(overlay.summary, preferOther = true),
            developer = Developer(
                id = overlay.developer.id ?: base.developer.id,
                name = base.developer.name.merge(overlay.developer.name, preferOther = true),
            ),
            projectGroup = overlay.projectGroup ?: base.projectGroup,
            projectLicense = overlay.projectLicense ?: base.projectLicense,
            packageNames = mergeDistinct(base.packageNames, overlay.packageNames),
            sourcePackageName = overlay.sourcePackageName ?: base.sourcePackageName,
            bundles = mergeDistinct(base.bundles, overlay.bundles),
            launchables = mergeDistinct(base.launchables, overlay.launchables),
            categories = mergeDistinct(base.categories, overlay.categories),
            keywords = mergeKeywordMaps(base.keywords, overlay.keywords),
            icons = mergeDistinct(base.icons, overlay.icons),
            extends = mergeDistinct(base.extends, overlay.extends),
            replaces = mergeDistinct(base.replaces, overlay.replaces),
            suggests = mergeDistinct(base.suggests, overlay.suggests),
            providedMediaTypes = mergeDistinct(base.providedMediaTypes, overlay.providedMediaTypes),
            providedBinaries = mergeDistinct(base.providedBinaries, overlay.providedBinaries),
            origin = overlay.origin ?: base.origin,
            origins = mergedOrigins,
            scope = overlay.scope,
            format = overlay.format,
            sourcePaths = mergeDistinct(base.sourcePaths, overlay.sourcePaths),
            iconRootDirs = mergeDistinct(base.iconRootDirs, overlay.iconRootDirs),
        )
    }

    private fun mergeKeywordMaps(
        base: io.silex.appstream.locale.LocalizedMap<List<String>>,
        overlay: io.silex.appstream.locale.LocalizedMap<List<String>>,
    ): io.silex.appstream.locale.LocalizedMap<List<String>> {
        if (overlay.isEmpty) return base
        if (base.isEmpty) return overlay
        val map = LinkedHashMap<String, List<String>>(base.size + overlay.size)
        map.putAll(base.asMap())
        for ((loc, kws) in overlay.asMap()) {
            val existing = map[loc]
            map[loc] = if (existing == null) kws else mergeDistinct(existing, kws)
        }
        return io.silex.appstream.locale.LocalizedMap.fromMap(map)
    }

    private fun mergeScreenshots(base: List<Screenshot>, overlay: List<Screenshot>): List<Screenshot> {
        val byKey = LinkedHashMap<String, Screenshot>(base.size + overlay.size)
        for (shot in base + overlay) {
            val key = shot.preferredSourceImage()?.url ?: shot.videos.firstOrNull()?.url ?: shot.toString()
            val prev = byKey[key]
            byKey[key] = if (prev == null) shot else Screenshot(
                isDefault = prev.isDefault || shot.isDefault,
                environment = shot.environment ?: prev.environment,
                caption = prev.caption.merge(shot.caption, preferOther = true),
                images = mergeDistinct(prev.images, shot.images),
                videos = mergeDistinct(prev.videos, shot.videos),
            )
        }
        return byKey.values.toList()
    }

    private fun mergeReleases(base: List<Release>, overlay: List<Release>): List<Release> {
        if (overlay.isEmpty()) return base
        if (base.isEmpty()) return overlay
        val byVersion = LinkedHashMap<String, Release>(base.size + overlay.size)
        for (rel in base) {
            byVersion[rel.version] = rel
        }
        for (rel in overlay) {
            val prev = byVersion[rel.version]
            byVersion[rel.version] = if (prev == null) rel else Release(
                version = rel.version,
                type = if (rel.type != ReleaseType.UNKNOWN) rel.type else prev.type,
                date = rel.date ?: prev.date,
                dateEol = rel.dateEol ?: prev.dateEol,
                timestamp = rel.timestamp ?: prev.timestamp,
                urgency = if (rel.urgency != ReleaseUrgency.UNKNOWN) rel.urgency else prev.urgency,
                url = rel.url ?: prev.url,
                description = prev.description.merge(rel.description, preferOther = true),
                issues = mergeDistinct(prev.issues, rel.issues),
                artifacts = mergeDistinct(prev.artifacts, rel.artifacts),
                tags = mergeDistinct(prev.tags, rel.tags),
            )
        }
        return byVersion.values.toList()
    }

    private fun mergeUrls(base: List<ComponentUrl>, overlay: List<ComponentUrl>): List<ComponentUrl> {
        if (overlay.isEmpty()) return base
        if (base.isEmpty()) return overlay
        val byType = LinkedHashMap<Pair<UrlType, String?>, ComponentUrl>(base.size + overlay.size)
        for (u in base) byType[u.type to u.rawType] = u
        for (u in overlay) byType[u.type to u.rawType] = u
        return byType.values.toList()
    }

    private fun mergeLanguages(base: List<LanguageStatus>, overlay: List<LanguageStatus>): List<LanguageStatus> {
        if (overlay.isEmpty()) return base
        if (base.isEmpty()) return overlay
        val byLoc = LinkedHashMap<String, LanguageStatus>(base.size + overlay.size)
        for (l in base) byLoc[l.locale] = l
        for (l in overlay) byLoc[l.locale] = l
        return byLoc.values.toList()
    }

    private fun <T> mergeDistinct(a: List<T>, b: List<T>): List<T> {
        if (b.isEmpty()) return a
        if (a.isEmpty()) return b
        val set = LinkedHashSet<T>(a.size + b.size)
        set.addAll(a)
        set.addAll(b)
        return set.toList()
    }
}
