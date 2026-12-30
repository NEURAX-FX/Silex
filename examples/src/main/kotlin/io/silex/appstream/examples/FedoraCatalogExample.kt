package io.silex.appstream.examples

import io.silex.appstream.AppStream
import io.silex.appstream.discovery.DiscoveryOptions
import io.silex.appstream.locale.LocaleFilter
import io.silex.appstream.locale.LocalePreference
import io.silex.appstream.media.IconResolver
import io.silex.appstream.merge.MergeStrategy
import io.silex.appstream.model.ComponentType
import io.silex.appstream.model.UrlType
import io.silex.appstream.parser.ParseMode
import io.silex.appstream.parser.ParserOptions
import io.silex.appstream.pool.AppStreamPool
import io.silex.appstream.pool.AppStreamQuery
import io.silex.appstream.pool.LoadingMode
import io.silex.appstream.pool.PoolOptions
import java.nio.file.Files
import java.nio.file.Paths

/**
 * End-to-end example inspecting live Fedora AppStream catalogs, Flatpak AppStream metadata,
 * and local MetaInfo XML files. Also serves as the GraalVM Native Image smoke-test entry point.
 *
 * Usage:
 *   ./gradlew :examples:run --args="search konsole"
 *   ./gradlew :examples:run --args="show org.kde.konsole.desktop"
 *   ./gradlew :examples:run --args="category AudioVideo"
 *   ./gradlew :examples:run --args="summary"
 */
fun main(args: Array<String>) {
    val localePref = LocalePreference.of("zh-CN", "en-US")
    val pool = AppStreamPool(
        PoolOptions(
            discoveryOptions = DiscoveryOptions.SYSTEM_DEFAULT,
            loadingMode = LoadingMode.LAZY,
            mergeStrategy = MergeStrategy.UNIFY_BY_ID,
            normalizeDesktopIds = true,
            localeFilter = LocaleFilter.forPreference(localePref),
            detailCacheCapacity = 128,
        )
    )

    val report = pool.refresh()
    println("=== Silex AppStream Pool (LAZY + LocaleFilter[zh-CN, en-US]) ===")
    println("Discovered sources : ${report.addedSources.size}")
    println("Merged components  : ${report.totalComponents}")
    println("Initial index time : ${report.durationMillis} ms")
    println("Diagnostics        : ${pool.diagnostics().size}")

    // Demonstrate incremental no-op refresh
    val refresh2 = pool.refresh()
    println("Incremental refresh: ${refresh2.durationMillis} ms (unchanged=${refresh2.unchangedSources.size}, affected=${refresh2.affectedKeys.size})")

    val command = args.firstOrNull()?.lowercase() ?: "summary"
    val arg = args.drop(1).joinToString(" ").trim()

    when (command) {
        "search" -> {
            val queryText = arg.ifEmpty { "terminal" }
            val result = pool.query(
                AppStreamQuery(
                    text = queryText,
                    types = setOf(ComponentType.DESKTOP_APPLICATION, ComponentType.CONSOLE_APPLICATION),
                    locale = localePref,
                    limit = 10,
                )
            )
            println("\nSearch '$queryText' (${result.totalMatches} matches, showing ${result.items.size}):")
            for ((item, score) in result.items) {
                val icon = IconResolver.resolveBest(item, preferredSizePx = 64)
                println("  [$score] ${item.id} | ${item.localizedName(localePref)} — ${item.localizedSummary(localePref).orEmpty()}")
                println("       pkgs=${item.packageNames} bundles=${item.bundles.map { "${it.type.specName}:${it.id}" }} icon=$icon")
            }
        }

        "show" -> {
            val targetId = arg.ifEmpty { "org.kde.konsole.desktop" }
            val comp = pool.getComponent(targetId)
            if (comp == null) {
                println("Component not found: $targetId")
                return
            }
            println("\n=== Component Detail: ${comp.id} ===")
            println("Name        : ${comp.localizedName(localePref)} (default: ${comp.name.defaultValue})")
            println("Summary     : ${comp.localizedSummary(localePref)}")
            println("Type        : ${comp.type} (origins=${comp.origins})")
            println("Developer   : ${comp.localizedDeveloperName(localePref)} (id=${comp.developer.id})")
            println("License     : ${comp.projectLicense} (metadata=${comp.metadataLicense})")
            println("Packages    : ${comp.packageNames} (src=${comp.sourcePackageName})")
            println("Bundles     : ${comp.bundles}")
            println("Categories  : ${comp.categories}")
            println("Homepage    : ${comp.url(UrlType.HOMEPAGE)}")
            println("Icons       : ${IconResolver.resolveAll(comp, 128).take(3)}")
            println("Screenshots : ${comp.screenshots.size} (default=${comp.defaultScreenshot()?.preferredSourceImage()?.url})")
            println("Releases    : ${comp.releases.size} (latest=${comp.latestRelease()?.version} @ ${comp.latestRelease()?.date ?: comp.latestRelease()?.timestamp})")
            println("Addons      : ${pool.getAddonsFor(comp.id).map { it.id }}")
            println("Description :\n${comp.localizedDescription(localePref)?.toPlainText()?.take(400).orEmpty()}")
            println("Cache stats : ${pool.cacheStats()}")
        }

        "category" -> {
            val category = arg.ifEmpty { "AudioVideo" }
            val res = pool.query(
                AppStreamQuery(
                    categories = setOf(category),
                    types = setOf(ComponentType.DESKTOP_APPLICATION),
                    locale = localePref,
                    limit = 15,
                )
            )
            println("\nCategory '$category' (${res.totalMatches} desktop apps, showing ${res.items.size}):")
            for (item in res.values) {
                println("  - ${item.id}: ${item.localizedName(localePref)} [${item.packageNames.joinToString()}]")
            }
        }

        "stream" -> {
            val fedoraCatalog = Paths.get("/usr/share/swcatalog/xml/fedora.xml.gz")
            if (!Files.isRegularFile(fedoraCatalog)) {
                println("Fedora catalog not found at $fedoraCatalog")
                return
            }
            val start = System.nanoTime()
            var count = 0
            val byType = LinkedHashMap<ComponentType, Int>()
            AppStream.streamFile(
                path = fedoraCatalog,
                options = ParserOptions(
                    localeFilter = LocaleFilter.DEFAULT_ONLY,
                    parseMode = ParseMode.SUMMARY_ONLY,
                ),
            ) { comp ->
                count++
                byType[comp.type] = (byType[comp.type] ?: 0) + 1
            }
            val ms = (System.nanoTime() - start) / 1_000_000L
            println("\nO(1) Streaming scan of $fedoraCatalog: $count components in ${ms}ms")
            byType.entries.sortedByDescending { it.value }.forEach { (t, c) ->
                println("  ${t.specName.padEnd(22)} $c")
            }
        }

        else -> {
            val topCategories = pool.categoryCounts().entries.sortedByDescending { it.value }.take(10)
            println("\nTop 10 categories:")
            for ((cat, cnt) in topCategories) {
                println("  ${cat.padEnd(20)} $cnt")
            }
            val sample = pool.getComponent("org.kde.konsole.desktop")
                ?: pool.allSummaries().firstOrNull { it.type == ComponentType.DESKTOP_APPLICATION }?.let { pool.getComponent(it.id) }
            if (sample != null) {
                println("\nSample lazily loaded component: ${sample.id} -> ${sample.localizedName(localePref)}")
                println("  Packages=${sample.packageNames}, Bundles=${sample.bundles.size}, Releases=${sample.releases.size}, Screenshots=${sample.screenshots.size}")
                // Second lookup demonstrates LRU cache hit
                pool.getComponent(sample.id)
                println("  Cache stats after 2nd lookup: ${pool.cacheStats()}")
            }
        }
    }
}
