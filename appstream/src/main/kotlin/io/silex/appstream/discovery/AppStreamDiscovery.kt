package io.silex.appstream.discovery

import io.silex.appstream.model.MetadataFormat
import io.silex.appstream.model.MetadataScope
import io.silex.appstream.model.SourceMetadata
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.Paths

/**
 * Fingerprint of a metadata file on disk used for incremental refresh change detection.
 */
data class SourceFingerprint(
    val path: Path,
    val lastModifiedMillis: Long,
    val sizeBytes: Long,
) {
    companion object {
        fun of(path: Path): SourceFingerprint? = runCatching {
            val attrs = Files.readAttributes(path, java.nio.file.attribute.BasicFileAttributes::class.java)
            if (!attrs.isRegularFile) return null
            SourceFingerprint(
                path = path.toAbsolutePath().normalize(),
                lastModifiedMillis = attrs.lastModifiedTime().toMillis(),
                sizeBytes = attrs.size(),
            )
        }.getOrNull()
    }
}

/**
 * Represents a discovered AppStream XML file ready for parsing.
 */
data class DiscoveredSource(
    val path: Path,
    val fingerprint: SourceFingerprint,
    val metadata: SourceMetadata,
    /** Deterministic order rank when two sources have identical XML priority. */
    val discoveryOrder: Int,
)

/**
 * Options controlling automatic discovery of Linux AppStream metadata directories.
 */
data class DiscoveryOptions(
    val includeSystemCatalogs: Boolean = true,
    val includeUserCatalogs: Boolean = true,
    val includeFlatpakSystemCatalogs: Boolean = true,
    val includeFlatpakUserCatalogs: Boolean = true,
    val includeSystemMetaInfo: Boolean = true,
    val includeUserMetaInfo: Boolean = true,
    val extraCatalogDirs: List<Path> = emptyList(),
    val extraCatalogFiles: List<Path> = emptyList(),
    val extraMetaInfoDirs: List<Path> = emptyList(),
    val extraMetaInfoFiles: List<Path> = emptyList(),
    /** Optional environment overrides (defaults to [System.getenv]). */
    val environment: Map<String, String> = System.getenv(),
    /** Optional filesystem root prefix (defaults to `/`; useful for chroots or tests). */
    val sysRoot: Path = Paths.get("/"),
    /** Optional home directory override (defaults to `user.home`). */
    val userHome: Path? = System.getProperty("user.home")?.let { Paths.get(it) },
) {
    companion object {
        val SYSTEM_DEFAULT = DiscoveryOptions()

        fun customOnly(
            catalogDirs: List<Path> = emptyList(),
            catalogFiles: List<Path> = emptyList(),
            metaInfoDirs: List<Path> = emptyList(),
            metaInfoFiles: List<Path> = emptyList(),
        ): DiscoveryOptions = DiscoveryOptions(
            includeSystemCatalogs = false,
            includeUserCatalogs = false,
            includeFlatpakSystemCatalogs = false,
            includeFlatpakUserCatalogs = false,
            includeSystemMetaInfo = false,
            includeUserMetaInfo = false,
            extraCatalogDirs = catalogDirs,
            extraCatalogFiles = catalogFiles,
            extraMetaInfoDirs = metaInfoDirs,
            extraMetaInfoFiles = metaInfoFiles,
        )
    }
}

/**
 * Discovers AppStream Catalog XML (plain & compressed), Flatpak AppStream catalogs,
 * and local MetaInfo/AppData XML files across standard freedesktop.org directories.
 */
object AppStreamDiscovery {

    private val CATALOG_SUFFIXES = listOf(
        ".xml", ".xml.gz", ".xml.xz", ".xml.bz2", ".xml.zst",
    )

    private val METAINFO_SUFFIXES = listOf(
        ".metainfo.xml", ".appdata.xml",
    )

    fun discover(options: DiscoveryOptions = DiscoveryOptions.SYSTEM_DEFAULT): List<DiscoveredSource> {
        val seenPaths = LinkedHashSet<Path>()
        val results = mutableListOf<DiscoveredSource>()
        var order = 0

        fun addFile(
            path: Path,
            format: MetadataFormat,
            scope: MetadataScope,
            defaultPriority: Int,
            originHint: String? = null,
            archHint: String? = null,
            iconRoots: List<Path> = emptyList(),
        ) {
            val normalized = path.toAbsolutePath().normalize()
            if (!seenPaths.add(normalized)) return
            val fp = SourceFingerprint.of(normalized) ?: return
            val meta = SourceMetadata(
                sourcePath = normalized,
                sourceLabel = normalized.toString(),
                format = format,
                scope = scope,
                origin = originHint,
                catalogPriority = defaultPriority,
                architecture = archHint,
                iconRootDirs = iconRoots.filter { Files.isDirectory(it) }.distinct(),
            )
            results.add(
                DiscoveredSource(
                    path = normalized,
                    fingerprint = fp,
                    metadata = meta,
                    discoveryOrder = order++,
                )
            )
        }

        fun scanCatalogDir(dir: Path, scope: MetadataScope, defaultPriority: Int) {
            if (!Files.isDirectory(dir)) return
            val iconRoot = dir.parent?.resolve("icons")
            val iconRoots = if (iconRoot != null && Files.isDirectory(iconRoot)) listOf(iconRoot) else emptyList()
            listSortedFiles(dir)
                .filter { isCatalogFileName(it.fileName.toString()) }
                .forEach { file ->
                    addFile(
                        path = file,
                        format = MetadataFormat.CATALOG,
                        scope = scope,
                        defaultPriority = defaultPriority,
                        iconRoots = iconRoots,
                    )
                }
        }

        fun scanMetaInfoDir(dir: Path, scope: MetadataScope, defaultPriority: Int) {
            if (!Files.isDirectory(dir)) return
            listSortedFiles(dir)
                .filter { isMetaInfoFileName(it.fileName.toString()) }
                .forEach { file ->
                    addFile(
                        path = file,
                        format = MetadataFormat.METAINFO,
                        scope = scope,
                        defaultPriority = defaultPriority,
                    )
                }
        }

        fun scanFlatpakAppstreamRoot(root: Path, scope: MetadataScope, defaultPriority: Int) {
            if (!Files.isDirectory(root)) return
            // Layout: <root>/<remote>/<arch>/active/appstream.xml[.gz|.xz|...] OR <root>/<remote>/<arch>/appstream.xml[.gz|...]
            listSortedDirs(root).forEach { remoteDir ->
                val remoteName = remoteDir.fileName.toString()
                listSortedDirs(remoteDir).forEach { archDir ->
                    val archName = archDir.fileName.toString()
                    val activeDir = archDir.resolve("active")
                    val candidateDir = if (Files.isDirectory(activeDir)) activeDir else archDir
                    val iconDir = candidateDir.resolve("icons")
                    val iconRoots = if (Files.isDirectory(iconDir)) listOf(iconDir) else emptyList()
                    listSortedFiles(candidateDir)
                        .filter { name ->
                            val fn = name.fileName.toString().lowercase()
                            fn.startsWith("appstream.") && isCatalogFileName(fn)
                        }
                        .forEach { file ->
                            addFile(
                                path = file,
                                format = MetadataFormat.CATALOG,
                                scope = scope,
                                defaultPriority = defaultPriority,
                                originHint = "flatpak:$remoteName",
                                archHint = archName,
                                iconRoots = iconRoots,
                            )
                        }
                }
            }
        }

        val xdgDataDirs = resolveXdgDataDirs(options)
        val xdgDataHome = resolveXdgDataHome(options)

        // 1. System Catalog XML (current swcatalog + legacy app-info, plus /var/cache & /var/lib)
        if (options.includeSystemCatalogs) {
            for (base in xdgDataDirs) {
                scanCatalogDir(base.resolve("swcatalog/xml"), MetadataScope.SYSTEM, defaultPriority = 0)
                scanCatalogDir(base.resolve("app-info/xmls"), MetadataScope.SYSTEM, defaultPriority = -10)
            }
            scanCatalogDir(resolveUnderRoot(options.sysRoot, "var/lib/swcatalog/xml"), MetadataScope.SYSTEM, defaultPriority = 5)
            scanCatalogDir(resolveUnderRoot(options.sysRoot, "var/cache/swcatalog/xml"), MetadataScope.SYSTEM, defaultPriority = 10)
            scanCatalogDir(resolveUnderRoot(options.sysRoot, "var/lib/app-info/xmls"), MetadataScope.SYSTEM, defaultPriority = -5)
            scanCatalogDir(resolveUnderRoot(options.sysRoot, "var/cache/app-info/xmls"), MetadataScope.SYSTEM, defaultPriority = 0)
        }

        // 2. Flatpak System Catalogs
        if (options.includeFlatpakSystemCatalogs) {
            scanFlatpakAppstreamRoot(
                resolveUnderRoot(options.sysRoot, "var/lib/flatpak/appstream"),
                MetadataScope.FLATPAK_SYSTEM,
                defaultPriority = 0,
            )
        }

        // 3. System MetaInfo XML (local installed metadata enriches catalog data)
        if (options.includeSystemMetaInfo) {
            for (base in xdgDataDirs) {
                scanMetaInfoDir(base.resolve("appdata"), MetadataScope.SYSTEM, defaultPriority = 15)
                scanMetaInfoDir(base.resolve("metainfo"), MetadataScope.SYSTEM, defaultPriority = 20)
            }
        }

        // 4. User Catalogs, Flatpak User Catalogs, and User MetaInfo
        if (xdgDataHome != null) {
            if (options.includeUserCatalogs) {
                scanCatalogDir(xdgDataHome.resolve("app-info/xmls"), MetadataScope.USER, defaultPriority = 25)
                scanCatalogDir(xdgDataHome.resolve("swcatalog/xml"), MetadataScope.USER, defaultPriority = 30)
            }
            if (options.includeFlatpakUserCatalogs) {
                scanFlatpakAppstreamRoot(
                    xdgDataHome.resolve("flatpak/appstream"),
                    MetadataScope.FLATPAK_USER,
                    defaultPriority = 30,
                )
            }
            if (options.includeUserMetaInfo) {
                scanMetaInfoDir(xdgDataHome.resolve("appdata"), MetadataScope.USER, defaultPriority = 35)
                scanMetaInfoDir(xdgDataHome.resolve("metainfo"), MetadataScope.USER, defaultPriority = 40)
            }
        }

        // 5. Caller-supplied custom paths
        for (dir in options.extraCatalogDirs) {
            scanCatalogDir(dir, MetadataScope.CUSTOM, defaultPriority = 50)
        }
        for (file in options.extraCatalogFiles) {
            val iconRoot = file.parent?.parent?.resolve("icons")
            addFile(
                path = file,
                format = MetadataFormat.CATALOG,
                scope = MetadataScope.CUSTOM,
                defaultPriority = 50,
                iconRoots = if (iconRoot != null && Files.isDirectory(iconRoot)) listOf(iconRoot) else emptyList(),
            )
        }
        for (dir in options.extraMetaInfoDirs) {
            scanMetaInfoDir(dir, MetadataScope.CUSTOM, defaultPriority = 55)
        }
        for (file in options.extraMetaInfoFiles) {
            addFile(
                path = file,
                format = MetadataFormat.METAINFO,
                scope = MetadataScope.CUSTOM,
                defaultPriority = 55,
            )
        }

        return results
    }

    private fun resolveXdgDataDirs(options: DiscoveryOptions): List<Path> {
        val raw = options.environment["XDG_DATA_DIRS"]?.takeIf { it.isNotBlank() }
        val dirs = if (raw != null) {
            raw.split(':')
                .map { it.trim() }
                .filter { it.isNotEmpty() }
                .map { relOrAbs ->
                    val p = Paths.get(relOrAbs)
                    if (options.sysRoot == Paths.get("/")) p
                    else resolveUnderRoot(options.sysRoot, relOrAbs.trimStart('/'))
                }
        } else {
            listOf(
                resolveUnderRoot(options.sysRoot, "usr/local/share"),
                resolveUnderRoot(options.sysRoot, "usr/share"),
            )
        }
        return dirs.distinct()
    }

    private fun resolveXdgDataHome(options: DiscoveryOptions): Path? {
        val envHome = options.environment["XDG_DATA_HOME"]?.takeIf { it.isNotBlank() }
        if (envHome != null) return Paths.get(envHome)
        val home = options.userHome ?: return null
        return home.resolve(".local/share")
    }

    private fun resolveUnderRoot(root: Path, relative: String): Path =
        root.resolve(relative).normalize()

    private fun listSortedFiles(dir: Path): List<Path> = runCatching {
        Files.list(dir).use { stream ->
            stream.filter { Files.isRegularFile(it) }
                .sorted(Comparator.comparing { it.fileName.toString() })
                .toList()
        }
    }.getOrDefault(emptyList())

    private fun listSortedDirs(dir: Path): List<Path> = runCatching {
        Files.list(dir).use { stream ->
            stream.filter { Files.isDirectory(it) }
                .sorted(Comparator.comparing { it.fileName.toString() })
                .toList()
        }
    }.getOrDefault(emptyList())

    fun isCatalogFileName(name: String): Boolean {
        val lower = name.lowercase()
        return CATALOG_SUFFIXES.any { lower.endsWith(it) }
    }

    fun isMetaInfoFileName(name: String): Boolean {
        val lower = name.lowercase()
        return METAINFO_SUFFIXES.any { lower.endsWith(it) }
    }
}
