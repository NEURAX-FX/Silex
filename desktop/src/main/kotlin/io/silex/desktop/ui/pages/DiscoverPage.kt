package io.silex.desktop.ui.pages

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.silex.appstream.locale.LocalePreference
import io.silex.appstream.model.ComponentSummary
import io.silex.appstream.model.ComponentType
import io.silex.appstream.pool.SortOrder
import io.silex.desktop.daemon.DaemonSnapshot
import io.silex.desktop.daemon.DaemonStatus
import io.silex.desktop.daemon.SilexCatalogDaemon
import io.silex.desktop.media.StoreMediaLoader
import io.silex.desktop.state.StoreCategories
import io.silex.desktop.state.StoreCategory
import io.silex.desktop.theme.StoreMotion
import io.silex.desktop.theme.StoreTokens
import io.silex.desktop.ui.components.AppIconView
import io.silex.desktop.ui.components.FeaturedAppRow
import io.silex.desktop.ui.components.InsetHairlineDivider
import io.silex.desktop.ui.components.PlaceholderMessage
import io.silex.desktop.ui.components.SectionHeader
import io.silex.desktop.ui.components.categoryIcon
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.InfiniteProgressIndicator
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.symbol.Compass
import top.yukonga.miuix.kmp.squircle.squircleClip
import top.yukonga.miuix.kmp.squircle.squircleSurface
import top.yukonga.miuix.kmp.symbol.rememberSymbolPainter
import top.yukonga.miuix.kmp.theme.MiuixTheme
import top.yukonga.miuix.kmp.utils.overScrollHorizontal
import top.yukonga.miuix.kmp.utils.overScrollVertical

/**
 * L0 Software discovery page shaped by Sileo iPad Featured craft and DESIGN.md:
 * - Top visual banner row backed by real AppStream screenshots (graceful solid fallback, zero gradients)
 * - Side-by-side frameless ranked columns separated by inset hairline dividers
 * - Category shortcuts shown ONLY when the sidebar is hidden (avoids duplicate navigation)
 */
@Composable
fun DiscoverPage(
    daemon: SilexCatalogDaemon,
    snapshot: DaemonSnapshot,
    mediaLoader: StoreMediaLoader,
    loadRemoteScreenshots: Boolean,
    listState: LazyListState,
    showCategoryShortcuts: Boolean,
    onOpenApp: (ComponentSummary) -> Unit,
    onOpenCategory: (StoreCategory) -> Unit,
    onOpenAllApps: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val locale = daemon.localePreference
    val featured = remember(snapshot.revision) { daemon.featuredApps(limit = 20) }

    val bannerApps = remember(featured) { featured.take(4) }
    val bannerIds = remember(bannerApps) { bannerApps.mapTo(HashSet()) { it.id } }

    val hotApps = remember(featured) {
        featured.drop(4).take(5)
    }
    val usedIds = remember(bannerIds, hotApps) {
        HashSet(bannerIds).apply { hotApps.forEach { add(it.id) } }
    }

    val devAndToolsApps = remember(snapshot.revision, usedIds) {
        val dev = daemon.query(
            category = "Development",
            types = setOf(ComponentType.DESKTOP_APPLICATION),
            sortBy = SortOrder.NAME_ASC,
            limit = 16,
        ).values
        val util = daemon.query(
            category = "Utility",
            types = setOf(ComponentType.DESKTOP_APPLICATION),
            sortBy = SortOrder.NAME_ASC,
            limit = 16,
        ).values
        (dev + util)
            .distinctBy { it.id }
            .filter { it.id !in usedIds && !it.localizedSummary(locale).isNullOrBlank() }
            .take(5)
    }

    val mediaAndDesignApps = remember(snapshot.revision, usedIds) {
        val av = daemon.query(
            category = "AudioVideo",
            types = setOf(ComponentType.DESKTOP_APPLICATION),
            sortBy = SortOrder.NAME_ASC,
            limit = 16,
        ).values
        val gfx = daemon.query(
            category = "Graphics",
            types = setOf(ComponentType.DESKTOP_APPLICATION),
            sortBy = SortOrder.NAME_ASC,
            limit = 16,
        ).values
        (av + gfx)
            .distinctBy { it.id }
            .filter { it.id !in usedIds && !it.localizedSummary(locale).isNullOrBlank() }
            .take(5)
    }

    val everydayApps = remember(snapshot.revision, usedIds) {
        val net = daemon.query(
            category = "Network",
            types = setOf(ComponentType.DESKTOP_APPLICATION),
            sortBy = SortOrder.NAME_ASC,
            limit = 12,
        ).values
        val office = daemon.query(
            category = "Office",
            types = setOf(ComponentType.DESKTOP_APPLICATION),
            sortBy = SortOrder.NAME_ASC,
            limit = 12,
        ).values
        val sys = daemon.query(
            category = "System",
            types = setOf(ComponentType.DESKTOP_APPLICATION),
            sortBy = SortOrder.NAME_ASC,
            limit = 12,
        ).values
        (net + office + sys)
            .distinctBy { it.id }
            .filter { it.id !in usedIds && !it.localizedSummary(locale).isNullOrBlank() }
            .take(5)
    }

    BoxWithConstraints(
        modifier = modifier.fillMaxSize(),
        contentAlignment = Alignment.TopCenter,
    ) {
        val effectiveWidth = minOf(maxWidth, StoreTokens.Layout.contentMaxWidth)
        val useTwoColumnLists = effectiveWidth >= StoreTokens.Layout.twoColumnDiscoverBreakpoint
        val useFourBannerRow = effectiveWidth >= 820.dp

        if (snapshot.status == DaemonStatus.INDEXING && featured.isEmpty()) {
            Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(StoreTokens.Space.md),
                ) {
                    InfiniteProgressIndicator()
                    Text(
                        text = "正在加载软件目录…",
                        style = MiuixTheme.textStyles.body2,
                        color = StoreTokens.colors().textMuted,
                    )
                }
            }
            return@BoxWithConstraints
        }

        if (featured.isEmpty()) {
            PlaceholderMessage(
                icon = MiuixIcons.Symbol.Compass,
                title = "暂无可用软件",
                explanation = "未找到可显示的软件目录，请刷新重试。",
                actionLabel = "刷新",
                onAction = { daemon.triggerRefresh("discover-empty") },
            )
            return@BoxWithConstraints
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
                vertical = StoreTokens.Space.xl,
            ),
            verticalArrangement = Arrangement.spacedBy(StoreTokens.Space.xxl),
        ) {
            // 1. Sileo-inspired top visual banner strip
            if (bannerApps.isNotEmpty()) {
                item(key = "featured-banners") {
                    FeaturedBannersStrip(
                        apps = bannerApps,
                        useFourColumnRow = useFourBannerRow,
                        daemon = daemon,
                        mediaLoader = mediaLoader,
                        loadRemoteScreenshots = loadRemoteScreenshots,
                        locale = locale,
                        onOpenApp = onOpenApp,
                    )
                }
            }

            // 2. Category shortcuts shown ONLY when sidebar is hidden (avoids duplicate navigation)
            if (showCategoryShortcuts) {
                item(key = "category-strip") {
                    Column(verticalArrangement = Arrangement.spacedBy(StoreTokens.Space.md)) {
                        SectionHeader(
                            title = "分类",
                            actionLabel = "全部软件",
                            onAction = onOpenAllApps,
                        )
                        LazyRow(
                            modifier = Modifier
                                .fillMaxWidth()
                                .overScrollHorizontal(),
                            overscrollEffect = null,
                            horizontalArrangement = Arrangement.spacedBy(StoreTokens.Space.sm),
                        ) {
                            items(StoreCategories.all, key = { it.id }) { cat ->
                                CompactCategoryItem(
                                    category = cat,
                                    onClick = { onOpenCategory(cat) },
                                )
                            }
                        }
                    }
                }
            }

            // 3. First paired Sileo-style frameless columns: 精选应用 | 开发与效率
            if (hotApps.isNotEmpty() || devAndToolsApps.isNotEmpty()) {
                val devCat = StoreCategories.findById("Development")
                item(key = "paired-primary") {
                    PairedRankedColumns(
                        twoColumns = useTwoColumnLists,
                        leftTitle = "精选应用",
                        leftApps = hotApps,
                        leftActionLabel = "查看全部",
                        onLeftAction = onOpenAllApps,
                        rightTitle = "开发与效率",
                        rightApps = devAndToolsApps,
                        rightActionLabel = if (devCat != null) "查看全部" else null,
                        onRightAction = devCat?.let { c -> { onOpenCategory(c) } },
                        locale = locale,
                        mediaLoader = mediaLoader,
                        onOpenApp = onOpenApp,
                    )
                }
            }

            // 4. Second paired frameless columns: 影音与创作 | 日常与办公
            if (mediaAndDesignApps.isNotEmpty() || everydayApps.isNotEmpty()) {
                val mediaCat = StoreCategories.findById("AudioVideo")
                val netCat = StoreCategories.findById("Network")
                item(key = "paired-secondary") {
                    PairedRankedColumns(
                        twoColumns = useTwoColumnLists,
                        leftTitle = "影音与创作",
                        leftApps = mediaAndDesignApps,
                        leftActionLabel = if (mediaCat != null) "查看全部" else null,
                        onLeftAction = mediaCat?.let { c -> { onOpenCategory(c) } },
                        rightTitle = "日常与办公",
                        rightApps = everydayApps,
                        rightActionLabel = if (netCat != null) "查看全部" else null,
                        onRightAction = netCat?.let { c -> { onOpenCategory(c) } },
                        locale = locale,
                        mediaLoader = mediaLoader,
                        onOpenApp = onOpenApp,
                    )
                }
            }
        }
    }
}

@Composable
private fun FeaturedBannersStrip(
    apps: List<ComponentSummary>,
    useFourColumnRow: Boolean,
    daemon: SilexCatalogDaemon,
    mediaLoader: StoreMediaLoader,
    loadRemoteScreenshots: Boolean,
    locale: LocalePreference,
    onOpenApp: (ComponentSummary) -> Unit,
) {
    if (useFourColumnRow) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(StoreTokens.Space.md),
        ) {
            apps.forEach { app ->
                FeaturedVisualBannerCard(
                    app = app,
                    daemon = daemon,
                    mediaLoader = mediaLoader,
                    loadRemoteScreenshots = loadRemoteScreenshots,
                    locale = locale,
                    onClick = { onOpenApp(app) },
                    modifier = Modifier
                        .weight(1f)
                        .height(150.dp),
                )
            }
        }
    } else {
        LazyRow(
            modifier = Modifier
                .fillMaxWidth()
                .overScrollHorizontal(),
            overscrollEffect = null,
            horizontalArrangement = Arrangement.spacedBy(StoreTokens.Space.md),
        ) {
            items(apps, key = { "banner-${it.id}" }) { app ->
                FeaturedVisualBannerCard(
                    app = app,
                    daemon = daemon,
                    mediaLoader = mediaLoader,
                    loadRemoteScreenshots = loadRemoteScreenshots,
                    locale = locale,
                    onClick = { onOpenApp(app) },
                    modifier = Modifier
                        .width(248.dp)
                        .height(146.dp),
                )
            }
        }
    }
}

/**
 * Sileo FeaturedBannerView-inspired visual showcase tile:
 * - Renders real AppStream screenshot when available and enabled, with a solid dark bottom caption bar
 * - Gracefully falls back to a clean solid Semantic Surface tile with the app icon (zero gradients)
 * - Subtle Sileo-style dark highlight veil on press
 */
@Composable
private fun FeaturedVisualBannerCard(
    app: ComponentSummary,
    daemon: SilexCatalogDaemon,
    mediaLoader: StoreMediaLoader,
    loadRemoteScreenshots: Boolean,
    locale: LocalePreference,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = StoreTokens.colors()
    val interaction = remember { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()
    val pressed by interaction.collectIsPressedAsState()

    var screenshotBitmap by remember(app.id, loadRemoteScreenshots) { mutableStateOf<ImageBitmap?>(null) }

    LaunchedEffect(app.id, loadRemoteScreenshots) {
        if (!loadRemoteScreenshots) {
            screenshotBitmap = null
            return@LaunchedEffect
        }
        val detail = daemon.loadComponentDetail(app.id)
        val shotUrl = detail?.defaultScreenshot()?.preferredSourceImage()?.url
        screenshotBitmap = if (!shotUrl.isNullOrBlank()) {
            mediaLoader.loadScreenshot(shotUrl)
        } else {
            null
        }
    }

    val title = app.localizedName(locale)
    val summary = app.localizedSummary(locale).orEmpty()
    val surfaceBg by StoreMotion.animateColor(
        targetValue = if (hovered) colors.hoverSurface else colors.surface,
        label = "banner-surface-bg",
    )
    val pressScale by StoreMotion.animatePressScale(
        pressed = pressed,
        pressedScale = 0.985f,
        label = "banner-press-scale",
    )

    Box(
        modifier = modifier
            .graphicsLayer {
                scaleX = pressScale
                scaleY = pressScale
            }
            .squircleClip(StoreTokens.Radius.surface)
            .background(surfaceBg)
            .hoverable(interaction)
            .pointerHoverIcon(PointerIcon.Hand)
            .clickable(
                interactionSource = interaction,
                indication = null,
                onClick = onClick,
            ),
    ) {
        val shot = screenshotBitmap
        if (shot != null) {
            Image(
                bitmap = shot,
                contentDescription = title,
                contentScale = ContentScale.Crop,
                filterQuality = FilterQuality.Medium,
                modifier = Modifier.fillMaxSize(),
            )
            // Solid semi-opaque readability scrim bar (no decorative gradient)
            Row(
                modifier = Modifier
                    .align(Alignment.BottomStart)
                    .fillMaxWidth()
                    .background(Color(0xC8141416))
                    .padding(horizontal = StoreTokens.Space.md, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                AppIconView(
                    summary = app,
                    mediaLoader = mediaLoader,
                    locale = locale,
                    size = StoreTokens.IconSize.compact,
                )
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(1.dp),
                ) {
                    Text(
                        text = title,
                        color = Color.White,
                        style = MiuixTheme.textStyles.body2,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (summary.isNotBlank()) {
                        Text(
                            text = summary,
                            color = Color.White.copy(alpha = 0.78f),
                            style = MiuixTheme.textStyles.footnote2,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
        } else {
            // Solid surface fallback: icon + title + concise summary
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(StoreTokens.Space.lg),
                verticalArrangement = Arrangement.SpaceBetween,
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.Top,
                ) {
                    AppIconView(
                        summary = app,
                        mediaLoader = mediaLoader,
                        locale = locale,
                        size = StoreTokens.IconSize.featured,
                    )
                }

                Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                    Text(
                        text = title,
                        color = colors.textPrimary,
                        style = MiuixTheme.textStyles.headline2,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (summary.isNotBlank()) {
                        Text(
                            text = summary,
                            color = colors.textMuted,
                            style = MiuixTheme.textStyles.footnote1,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
        }

        if (pressed) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(Color.Black.copy(alpha = 0.16f)),
            )
        }
    }
}

@Composable
private fun PairedRankedColumns(
    twoColumns: Boolean,
    leftTitle: String,
    leftApps: List<ComponentSummary>,
    leftActionLabel: String?,
    onLeftAction: (() -> Unit)?,
    rightTitle: String,
    rightApps: List<ComponentSummary>,
    rightActionLabel: String?,
    onRightAction: (() -> Unit)?,
    locale: LocalePreference,
    mediaLoader: StoreMediaLoader,
    onOpenApp: (ComponentSummary) -> Unit,
) {
    if (twoColumns && leftApps.isNotEmpty() && rightApps.isNotEmpty()) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(StoreTokens.Space.xxl),
            verticalAlignment = Alignment.Top,
        ) {
            RankedAppColumn(
                title = leftTitle,
                apps = leftApps,
                actionLabel = leftActionLabel,
                onAction = onLeftAction,
                locale = locale,
                mediaLoader = mediaLoader,
                onOpenApp = onOpenApp,
                modifier = Modifier.weight(1f),
            )
            RankedAppColumn(
                title = rightTitle,
                apps = rightApps,
                actionLabel = rightActionLabel,
                onAction = onRightAction,
                locale = locale,
                mediaLoader = mediaLoader,
                onOpenApp = onOpenApp,
                modifier = Modifier.weight(1f),
            )
        }
    } else {
        Column(verticalArrangement = Arrangement.spacedBy(StoreTokens.Space.xl)) {
            if (leftApps.isNotEmpty()) {
                RankedAppColumn(
                    title = leftTitle,
                    apps = leftApps,
                    actionLabel = leftActionLabel,
                    onAction = onLeftAction,
                    locale = locale,
                    mediaLoader = mediaLoader,
                    onOpenApp = onOpenApp,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
            if (rightApps.isNotEmpty()) {
                RankedAppColumn(
                    title = rightTitle,
                    apps = rightApps,
                    actionLabel = rightActionLabel,
                    onAction = onRightAction,
                    locale = locale,
                    mediaLoader = mediaLoader,
                    onOpenApp = onOpenApp,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        }
    }
}

@Composable
private fun RankedAppColumn(
    title: String,
    apps: List<ComponentSummary>,
    actionLabel: String?,
    onAction: (() -> Unit)?,
    locale: LocalePreference,
    mediaLoader: StoreMediaLoader,
    onOpenApp: (ComponentSummary) -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(modifier = modifier) {
        SectionHeader(
            title = title,
            actionLabel = actionLabel,
            onAction = onAction,
            modifier = Modifier.padding(horizontal = StoreTokens.Space.sm, vertical = StoreTokens.Space.xs),
        )
        Spacer(Modifier.height(StoreTokens.Space.xxs))
        apps.forEachIndexed { index, app ->
            FeaturedAppRow(
                summary = app,
                locale = locale,
                mediaLoader = mediaLoader,
                onClick = { onOpenApp(app) },
            )
            if (index < apps.lastIndex) {
                // 8dp row horizontal padding + 48dp icon + 12dp gap = 68dp text alignment
                InsetHairlineDivider(startIndent = 68.dp, endIndent = StoreTokens.Space.sm)
            }
        }
    }
}

@Composable
private fun CompactCategoryItem(
    category: StoreCategory,
    onClick: () -> Unit,
) {
    val colors = StoreTokens.colors()
    val interaction = remember { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()

    val chipBg by StoreMotion.animateColor(
        targetValue = if (hovered) colors.hoverSurface else colors.surface,
        label = "compact-cat-bg",
    )
    Row(
        modifier = Modifier
            .squircleSurface(
                color = chipBg,
                cornerRadius = StoreTokens.Radius.control,
            )
            .hoverable(interaction)
            .pointerHoverIcon(PointerIcon.Hand)
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(StoreTokens.Space.sm),
    ) {
        Icon(
            painter = rememberSymbolPainter(categoryIcon(category.id)),
            contentDescription = null,
            tint = colors.textSecondary,
            modifier = Modifier.size(StoreTokens.IconSize.small),
        )
        Text(
            text = category.label,
            color = colors.textPrimary,
            style = MiuixTheme.textStyles.body2,
            fontWeight = FontWeight.Medium,
        )
    }
}
