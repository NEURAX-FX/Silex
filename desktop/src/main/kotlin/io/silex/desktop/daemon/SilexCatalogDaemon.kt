package io.silex.desktop.daemon

import dev.nucleusframework.fswatcher.FsWatchBackendStrategy
import dev.nucleusframework.fswatcher.FsWatchDeliveryMode
import dev.nucleusframework.fswatcher.FsWatchEvent
import dev.nucleusframework.fswatcher.FsWatchRegistration
import dev.nucleusframework.fswatcher.FsWatcher
import dev.nucleusframework.fswatcher.FsWatcherConfig
import dev.nucleusframework.fswatcher.FsWatchers
import io.silex.appstream.cache.CacheStats
import io.silex.appstream.discovery.AppStreamDiscovery
import io.silex.appstream.discovery.DiscoveryOptions
import io.silex.appstream.locale.LocaleFilter
import io.silex.appstream.locale.LocalePreference
import io.silex.appstream.media.IconResolver
import io.silex.appstream.media.ResolvedIcon
import io.silex.appstream.merge.MergeStrategy
import io.silex.appstream.model.BundleType
import io.silex.appstream.model.Component
import io.silex.appstream.model.ComponentSummary
import io.silex.appstream.model.ComponentType
import io.silex.appstream.model.IconType
import io.silex.appstream.model.ParseDiagnostic
import io.silex.appstream.model.Screenshot
import io.silex.appstream.model.SourceMetadata
import io.silex.appstream.pool.AppStreamPool
import io.silex.appstream.pool.AppStreamQuery
import io.silex.appstream.pool.LoadingMode
import io.silex.appstream.pool.PoolOptions
import io.silex.appstream.pool.QueryResult
import io.silex.appstream.pool.RefreshReport
import io.silex.appstream.pool.ScoredItem
import io.silex.appstream.pool.SortOrder
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.nio.file.Files
import java.nio.file.Path
import java.time.Duration
import java.time.Instant

enum class DaemonStatus {
    STOPPED,
    INDEXING,
    WATCHING,
    IDLE,
    ERROR,
}

data class DaemonWatchLogEntry(
    val timestamp: Instant,
    val summary: String,
)

data class DaemonSnapshot(
    val status: DaemonStatus = DaemonStatus.STOPPED,
    val revision: Long = 0L,
    val totalComponents: Int = 0,
    val desktopAppCount: Int = 0,
    val sourceCount: Int = 0,
    val diagnosticsCount: Int = 0,
    val lastRefreshMillis: Long = 0L,
    val lastRefreshAffectedKeys: Int = 0,
    val watchedDirectories: List<Path> = emptyList(),
    val autoWatchEnabled: Boolean = true,
    val cacheStats: CacheStats = CacheStats(0, 0, 0, 0, 0),
    val topCategories: List<Pair<String, Int>> = emptyList(),
    val categoryCounts: Map<String, Int> = emptyMap(),
    val availableOrigins: List<String> = emptyList(),
    val loadedSources: List<SourceMetadata> = emptyList(),
    val recentEvents: List<DaemonWatchLogEntry> = emptyList(),
    val watcherUnavailable: Boolean = false,
    val lastError: String? = null,
)

/**
 * In-process AppStream metadata daemon bridging `:appstream` [AppStreamPool] with
 * Nucleus [FsWatchers]. Performs initial streaming indexing, watches standard Linux
 * AppStream directories for file changes, and triggers debounced incremental refreshes.
 */
class SilexCatalogDaemon(
    val localePreference: LocalePreference = LocalePreference.fromEnvironment().let { env ->
        if (env.preferred.isEmpty()) LocalePreference.of("zh-CN", "en-US") else env
    },
    private val discoveryOptions: DiscoveryOptions = DiscoveryOptions.SYSTEM_DEFAULT,
    private val detailCacheCapacity: Int = 128,
    private val debounceWindow: Duration = Duration.ofMillis(400),
    private val watcherBackend: FsWatchBackendStrategy = FsWatchBackendStrategy.Auto,
) : AutoCloseable {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val refreshMutex = Mutex()
    private val watcherMutex = Mutex()

    private val pool = AppStreamPool(
        PoolOptions(
            discoveryOptions = discoveryOptions,
            loadingMode = LoadingMode.LAZY,
            mergeStrategy = MergeStrategy.UNIFY_BY_ID,
            normalizeDesktopIds = true,
            localeFilter = LocaleFilter.forPreference(localePreference),
            detailCacheCapacity = detailCacheCapacity,
        )
    )

    private val _snapshot = MutableStateFlow(DaemonSnapshot())
    val snapshot: StateFlow<DaemonSnapshot> = _snapshot.asStateFlow()

    @Volatile
    private var autoWatch: Boolean = true
    private var watcher: FsWatcher? = null
    private var watcherJob: Job? = null
    private var watcherErrorJob: Job? = null
    private val registrations = mutableListOf<FsWatchRegistration>()

    fun start(enableAutoWatch: Boolean = true) {
        autoWatch = enableAutoWatch
        scope.launch {
            refreshNow(reason = "initial-index")
            if (autoWatch) {
                startWatching()
            }
        }
    }

    suspend fun startAndAwaitInitialIndex(enableAutoWatch: Boolean = true): RefreshReport {
        autoWatch = enableAutoWatch
        val report = refreshNow(reason = "initial-index")
        if (autoWatch) {
            startWatching()
        }
        return report
    }

    fun triggerRefresh(reason: String = "manual") {
        scope.launch {
            refreshNow(reason)
        }
    }

    fun setAutoWatch(enabled: Boolean) {
        autoWatch = enabled
        scope.launch {
            if (enabled) {
                startWatching()
            } else {
                stopWatching()
                _snapshot.value = _snapshot.value.copy(
                    autoWatchEnabled = false,
                    status = if (_snapshot.value.status == DaemonStatus.WATCHING) DaemonStatus.IDLE else _snapshot.value.status,
                )
            }
        }
    }

    suspend fun refreshNow(reason: String = "manual"): RefreshReport = refreshMutex.withLock {
        val prev = _snapshot.value
        _snapshot.value = prev.copy(status = DaemonStatus.INDEXING, lastError = null)
        return try {
            val report = withContext(Dispatchers.IO) { pool.refresh() }
            val catMap = pool.categoryCounts()
            val topCats = catMap
                .entries
                .sortedByDescending { it.value }
                .take(12)
                .map { it.key to it.value }
            val allSummaries = pool.allSummaries()
            val desktopCount = allSummaries.count {
                it.type == ComponentType.DESKTOP_APPLICATION || it.type == ComponentType.CONSOLE_APPLICATION
            }
            val sources = pool.loadedSources()
            val origins = sources.mapNotNull { it.origin?.takeIf(String::isNotBlank) }.distinct().sorted()

            val eventMsg = "Refresh ($reason): +${report.addedSources.size} ~${report.modifiedSources.size} " +
                "-${report.removedSources.size} (${report.durationMillis} ms, ${report.affectedKeys.size} keys)"
            val updatedLogs = (listOf(DaemonWatchLogEntry(Instant.now(), eventMsg)) + prev.recentEvents).take(MAX_LOG_ENTRIES)

            _snapshot.value = _snapshot.value.copy(
                status = if (autoWatch && watcher != null) DaemonStatus.WATCHING else DaemonStatus.IDLE,
                revision = prev.revision + 1L,
                totalComponents = report.totalComponents,
                desktopAppCount = desktopCount,
                sourceCount = sources.size,
                diagnosticsCount = pool.diagnostics().size,
                lastRefreshMillis = report.durationMillis,
                lastRefreshAffectedKeys = report.affectedKeys.size,
                autoWatchEnabled = autoWatch,
                cacheStats = pool.cacheStats(),
                topCategories = topCats,
                categoryCounts = catMap,
                availableOrigins = origins,
                loadedSources = sources,
                recentEvents = updatedLogs,
                lastError = null,
            )
            report
        } catch (t: Throwable) {
            val errLogs = (listOf(DaemonWatchLogEntry(Instant.now(), "Refresh error ($reason): ${t.message}")) + prev.recentEvents)
                .take(MAX_LOG_ENTRIES)
            _snapshot.value = prev.copy(
                status = DaemonStatus.ERROR,
                lastError = t.message ?: t.javaClass.simpleName,
                recentEvents = errLogs,
            )
            throw t
        }
    }

    fun query(
        text: String? = null,
        category: String? = null,
        types: Set<ComponentType> = emptySet(),
        origins: Set<String> = emptySet(),
        bundleTypes: Set<BundleType> = emptySet(),
        sortBy: SortOrder = SortOrder.RELEVANCE,
        offset: Int = 0,
        limit: Int = 80,
    ): QueryResult<ComponentSummary> {
        val q = AppStreamQuery(
            text = text?.takeIf { it.isNotBlank() },
            categories = if (category.isNullOrBlank()) emptySet() else setOf(category),
            types = types,
            origins = origins,
            bundleTypes = bundleTypes,
            locale = localePreference,
            sortBy = sortBy,
            offset = offset,
            limit = limit,
        )
        return pool.query(q)
    }

    /**
     * Selects visually rich desktop applications for the Discover hero & featured grid.
     * Prioritizes apps with resolved local icons, localized summaries, multiple sources
     * (e.g. RPM + Flatpak), and well-known desktop categories.
     */
    fun featuredApps(limit: Int = 18): List<ComponentSummary> {
        val candidates = pool.query(
            AppStreamQuery(
                types = setOf(ComponentType.DESKTOP_APPLICATION),
                locale = localePreference,
                sortBy = SortOrder.NAME_ASC,
                limit = 2000,
            )
        ).values
        if (candidates.isEmpty()) return emptyList()

        return candidates
            .asSequence()
            .filter { !it.localizedSummary(localePreference).isNullOrBlank() }
            // Resolving local icons touches the filesystem. Score once, not on every comparison.
            .map { summary ->
                var score = 0
                if (summary.id in CURATED_SPOTLIGHT_IDS) score += 120
                val bestIcon = IconResolver.resolveBest(summary, preferredSizePx = 128)
                when (bestIcon) {
                    is ResolvedIcon.LocalFile -> score += 60
                    is ResolvedIcon.StockThemeName -> score += 20
                    is ResolvedIcon.RemoteUrl -> score += 15
                    null -> Unit
                }
                if (summary.icons.any { it.type == IconType.CACHED && (it.width ?: 0) >= 128 }) score += 25
                if (summary.bundles.isNotEmpty() && summary.packageNames.isNotEmpty()) score += 30
                if (summary.origins.size >= 2) score += 15
                if (summary.categories.isNotEmpty()) score += 10
                if (summary.name.resolve(localePreference) != summary.name.defaultValue) score += 8
                ScoredItem(summary, score)
            }
            .sortedByDescending { it.score }
            .take(limit)
            .map { it.item }
            .toList()
    }

    fun getSummary(componentId: String): ComponentSummary? = pool.getSummary(componentId)

    internal fun applicationForPackage(name: String): ComponentSummary? =
        pool.getComponentsByPackage(name).firstOrNull { it.type == ComponentType.DESKTOP_APPLICATION }

    suspend fun loadComponentDetail(componentId: String): Component? = withContext(Dispatchers.IO) {
        val component = pool.getComponent(componentId)
        _snapshot.value = _snapshot.value.copy(cacheStats = pool.cacheStats())
        component
    }

    internal suspend fun loadBannerScreenshots(apps: List<ComponentSummary>): Map<String, Screenshot?> =
        withContext(Dispatchers.IO) {
            val details = pool.getComponents(apps.map { it.id })
            _snapshot.value = _snapshot.value.copy(cacheStats = pool.cacheStats())
            buildMap {
                for ((index, app) in apps.withIndex()) put(app.id, details[index]?.defaultScreenshot())
            }
        }

    fun getAddonsFor(componentId: String): List<ComponentSummary> = pool.getAddonsFor(componentId)

    fun getExtendedTargetsOf(componentId: String): List<ComponentSummary> = pool.getExtendedTargetsOf(componentId)

    fun getSuggestedFor(componentId: String): List<ComponentSummary> = pool.getSuggestedFor(componentId)

    fun getReplacedBy(componentId: String): List<ComponentSummary> = pool.getReplacedBy(componentId)

    fun diagnostics(): List<ParseDiagnostic> = pool.diagnostics()

    fun clearDetailCache() {
        pool.clearDetailCache()
        _snapshot.value = _snapshot.value.copy(cacheStats = pool.cacheStats())
    }

    private suspend fun startWatching() {
        watcherMutex.withLock {
            if (watcher != null) return
            val dirs = resolveWatchDirectories()
            if (dirs.isEmpty()) {
                _snapshot.value = _snapshot.value.copy(
                    status = DaemonStatus.IDLE,
                    watchedDirectories = emptyList(),
                    autoWatchEnabled = autoWatch,
                )
                return
            }

            val config = FsWatcherConfig(
                followSymlinks = true,
                backend = watcherBackend,
                deliveryMode = FsWatchDeliveryMode.Debounced(debounceWindow),
            )

            runCatching {
                val fsWatcher = FsWatchers.create(config)
                val watched = mutableListOf<Path>()
            for (dir in dirs) {
                try {
                    val reg = fsWatcher.watch(dir, recursive = false, name = dir.toString())
                    registrations.add(reg)
                    watched.add(dir)
                } catch (_: Throwable) {
                    // Ignore inaccessible directories
                }
            }
                watcher = fsWatcher
                watcherJob = scope.launch {
                    fsWatcher.events.collect { event ->
                        handleFsEvent(event)
                    }
                }
                watcherErrorJob = scope.launch {
                    fsWatcher.errors.collect { err ->
                        appendLog("Watcher warning: ${err.message}")
                    }
                }
                _snapshot.value = _snapshot.value.copy(
                    status = DaemonStatus.WATCHING,
                    watchedDirectories = watched,
                    autoWatchEnabled = true,
                    watcherUnavailable = false,
                )
                appendLog("Watching ${watched.size} AppStream directories")
            }.onFailure { err ->
                appendLog("Watcher unavailable (${err.message}); manual refresh active")
                _snapshot.value = _snapshot.value.copy(
                    status = DaemonStatus.IDLE,
                    watchedDirectories = emptyList(),
                    autoWatchEnabled = autoWatch,
                    watcherUnavailable = true,
                )
            }
        }
    }

    private suspend fun stopWatching() {
        watcherMutex.withLock {
            watcherJob?.cancel()
            watcherJob = null
            watcherErrorJob?.cancel()
            watcherErrorJob = null
            registrations.forEach { try { it.close() } catch (_: Throwable) {} }
            registrations.clear()
            try { watcher?.close() } catch (_: Throwable) {}
            watcher = null
            _snapshot.value = _snapshot.value.copy(
                watchedDirectories = emptyList(),
                watcherUnavailable = false,
            )
        }
    }

    private suspend fun handleFsEvent(event: FsWatchEvent) {
        val label = when (event) {
            is FsWatchEvent.Created -> "created:${event.path.fileName}"
            is FsWatchEvent.Modified -> "modified:${event.path.fileName}"
            is FsWatchEvent.Removed -> "removed:${event.path.fileName}"
            is FsWatchEvent.Moved -> "moved:${event.to.fileName}"
            is FsWatchEvent.Overflow -> "overflow"
            is FsWatchEvent.Other -> "change"
        }
        try {
            refreshNow(reason = "fs:$label")
        } catch (_: Throwable) {
            // Error is already captured in snapshot.lastError
        }
    }

    private fun resolveWatchDirectories(): List<Path> {
        val dirs = LinkedHashSet<Path>()
        // Directories of already-discovered sources
        for (src in AppStreamDiscovery.discover(discoveryOptions)) {
            src.path.parent?.takeIf { Files.isDirectory(it) }?.let { dirs.add(it.toAbsolutePath().normalize()) }
        }
        // Plus explicit extra dirs (even if initially empty)
        for (d in discoveryOptions.extraCatalogDirs + discoveryOptions.extraMetaInfoDirs) {
            if (Files.isDirectory(d)) dirs.add(d.toAbsolutePath().normalize())
        }
        return dirs.toList()
    }

    private fun appendLog(message: String) {
        val prev = _snapshot.value
        val updated = (listOf(DaemonWatchLogEntry(Instant.now(), message)) + prev.recentEvents).take(MAX_LOG_ENTRIES)
        _snapshot.value = prev.copy(recentEvents = updated)
    }

    override fun close() {
        watcherJob?.cancel()
        watcherErrorJob?.cancel()
        registrations.forEach { try { it.close() } catch (_: Throwable) {} }
        registrations.clear()
        try { watcher?.close() } catch (_: Throwable) {}
        watcher = null
        scope.cancel()
        _snapshot.value = _snapshot.value.copy(status = DaemonStatus.STOPPED, watchedDirectories = emptyList())
    }

    companion object {
        private const val MAX_LOG_ENTRIES = 20

        /** Well-known open-source desktop apps highlighted when present in the active catalog. */
        private val CURATED_SPOTLIGHT_IDS = setOf(
            "com.obsproject.Studio",
            "org.inkscape.Inkscape",
            "org.blender.Blender",
            "org.kde.krita",
            "org.kde.kdenlive",
            "org.gimp.GIMP",
            "org.videolan.VLC",
            "org.mozilla.firefox",
            "org.kde.konsole",
            "org.kde.konsole.desktop",
            "org.kde.dolphin",
            "org.kde.dolphin.desktop",
            "org.libreoffice.LibreOffice.writer",
            "com.github.johnfactotum.Foliate",
            "org.gnome.Builder",
        )
    }
}
