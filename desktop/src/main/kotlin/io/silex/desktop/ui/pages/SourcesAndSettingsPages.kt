package io.silex.desktop.ui.pages

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import io.silex.appstream.model.MetadataFormat
import io.silex.appstream.model.MetadataScope
import io.silex.appstream.model.SourceMetadata
import io.silex.desktop.daemon.DaemonSnapshot
import io.silex.desktop.daemon.DaemonStatus
import io.silex.desktop.media.StoreMediaLoader
import io.silex.desktop.state.CatalogViewMode
import androidx.compose.ui.draw.rotate
import io.silex.desktop.state.DesktopPreferences
import io.silex.desktop.state.PreferencesUpdate
import io.silex.desktop.theme.LocalReducedMotion
import io.silex.desktop.theme.StoreMotion
import io.silex.desktop.theme.StoreTokens
import io.silex.desktop.ui.components.DesktopActionButton
import io.silex.desktop.ui.components.InlineStatusBanner
import io.silex.desktop.ui.components.PlaceholderMessage
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.HorizontalDivider
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.SmallTitle
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.symbol.ArrowDown
import top.yukonga.miuix.kmp.icon.symbol.ChevronForward
import top.yukonga.miuix.kmp.icon.symbol.FilePackage
import top.yukonga.miuix.kmp.preference.ArrowPreference
import top.yukonga.miuix.kmp.preference.OverlayDropdownPreference
import top.yukonga.miuix.kmp.preference.SwitchPreference
import top.yukonga.miuix.kmp.symbol.rememberSymbolPainter
import top.yukonga.miuix.kmp.theme.ColorSchemeMode
import top.yukonga.miuix.kmp.theme.MiuixTheme
import top.yukonga.miuix.kmp.utils.overScrollVertical
import java.time.ZoneId
import java.time.format.DateTimeFormatter

private val logTimeFmt: DateTimeFormatter = DateTimeFormatter.ofPattern("HH:mm:ss")

private val colorModeOptions = listOf(
    ColorSchemeMode.System to "跟随系统",
    ColorSchemeMode.Light to "浅色",
    ColorSchemeMode.Dark to "深色",
    ColorSchemeMode.MonetSystem to "动态取色（跟随系统）",
    ColorSchemeMode.MonetLight to "动态取色（浅色）",
    ColorSchemeMode.MonetDark to "动态取色（深色）",
)

private val viewModeOptions = listOf(
    CatalogViewMode.GRID to "网格",
    CatalogViewMode.LIST to "列表",
)

private val shortcutRows = listOf(
    "Ctrl + F" to "搜索软件",
    "Ctrl + J" to "查看任务队列",
    "Ctrl + P" to "管理已安装软件",
    "Ctrl + U" to "检查更新",
    "Ctrl + I" to "导入 AppImage",
    "Alt + ← / →" to "后退 / 前进",
    "F5 / Ctrl + R" to "刷新软件目录",
    "Ctrl + 1 ~ 4" to "切换导航页面",
    "Esc" to "清空搜索或返回上一页",
)

/**
 * L2 Software Sources management page (strictly separated from L3 internal service diagnostics).
 */
@Composable
fun SourcesPage(
    transactions: io.silex.backend.Transactions,
    snapshot: DaemonSnapshot,
    listState: LazyListState,
    onRefreshNow: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = StoreTokens.colors()
    val groupedSources = remember(snapshot.loadedSources) {
        snapshot.loadedSources
            .groupBy { sourceDisplayName(it) }
            .entries
            .sortedBy { it.key }
    }

    Box(modifier = modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
        LazyColumn(
            state = listState,
            modifier = Modifier
                .widthIn(max = StoreTokens.Layout.formMaxWidth)
                .fillMaxSize()
                .overScrollVertical(),
            overscrollEffect = null,
            contentPadding = PaddingValues(
                horizontal = StoreTokens.Space.xl,
                vertical = StoreTokens.Space.xl,
            ),
            verticalArrangement = Arrangement.spacedBy(StoreTokens.Space.lg),
        ) {
            item(key = "sources-header") {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = "软件源",
                        style = MiuixTheme.textStyles.title2,
                        fontWeight = FontWeight.Bold,
                        color = colors.textPrimary,
                    )
                    DesktopActionButton(
                        text = if (snapshot.status == DaemonStatus.INDEXING) "正在刷新…" else "刷新目录",
                        onClick = onRefreshNow,
                        primary = true,
                        enabled = snapshot.status != DaemonStatus.INDEXING,
                    )
                }
            }

            if (snapshot.status == DaemonStatus.ERROR) {
                item(key = "sources-error") {
                    InlineStatusBanner(
                        message = "无法刷新软件目录，请检查软件源后重试。",
                        isError = true,
                        actionLabel = "重试",
                        onAction = onRefreshNow,
                    )
                }
            }

            item(key = "package-sources") { PackageSources(transactions) }
            if (groupedSources.isEmpty()) {
                item(key = "sources-empty") {
                    PlaceholderMessage(
                        icon = MiuixIcons.Symbol.FilePackage,
                        title = "未发现软件源",
                        explanation = "当前系统中没有可用的软件目录来源。",
                        actionLabel = "重新扫描",
                        onAction = onRefreshNow,
                    )
                }
            } else {
                item(key = "sources-list") {
                    Column(modifier = Modifier.fillMaxWidth()) {
                        HorizontalDivider()
                        groupedSources.forEachIndexed { idx, (name, entries) ->
                            if (idx > 0) HorizontalDivider()
                            val first = entries.first()
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(vertical = StoreTokens.Space.md),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Column(
                                    modifier = Modifier.weight(1f),
                                    verticalArrangement = Arrangement.spacedBy(2.dp),
                                ) {
                                    Text(
                                        text = name,
                                        style = MiuixTheme.textStyles.body1,
                                        fontWeight = FontWeight.Medium,
                                        color = colors.textPrimary,
                                    )
                                    Text(
                                        text = sourceKindLabel(first),
                                        style = MiuixTheme.textStyles.footnote1,
                                        color = colors.textMuted,
                                    )
                                }
                                Text(
                                    text = sourceScopeLabel(first.scope),
                                    style = MiuixTheme.textStyles.footnote1,
                                    color = colors.textMuted,
                                )
                            }
                        }
                        HorizontalDivider()
                    }
                }
            }
        }
    }
}

/**
 * Settings page aligned with DESIGN.md UX Writing & IA:
 * - Natural user-facing copy (zero framework/class/cache/shader implementation leaks)
 * - Clean preference groups for Browsing, Appearance, and Advanced (including Diagnostics entry)
 */
@Composable
fun SettingsPage(
    preferences: DesktopPreferences,
    runtimeShaderSupported: Boolean,
    smoothCornersActive: Boolean,
    onPreferencesChange: (PreferencesUpdate) -> Unit,
    onOpenDiagnostics: () -> Unit,
    listState: LazyListState,
    modifier: Modifier = Modifier,
) {
    val colors = StoreTokens.colors()
    var shortcutsExpanded by remember { mutableStateOf(false) }

    Box(modifier = modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
        LazyColumn(
            state = listState,
            modifier = Modifier
                .widthIn(max = StoreTokens.Layout.formMaxWidth)
                .fillMaxSize()
                .overScrollVertical(),
            overscrollEffect = null,
            contentPadding = PaddingValues(
                horizontal = StoreTokens.Space.xl,
                vertical = StoreTokens.Space.xl,
            ),
            verticalArrangement = Arrangement.spacedBy(StoreTokens.Space.md),
        ) {
            item(key = "settings-header") {
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(
                        text = "设置",
                        style = MiuixTheme.textStyles.title2,
                        fontWeight = FontWeight.Bold,
                        color = colors.textPrimary,
                    )
                    Text(
                        text = "所有更改将自动保存",
                        style = MiuixTheme.textStyles.footnote1,
                        color = colors.textMuted,
                    )
                }
            }

            item(key = "browsing-title") {
                SmallTitle(text = "浏览")
            }
            item(key = "browsing-card") {
                Card(modifier = Modifier.fillMaxWidth()) {
                    OverlayDropdownPreference(
                        title = "默认视图",
                        items = viewModeOptions.map { it.second },
                        selectedIndex = viewModeOptions.indexOfFirst { it.first == preferences.defaultViewMode }
                            .coerceAtLeast(0),
                        onSelectedIndexChange = { idx ->
                            val chosen = viewModeOptions[idx].first
                            onPreferencesChange { it.copy(defaultViewMode = chosen) }
                        },
                    )
                    SwitchPreference(
                        title = "仅显示常用应用",
                        summary = "隐藏字体、插件、编解码器等系统组件",
                        checked = preferences.desktopAppsOnlyByDefault,
                        onCheckedChange = { checked ->
                            onPreferencesChange { it.copy(desktopAppsOnlyByDefault = checked) }
                        },
                    )
                    SwitchPreference(
                        title = "显示在线截图",
                        summary = "在软件详情页显示在线截图",
                        checked = preferences.loadRemoteScreenshots,
                        onCheckedChange = { checked ->
                            onPreferencesChange { it.copy(loadRemoteScreenshots = checked) }
                        },
                    )
                    SwitchPreference(
                        title = "自动更新软件目录",
                        summary = "软件源变化时自动刷新列表",
                        checked = preferences.autoWatchDaemon,
                        onCheckedChange = { checked ->
                            onPreferencesChange { it.copy(autoWatchDaemon = checked) }
                        },
                    )
                }
            }

            item(key = "appearance-title") {
                SmallTitle(text = "外观")
            }
            item(key = "appearance-card") {
                Card(modifier = Modifier.fillMaxWidth()) {
                    OverlayDropdownPreference(
                        title = "外观模式",
                        items = colorModeOptions.map { it.second },
                        selectedIndex = colorModeOptions.indexOfFirst { it.first == preferences.colorSchemeMode }
                            .coerceAtLeast(0),
                        onSelectedIndexChange = { idx ->
                            val chosen = colorModeOptions[idx].first
                            onPreferencesChange { it.copy(colorSchemeMode = chosen) }
                        },
                    )
                    SwitchPreference(
                        title = "使用系统强调色",
                        checked = preferences.useSystemAccent,
                        onCheckedChange = { checked ->
                            onPreferencesChange { it.copy(useSystemAccent = checked) }
                        },
                    )
                    SwitchPreference(
                        title = "平滑圆角",
                        summary = if (runtimeShaderSupported) null else "当前环境不支持",
                        enabled = runtimeShaderSupported,
                        checked = smoothCornersActive,
                        onCheckedChange = { checked ->
                            onPreferencesChange { it.copy(smoothCorners = checked) }
                        },
                    )
                }
            }

            item(key = "advanced-title") {
                SmallTitle(text = "高级")
            }
            item(key = "advanced-card") {
                Card(modifier = Modifier.fillMaxWidth()) {
                    ArrowPreference(
                        title = "诊断",
                        summary = "查看目录索引、缓存与系统日志",
                        onClick = onOpenDiagnostics,
                    )
                    HorizontalDivider(modifier = Modifier.padding(horizontal = StoreTokens.Space.lg))
                    Column(modifier = Modifier.fillMaxWidth()) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .pointerHoverIcon(PointerIcon.Hand)
                                .clickable { shortcutsExpanded = !shortcutsExpanded }
                                .padding(horizontal = StoreTokens.Space.lg, vertical = 14.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = "键盘快捷键",
                                style = MiuixTheme.textStyles.body1,
                                color = colors.textPrimary,
                            )
                            val arrowRotation by StoreMotion.animateFloat(
                                targetValue = if (shortcutsExpanded) 90f else 0f,
                                label = "shortcuts-arrow-rotation",
                            )
                            Icon(
                                painter = rememberSymbolPainter(MiuixIcons.Symbol.ChevronForward),
                                contentDescription = null,
                                tint = colors.textMuted,
                                modifier = Modifier
                                    .size(16.dp)
                                    .rotate(arrowRotation),
                            )
                        }
                        val reducedMotion = LocalReducedMotion.current
                        AnimatedVisibility(
                            visible = shortcutsExpanded,
                            enter = StoreMotion.Transitions.disclosureEnter(reducedMotion),
                            exit = StoreMotion.Transitions.disclosureExit(reducedMotion),
                        ) {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(
                                        start = StoreTokens.Space.lg,
                                        end = StoreTokens.Space.lg,
                                        bottom = StoreTokens.Space.md,
                                    ),
                                verticalArrangement = Arrangement.spacedBy(StoreTokens.Space.xs),
                            ) {
                                shortcutRows.forEach { (keys, action) ->
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                    ) {
                                        Text(
                                            text = action,
                                            style = MiuixTheme.textStyles.footnote1,
                                            color = colors.textSecondary,
                                        )
                                        Text(
                                            text = keys,
                                            style = MiuixTheme.textStyles.footnote1.copy(fontFamily = FontFamily.Monospace),
                                            color = colors.textMuted,
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

/**
 * L3 System Diagnostics page, reachable strictly via Settings -> Advanced -> Diagnostics.
 * Houses file watching, index timing, component counts, cache hit rates, parse diagnostics,
 * and refresh logs in structured desktop tables (not SaaS KPI cards).
 */
@Composable
fun DiagnosticsPage(
    snapshot: DaemonSnapshot,
    mediaLoader: StoreMediaLoader,
    listState: LazyListState,
    onRefreshNow: () -> Unit,
    onClearCaches: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = StoreTokens.colors()
    val detailStats = snapshot.cacheStats
    val iconStats = mediaLoader.iconCacheStats()

    Box(modifier = modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
        LazyColumn(
            state = listState,
            modifier = Modifier
                .widthIn(max = StoreTokens.Layout.formMaxWidth)
                .fillMaxSize()
                .overScrollVertical(),
            overscrollEffect = null,
            contentPadding = PaddingValues(
                horizontal = StoreTokens.Space.xl,
                vertical = StoreTokens.Space.xl,
            ),
            verticalArrangement = Arrangement.spacedBy(StoreTokens.Space.lg),
        ) {
            item(key = "diag-header") {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = "诊断",
                        style = MiuixTheme.textStyles.title2,
                        fontWeight = FontWeight.Bold,
                        color = colors.textPrimary,
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(StoreTokens.Space.sm)) {
                        DesktopActionButton(
                            text = "清空缓存",
                            onClick = onClearCaches,
                        )
                        DesktopActionButton(
                            text = if (snapshot.status == DaemonStatus.INDEXING) "刷新中…" else "立即刷新",
                            onClick = onRefreshNow,
                            primary = true,
                            enabled = snapshot.status != DaemonStatus.INDEXING,
                        )
                    }
                }
            }

            snapshot.lastError?.let { err ->
                item(key = "diag-error") {
                    InlineStatusBanner(
                        message = "最近一次刷新失败：$err",
                        isError = true,
                        actionLabel = "重试",
                        onAction = onRefreshNow,
                    )
                }
            }

            item(key = "diag-index") {
                Column(verticalArrangement = Arrangement.spacedBy(StoreTokens.Space.sm)) {
                    Text(
                        text = "目录索引",
                        style = MiuixTheme.textStyles.title4,
                        fontWeight = FontWeight.SemiBold,
                        color = colors.textPrimary,
                    )
                    HorizontalDivider()
                    DiagnosticRow(
                        label = "运行状态",
                        value = when (snapshot.status) {
                            DaemonStatus.WATCHING -> "自动监听中"
                            DaemonStatus.INDEXING -> "正在索引"
                            DaemonStatus.IDLE -> "就绪"
                            DaemonStatus.ERROR -> "异常"
                            DaemonStatus.STOPPED -> "已停止"
                        },
                    )
                    DiagnosticRow("刷新耗时", "${snapshot.lastRefreshMillis} ms（修订 #${snapshot.revision}）")
                    DiagnosticRow("已索引组件", "${snapshot.totalComponents} 项（常用应用 ${snapshot.desktopAppCount} 项）")
                    DiagnosticRow("元数据文件", "${snapshot.sourceCount} 份")
                    DiagnosticRow("解析警告与异常", "${snapshot.diagnosticsCount} 条")
                }
            }

            item(key = "diag-cache") {
                Column(verticalArrangement = Arrangement.spacedBy(StoreTokens.Space.sm)) {
                    Text(
                        text = "缓存统计",
                        style = MiuixTheme.textStyles.title4,
                        fontWeight = FontWeight.SemiBold,
                        color = colors.textPrimary,
                    )
                    HorizontalDivider()
                    DiagnosticRow(
                        label = "详情缓存",
                        value = "${detailStats.size} / ${detailStats.capacity} · 命中 ${detailStats.hits} / 未命中 ${detailStats.misses}（${"%.1f%%".format(detailStats.hitRate * 100.0)}）",
                    )
                    DiagnosticRow(
                        label = "图标缓存",
                        value = "${iconStats.size} / ${iconStats.capacity} · 命中 ${iconStats.hits} / 未命中 ${iconStats.misses}（${"%.1f%%".format(iconStats.hitRate * 100.0)}）",
                    )
                }
            }

            item(key = "diag-watch") {
                Column(verticalArrangement = Arrangement.spacedBy(StoreTokens.Space.sm)) {
                    Text(
                        text = "目录监听（${snapshot.watchedDirectories.size}）",
                        style = MiuixTheme.textStyles.title4,
                        fontWeight = FontWeight.SemiBold,
                        color = colors.textPrimary,
                    )
                    HorizontalDivider()
                    if (snapshot.watchedDirectories.isEmpty()) {
                        Text(
                            text = when {
                                !snapshot.autoWatchEnabled -> "已在设置中关闭自动目录更新"
                                snapshot.watcherUnavailable -> "无法自动刷新软件目录，请手动刷新"
                                else -> "暂无监听目录"
                            },
                            style = MiuixTheme.textStyles.body2,
                            color = colors.textMuted,
                        )
                    } else {
                        snapshot.watchedDirectories.forEach { dir ->
                            Text(
                                text = dir.toString(),
                                style = MiuixTheme.textStyles.footnote1.copy(fontFamily = FontFamily.Monospace),
                                color = colors.textSecondary,
                            )
                        }
                    }
                }
            }

            item(key = "diag-logs") {
                Column(verticalArrangement = Arrangement.spacedBy(StoreTokens.Space.sm)) {
                    Text(
                        text = "刷新日志",
                        style = MiuixTheme.textStyles.title4,
                        fontWeight = FontWeight.SemiBold,
                        color = colors.textPrimary,
                    )
                    HorizontalDivider()
                    if (snapshot.recentEvents.isEmpty()) {
                        Text(
                            text = "暂无记录",
                            style = MiuixTheme.textStyles.body2,
                            color = colors.textMuted,
                        )
                    } else {
                        snapshot.recentEvents.forEach { entry ->
                            val ts = logTimeFmt.format(entry.timestamp.atZone(ZoneId.systemDefault()))
                            Text(
                                text = "[$ts] ${entry.summary}",
                                style = MiuixTheme.textStyles.footnote1.copy(fontFamily = FontFamily.Monospace),
                                color = colors.textSecondary,
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun DiagnosticRow(label: String, value: String) {
    val colors = StoreTokens.colors()
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 2.dp),
        horizontalArrangement = Arrangement.spacedBy(StoreTokens.Space.lg),
        verticalAlignment = Alignment.Top,
    ) {
        Text(
            text = label,
            style = MiuixTheme.textStyles.body2,
            color = colors.textMuted,
            modifier = Modifier.width(120.dp),
        )
        Text(
            text = value,
            style = MiuixTheme.textStyles.body2,
            color = colors.textPrimary,
            modifier = Modifier.weight(1f),
        )
    }
}

private fun sourceDisplayName(src: SourceMetadata): String {
    val rawOrigin = src.origin?.takeIf(String::isNotBlank)
    return when {
        rawOrigin != null -> rawOrigin
        src.format == MetadataFormat.METAINFO -> "本地已安装应用"
        else -> "系统软件源"
    }
}

private fun sourceKindLabel(src: SourceMetadata): String = when {
    src.scope == MetadataScope.FLATPAK_SYSTEM || src.scope == MetadataScope.FLATPAK_USER -> "Flatpak 软件仓库"
    src.format == MetadataFormat.METAINFO -> "本机已安装软件描述"
    else -> "系统软件仓库"
}

private fun sourceScopeLabel(scope: MetadataScope): String = when (scope) {
    MetadataScope.SYSTEM, MetadataScope.FLATPAK_SYSTEM -> "系统级"
    MetadataScope.USER, MetadataScope.FLATPAK_USER -> "当前用户"
    MetadataScope.CUSTOM -> "自定义"
}
