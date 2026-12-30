package io.silex.appstream.model

import io.silex.appstream.locale.LocalePreference
import io.silex.appstream.locale.LocalizedMap
import java.nio.file.Path

/**
 * Unified, strongly-typed AppStream software component model covering both Catalog XML
 * and local MetaInfo XML per freedesktop.org AppStream 1.0 specification.
 */
data class Component(
    val id: String,
    val type: ComponentType = ComponentType.GENERIC,
    val rawType: String? = null,
    val mergeKind: MergeKind = MergeKind.NONE,
    val priority: Int = 0,
    val dateEol: String? = null,

    // Core localized metadata
    val name: LocalizedMap<String> = LocalizedMap.empty(),
    val summary: LocalizedMap<String> = LocalizedMap.empty(),
    val description: LocalizedMap<RichText> = LocalizedMap.empty(),
    val developer: Developer = Developer(),
    val projectGroup: String? = null,
    val metadataLicense: String? = null,
    val projectLicense: String? = null,
    val updateContact: String? = null,

    // Packaging & Bundles
    val packageNames: List<String> = emptyList(),
    val sourcePackageName: String? = null,
    val bundles: List<Bundle> = emptyList(),
    val launchables: List<Launchable> = emptyList(),

    // Discovery & Classification
    val categories: List<String> = emptyList(),
    val keywords: LocalizedMap<List<String>> = LocalizedMap.empty(),
    val compulsoryForDesktops: List<String> = emptyList(),
    val kudos: List<String> = emptyList(),
    val vetos: List<String> = emptyList(),
    val tags: List<Tag> = emptyList(),

    // Visuals & Media
    val icons: List<Icon> = emptyList(),
    val screenshots: List<Screenshot> = emptyList(),
    val branding: Branding? = null,

    // Releases & Links
    val releases: List<Release> = emptyList(),
    val externalReleasesUrl: String? = null,
    val urls: List<ComponentUrl> = emptyList(),

    // Relationships & Capabilities
    val provides: List<Provide> = emptyList(),
    val relations: List<Relation> = emptyList(),
    val extends: List<String> = emptyList(),
    val replaces: List<String> = emptyList(),
    val suggests: List<SuggestionGroup> = emptyList(),

    // Localization & Compliance
    val translations: List<Translation> = emptyList(),
    val languages: List<LanguageStatus> = emptyList(),
    val contentRatings: List<ContentRating> = emptyList(),
    val agreements: List<Agreement> = emptyList(),

    // Extensions & Provenance
    val custom: Map<String, String> = emptyMap(),
    val unknownElements: List<UnknownElement> = emptyList(),
    val origin: String? = null,
    val origins: List<String> = emptyList(),
    val scope: MetadataScope = MetadataScope.CUSTOM,
    val format: MetadataFormat = MetadataFormat.CATALOG,
    val sources: List<SourceMetadata> = emptyList(),
) {
    fun localizedName(preference: LocalePreference = LocalePreference.DEFAULT): String =
        name.resolve(preference) ?: id

    fun localizedSummary(preference: LocalePreference = LocalePreference.DEFAULT): String? =
        summary.resolve(preference)

    fun localizedDescription(preference: LocalePreference = LocalePreference.DEFAULT): RichText? =
        description.resolve(preference)

    fun localizedDeveloperName(preference: LocalePreference = LocalePreference.DEFAULT): String? =
        developer.name.resolve(preference)

    fun localizedKeywords(preference: LocalePreference = LocalePreference.DEFAULT): List<String> =
        keywords.resolve(preference).orEmpty()

    fun url(type: UrlType): String? = urls.firstOrNull { it.type == type }?.url

    fun latestRelease(): Release? =
        releases.maxByOrNull { it.resolvedEpochSeconds() ?: Long.MIN_VALUE } ?: releases.firstOrNull()

    fun defaultScreenshot(): Screenshot? =
        screenshots.firstOrNull { it.isDefault } ?: screenshots.firstOrNull()

    fun providedMediaTypes(): List<String> =
        provides.filterIsInstance<Provide.MediaType>().map { it.mimeType }

    fun providedBinaries(): List<String> =
        provides.filterIsInstance<Provide.Binary>().map { it.name }

    fun requires(): List<RelationItem> =
        relations.filter { it.kind == RelationKind.REQUIRES }.map { it.item }

    fun recommends(): List<RelationItem> =
        relations.filter { it.kind == RelationKind.RECOMMENDS }.map { it.item }

    fun supports(): List<RelationItem> =
        relations.filter { it.kind == RelationKind.SUPPORTS }.map { it.item }

    /** Creates a compact summary projection suitable for indexing without heavy payload retention. */
    fun toSummary(): ComponentSummary = ComponentSummary(
        id = id,
        type = type,
        rawType = rawType,
        mergeKind = mergeKind,
        priority = priority,
        name = name,
        summary = summary,
        developer = developer,
        projectGroup = projectGroup,
        projectLicense = projectLicense,
        packageNames = packageNames,
        sourcePackageName = sourcePackageName,
        bundles = bundles,
        launchables = launchables,
        categories = categories,
        keywords = keywords,
        icons = icons,
        extends = extends,
        replaces = replaces,
        suggests = suggests,
        providedMediaTypes = providedMediaTypes(),
        providedBinaries = providedBinaries(),
        origin = origin,
        origins = origins,
        scope = scope,
        format = format,
        sourcePaths = sources.mapNotNull { it.sourcePath },
        iconRootDirs = sources.flatMap { it.iconRootDirs }.distinct(),
    )
}

/**
 * Memory-efficient indexed projection of a [Component].
 * Omits heavy fields (full rich-text descriptions, full release changelogs, screenshots, custom maps)
 * so thousands of components can be indexed, searched, and filtered in a few megabytes of heap,
 * while full [Component] details are lazily loaded on demand and cached in an LRU cache.
 */
data class ComponentSummary(
    val id: String,
    val type: ComponentType,
    val rawType: String? = null,
    val mergeKind: MergeKind = MergeKind.NONE,
    val priority: Int = 0,
    val name: LocalizedMap<String> = LocalizedMap.empty(),
    val summary: LocalizedMap<String> = LocalizedMap.empty(),
    val developer: Developer = Developer(),
    val projectGroup: String? = null,
    val projectLicense: String? = null,
    val packageNames: List<String> = emptyList(),
    val sourcePackageName: String? = null,
    val bundles: List<Bundle> = emptyList(),
    val launchables: List<Launchable> = emptyList(),
    val categories: List<String> = emptyList(),
    val keywords: LocalizedMap<List<String>> = LocalizedMap.empty(),
    val icons: List<Icon> = emptyList(),
    val extends: List<String> = emptyList(),
    val replaces: List<String> = emptyList(),
    val suggests: List<SuggestionGroup> = emptyList(),
    val providedMediaTypes: List<String> = emptyList(),
    val providedBinaries: List<String> = emptyList(),
    val origin: String? = null,
    val origins: List<String> = emptyList(),
    val scope: MetadataScope = MetadataScope.CUSTOM,
    val format: MetadataFormat = MetadataFormat.CATALOG,
    val sourcePaths: List<Path> = emptyList(),
    val iconRootDirs: List<Path> = emptyList(),
) {
    fun localizedName(preference: LocalePreference = LocalePreference.DEFAULT): String =
        name.resolve(preference) ?: id

    fun localizedSummary(preference: LocalePreference = LocalePreference.DEFAULT): String? =
        summary.resolve(preference)

    fun localizedKeywords(preference: LocalePreference = LocalePreference.DEFAULT): List<String> =
        keywords.resolve(preference).orEmpty()
}

/**
 * Header and parsed result of a single AppStream XML document (Catalog or MetaInfo).
 */
data class CatalogDocument(
    val metadata: SourceMetadata,
    val components: List<Component>,
    val diagnostics: List<ParseDiagnostic> = emptyList(),
)
