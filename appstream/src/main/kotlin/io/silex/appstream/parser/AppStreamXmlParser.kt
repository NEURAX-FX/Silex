package io.silex.appstream.parser

import io.silex.appstream.io.DecompressorRegistry
import io.silex.appstream.io.XmlSanitizingInputStream
import io.silex.appstream.locale.LocaleFilter
import io.silex.appstream.locale.LocaleTag
import io.silex.appstream.locale.LocalizedMap
import io.silex.appstream.model.*
import java.io.InputStream
import java.nio.file.Path
import javax.xml.XMLConstants
import javax.xml.stream.XMLInputFactory
import javax.xml.stream.XMLStreamConstants
import javax.xml.stream.XMLStreamException
import javax.xml.stream.XMLStreamReader

/**
 * Streaming StAX parser for freedesktop.org AppStream Catalog XML (`.xml`, `.xml.gz`, `.xml.xz`,
 * `.xml.bz2`, `.xml.zst`) and local MetaInfo / AppData XML (`*.metainfo.xml`, `*.appdata.xml`).
 *
 * Design guarantees:
 * - Constant O(1) streaming memory per component (no DOM tree construction).
 * - Zero reflection, safe for GraalVM Native Image.
 * - XXE / external DTD resolution disabled.
 * - Resilient to unknown tags, invalid numbers, missing optional fields, namespaces,
 *   empty files, and malformed XML prologs.
 */
class AppStreamXmlParser(
    private val decompressors: DecompressorRegistry = DecompressorRegistry.DEFAULT,
) {
    private val xmlInputFactory: XMLInputFactory = createSafeXmlInputFactory()

    /**
     * Parses a local file (auto-detecting compression) into a [CatalogDocument].
     */
    fun parseFile(
        path: Path,
        sourceMetadata: SourceMetadata = SourceMetadata(
            sourcePath = path,
            sourceLabel = path.toString(),
        ),
        options: ParserOptions = ParserOptions.DEFAULT,
    ): CatalogDocument {
        val components = mutableListOf<Component>()
        val diagnostics = mutableListOf<ParseDiagnostic>()
        val enrichedMeta = decompressors.open(path).use { stream ->
            stream(
                input = stream,
                sourceMetadata = sourceMetadata.copy(
                    sourcePath = sourceMetadata.sourcePath ?: path,
                    sourceLabel = sourceMetadata.sourceLabel.ifEmpty { path.toString() },
                ),
                options = options,
                onDiagnostic = { diagnostics.add(it) },
                onComponent = { components.add(it) },
            )
        }
        return CatalogDocument(
            metadata = enrichedMeta,
            components = components,
            diagnostics = diagnostics,
        )
    }

    /**
     * Parses an [InputStream] (optionally compressed if [autoDecompress] is true) into a [CatalogDocument].
     */
    fun parseStream(
        input: InputStream,
        sourceMetadata: SourceMetadata = SourceMetadata(),
        options: ParserOptions = ParserOptions.DEFAULT,
        autoDecompress: Boolean = true,
        filenameHint: String? = null,
    ): CatalogDocument {
        val components = mutableListOf<Component>()
        val diagnostics = mutableListOf<ParseDiagnostic>()
        val effectiveInput = if (autoDecompress) {
            decompressors.open(input, filenameHint ?: sourceMetadata.sourcePath?.fileName?.toString())
        } else {
            input
        }
        val enrichedMeta = stream(
            input = effectiveInput,
            sourceMetadata = sourceMetadata,
            options = options,
            onDiagnostic = { diagnostics.add(it) },
            onComponent = { components.add(it) },
        )
        return CatalogDocument(
            metadata = enrichedMeta,
            components = components,
            diagnostics = diagnostics,
        )
    }

    /**
     * Streams components from a file directly into [onComponent] without accumulating a list in memory.
     */
    fun streamFile(
        path: Path,
        sourceMetadata: SourceMetadata = SourceMetadata(
            sourcePath = path,
            sourceLabel = path.toString(),
        ),
        options: ParserOptions = ParserOptions.DEFAULT,
        onDiagnostic: (ParseDiagnostic) -> Unit = {},
        onComponent: (Component) -> Unit,
    ): SourceMetadata = decompressors.open(path).use { decompressed ->
        stream(
            input = decompressed,
            sourceMetadata = sourceMetadata.copy(
                sourcePath = sourceMetadata.sourcePath ?: path,
                sourceLabel = sourceMetadata.sourceLabel.ifEmpty { path.toString() },
            ),
            options = options,
            onDiagnostic = onDiagnostic,
            onComponent = onComponent,
        )
    }

    /**
     * Core streaming pull-parser entry point. Expects an uncompressed XML [InputStream].
     * Returns [SourceMetadata] enriched with `<components>` root attributes when present.
     */
    fun stream(
        input: InputStream,
        sourceMetadata: SourceMetadata = SourceMetadata(),
        options: ParserOptions = ParserOptions.DEFAULT,
        onDiagnostic: (ParseDiagnostic) -> Unit = {},
        onComponent: (Component) -> Unit,
    ): SourceMetadata {
        val sanitized = XmlSanitizingInputStream(input)
        sanitized.ensureInitialized()
        if (sanitized.isEmptyDocument) {
            onDiagnostic(
                ParseDiagnostic(
                    severity = DiagnosticSeverity.WARNING,
                    source = sourceMetadata.sourceLabel,
                    message = "Empty XML document; skipping",
                )
            )
            return sourceMetadata
        }
        if (sanitized.prologRepaired) {
            onDiagnostic(
                ParseDiagnostic(
                    severity = DiagnosticSeverity.INFO,
                    source = sourceMetadata.sourceLabel,
                    message = "Repaired misplaced XML declaration after leading comments/whitespace",
                )
            )
        }

        val interner = if (options.deduplicateStrings) BoundedStringPool() else null
        var reader: XMLStreamReader? = null
        var currentMeta = sourceMetadata

        try {
            reader = xmlInputFactory.createXMLStreamReader(sanitized, "UTF-8")
            while (reader.hasNext()) {
                val event = reader.next()
                if (event != XMLStreamConstants.START_ELEMENT) continue

                when (reader.localName.lowercase()) {
                    "components" -> {
                        val origin = reader.attr("origin")?.takeIf { it.isNotBlank() }?.let { interner.intern(it) }
                        val version = reader.attr("version")?.takeIf { it.isNotBlank() }?.let { interner.intern(it) }
                        val priority = reader.attr("priority")?.toIntOrNull() ?: currentMeta.catalogPriority
                        val arch = reader.attr("architecture")?.takeIf { it.isNotBlank() }?.let { interner.intern(it) }
                        currentMeta = currentMeta.copy(
                            format = MetadataFormat.CATALOG,
                            origin = origin ?: currentMeta.origin,
                            catalogVersion = version,
                            catalogPriority = priority,
                            architecture = arch ?: currentMeta.architecture,
                        )
                        parseCatalogChildren(reader, currentMeta, options, interner, onDiagnostic, onComponent)
                        break
                    }
                    "component", "application" -> {
                        currentMeta = currentMeta.copy(format = MetadataFormat.METAINFO)
                        val component = parseComponentElement(reader, currentMeta, options, interner, onDiagnostic)
                        if (component != null) {
                            onComponent(component)
                        }
                        break
                    }
                    else -> {
                        onDiagnostic(
                            ParseDiagnostic(
                                severity = DiagnosticSeverity.WARNING,
                                source = currentMeta.sourceLabel,
                                message = "Unexpected root element <${reader.localName}>",
                                line = reader.location?.lineNumber,
                                column = reader.location?.columnNumber,
                            )
                        )
                        skipCurrentElement(reader)
                    }
                }
            }
        } catch (ex: XMLStreamException) {
            onDiagnostic(
                ParseDiagnostic(
                    severity = DiagnosticSeverity.ERROR,
                    source = currentMeta.sourceLabel,
                    message = "XML parse error: ${ex.message ?: ex.javaClass.simpleName}",
                    line = ex.location?.lineNumber,
                    column = ex.location?.columnNumber,
                )
            )
        } finally {
            runCatching { reader?.close() }
        }
        return currentMeta
    }

    private fun parseCatalogChildren(
        reader: XMLStreamReader,
        meta: SourceMetadata,
        options: ParserOptions,
        interner: BoundedStringPool?,
        onDiagnostic: (ParseDiagnostic) -> Unit,
        onComponent: (Component) -> Unit,
    ) {
        var depth = 1
        while (reader.hasNext() && depth > 0) {
            when (reader.next()) {
                XMLStreamConstants.START_ELEMENT -> {
                    val tag = reader.localName.lowercase()
                    if (depth == 1 && (tag == "component" || tag == "application")) {
                        val component = parseComponentElement(reader, meta, options, interner, onDiagnostic)
                        if (component != null) {
                            onComponent(component)
                        }
                    } else {
                        depth++
                    }
                }
                XMLStreamConstants.END_ELEMENT -> depth--
            }
        }
    }

    private fun parseComponentElement(
        reader: XMLStreamReader,
        meta: SourceMetadata,
        options: ParserOptions,
        interner: BoundedStringPool?,
        onDiagnostic: (ParseDiagnostic) -> Unit,
    ): Component? {
        val rawTypeAttr = reader.attr("type")?.trim()?.takeIf { it.isNotEmpty() }
        var componentType = ComponentType.parse(rawTypeAttr)
        var rawType = rawTypeAttr?.let { interner.intern(it) }
        val mergeKind = MergeKind.parse(reader.attr("merge"))
        val priorityAttr = reader.attr("priority")
        val priority = if (priorityAttr != null) {
            priorityAttr.toIntOrNull() ?: run {
                warn(onDiagnostic, meta, reader, "Invalid component priority '$priorityAttr'")
                meta.catalogPriority
            }
        } else {
            meta.catalogPriority
        }
        val dateEol = reader.attr("date_eol")?.trim()?.takeIf { it.isNotEmpty() }

        val targetIds = options.targetComponentIds
        val summaryOnly = options.parseMode == ParseMode.SUMMARY_ONLY
        val localeFilter = options.localeFilter

        var id: String? = null
        val names = LinkedHashMap<String, String>(4)
        val summaries = LinkedHashMap<String, String>(4)
        val descriptions = LinkedHashMap<String, RichText>(2)
        var developerId: String? = null
        val developerNames = LinkedHashMap<String, String>(2)
        var projectGroup: String? = null
        var metadataLicense: String? = null
        var projectLicense: String? = null
        var updateContact: String? = null

        val packageNames = mutableListOf<String>()
        var sourcePackageName: String? = null
        val bundles = mutableListOf<Bundle>()
        val launchables = mutableListOf<Launchable>()

        val categories = mutableListOf<String>()
        val keywordsByLocale = LinkedHashMap<String, MutableList<String>>(2)
        val compulsoryForDesktops = mutableListOf<String>()
        val kudos = mutableListOf<String>()
        val vetos = mutableListOf<String>()
        val tags = mutableListOf<Tag>()

        val icons = mutableListOf<Icon>()
        val screenshots = mutableListOf<Screenshot>()
        var branding: Branding? = null

        val releases = mutableListOf<Release>()
        var externalReleasesUrl: String? = null
        val urls = mutableListOf<ComponentUrl>()

        val provides = mutableListOf<Provide>()
        val relations = mutableListOf<Relation>()
        val extends = mutableListOf<String>()
        val replaces = mutableListOf<String>()
        val suggests = mutableListOf<SuggestionGroup>()

        val translations = mutableListOf<Translation>()
        val languages = mutableListOf<LanguageStatus>()
        val contentRatings = mutableListOf<ContentRating>()
        val agreements = mutableListOf<Agreement>()

        val custom = LinkedHashMap<String, String>()
        val unknownElements = if (options.captureUnknownElements) mutableListOf<UnknownElement>() else null

        while (reader.hasNext()) {
            val event = reader.next()
            if (event == XMLStreamConstants.END_ELEMENT) {
                break
            }
            if (event != XMLStreamConstants.START_ELEMENT) continue

            val tag = reader.localName.lowercase()

            // Early abort if filtering by targetComponentIds and <id> does not match
            if (tag == "id") {
                val legacyIdType = reader.attr("type")?.trim()?.takeIf { it.isNotEmpty() }
                if (rawTypeAttr == null && legacyIdType != null) {
                    componentType = ComponentType.parse(legacyIdType)
                    rawType = interner.intern(legacyIdType)
                }
                val parsedId = readElementTextTrimmed(reader)
                if (parsedId.isNotEmpty()) {
                    id = parsedId
                    if (targetIds != null && parsedId !in targetIds) {
                        // Skip the rest of this <component> immediately without allocating anything
                        skipRemainingChildren(reader)
                        return null
                    }
                }
                continue
            }

            when (tag) {
                "name" -> readLocalizedTextInto(reader, names, localeFilter, interner)
                "summary" -> readLocalizedTextInto(reader, summaries, localeFilter, interner)
                "description" -> {
                    if (summaryOnly) {
                        skipCurrentElement(reader)
                    } else {
                        parseDescriptionInto(reader, descriptions, localeFilter, interner)
                    }
                }
                "developer" -> {
                    val devId = reader.attr("id")?.trim()?.takeIf { it.isNotEmpty() }
                    if (devId != null) developerId = devId
                    parseDeveloperChildren(reader, developerNames, localeFilter, interner)
                }
                "developer_name" -> readLocalizedTextInto(reader, developerNames, localeFilter, interner)
                "project_group" -> readElementTextTrimmed(reader).takeIf { it.isNotEmpty() }?.let {
                    projectGroup = interner.intern(it)
                }
                "metadata_license" -> readElementTextTrimmed(reader).takeIf { it.isNotEmpty() }?.let {
                    metadataLicense = interner.intern(it)
                }
                "project_license", "licence" -> readElementTextTrimmed(reader).takeIf { it.isNotEmpty() }?.let {
                    projectLicense = interner.intern(it)
                }
                "update_contact", "updatecontact" -> readElementTextTrimmed(reader).takeIf { it.isNotEmpty() }?.let {
                    updateContact = it
                }
                "pkgname" -> readElementTextTrimmed(reader).takeIf { it.isNotEmpty() }?.let {
                    if (it !in packageNames) packageNames.add(it)
                }
                "source_pkgname" -> readElementTextTrimmed(reader).takeIf { it.isNotEmpty() }?.let {
                    sourcePackageName = it
                }
                "bundle" -> {
                    val rawBundleType = reader.attr("type")?.trim()
                    val runtime = reader.attr("runtime")?.trim()?.takeIf { it.isNotEmpty() }
                    val sdk = reader.attr("sdk")?.trim()?.takeIf { it.isNotEmpty() }
                    val value = readElementTextTrimmed(reader)
                    if (value.isNotEmpty()) {
                        bundles.add(
                            Bundle(
                                type = BundleType.parse(rawBundleType),
                                id = value,
                                runtime = runtime,
                                sdk = sdk,
                                rawType = rawBundleType?.let { interner.intern(it) },
                            )
                        )
                    }
                }
                "launchable" -> {
                    val rawLaunchType = reader.attr("type")?.trim()
                    val value = readElementTextTrimmed(reader)
                    if (value.isNotEmpty()) {
                        launchables.add(
                            Launchable(
                                type = LaunchableType.parse(rawLaunchType),
                                value = value,
                                rawType = rawLaunchType?.let { interner.intern(it) },
                            )
                        )
                    }
                }
                "categories" -> parseStringListChildren(reader, "category") { cat ->
                    val interned = interner.intern(cat)
                    if (interned !in categories) categories.add(interned)
                }
                "keywords" -> parseKeywords(reader, keywordsByLocale, localeFilter, interner)
                "compulsory_for_desktop" -> readElementTextTrimmed(reader).takeIf { it.isNotEmpty() }?.let {
                    val interned = interner.intern(it)
                    if (interned !in compulsoryForDesktops) compulsoryForDesktops.add(interned)
                }
                "kudos" -> {
                    if (summaryOnly) skipCurrentElement(reader)
                    else parseStringListChildren(reader, "kudo") { kudos.add(interner.intern(it)) }
                }
                "vetos" -> {
                    if (summaryOnly) skipCurrentElement(reader)
                    else parseStringListChildren(reader, "veto") { vetos.add(it) }
                }
                "tags" -> {
                    if (summaryOnly) skipCurrentElement(reader)
                    else parseTagsInto(reader, tags, interner)
                }
                "icon" -> {
                    val rawIconType = reader.attr("type")?.trim()
                    val width = reader.attr("width")?.toIntOrNull()
                    val height = reader.attr("height")?.toIntOrNull()
                    val scale = reader.attr("scale")?.toIntOrNull()?.takeIf { it > 0 } ?: 1
                    val value = readElementTextTrimmed(reader)
                    if (value.isNotEmpty()) {
                        icons.add(
                            Icon(
                                type = IconType.parse(rawIconType),
                                value = value,
                                width = width,
                                height = height,
                                scale = scale,
                                rawType = rawIconType?.let { interner.intern(it) },
                            )
                        )
                    }
                }
                "screenshots" -> {
                    if (summaryOnly) skipCurrentElement(reader)
                    else parseScreenshotsInto(reader, screenshots, localeFilter, interner)
                }
                "branding" -> {
                    if (summaryOnly) skipCurrentElement(reader)
                    else branding = parseBranding(reader, interner)
                }
                "releases" -> {
                    val relType = reader.attr("type")?.trim()?.lowercase()
                    val extUrl = reader.attr("url")?.trim()?.takeIf { it.isNotEmpty() }
                    if (relType == "external" && extUrl != null) {
                        externalReleasesUrl = extUrl
                    }
                    if (summaryOnly) {
                        skipCurrentElement(reader)
                    } else {
                        parseReleasesInto(reader, releases, localeFilter, interner, meta, onDiagnostic)
                    }
                }
                "url" -> {
                    val rawUrlType = reader.attr("type")?.trim()
                    val value = readElementTextTrimmed(reader)
                    if (value.isNotEmpty()) {
                        urls.add(
                            ComponentUrl(
                                type = UrlType.parse(rawUrlType),
                                url = value,
                                rawType = rawUrlType?.let { interner.intern(it) },
                            )
                        )
                    }
                }
                "provides" -> parseProvidesInto(reader, provides, interner, summaryOnly)
                "mimetypes" -> parseStringListChildren(reader, "mimetype") { mime ->
                    provides.add(Provide.MediaType(interner.intern(mime)))
                }
                "binaries" -> parseStringListChildren(reader, "binary") { bin ->
                    provides.add(Provide.Binary(bin))
                }
                "requires" -> {
                    if (summaryOnly) skipCurrentElement(reader)
                    else parseRelationsInto(reader, RelationKind.REQUIRES, relations, interner)
                }
                "recommends" -> {
                    if (summaryOnly) skipCurrentElement(reader)
                    else parseRelationsInto(reader, RelationKind.RECOMMENDS, relations, interner)
                }
                "supports" -> {
                    if (summaryOnly) skipCurrentElement(reader)
                    else parseRelationsInto(reader, RelationKind.SUPPORTS, relations, interner)
                }
                "extends" -> readElementTextTrimmed(reader).takeIf { it.isNotEmpty() }?.let {
                    if (it !in extends) extends.add(it)
                }
                "replaces" -> parseStringListChildren(reader, "id") { repId ->
                    if (repId !in replaces) replaces.add(repId)
                }
                "suggests" -> {
                    val sType = SuggestionType.parse(reader.attr("type"))
                    val ids = mutableListOf<String>()
                    parseStringListChildren(reader, "id") { ids.add(it) }
                    if (ids.isNotEmpty()) {
                        suggests.add(SuggestionGroup(type = sType, componentIds = ids))
                    }
                }
                "translation" -> {
                    if (summaryOnly) {
                        skipCurrentElement(reader)
                    } else {
                        val rawTrType = reader.attr("type")?.trim()
                        val sourceLocale = reader.attr("source_locale")?.trim()?.takeIf { it.isNotEmpty() }
                        val value = readElementTextTrimmed(reader)
                        if (value.isNotEmpty()) {
                            translations.add(
                                Translation(
                                    type = TranslationType.parse(rawTrType),
                                    id = value,
                                    sourceLocale = sourceLocale,
                                    rawType = rawTrType?.let { interner.intern(it) },
                                )
                            )
                        }
                    }
                }
                "languages" -> {
                    if (summaryOnly) skipCurrentElement(reader)
                    else parseLanguagesInto(reader, languages, interner)
                }
                "content_rating" -> {
                    if (summaryOnly) skipCurrentElement(reader)
                    else parseContentRating(reader, interner)?.let { contentRatings.add(it) }
                }
                "agreements" -> {
                    if (summaryOnly) skipCurrentElement(reader)
                    else parseAgreementsInto(reader, agreements, localeFilter, interner)
                }
                "custom", "metadata" -> {
                    if (summaryOnly) skipCurrentElement(reader)
                    else parseCustomValuesInto(reader, custom, interner)
                }
                else -> {
                    if (unknownElements != null) {
                        val attrs = readAllAttributes(reader)
                        val text = readElementTextTrimmed(reader).takeIf { it.isNotEmpty() }
                        unknownElements.add(UnknownElement(name = reader.localName, attributes = attrs, text = text))
                    } else {
                        skipCurrentElement(reader)
                    }
                }
            }
        }

        val finalId = id
        if (finalId.isNullOrBlank()) {
            warn(onDiagnostic, meta, reader, "Skipping <component> missing required <id> element")
            return null
        }

        // If targetComponentIds was specified and <id> wasn't seen until late (or not matched)
        if (targetIds != null && finalId !in targetIds) {
            return null
        }

        val keywordsMap = if (keywordsByLocale.isEmpty()) {
            LocalizedMap.empty()
        } else {
            val frozen = LinkedHashMap<String, List<String>>(keywordsByLocale.size)
            for ((k, v) in keywordsByLocale) {
                frozen[k] = v.toList()
            }
            LocalizedMap.fromMap(frozen)
        }

        return Component(
            id = finalId,
            type = componentType,
            rawType = rawType,
            mergeKind = mergeKind,
            priority = priority,
            dateEol = dateEol,
            name = LocalizedMap.fromMap(names),
            summary = LocalizedMap.fromMap(summaries),
            description = LocalizedMap.fromMap(descriptions),
            developer = Developer(id = developerId, name = LocalizedMap.fromMap(developerNames)),
            projectGroup = projectGroup,
            metadataLicense = metadataLicense,
            projectLicense = projectLicense,
            updateContact = updateContact,
            packageNames = packageNames,
            sourcePackageName = sourcePackageName,
            bundles = bundles,
            launchables = launchables,
            categories = categories,
            keywords = keywordsMap,
            compulsoryForDesktops = compulsoryForDesktops,
            kudos = kudos,
            vetos = vetos,
            tags = tags,
            icons = icons,
            screenshots = screenshots,
            branding = branding,
            releases = releases,
            externalReleasesUrl = externalReleasesUrl,
            urls = urls,
            provides = provides,
            relations = relations,
            extends = extends,
            replaces = replaces,
            suggests = suggests,
            translations = translations,
            languages = languages,
            contentRatings = contentRatings,
            agreements = agreements,
            custom = custom,
            unknownElements = unknownElements.orEmpty(),
            origin = meta.origin,
            origins = listOfNotNull(meta.origin),
            scope = meta.scope,
            format = meta.format,
            sources = listOf(meta),
        )
    }

    private fun parseDeveloperChildren(
        reader: XMLStreamReader,
        developerNames: MutableMap<String, String>,
        localeFilter: LocaleFilter,
        interner: BoundedStringPool?,
    ) {
        while (reader.hasNext()) {
            val event = reader.next()
            if (event == XMLStreamConstants.END_ELEMENT) break
            if (event != XMLStreamConstants.START_ELEMENT) continue
            if (reader.localName.equals("name", ignoreCase = true)) {
                readLocalizedTextInto(reader, developerNames, localeFilter, interner)
            } else {
                skipCurrentElement(reader)
            }
        }
    }

    /**
     * Parses `<description>` supporting BOTH:
     * - Catalog XML style: `<description xml:lang="de"><p>...</p></description>`
     * - MetaInfo XML style: `<description><p>En</p><p xml:lang="de">De</p><ul><li>A</li><li xml:lang="de">B</li></ul></description>`
     * Also tolerates non-standard `<P>`, Cyrillic `<р>`, and bare text inside `<description>`.
     */
    private fun parseDescriptionInto(
        reader: XMLStreamReader,
        target: MutableMap<String, RichText>,
        localeFilter: LocaleFilter,
        interner: BoundedStringPool?,
    ) {
        val outerRawLang = reader.xmlLang()
        val outerLocale = interner.intern(LocaleTag.normalize(outerRawLang))
        if (outerRawLang != null && !localeFilter.accept(outerLocale)) {
            skipCurrentElement(reader)
            return
        }

        val blocksByLocale = LinkedHashMap<String, MutableList<RichTextBlock>>(2)
        val looseText = StringBuilder()

        fun flushLooseText() {
            val normalized = collapseWhitespace(looseText.toString())
            looseText.setLength(0)
            if (normalized.isNotEmpty() && localeFilter.accept(outerLocale)) {
                blocksByLocale.getOrPut(outerLocale) { mutableListOf() }
                    .add(RichTextBlock.Paragraph(listOf(RichTextInline.Text(normalized))))
            }
        }

        while (reader.hasNext()) {
            val event = reader.next()
            when (event) {
                XMLStreamConstants.CHARACTERS, XMLStreamConstants.CDATA -> {
                    looseText.append(reader.text)
                }
                XMLStreamConstants.END_ELEMENT -> {
                    flushLooseText()
                    break
                }
                XMLStreamConstants.START_ELEMENT -> {
                    flushLooseText()
                    val childName = reader.localName
                    val lower = childName.lowercase()
                    when {
                        lower == "p" || childName == "р" || childName == "Р" -> {
                            val pLang = reader.xmlLang()
                            val locale = if (pLang != null) interner.intern(LocaleTag.normalize(pLang)) else outerLocale
                            if (!localeFilter.accept(locale)) {
                                skipCurrentElement(reader)
                            } else {
                                val inlines = parseInlineRichText(reader)
                                if (inlines.isNotEmpty()) {
                                    blocksByLocale.getOrPut(locale) { mutableListOf() }
                                        .add(RichTextBlock.Paragraph(inlines))
                                }
                            }
                        }
                        lower == "ul" || lower == "ol" -> {
                            val isOrdered = lower == "ol"
                            val listLang = reader.xmlLang()
                            val listDefaultLocale = if (listLang != null) interner.intern(LocaleTag.normalize(listLang)) else outerLocale
                            val itemsByLocale = LinkedHashMap<String, MutableList<ListItem>>(2)
                            while (reader.hasNext()) {
                                val ev = reader.next()
                                if (ev == XMLStreamConstants.END_ELEMENT) break
                                if (ev != XMLStreamConstants.START_ELEMENT) continue
                                if (reader.localName.equals("li", ignoreCase = true)) {
                                    val liLang = reader.xmlLang()
                                    val liLocale = if (liLang != null) interner.intern(LocaleTag.normalize(liLang)) else listDefaultLocale
                                    if (!localeFilter.accept(liLocale)) {
                                        skipCurrentElement(reader)
                                    } else {
                                        val inlines = parseInlineRichText(reader)
                                        if (inlines.isNotEmpty()) {
                                            itemsByLocale.getOrPut(liLocale) { mutableListOf() }
                                                .add(ListItem(inlines))
                                        }
                                    }
                                } else {
                                    skipCurrentElement(reader)
                                }
                            }
                            for ((loc, items) in itemsByLocale) {
                                val block = if (isOrdered) RichTextBlock.OrderedList(items) else RichTextBlock.UnorderedList(items)
                                blocksByLocale.getOrPut(loc) { mutableListOf() }.add(block)
                            }
                        }
                        else -> {
                            // Unknown inline/block element inside description: extract text gracefully
                            val fallbackText = collapseWhitespace(readElementTextTrimmed(reader))
                            if (fallbackText.isNotEmpty() && localeFilter.accept(outerLocale)) {
                                blocksByLocale.getOrPut(outerLocale) { mutableListOf() }
                                    .add(RichTextBlock.Paragraph(listOf(RichTextInline.Text(fallbackText))))
                            }
                        }
                    }
                }
            }
        }

        for ((loc, blocks) in blocksByLocale) {
            if (blocks.isNotEmpty()) {
                val existing = target[loc]
                target[loc] = if (existing == null) RichText(blocks) else RichText(existing.blocks + blocks)
            }
        }
    }

    /**
     * Parses inline content inside `<p>` or `<li>`: plain text, `<code>`, `<em>`, `<a href="...">`.
     */
    private fun parseInlineRichText(reader: XMLStreamReader): List<RichTextInline> {
        val inlines = mutableListOf<RichTextInline>()
        val textBuf = StringBuilder()

        fun flushText() {
            if (textBuf.isEmpty()) return
            val collapsed = collapseInlineWhitespace(textBuf.toString())
            textBuf.setLength(0)
            if (collapsed.isNotEmpty()) {
                inlines.add(RichTextInline.Text(collapsed))
            }
        }

        while (reader.hasNext()) {
            when (reader.next()) {
                XMLStreamConstants.CHARACTERS, XMLStreamConstants.CDATA -> textBuf.append(reader.text)
                XMLStreamConstants.END_ELEMENT -> {
                    flushText()
                    break
                }
                XMLStreamConstants.START_ELEMENT -> {
                    flushText()
                    when (reader.localName.lowercase()) {
                        "code" -> {
                            val code = readElementTextTrimmed(reader)
                            if (code.isNotEmpty()) inlines.add(RichTextInline.Code(code))
                        }
                        "em", "i", "b", "strong" -> {
                            val em = collapseWhitespace(readElementTextTrimmed(reader))
                            if (em.isNotEmpty()) inlines.add(RichTextInline.Emphasis(em))
                        }
                        "a" -> {
                            val href = reader.attr("href")?.trim().orEmpty()
                            val label = collapseWhitespace(readElementTextTrimmed(reader))
                            if (label.isNotEmpty() || href.isNotEmpty()) {
                                inlines.add(RichTextInline.Link(href = href, text = label))
                            }
                        }
                        else -> {
                            val nested = collapseWhitespace(readElementTextTrimmed(reader))
                            if (nested.isNotEmpty()) inlines.add(RichTextInline.Text(nested))
                        }
                    }
                }
            }
        }

        // Trim leading whitespace on first Text inline and trailing whitespace on last Text inline
        if (inlines.isNotEmpty()) {
            val first = inlines.first()
            if (first is RichTextInline.Text) {
                val trimmed = first.text.trimStart()
                if (trimmed.isEmpty()) inlines.removeAt(0) else inlines[0] = RichTextInline.Text(trimmed)
            }
        }
        if (inlines.isNotEmpty()) {
            val lastIdx = inlines.lastIndex
            val last = inlines[lastIdx]
            if (last is RichTextInline.Text) {
                val trimmed = last.text.trimEnd()
                if (trimmed.isEmpty()) inlines.removeAt(lastIdx) else inlines[lastIdx] = RichTextInline.Text(trimmed)
            }
        }
        return inlines
    }

    private fun parseKeywords(
        reader: XMLStreamReader,
        target: MutableMap<String, MutableList<String>>,
        localeFilter: LocaleFilter,
        interner: BoundedStringPool?,
    ) {
        val groupRawLang = reader.xmlLang()
        val groupLocale = interner.intern(LocaleTag.normalize(groupRawLang))
        if (groupRawLang != null && !localeFilter.accept(groupLocale)) {
            skipCurrentElement(reader)
            return
        }
        while (reader.hasNext()) {
            val event = reader.next()
            if (event == XMLStreamConstants.END_ELEMENT) break
            if (event != XMLStreamConstants.START_ELEMENT) continue
            if (reader.localName.equals("keyword", ignoreCase = true)) {
                val kwLang = reader.xmlLang()
                val locale = if (kwLang != null) interner.intern(LocaleTag.normalize(kwLang)) else groupLocale
                if (!localeFilter.accept(locale)) {
                    skipCurrentElement(reader)
                } else {
                    val kw = readElementTextTrimmed(reader)
                    if (kw.isNotEmpty()) {
                        val list = target.getOrPut(locale) { mutableListOf() }
                        if (kw !in list) list.add(kw)
                    }
                }
            } else {
                skipCurrentElement(reader)
            }
        }
    }

    private fun parseScreenshotsInto(
        reader: XMLStreamReader,
        target: MutableList<Screenshot>,
        localeFilter: LocaleFilter,
        interner: BoundedStringPool?,
    ) {
        while (reader.hasNext()) {
            val event = reader.next()
            if (event == XMLStreamConstants.END_ELEMENT) break
            if (event != XMLStreamConstants.START_ELEMENT) continue
            if (!reader.localName.equals("screenshot", ignoreCase = true)) {
                skipCurrentElement(reader)
                continue
            }

            val isDefault = reader.attr("type")?.equals("default", ignoreCase = true) == true
            val environment = reader.attr("environment")?.trim()?.takeIf { it.isNotEmpty() }
            val legacyWidth = reader.attr("width")?.toIntOrNull()
            val legacyHeight = reader.attr("height")?.toIntOrNull()
            val captions = LinkedHashMap<String, String>(2)
            val images = mutableListOf<ScreenshotImage>()
            val videos = mutableListOf<ScreenshotVideo>()
            val directText = StringBuilder()

            while (reader.hasNext()) {
                when (reader.next()) {
                    XMLStreamConstants.CHARACTERS, XMLStreamConstants.CDATA -> directText.append(reader.text)
                    XMLStreamConstants.END_ELEMENT -> break
                    XMLStreamConstants.START_ELEMENT -> {
                        when (reader.localName.lowercase()) {
                            "caption" -> readLocalizedTextInto(reader, captions, localeFilter, interner)
                            "image" -> {
                                val imgType = ImageType.parse(reader.attr("type"))
                                val w = reader.attr("width")?.toIntOrNull()
                                val h = reader.attr("height")?.toIntOrNull()
                                val scale = reader.attr("scale")?.toIntOrNull()?.takeIf { it > 0 } ?: 1
                                val lang = reader.xmlLang()?.let { interner.intern(LocaleTag.normalize(it)) }
                                val url = readElementTextTrimmed(reader)
                                if (url.isNotEmpty()) {
                                    images.add(
                                        ScreenshotImage(
                                            type = imgType,
                                            url = url,
                                            width = w,
                                            height = h,
                                            scale = scale,
                                            locale = lang,
                                        )
                                    )
                                }
                            }
                            "video" -> {
                                val container = reader.attr("container")?.trim()?.takeIf { it.isNotEmpty() }
                                val codec = reader.attr("codec")?.trim()?.takeIf { it.isNotEmpty() }
                                val w = reader.attr("width")?.toIntOrNull()
                                val h = reader.attr("height")?.toIntOrNull()
                                val lang = reader.xmlLang()?.let { interner.intern(LocaleTag.normalize(it)) }
                                val url = readElementTextTrimmed(reader)
                                if (url.isNotEmpty()) {
                                    videos.add(
                                        ScreenshotVideo(
                                            url = url,
                                            container = container,
                                            codec = codec,
                                            width = w,
                                            height = h,
                                            locale = lang,
                                        )
                                    )
                                }
                            }
                            else -> skipCurrentElement(reader)
                        }
                    }
                }
            }

            // Legacy AppData format: <screenshot>https://example.org/shot.png</screenshot>
            val directUrl = directText.toString().trim()
            if (images.isEmpty() && videos.isEmpty() && directUrl.isNotEmpty()) {
                images.add(
                    ScreenshotImage(
                        type = ImageType.SOURCE,
                        url = directUrl,
                        width = legacyWidth,
                        height = legacyHeight,
                    )
                )
            }

            if (images.isNotEmpty() || videos.isNotEmpty()) {
                target.add(
                    Screenshot(
                        isDefault = isDefault,
                        environment = environment,
                        caption = LocalizedMap.fromMap(captions),
                        images = images,
                        videos = videos,
                    )
                )
            }
        }
    }

    private fun parseReleasesInto(
        reader: XMLStreamReader,
        target: MutableList<Release>,
        localeFilter: LocaleFilter,
        interner: BoundedStringPool?,
        meta: SourceMetadata,
        onDiagnostic: (ParseDiagnostic) -> Unit,
    ) {
        while (reader.hasNext()) {
            val event = reader.next()
            if (event == XMLStreamConstants.END_ELEMENT) break
            if (event != XMLStreamConstants.START_ELEMENT) continue
            if (!reader.localName.equals("release", ignoreCase = true)) {
                skipCurrentElement(reader)
                continue
            }

            val version = reader.attr("version")?.trim().orEmpty()
            val relType = ReleaseType.parse(reader.attr("type"))
            val date = reader.attr("date")?.trim()?.takeIf { it.isNotEmpty() }
            val dateEol = reader.attr("date_eol")?.trim()?.takeIf { it.isNotEmpty() }
            val tsRaw = reader.attr("timestamp")?.trim()
            val timestamp = if (!tsRaw.isNullOrEmpty()) {
                tsRaw.toLongOrNull() ?: run {
                    warn(onDiagnostic, meta, reader, "Invalid release timestamp '$tsRaw'")
                    null
                }
            } else {
                null
            }
            val urgency = ReleaseUrgency.parse(reader.attr("urgency"))

            var url: String? = null
            val descriptions = LinkedHashMap<String, RichText>(2)
            val issues = mutableListOf<ReleaseIssue>()
            val artifacts = mutableListOf<ReleaseArtifact>()
            val tags = mutableListOf<Tag>()

            while (reader.hasNext()) {
                val ev = reader.next()
                if (ev == XMLStreamConstants.END_ELEMENT) break
                if (ev != XMLStreamConstants.START_ELEMENT) continue
                when (reader.localName.lowercase()) {
                    "url" -> readElementTextTrimmed(reader).takeIf { it.isNotEmpty() }?.let { url = it }
                    "description" -> parseDescriptionInto(reader, descriptions, localeFilter, interner)
                    "issues" -> parseReleaseIssuesInto(reader, issues, interner)
                    "artifacts" -> parseReleaseArtifactsInto(reader, artifacts, interner)
                    "tags" -> parseTagsInto(reader, tags, interner)
                    else -> skipCurrentElement(reader)
                }
            }

            if (version.isNotEmpty()) {
                target.add(
                    Release(
                        version = version,
                        type = relType,
                        date = date,
                        dateEol = dateEol,
                        timestamp = timestamp,
                        urgency = urgency,
                        url = url,
                        description = LocalizedMap.fromMap(descriptions),
                        issues = issues,
                        artifacts = artifacts,
                        tags = tags,
                    )
                )
            }
        }
    }

    private fun parseReleaseIssuesInto(
        reader: XMLStreamReader,
        target: MutableList<ReleaseIssue>,
        interner: BoundedStringPool?,
    ) {
        while (reader.hasNext()) {
            val ev = reader.next()
            if (ev == XMLStreamConstants.END_ELEMENT) break
            if (ev != XMLStreamConstants.START_ELEMENT) continue
            if (reader.localName.equals("issue", ignoreCase = true)) {
                val type = interner.intern(reader.attr("type")?.trim()?.ifEmpty { "generic" } ?: "generic")
                val url = reader.attr("url")?.trim()?.takeIf { it.isNotEmpty() }
                val id = readElementTextTrimmed(reader)
                if (id.isNotEmpty()) {
                    target.add(ReleaseIssue(type = type, id = id, url = url))
                }
            } else {
                skipCurrentElement(reader)
            }
        }
    }

    private fun parseReleaseArtifactsInto(
        reader: XMLStreamReader,
        target: MutableList<ReleaseArtifact>,
        interner: BoundedStringPool?,
    ) {
        while (reader.hasNext()) {
            val ev = reader.next()
            if (ev == XMLStreamConstants.END_ELEMENT) break
            if (ev != XMLStreamConstants.START_ELEMENT) continue
            if (!reader.localName.equals("artifact", ignoreCase = true)) {
                skipCurrentElement(reader)
                continue
            }

            val type = ArtifactType.parse(reader.attr("type"))
            val platform = reader.attr("platform")?.trim()?.takeIf { it.isNotEmpty() }?.let { interner.intern(it) }
            val bundleType = reader.attr("bundle")?.trim()?.takeIf { it.isNotEmpty() }?.let { interner.intern(it) }
            val locations = mutableListOf<String>()
            val checksums = mutableListOf<Checksum>()
            val sizes = mutableListOf<ArtifactSize>()
            var filename: String? = null

            while (reader.hasNext()) {
                val aev = reader.next()
                if (aev == XMLStreamConstants.END_ELEMENT) break
                if (aev != XMLStreamConstants.START_ELEMENT) continue
                when (reader.localName.lowercase()) {
                    "location" -> readElementTextTrimmed(reader).takeIf { it.isNotEmpty() }?.let { locations.add(it) }
                    "checksum" -> {
                        val csType = interner.intern(reader.attr("type")?.trim().orEmpty())
                        val value = readElementTextTrimmed(reader)
                        if (value.isNotEmpty()) checksums.add(Checksum(csType, value))
                    }
                    "size" -> {
                        val sizeType = interner.intern(reader.attr("type")?.trim().orEmpty())
                        val bytes = readElementTextTrimmed(reader).toLongOrNull()
                        if (bytes != null) sizes.add(ArtifactSize(sizeType, bytes))
                    }
                    "filename" -> readElementTextTrimmed(reader).takeIf { it.isNotEmpty() }?.let { filename = it }
                    else -> skipCurrentElement(reader)
                }
            }
            target.add(
                ReleaseArtifact(
                    type = type,
                    platform = platform,
                    bundleType = bundleType,
                    locations = locations,
                    checksums = checksums,
                    sizes = sizes,
                    filename = filename,
                )
            )
        }
    }

    private fun parseProvidesInto(
        reader: XMLStreamReader,
        target: MutableList<Provide>,
        interner: BoundedStringPool?,
        summaryOnly: Boolean,
    ) {
        while (reader.hasNext()) {
            val ev = reader.next()
            if (ev == XMLStreamConstants.END_ELEMENT) break
            if (ev != XMLStreamConstants.START_ELEMENT) continue
            val tag = reader.localName.lowercase()
            if (summaryOnly && tag !in SUMMARY_PROVIDE_TAGS) {
                skipCurrentElement(reader)
                continue
            }
            val attrs = if (tag == "firmware" || tag == "dbus") emptyMap() else readAllAttributesIfUnknown(reader, tag)
            val firmwareType = if (tag == "firmware") reader.attr("type")?.trim()?.takeIf { it.isNotEmpty() } else null
            val dbusType = if (tag == "dbus") reader.attr("type")?.trim()?.takeIf { it.isNotEmpty() } else null
            val value = readElementTextTrimmed(reader)
            if (value.isEmpty()) continue
            val provide: Provide = when (tag) {
                "binary" -> Provide.Binary(value)
                "library" -> Provide.Library(value)
                "mediatype", "mimetype" -> Provide.MediaType(interner.intern(value))
                "font" -> Provide.Font(value)
                "modalias" -> Provide.Modalias(value)
                "firmware" -> Provide.Firmware(firmwareType?.let { interner.intern(it) }, value)
                "python2" -> Provide.Python2(value)
                "python3" -> Provide.Python3(value)
                "dbus" -> Provide.DBus(dbusType?.let { interner.intern(it) }, value)
                "id" -> Provide.ComponentId(value)
                else -> Provide.Unknown(interner.intern(tag), value, attrs)
            }
            target.add(provide)
        }
    }

    private fun parseRelationsInto(
        reader: XMLStreamReader,
        kind: RelationKind,
        target: MutableList<Relation>,
        interner: BoundedStringPool?,
    ) {
        while (reader.hasNext()) {
            val ev = reader.next()
            if (ev == XMLStreamConstants.END_ELEMENT) break
            if (ev != XMLStreamConstants.START_ELEMENT) continue
            val tag = reader.localName.lowercase()
            val version = reader.attr("version")?.trim()?.takeIf { it.isNotEmpty() }
            val compare = VersionCompare.parse(reader.attr("compare"))
            val side = if (tag == "display_length") reader.attr("side")?.trim()?.takeIf { it.isNotEmpty() } else null
            val bandwidth = if (tag == "internet") reader.attr("bandwidth_mbitps")?.trim()?.toIntOrNull() else null
            val fwType = if (tag == "firmware") reader.attr("type")?.trim()?.takeIf { it.isNotEmpty() } else null
            val extraAttrs = if (tag !in KNOWN_RELATION_TAGS) readAllAttributes(reader) else emptyMap()
            val value = readElementTextTrimmed(reader)
            if (value.isEmpty()) continue

            val item: RelationItem = when (tag) {
                "id" -> RelationItem.ComponentId(id = value, version = version, compare = compare)
                "modalias" -> RelationItem.Modalias(value)
                "kernel" -> RelationItem.Kernel(name = interner.intern(value), version = version, compare = compare)
                "memory" -> value.toLongOrNull()?.let { RelationItem.Memory(it) }
                    ?: RelationItem.Unknown(tag, value, extraAttrs)
                "firmware" -> RelationItem.Firmware(type = fwType, value = value, version = version, compare = compare)
                "control" -> RelationItem.Control(interner.intern(value))
                "display_length" -> RelationItem.DisplayLength(value = value, side = side, compare = compare)
                "internet" -> RelationItem.Internet(connectivity = interner.intern(value), bandwidthMbitps = bandwidth)
                else -> RelationItem.Unknown(tag = interner.intern(tag), value = value, attributes = extraAttrs)
            }
            target.add(Relation(kind = kind, item = item))
        }
    }

    private fun parseBranding(reader: XMLStreamReader, interner: BoundedStringPool?): Branding? {
        val colors = mutableListOf<BrandColor>()
        while (reader.hasNext()) {
            val ev = reader.next()
            if (ev == XMLStreamConstants.END_ELEMENT) break
            if (ev != XMLStreamConstants.START_ELEMENT) continue
            if (reader.localName.equals("color", ignoreCase = true)) {
                val rawType = reader.attr("type")?.trim()
                val scheme = SchemePreference.parse(reader.attr("scheme_preference"))
                val value = readElementTextTrimmed(reader)
                if (value.isNotEmpty()) {
                    colors.add(
                        BrandColor(
                            type = BrandColorType.parse(rawType),
                            value = value,
                            schemePreference = scheme,
                            rawType = rawType?.let { interner.intern(it) },
                        )
                    )
                }
            } else {
                skipCurrentElement(reader)
            }
        }
        return if (colors.isEmpty()) null else Branding(colors)
    }

    private fun parseTagsInto(
        reader: XMLStreamReader,
        target: MutableList<Tag>,
        interner: BoundedStringPool?,
    ) {
        while (reader.hasNext()) {
            val ev = reader.next()
            if (ev == XMLStreamConstants.END_ELEMENT) break
            if (ev != XMLStreamConstants.START_ELEMENT) continue
            if (reader.localName.equals("tag", ignoreCase = true)) {
                val ns = interner.intern(reader.attr("namespace")?.trim().orEmpty())
                val value = readElementTextTrimmed(reader)
                if (value.isNotEmpty()) {
                    target.add(Tag(namespace = ns, value = interner.intern(value)))
                }
            } else {
                skipCurrentElement(reader)
            }
        }
    }

    private fun parseLanguagesInto(
        reader: XMLStreamReader,
        target: MutableList<LanguageStatus>,
        interner: BoundedStringPool?,
    ) {
        while (reader.hasNext()) {
            val ev = reader.next()
            if (ev == XMLStreamConstants.END_ELEMENT) break
            if (ev != XMLStreamConstants.START_ELEMENT) continue
            if (reader.localName.equals("lang", ignoreCase = true)) {
                val pct = reader.attr("percentage")?.trim()?.toIntOrNull()
                val loc = readElementTextTrimmed(reader)
                if (loc.isNotEmpty()) {
                    target.add(LanguageStatus(locale = interner.intern(LocaleTag.normalize(loc)), percentage = pct))
                }
            } else {
                skipCurrentElement(reader)
            }
        }
    }

    private fun parseContentRating(reader: XMLStreamReader, interner: BoundedStringPool?): ContentRating? {
        val type = interner.intern(reader.attr("type")?.trim()?.ifEmpty { "oars-1.1" } ?: "oars-1.1")
        val attrs = LinkedHashMap<String, RatingIntensity>()
        while (reader.hasNext()) {
            val ev = reader.next()
            if (ev == XMLStreamConstants.END_ELEMENT) break
            if (ev != XMLStreamConstants.START_ELEMENT) continue
            if (reader.localName.equals("content_attribute", ignoreCase = true)) {
                val id = reader.attr("id")?.trim()?.takeIf { it.isNotEmpty() }
                val intensity = RatingIntensity.parse(readElementTextTrimmed(reader))
                if (id != null) {
                    attrs[interner.intern(id)] = intensity
                }
            } else {
                skipCurrentElement(reader)
            }
        }
        return ContentRating(type = type, attributes = attrs)
    }

    private fun parseAgreementsInto(
        reader: XMLStreamReader,
        target: MutableList<Agreement>,
        localeFilter: LocaleFilter,
        interner: BoundedStringPool?,
    ) {
        while (reader.hasNext()) {
            val ev = reader.next()
            if (ev == XMLStreamConstants.END_ELEMENT) break
            if (ev != XMLStreamConstants.START_ELEMENT) continue
            if (!reader.localName.equals("agreement", ignoreCase = true)) {
                skipCurrentElement(reader)
                continue
            }
            val type = interner.intern(reader.attr("type")?.trim().orEmpty())
            val versionId = reader.attr("version_id")?.trim()?.takeIf { it.isNotEmpty() }
            val sections = mutableListOf<AgreementSection>()

            while (reader.hasNext()) {
                val sev = reader.next()
                if (sev == XMLStreamConstants.END_ELEMENT) break
                if (sev != XMLStreamConstants.START_ELEMENT) continue
                if (!reader.localName.equals("agreement_section", ignoreCase = true)) {
                    skipCurrentElement(reader)
                    continue
                }
                val secId = reader.attr("id")?.trim().orEmpty()
                val secNames = LinkedHashMap<String, String>(2)
                val secDescs = LinkedHashMap<String, RichText>(2)
                while (reader.hasNext()) {
                    val cev = reader.next()
                    if (cev == XMLStreamConstants.END_ELEMENT) break
                    if (cev != XMLStreamConstants.START_ELEMENT) continue
                    when (reader.localName.lowercase()) {
                        "name" -> readLocalizedTextInto(reader, secNames, localeFilter, interner)
                        "description" -> parseDescriptionInto(reader, secDescs, localeFilter, interner)
                        else -> skipCurrentElement(reader)
                    }
                }
                sections.add(
                    AgreementSection(
                        id = secId,
                        name = LocalizedMap.fromMap(secNames),
                        description = LocalizedMap.fromMap(secDescs),
                    )
                )
            }
            target.add(Agreement(type = type, versionId = versionId, sections = sections))
        }
    }

    private fun parseCustomValuesInto(
        reader: XMLStreamReader,
        target: MutableMap<String, String>,
        interner: BoundedStringPool?,
    ) {
        while (reader.hasNext()) {
            val ev = reader.next()
            if (ev == XMLStreamConstants.END_ELEMENT) break
            if (ev != XMLStreamConstants.START_ELEMENT) continue
            if (reader.localName.equals("value", ignoreCase = true)) {
                val key = reader.attr("key")?.trim()?.takeIf { it.isNotEmpty() }
                val value = readElementTextTrimmed(reader)
                if (key != null) {
                    target[interner.intern(key)] = value
                }
            } else {
                skipCurrentElement(reader)
            }
        }
    }

    private fun readLocalizedTextInto(
        reader: XMLStreamReader,
        target: MutableMap<String, String>,
        localeFilter: LocaleFilter,
        interner: BoundedStringPool?,
    ) {
        val rawLang = reader.xmlLang()
        val locale = interner.intern(LocaleTag.normalize(rawLang))
        if (!localeFilter.accept(locale)) {
            skipCurrentElement(reader)
            return
        }
        val text = collapseWhitespace(readElementTextTrimmed(reader))
        if (text.isNotEmpty()) {
            target[locale] = text
        }
    }

    private fun parseStringListChildren(
        reader: XMLStreamReader,
        childTagName: String,
        onItem: (String) -> Unit,
    ) {
        while (reader.hasNext()) {
            val ev = reader.next()
            if (ev == XMLStreamConstants.END_ELEMENT) break
            if (ev != XMLStreamConstants.START_ELEMENT) continue
            if (reader.localName.equals(childTagName, ignoreCase = true)) {
                val text = readElementTextTrimmed(reader)
                if (text.isNotEmpty()) onItem(text)
            } else {
                skipCurrentElement(reader)
            }
        }
    }

    private fun readElementTextTrimmed(reader: XMLStreamReader): String {
        val sb = StringBuilder()
        var depth = 1
        while (reader.hasNext() && depth > 0) {
            when (reader.next()) {
                XMLStreamConstants.CHARACTERS, XMLStreamConstants.CDATA -> sb.append(reader.text)
                XMLStreamConstants.START_ELEMENT -> depth++
                XMLStreamConstants.END_ELEMENT -> depth--
            }
        }
        return sb.toString().trim()
    }

    private fun skipCurrentElement(reader: XMLStreamReader) {
        var depth = 1
        while (reader.hasNext() && depth > 0) {
            when (reader.next()) {
                XMLStreamConstants.START_ELEMENT -> depth++
                XMLStreamConstants.END_ELEMENT -> depth--
            }
        }
    }

    private fun skipRemainingChildren(reader: XMLStreamReader) {
        skipCurrentElement(reader)
    }

    private fun readAllAttributes(reader: XMLStreamReader): Map<String, String> {
        val count = reader.attributeCount
        if (count == 0) return emptyMap()
        val map = LinkedHashMap<String, String>(count)
        for (i in 0 until count) {
            map[reader.getAttributeLocalName(i)] = reader.getAttributeValue(i)
        }
        return map
    }

    private fun readAllAttributesIfUnknown(reader: XMLStreamReader, tag: String): Map<String, String> =
        if (tag in KNOWN_PROVIDE_TAGS) emptyMap() else readAllAttributes(reader)

    private fun warn(
        onDiagnostic: (ParseDiagnostic) -> Unit,
        meta: SourceMetadata,
        reader: XMLStreamReader,
        message: String,
    ) {
        onDiagnostic(
            ParseDiagnostic(
                severity = DiagnosticSeverity.WARNING,
                source = meta.sourceLabel,
                message = message,
                line = reader.location?.lineNumber,
                column = reader.location?.columnNumber,
            )
        )
    }

    private fun XMLStreamReader.attr(name: String): String? {
        for (i in 0 until attributeCount) {
            if (getAttributeLocalName(i) == name) {
                return getAttributeValue(i)
            }
        }
        return null
    }

    private fun XMLStreamReader.xmlLang(): String? {
        for (i in 0 until attributeCount) {
            if (getAttributeLocalName(i) == "lang") {
                return getAttributeValue(i)
            }
        }
        return null
    }

    private fun BoundedStringPool?.intern(value: String): String =
        if (this == null) value else this.intern(value)

    companion object {
        private val SUMMARY_PROVIDE_TAGS = setOf("binary", "mediatype", "mimetype")
        private val KNOWN_PROVIDE_TAGS = setOf(
            "binary", "library", "mediatype", "mimetype", "font",
            "modalias", "firmware", "python2", "python3", "dbus", "id",
        )
        private val KNOWN_RELATION_TAGS = setOf(
            "id", "modalias", "kernel", "memory", "firmware",
            "control", "display_length", "internet",
        )

        private fun createSafeXmlInputFactory(): XMLInputFactory =
            XMLInputFactory.newInstance().apply {
                setProperty(XMLInputFactory.IS_NAMESPACE_AWARE, true)
                setProperty(XMLInputFactory.IS_COALESCING, false)
                setProperty(XMLInputFactory.SUPPORT_DTD, false)
                setProperty(XMLInputFactory.IS_SUPPORTING_EXTERNAL_ENTITIES, false)
                runCatching { setProperty(XMLConstants.ACCESS_EXTERNAL_DTD, "") }
                runCatching { setProperty(XMLConstants.ACCESS_EXTERNAL_SCHEMA, "") }
            }

        private fun collapseWhitespace(input: String): String {
            if (input.isEmpty()) return ""
            val sb = StringBuilder(input.length)
            var inSpace = true
            for (ch in input) {
                if (ch.isWhitespace()) {
                    if (!inSpace) {
                        sb.append(' ')
                        inSpace = true
                    }
                } else {
                    sb.append(ch)
                    inSpace = false
                }
            }
            if (sb.isNotEmpty() && sb[sb.length - 1] == ' ') {
                sb.setLength(sb.length - 1)
            }
            return sb.toString()
        }

        private fun collapseInlineWhitespace(input: String): String {
            if (input.isEmpty()) return ""
            val sb = StringBuilder(input.length)
            var inSpace = false
            for (ch in input) {
                if (ch.isWhitespace()) {
                    if (!inSpace) {
                        sb.append(' ')
                        inSpace = true
                    }
                } else {
                    sb.append(ch)
                    inSpace = false
                }
            }
            return sb.toString()
        }
    }
}

/**
 * Bounded per-parse string deduplication table avoiding JVM perm/metaspace interning
 * while shrinking duplicate locale, license, category, and MIME strings across thousands of components.
 */
internal class BoundedStringPool(private val maxEntries: Int = 8192) {
    private val pool = HashMap<String, String>(256)

    fun intern(value: String): String {
        if (value.isEmpty() || value.length > 128) return value
        pool[value]?.let { return it }
        if (pool.size < maxEntries) {
            pool[value] = value
        }
        return value
    }
}
