package io.silex.desktop.ui.pages

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import io.silex.appstream.model.BundleType
import io.silex.appstream.model.ComponentSummary
import io.silex.appstream.model.ComponentType
import io.silex.appstream.pool.SortOrder
import io.silex.desktop.daemon.DaemonSnapshot
import io.silex.desktop.daemon.SilexCatalogDaemon
import io.silex.desktop.media.StoreMediaLoader
import io.silex.desktop.state.CatalogFilter
import io.silex.desktop.state.CatalogViewMode
import io.silex.desktop.theme.LocalReducedMotion
import io.silex.desktop.theme.StoreMotion
import io.silex.desktop.theme.StoreTokens
import io.silex.desktop.ui.components.AppListRow
import io.silex.desktop.ui.components.DesktopActionButton
import io.silex.desktop.ui.components.FilterOptionChip
import io.silex.desktop.ui.components.InsetHairlineDivider
import io.silex.desktop.ui.components.PlaceholderMessage
import io.silex.desktop.ui.components.ResponsiveAppGridChunk
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.symbol.Filter
import top.yukonga.miuix.kmp.icon.symbol.GridView
import top.yukonga.miuix.kmp.icon.symbol.ListView
import top.yukonga.miuix.kmp.icon.symbol.Search
import top.yukonga.miuix.kmp.squircle.squircleSurface
import top.yukonga.miuix.kmp.symbol.VariableSymbol
import top.yukonga.miuix.kmp.symbol.rememberSymbolPainter
import top.yukonga.miuix.kmp.theme.MiuixTheme
import top.yukonga.miuix.kmp.utils.overScrollVertical

private val filterableTypes: List<Pair<ComponentType, String>> = listOf(
    ComponentType.DESKTOP_APPLICATION to "桌面应用",
    ComponentType.CONSOLE_APPLICATION to "命令行工具",
    ComponentType.ADDON to "扩展插件",
    ComponentType.FONT to "字体",
    ComponentType.CODEC to "编解码器",
    ComponentType.RUNTIME to "运行库",
    ComponentType.INPUT_METHOD to "输入法",
)

private val sortOptions: List<Pair<SortOrder, String>> = listOf(
    SortOrder.RELEVANCE to "相关度",
    SortOrder.NAME_ASC to "名称 A→Z",
    SortOrder.NAME_DESC to "名称 Z→A",
)

/**
 * Shared Category / All Apps / Search results page:
 * - Simple by default: clean Grid view, concise header, no unnecessary borders or technical jargon.
 * - Powerful when needed: List view toggle, sort switcher, and collapsible filter panel.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun CatalogBrowsePage(
    title: String,
    searchQuery: String?,
    categoryId: String?,
    daemon: SilexCatalogDaemon,
    snapshot: DaemonSnapshot,
    mediaLoader: StoreMediaLoader,
    viewMode: CatalogViewMode,
    onViewModeChange: (CatalogViewMode) -> Unit,
    filter: CatalogFilter,
    onFilterChange: (CatalogFilter) -> Unit,
    showAdvancedFilters: Boolean,
    onToggleAdvancedFilters: () -> Unit,
    onResetFilters: () -> Unit,
    listState: LazyListState,
    onOpenApp: (ComponentSummary) -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = StoreTokens.colors()
    val reducedMotion = LocalReducedMotion.current
    val locale = daemon.localePreference
    var pageLimit by remember(searchQuery, categoryId, filter) { mutableIntStateOf(60) }

    val result = remember(snapshot.revision, searchQuery, categoryId, filter, pageLimit) {
        daemon.query(
            text = searchQuery,
            category = categoryId,
            types = filter.effectiveTypes,
            origins = filter.selectedOrigin?.let { setOf(it) } ?: emptySet(),
            bundleTypes = filter.bundleType?.let { setOf(it) } ?: emptySet(),
            sortBy = filter.sortOrder,
            limit = pageLimit,
        )
    }

    BoxWithConstraints(
        modifier = modifier.fillMaxSize(),
        contentAlignment = Alignment.TopCenter,
    ) {
        val effectiveWidth = minOf(maxWidth, StoreTokens.Layout.contentMaxWidth)
        val gridColumns = when {
            effectiveWidth >= StoreTokens.Layout.threePaneGridBreakpoint -> 3
            effectiveWidth >= StoreTokens.Layout.twoPaneGridBreakpoint -> 2
            else -> 1
        }
        val gridRows = remember(result.values, gridColumns) {
            result.values.chunked(gridColumns)
        }

        LazyColumn(
            state = listState,
            modifier = Modifier
                .widthIn(max = StoreTokens.Layout.contentMaxWidth)
                .fillMaxSize()
                .overScrollVertical(),
            overscrollEffect = null,
            contentPadding = PaddingValues(
                horizontal = StoreTokens.Space.xl,
                vertical = StoreTokens.Space.lg,
            ),
            verticalArrangement = Arrangement.spacedBy(
                if (viewMode == CatalogViewMode.GRID) StoreTokens.Space.sm else 0.dp,
            ),
        ) {
            item(key = "browse-header") {
                Column(
                    modifier = Modifier.padding(bottom = StoreTokens.Space.md),
                    verticalArrangement = Arrangement.spacedBy(StoreTokens.Space.md),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Row(
                            modifier = Modifier.weight(1f),
                            verticalAlignment = Alignment.Bottom,
                            horizontalArrangement = Arrangement.spacedBy(StoreTokens.Space.sm),
                        ) {
                            Text(
                                text = title,
                                color = colors.textPrimary,
                                style = MiuixTheme.textStyles.title2,
                                fontWeight = FontWeight.Bold,
                            )
                            Text(
                                text = "${result.totalMatches} 项",
                                color = colors.textMuted,
                                style = MiuixTheme.textStyles.footnote1,
                                modifier = Modifier.padding(bottom = 3.dp),
                            )
                        }

                        Row(
                            horizontalArrangement = Arrangement.spacedBy(StoreTokens.Space.sm),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            val filterActive = showAdvancedFilters || filter.hasAdvancedFilters
                            Row(
                                modifier = Modifier
                                    .squircleSurface(
                                        color = if (filterActive) colors.accentSoft else colors.surface,
                                        cornerRadius = StoreTokens.Radius.control,
                                    )
                                    .pointerHoverIcon(PointerIcon.Hand)
                                    .clickable(onClick = onToggleAdvancedFilters)
                                    .padding(horizontal = 12.dp, vertical = 7.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                Icon(
                                    painter = rememberSymbolPainter(MiuixIcons.Symbol.Filter),
                                    contentDescription = "筛选",
                                    tint = if (filterActive) colors.onAccentSoft else colors.textSecondary,
                                    modifier = Modifier.size(StoreTokens.IconSize.small),
                                )
                                Text(
                                    text = if (filter.hasAdvancedFilters) "筛选（已选）" else "筛选",
                                    color = if (filterActive) colors.onAccentSoft else colors.textSecondary,
                                    style = MiuixTheme.textStyles.footnote1,
                                    fontWeight = FontWeight.Medium,
                                )
                            }

                            Row(
                                modifier = Modifier
                                    .squircleSurface(color = colors.surface, cornerRadius = StoreTokens.Radius.control)
                                    .padding(2.dp),
                                horizontalArrangement = Arrangement.spacedBy(2.dp),
                            ) {
                                ViewModeToggleButton(
                                    selected = viewMode == CatalogViewMode.GRID,
                                    icon = MiuixIcons.Symbol.GridView,
                                    label = "网格视图",
                                    onClick = { onViewModeChange(CatalogViewMode.GRID) },
                                )
                                ViewModeToggleButton(
                                    selected = viewMode == CatalogViewMode.LIST,
                                    icon = MiuixIcons.Symbol.ListView,
                                    label = "列表视图",
                                    onClick = { onViewModeChange(CatalogViewMode.LIST) },
                                )
                            }
                        }
                    }

                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(StoreTokens.Space.xs),
                        verticalArrangement = Arrangement.spacedBy(StoreTokens.Space.xs),
                    ) {
                        sortOptions.forEach { (order, label) ->
                            FilterOptionChip(
                                label = label,
                                selected = filter.sortOrder == order,
                                onClick = { onFilterChange(filter.copy(sortOrder = order)) },
                            )
                        }
                        if (filter.hasAdvancedFilters) {
                            FilterOptionChip(
                                label = "重置筛选",
                                selected = false,
                                onClick = onResetFilters,
                            )
                        }
                    }

                    AnimatedVisibility(
                        visible = showAdvancedFilters,
                        enter = StoreMotion.Transitions.disclosureEnter(reducedMotion),
                        exit = StoreMotion.Transitions.disclosureExit(reducedMotion),
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .squircleSurface(color = colors.surface, cornerRadius = StoreTokens.Radius.surface)
                                .padding(StoreTokens.Space.md),
                            verticalArrangement = Arrangement.spacedBy(StoreTokens.Space.md),
                        ) {
                            Column(verticalArrangement = Arrangement.spacedBy(StoreTokens.Space.xs)) {
                                Text(
                                    text = "类型",
                                    style = MiuixTheme.textStyles.footnote1,
                                    fontWeight = FontWeight.SemiBold,
                                    color = colors.textPrimary,
                                )
                                FlowRow(
                                    horizontalArrangement = Arrangement.spacedBy(StoreTokens.Space.xs),
                                    verticalArrangement = Arrangement.spacedBy(StoreTokens.Space.xs),
                                ) {
                                    FilterOptionChip(
                                        label = "全部类型",
                                        selected = !filter.desktopAppsOnly && filter.selectedTypes.isEmpty(),
                                        onClick = {
                                            onFilterChange(
                                                filter.copy(desktopAppsOnly = false, selectedTypes = emptySet())
                                            )
                                        },
                                    )
                                    filterableTypes.forEach { (type, label) ->
                                        val isSelected = type in filter.selectedTypes
                                        FilterOptionChip(
                                            label = label,
                                            selected = isSelected,
                                            onClick = {
                                                val nextTypes = if (isSelected) {
                                                    filter.selectedTypes - type
                                                } else {
                                                    filter.selectedTypes + type
                                                }
                                                onFilterChange(
                                                    filter.copy(
                                                        desktopAppsOnly = nextTypes.isEmpty(),
                                                        selectedTypes = nextTypes,
                                                    )
                                                )
                                            },
                                        )
                                    }
                                }
                            }

                            InsetHairlineDivider()

                            Column(verticalArrangement = Arrangement.spacedBy(StoreTokens.Space.xs)) {
                                Text(
                                    text = "来源",
                                    style = MiuixTheme.textStyles.footnote1,
                                    fontWeight = FontWeight.SemiBold,
                                    color = colors.textPrimary,
                                )
                                FlowRow(
                                    horizontalArrangement = Arrangement.spacedBy(StoreTokens.Space.xs),
                                    verticalArrangement = Arrangement.spacedBy(StoreTokens.Space.xs),
                                ) {
                                    FilterOptionChip(
                                        label = "全部来源",
                                        selected = filter.bundleType == null && filter.selectedOrigin == null,
                                        onClick = {
                                            onFilterChange(filter.copy(bundleType = null, selectedOrigin = null))
                                        },
                                    )
                                    FilterOptionChip(
                                        label = "Flatpak",
                                        selected = filter.bundleType == BundleType.FLATPAK,
                                        onClick = {
                                            onFilterChange(
                                                filter.copy(
                                                    bundleType = if (filter.bundleType == BundleType.FLATPAK) null else BundleType.FLATPAK
                                                )
                                            )
                                        },
                                    )
                                    snapshot.availableOrigins.take(8).forEach { origin ->
                                        val selected = filter.selectedOrigin == origin
                                        FilterOptionChip(
                                            label = origin,
                                            selected = selected,
                                            onClick = {
                                                onFilterChange(
                                                    filter.copy(selectedOrigin = if (selected) null else origin)
                                                )
                                            },
                                        )
                                    }
                                }
                            }
                        }
                    }

                    InsetHairlineDivider()
                }
            }

            if (result.values.isEmpty()) {
                item(key = "browse-empty") {
                    PlaceholderMessage(
                        icon = MiuixIcons.Symbol.Search,
                        title = "未找到相关软件",
                        explanation = if (!searchQuery.isNullOrBlank()) {
                            "没有与“$searchQuery”匹配的软件，可以尝试其他关键词或调整筛选条件。"
                        } else {
                            "当前条件下暂无可显示的软件。"
                        },
                        actionLabel = if (filter.hasAdvancedFilters) "重置筛选" else null,
                        onAction = if (filter.hasAdvancedFilters) onResetFilters else null,
                    )
                }
            } else if (viewMode == CatalogViewMode.GRID) {
                items(
                    items = gridRows,
                    key = { row -> "grid-${row.first().id}-${row.first().origin.orEmpty()}" },
                ) { chunk ->
                    ResponsiveAppGridChunk(
                        items = chunk,
                        columns = gridColumns,
                        locale = locale,
                        mediaLoader = mediaLoader,
                        onOpenApp = onOpenApp,
                    )
                }
            } else {
                itemsIndexed(
                    items = result.values,
                    key = { _, item -> "list-${item.id}-${item.origin.orEmpty()}" },
                ) { index, summary ->
                    Column(modifier = Modifier.fillMaxWidth()) {
                        if (index > 0) {
                            InsetHairlineDivider(startIndent = 64.dp, endIndent = StoreTokens.Space.md)
                        }
                        AppListRow(
                            summary = summary,
                            locale = locale,
                            mediaLoader = mediaLoader,
                            onClick = { onOpenApp(summary) },
                        )
                    }
                }
            }

            if (result.values.size < result.totalMatches) {
                item(key = "load-more") {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = StoreTokens.Space.md),
                        horizontalArrangement = Arrangement.Center,
                    ) {
                        DesktopActionButton(
                            text = "加载更多（剩余 ${result.totalMatches - result.values.size} 项）",
                            onClick = { pageLimit += 60 },
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun ViewModeToggleButton(
    selected: Boolean,
    icon: VariableSymbol,
    label: String,
    onClick: () -> Unit,
) {
    val colors = StoreTokens.colors()
    Row(
        modifier = Modifier
            .squircleSurface(
                color = if (selected) colors.accentSoft else Color.Transparent,
                cornerRadius = StoreTokens.Radius.chip,
            )
            .pointerHoverIcon(PointerIcon.Hand)
            .clickable(onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 5.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            painter = rememberSymbolPainter(icon),
            contentDescription = label,
            tint = if (selected) colors.onAccentSoft else colors.textMuted,
            modifier = Modifier.size(StoreTokens.IconSize.small),
        )
    }
}
