package io.silex.appstream

import io.silex.appstream.discovery.AppStreamDiscovery
import io.silex.appstream.discovery.DiscoveredSource
import io.silex.appstream.discovery.DiscoveryOptions
import io.silex.appstream.locale.LocaleFilter
import io.silex.appstream.locale.LocalePreference
import io.silex.appstream.model.CatalogDocument
import io.silex.appstream.model.Component
import io.silex.appstream.model.ParseDiagnostic
import io.silex.appstream.model.SourceMetadata
import io.silex.appstream.parser.AppStreamXmlParser
import io.silex.appstream.parser.ParserOptions
import io.silex.appstream.pool.AppStreamPool
import io.silex.appstream.pool.LoadingMode
import io.silex.appstream.pool.PoolOptions
import java.nio.file.Path

/**
 * Convenience entry point for parsing and querying Linux AppStream metadata.
 */
object AppStream {

    /**
     * Opens and refreshes an [AppStreamPool] configured for standard Linux system, user,
     * Flatpak, and local MetaInfo directories.
     */
    fun openSystemPool(
        localePreference: LocalePreference? = null,
        loadingMode: LoadingMode = LoadingMode.LAZY,
        detailCacheCapacity: Int = 256,
    ): AppStreamPool {
        val filter = localePreference?.let { LocaleFilter.forPreference(it) } ?: LocaleFilter.ALL
        return AppStreamPool(
            PoolOptions(
                discoveryOptions = DiscoveryOptions.SYSTEM_DEFAULT,
                loadingMode = loadingMode,
                localeFilter = filter,
                detailCacheCapacity = detailCacheCapacity,
            )
        ).apply { refresh() }
    }

    fun discover(options: DiscoveryOptions = DiscoveryOptions.SYSTEM_DEFAULT): List<DiscoveredSource> =
        AppStreamDiscovery.discover(options)

    fun parseFile(
        path: Path,
        options: ParserOptions = ParserOptions.DEFAULT,
    ): CatalogDocument = AppStreamXmlParser().parseFile(path, options = options)

    fun streamFile(
        path: Path,
        options: ParserOptions = ParserOptions.DEFAULT,
        onDiagnostic: (ParseDiagnostic) -> Unit = {},
        onComponent: (Component) -> Unit,
    ): SourceMetadata = AppStreamXmlParser().streamFile(
        path = path,
        options = options,
        onDiagnostic = onDiagnostic,
        onComponent = onComponent,
    )
}
