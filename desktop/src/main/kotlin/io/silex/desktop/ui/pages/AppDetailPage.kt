package io.silex.desktop.ui.pages

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.silex.appstream.media.IconResolver
import io.silex.appstream.model.BundleType
import io.silex.appstream.model.Component
import io.silex.appstream.model.ComponentSummary
import io.silex.appstream.model.Provide
import io.silex.appstream.model.Relation
import io.silex.appstream.model.RelationItem
import io.silex.appstream.model.Release
import io.silex.appstream.model.ReleaseType
import io.silex.appstream.model.Screenshot
import io.silex.appstream.model.UrlType
import io.silex.desktop.daemon.SilexCatalogDaemon
import io.silex.desktop.media.StoreMediaLoader
import io.silex.desktop.state.StoreCategories
import io.silex.desktop.theme.LocalReducedMotion
import io.silex.desktop.theme.StoreMotion
import io.silex.desktop.theme.StoreTokens
import io.silex.desktop.ui.DialogFocus
import io.silex.backend.Transactions
import io.silex.desktop.state.StoreRoute
import io.silex.desktop.ui.components.AppIconView
import io.silex.desktop.ui.components.AppListRow
import io.silex.desktop.ui.components.DesktopActionButton
import io.silex.desktop.ui.components.FilterOptionChip
import io.silex.desktop.ui.components.InlineStatusBanner
import io.silex.desktop.ui.components.InsetHairlineDivider
import io.silex.desktop.ui.components.KeyValueTableRow
import io.silex.desktop.ui.components.PlaceholderMessage
import io.silex.desktop.ui.components.RichTextContent
import io.silex.desktop.ui.components.ScreenshotPreviewBox
import io.silex.desktop.ui.components.SectionHeader
import io.silex.desktop.ui.components.SileoPillButton
import io.silex.desktop.ui.components.SileoUnderlineTabBar
import kotlinx.coroutines.delay
import top.yukonga.miuix.kmp.basic.InfiniteProgressIndicator
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.symbol.Info
import top.yukonga.miuix.kmp.overlay.OverlayDialog
import top.yukonga.miuix.kmp.theme.MiuixTheme
import top.yukonga.miuix.kmp.utils.overScrollHorizontal
import top.yukonga.miuix.kmp.utils.overScrollVertical
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

private val releaseDateFmt: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyy-MM-dd")

/**
 * Software detail page modeled on Sileo's Native Depiction craft and DESIGN.md:
 * - Unboxed editorial canvas with 1/4 squircle icon and Sileo capsule primary CTA
 * - Scroll-sticky compact action header appearing once the main hero scrolls out of view
 * - Underline tab switcher separating Overview, Release History, and on-demand Technical Info
 * - Left-muted / right-primary key-value rows without heavy enclosing cards
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun AppDetailPage(
    transactions: Transactions,
    onQueue: () -> Unit,
    navigate: (StoreRoute) -> Unit,
    componentId: String,
    daemon: SilexCatalogDaemon,
    revision: Long,
    mediaLoader: StoreMediaLoader,
    loadRemoteScreenshots: Boolean,
    onOpenRelatedApp: (ComponentSummary) -> Unit,
    onOpenCategory: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = StoreTokens.colors()
    val reducedMotion = LocalReducedMotion.current
    val locale = daemon.localePreference
    @Suppress("DEPRECATION")
    val clipboard = LocalClipboardManager.current

    var loading by remember(componentId, revision) { mutableStateOf(true) }
    var component by remember(componentId, revision) { mutableStateOf<Component?>(null) }
    var addons by remember(componentId, revision) { mutableStateOf<List<ComponentSummary>>(emptyList()) }
    var extendedTargets by remember(componentId, revision) { mutableStateOf<List<ComponentSummary>>(emptyList()) }
    var suggested by remember(componentId, revision) { mutableStateOf<List<ComponentSummary>>(emptyList()) }

    var selectedSourceIdx by remember(componentId) { mutableIntStateOf(0) }
    var selectedTabIndex by remember(componentId) { mutableIntStateOf(0) }
    var showAllReleases by remember(componentId) { mutableStateOf(false) }
    var copiedFeedback by remember(componentId) { mutableStateOf<String?>(null) }
    var copiedButtonTick by remember(componentId) { mutableIntStateOf(0) }
    var copiedButtonActive by remember(componentId) { mutableStateOf(false) }
    var previewScreenshot by remember(componentId) { mutableStateOf<Screenshot?>(null) }
    val lightboxFocus = remember { DialogFocus() }

    val listState = rememberLazyListState()
    val showStickyHeader by remember {
        derivedStateOf {
            listState.firstVisibleItemIndex > 0 || listState.firstVisibleItemScrollOffset > 135
        }
    }

    LaunchedEffect(copiedButtonTick) {
        if (copiedButtonTick > 0) {
            copiedButtonActive = true
            delay(1600)
            copiedButtonActive = false
        }
    }

    LaunchedEffect(componentId, revision) {
        loading = true
        val loaded = daemon.loadComponentDetail(componentId)
        component = loaded
        if (loaded != null) {
            addons = daemon.getAddonsFor(loaded.id)
            extendedTargets = daemon.getExtendedTargetsOf(loaded.id)
            suggested = daemon.getSuggestedFor(loaded.id)
        } else {
            addons = emptyList()
            extendedTargets = emptyList()
            suggested = emptyList()
        }
        loading = false
    }

    if (loading) {
        Box(modifier = modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(StoreTokens.Space.md),
            ) {
                InfiniteProgressIndicator()
                Text(
                    text = "正在加载软件详情…",
                    style = MiuixTheme.textStyles.body2,
                    color = colors.textMuted,
                )
            }
        }
        return
    }

    val comp = component
    if (comp == null) {
        PlaceholderMessage(
            icon = MiuixIcons.Symbol.Info,
            title = "未找到该软件",
            explanation = "该软件可能已从当前软件源移除。",
            modifier = modifier,
        )
        return
    }

    val distributionChoices = remember(comp) { buildDistributionChoices(comp) }
    val activeChoice = distributionChoices.getOrNull(selectedSourceIdx) ?: distributionChoices.firstOrNull()
    val latestRelease = remember(comp) { comp.latestRelease() }
    val resolvedIcon = remember(comp) { IconResolver.resolveBest(comp, preferredSizePx = 128) }
    val appName = comp.localizedName(locale)
    val devName = comp.localizedDeveloperName(locale) ?: comp.projectGroup

    val copyActiveCommand: () -> Unit = {
        activeChoice?.let { choice ->
            clipboard.setText(AnnotatedString(choice.installCommand))
            copiedFeedback = "已复制安装命令：${choice.installCommand}"
            copiedButtonTick++
        }
    }
    val ctaLabel = if (copiedButtonActive) "已复制" else "复制安装命令"
    val rpm = activeChoice?.rpm
    val packageAction = rpm?.let { rememberPackageAction(transactions, it, appName, componentId, onQueue) }

    val tabs = remember { listOf("概览", "版本历史", "技术信息") }

    Box(
        modifier = modifier
            .fillMaxSize()
            .then(lightboxFocus.background),
        contentAlignment = Alignment.TopCenter,
    ) {
        LazyColumn(
            state = listState,
            modifier = Modifier
                .widthIn(max = StoreTokens.Layout.detailMaxWidth)
                .fillMaxSize()
                .overScrollVertical(),
            overscrollEffect = null,
            contentPadding = PaddingValues(
                horizontal = StoreTokens.Space.xl,
                vertical = StoreTokens.Space.xl,
            ),
            verticalArrangement = Arrangement.spacedBy(StoreTokens.Space.xl),
        ) {
            // 1. Editorial Hero Header directly on canvas
            item(key = "detail-header") {
                Column(verticalArrangement = Arrangement.spacedBy(StoreTokens.Space.lg)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(StoreTokens.Space.xl),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        AppIconView(
                            component = comp,
                            mediaLoader = mediaLoader,
                            locale = locale,
                            size = StoreTokens.IconSize.hero,
                        )

                        Column(
                            modifier = Modifier.weight(1f),
                            verticalArrangement = Arrangement.spacedBy(StoreTokens.Space.xxs),
                        ) {
                            Text(
                                text = appName,
                                color = colors.textPrimary,
                                style = MiuixTheme.textStyles.title1,
                                fontWeight = FontWeight.Bold,
                            )
                            if (!devName.isNullOrBlank()) {
                                Text(
                                    text = devName,
                                    color = colors.textSecondary,
                                    style = MiuixTheme.textStyles.body2,
                                )
                            }
                            comp.localizedSummary(locale)?.let { sum ->
                                Spacer(Modifier.height(2.dp))
                                Text(
                                    text = sum,
                                    color = colors.textMuted,
                                    style = MiuixTheme.textStyles.body2,
                                )
                            }
                        }

                        if (activeChoice != null) {
                            DesktopActionButton(
                                text = packageAction?.label ?: ctaLabel,
                                onClick = packageAction?.click ?: copyActiveCommand,
                                enabled = packageAction?.enabled ?: true,
                                primary = true,
                                pill = true,
                            )
                        }
                    }

                    if (rpm != null) {
                        TaskRow(packageAction?.status.orEmpty(), "") {
                            DesktopActionButton("版本与操作", { navigate(StoreRoute.Package("dnf5", rpm)) })
                        }
                    }
                    // Show source switcher only when multiple installation sources exist
                    if (distributionChoices.size > 1) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(StoreTokens.Space.sm),
                        ) {
                            Text(
                                text = "来源",
                                style = MiuixTheme.textStyles.footnote1,
                                color = colors.textMuted,
                            )
                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(StoreTokens.Space.xs),
                                verticalArrangement = Arrangement.spacedBy(StoreTokens.Space.xs),
                            ) {
                                distributionChoices.forEachIndexed { idx, choice ->
                                    FilterOptionChip(
                                        label = choice.label,
                                        selected = idx == selectedSourceIdx,
                                        onClick = {
                                            selectedSourceIdx = idx
                                            copiedFeedback = null
                                        },
                                    )
                                }
                            }
                        }
                    }

                    AnimatedVisibility(
                        visible = copiedFeedback != null,
                        enter = StoreMotion.Transitions.disclosureEnter(reducedMotion),
                        exit = StoreMotion.Transitions.disclosureExit(reducedMotion),
                    ) {
                        copiedFeedback?.let { msg ->
                            InlineStatusBanner(
                                message = msg,
                                dismissLabel = "关闭",
                                onDismiss = { copiedFeedback = null },
                            )
                        }
                    }

                    // Compact 3-column key facts bar
                    InsetHairlineDivider()
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(StoreTokens.Space.xl),
                    ) {
                        FactCell(
                            label = "版本",
                            value = latestRelease?.version ?: "未提供",
                            modifier = Modifier.weight(1f),
                        )
                        FactCell(
                            label = "许可证",
                            value = comp.projectLicense ?: "未声明",
                            modifier = Modifier.weight(1f),
                        )
                        FactCell(
                            label = "来源",
                            value = distributionChoices.joinToString(" · ") { it.label }.ifEmpty { "本地应用" },
                            modifier = Modifier.weight(1.2f),
                        )
                    }

                    // Sileo DepictionTabView-style underline tabs
                    SileoUnderlineTabBar(
                        tabs = tabs,
                        selectedIndex = selectedTabIndex,
                        onSelect = { selectedTabIndex = it },
                    )
                }
            }

            // 2. Active Tab Content with unified StoreMotion tab transition
            item(key = "detail-tab-body") {
                AnimatedContent(
                    targetState = selectedTabIndex,
                    transitionSpec = {
                        StoreMotion.Transitions.tabSwitch(
                            forward = targetState > initialState,
                            reduced = reducedMotion,
                        )
                    },
                    label = "detail-tab-content",
                ) { tabIdx ->
                    when (tabIdx) {
                        0 -> Column(verticalArrangement = Arrangement.spacedBy(StoreTokens.Space.xl)) {
                            if (comp.screenshots.isNotEmpty()) {
                                LazyRow(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .overScrollHorizontal(),
                                    overscrollEffect = null,
                                    horizontalArrangement = Arrangement.spacedBy(StoreTokens.Space.md),
                                ) {
                                    items(comp.screenshots) { shot ->
                                        val imgUrl = shot.preferredSourceImage()?.url
                                        if (!imgUrl.isNullOrBlank()) {
                                            ScreenshotPreviewBox(
                                                url = imgUrl,
                                                caption = shot.caption.resolve(locale),
                                                mediaLoader = mediaLoader,
                                                enabled = loadRemoteScreenshots,
                                                onClick = { previewScreenshot = shot },
                                                modifier = Modifier.width(340.dp),
                                            )
                                        }
                                    }
                                }
                            }

                            val richDesc = comp.localizedDescription(locale)
                            Column(verticalArrangement = Arrangement.spacedBy(StoreTokens.Space.md)) {
                                SectionHeader(title = "介绍")
                                if (richDesc != null && !richDesc.isEmpty) {
                                    RichTextContent(richText = richDesc)
                                } else {
                                    Text(
                                        text = comp.localizedSummary(locale) ?: "暂无详细介绍。",
                                        style = MiuixTheme.textStyles.body2,
                                        color = colors.textMuted,
                                    )
                                }

                                if (comp.categories.isNotEmpty()) {
                                    FlowRow(
                                        horizontalArrangement = Arrangement.spacedBy(StoreTokens.Space.xs),
                                        verticalArrangement = Arrangement.spacedBy(StoreTokens.Space.xs),
                                    ) {
                                        comp.categories.forEach { cat ->
                                            val displayLabel = StoreCategories.findById(cat)?.label ?: cat
                                            FilterOptionChip(
                                                label = displayLabel,
                                                selected = false,
                                                onClick = { onOpenCategory(cat) },
                                            )
                                        }
                                    }
                                }

                                if (comp.urls.isNotEmpty()) {
                                    InsetHairlineDivider()
                                    FlowRow(
                                        horizontalArrangement = Arrangement.spacedBy(StoreTokens.Space.lg),
                                        verticalArrangement = Arrangement.spacedBy(StoreTokens.Space.xs),
                                    ) {
                                        comp.urls.forEach { u ->
                                            val label = when (u.type) {
                                                UrlType.HOMEPAGE -> "项目主页"
                                                UrlType.BUGTRACKER -> "问题反馈"
                                                UrlType.VCS_BROWSER -> "源码仓库"
                                                UrlType.DONATION -> "赞助支持"
                                                UrlType.HELP -> "帮助文档"
                                                UrlType.FAQ -> "常见问题"
                                                UrlType.TRANSLATE -> "参与翻译"
                                                UrlType.CONTACT -> "联系开发者"
                                                UrlType.CONTRIBUTE -> "参与贡献"
                                                UrlType.UNKNOWN -> u.rawType ?: "相关链接"
                                            }
                                            Text(
                                                text = label,
                                                color = colors.accent,
                                                style = MiuixTheme.textStyles.body2,
                                                fontWeight = FontWeight.Medium,
                                                modifier = Modifier
                                                    .pointerHoverIcon(PointerIcon.Hand)
                                                    .clickable {
                                                        clipboard.setText(AnnotatedString(u.url))
                                                        copiedFeedback = "已复制${label}链接：${u.url}"
                                                    },
                                            )
                                        }
                                    }
                                }
                            }

                            if (addons.isNotEmpty() || extendedTargets.isNotEmpty() || suggested.isNotEmpty()) {
                                Column(verticalArrangement = Arrangement.spacedBy(StoreTokens.Space.lg)) {
                                    if (addons.isNotEmpty()) {
                                        InsetHairlineDivider()
                                        RelatedAppsSection(
                                            title = "扩展与插件",
                                            items = addons.take(8),
                                            locale = locale,
                                            mediaLoader = mediaLoader,
                                            onOpenRelatedApp = onOpenRelatedApp,
                                        )
                                    }
                                    if (extendedTargets.isNotEmpty()) {
                                        InsetHairlineDivider()
                                        RelatedAppsSection(
                                            title = "所属主应用",
                                            items = extendedTargets,
                                            locale = locale,
                                            mediaLoader = mediaLoader,
                                            onOpenRelatedApp = onOpenRelatedApp,
                                        )
                                    }
                                    if (suggested.isNotEmpty()) {
                                        InsetHairlineDivider()
                                        RelatedAppsSection(
                                            title = "相关应用",
                                            items = suggested.take(6),
                                            locale = locale,
                                            mediaLoader = mediaLoader,
                                            onOpenRelatedApp = onOpenRelatedApp,
                                        )
                                    }
                                }
                            }
                        }

                        1 -> if (comp.releases.isEmpty()) {
                            PlaceholderMessage(
                                icon = MiuixIcons.Symbol.Info,
                                title = "暂无版本历史",
                                explanation = "当前软件源未提供该软件的更新日志。",
                            )
                        } else {
                            val displayed = if (showAllReleases) comp.releases else comp.releases.take(5)
                            Column(verticalArrangement = Arrangement.spacedBy(StoreTokens.Space.md)) {
                                if (comp.releases.size > 5) {
                                    SectionHeader(
                                        title = "更新记录",
                                        actionLabel = if (showAllReleases) "收起" else "查看全部 ${comp.releases.size} 个版本",
                                        onAction = { showAllReleases = !showAllReleases },
                                    )
                                }
                                displayed.forEachIndexed { idx, rel ->
                                    if (idx > 0) InsetHairlineDivider()
                                    ReleaseRow(release = rel, locale = locale)
                                }
                            }
                        }

                        else -> {
                            val rows = remember(comp, resolvedIcon) {
                                buildList<Pair<String, String>> {
                                    add("软件标识" to comp.id)
                                    add("组件类型" to comp.type.specName)
                                    comp.metadataLicense?.let { add("元数据许可证" to it) }
                                    comp.sourcePackageName?.let { add("源码包" to it) }
                                    if (comp.packageNames.isNotEmpty()) {
                                        add("软件包" to comp.packageNames.joinToString(", "))
                                    }
                                    if (comp.bundles.isNotEmpty()) {
                                        add(
                                            "Bundle" to comp.bundles.joinToString("\n") { b ->
                                                buildString {
                                                    append("${b.type.specName}: ${b.id}")
                                                    b.runtime?.let { append(" (runtime=$it)") }
                                                }
                                            }
                                        )
                                    }
                                    if (comp.launchables.isNotEmpty()) {
                                        add(
                                            "启动项" to comp.launchables.joinToString(", ") { "${it.type.specName}:${it.value}" }
                                        )
                                    }
                                    resolvedIcon?.let { add("图标路径" to it.toString()) }
                                    if (comp.provides.isNotEmpty()) {
                                        add(
                                            "提供能力 (${comp.provides.size})" to
                                                comp.provides.take(12).joinToString(", ") { formatProvide(it) }
                                        )
                                    }
                                    if (comp.relations.isNotEmpty()) {
                                        add(
                                            "依赖与关联 (${comp.relations.size})" to
                                                comp.relations.take(10).joinToString("\n") { formatRelation(it) }
                                        )
                                    }
                                    if (comp.sources.isNotEmpty()) {
                                        add(
                                            "元数据文件 (${comp.sources.size})" to
                                                comp.sources.joinToString("\n") { src -> src.sourceLabel }
                                        )
                                    }
                                }
                            }

                            Column(modifier = Modifier.fillMaxWidth()) {
                                rows.forEachIndexed { idx, (label, value) ->
                                    if (idx > 0) InsetHairlineDivider()
                                    KeyValueTableRow(
                                        label = label,
                                        value = value,
                                        monospaceValue = true,
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }

        // Sileo PackageViewController-inspired scroll-sticky compact header bar
        AnimatedVisibility(
            visible = showStickyHeader,
            enter = StoreMotion.Transitions.stickyHeaderEnter(reducedMotion),
            exit = StoreMotion.Transitions.stickyHeaderExit(reducedMotion),
            modifier = Modifier
                .align(Alignment.TopCenter)
                .fillMaxWidth(),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(colors.canvas),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Row(
                    modifier = Modifier
                        .widthIn(max = StoreTokens.Layout.detailMaxWidth)
                        .fillMaxWidth()
                        .height(54.dp)
                        .padding(horizontal = StoreTokens.Space.xl),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(StoreTokens.Space.md),
                ) {
                    AppIconView(
                        component = comp,
                        mediaLoader = mediaLoader,
                        locale = locale,
                        size = StoreTokens.IconSize.compact,
                    )
                    Column(
                        modifier = Modifier.weight(1f),
                        verticalArrangement = Arrangement.spacedBy(1.dp),
                    ) {
                        Text(
                            text = appName,
                            color = colors.textPrimary,
                            style = MiuixTheme.textStyles.body2,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        if (!devName.isNullOrBlank()) {
                            Text(
                                text = devName,
                                color = colors.textMuted,
                                style = MiuixTheme.textStyles.footnote2,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                    if (activeChoice != null) {
                        SileoPillButton(
                            text = packageAction?.label ?: ctaLabel,
                            onClick = packageAction?.click ?: copyActiveCommand,
                            enabled = packageAction?.enabled ?: true,
                            prominent = true,
                            compact = true,
                        )
                    }
                }
                InsetHairlineDivider()
            }
        }

        // Screenshot lightbox overlay with proper focus handling
        val activeShot = previewScreenshot
        OverlayDialog(
            show = activeShot != null,
            title = activeShot?.caption?.resolve(locale) ?: appName,
            summary = activeShot?.preferredSourceImage()?.let { img ->
                if (img.width != null && img.height != null) "${img.width} × ${img.height}" else null
            },
            onDismissRequest = { previewScreenshot = null },
            onDismissFinished = lightboxFocus::restore,
        ) {
            lightboxFocus.Panel(
                show = activeShot != null,
                onDismiss = { previewScreenshot = null },
            ) {
                val url = activeShot?.preferredSourceImage()?.url
                if (!url.isNullOrBlank()) {
                    ScreenshotPreviewBox(
                        url = url,
                        caption = null,
                        mediaLoader = mediaLoader,
                        enabled = loadRemoteScreenshots,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
                Spacer(Modifier.height(StoreTokens.Space.md))
                DesktopActionButton(
                    text = "关闭",
                    onClick = { previewScreenshot = null },
                    primary = true,
                    enabled = activeShot != null,
                    modifier = Modifier
                        .fillMaxWidth()
                        .focusRequester(lightboxFocus.close),
                )
            }
        }
    }
}

@Composable
private fun RelatedAppsSection(
    title: String,
    items: List<ComponentSummary>,
    locale: io.silex.appstream.locale.LocalePreference,
    mediaLoader: StoreMediaLoader,
    onOpenRelatedApp: (ComponentSummary) -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(StoreTokens.Space.xs)) {
        SectionHeader(title = title)
        items.forEachIndexed { idx, app ->
            if (idx > 0) InsetHairlineDivider(startIndent = 64.dp, endIndent = StoreTokens.Space.md)
            AppListRow(
                summary = app,
                locale = locale,
                mediaLoader = mediaLoader,
                onClick = { onOpenRelatedApp(app) },
            )
        }
    }
}

private data class DistributionChoice(
    val label: String,
    val installCommand: String,
    val rpm: String? = null,
)

private fun buildDistributionChoices(comp: Component): List<DistributionChoice> = buildList {
    for (pkg in comp.packageNames.distinct()) {
        val label = if (comp.packageNames.size == 1) "系统软件源" else pkg
        add(DistributionChoice(label, "", rpm = pkg))
    }
    comp.bundles.forEach { bundle ->
        when (bundle.type) {
            BundleType.FLATPAK -> add(
                DistributionChoice(
                    label = "Flatpak",
                    installCommand = "flatpak install ${bundle.id}",
                )
            )
            BundleType.SNAP -> add(
                DistributionChoice(
                    label = "Snap",
                    installCommand = "snap install ${bundle.id}",
                )
            )
            else -> add(
                DistributionChoice(
                    label = bundle.type.specName,
                    installCommand = bundle.id,
                )
            )
        }
    }
}

@Composable
private fun FactCell(
    label: String,
    value: String,
    modifier: Modifier = Modifier,
) {
    val colors = StoreTokens.colors()
    Column(
        modifier = modifier,
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        Text(
            text = label,
            style = MiuixTheme.textStyles.footnote2,
            color = colors.textMuted,
        )
        Text(
            text = value,
            style = MiuixTheme.textStyles.body2,
            fontWeight = FontWeight.Medium,
            color = colors.textPrimary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun ReleaseRow(
    release: Release,
    locale: io.silex.appstream.locale.LocalePreference,
) {
    val colors = StoreTokens.colors()
    val dateLabel = release.date ?: release.resolvedEpochSeconds()?.let { epoch ->
        releaseDateFmt.format(Instant.ofEpochSecond(epoch).atZone(ZoneId.systemDefault()))
    } ?: ""
    val channelSuffix = when (release.type) {
        ReleaseType.DEVELOPMENT -> " · 开发版"
        ReleaseType.SNAPSHOT -> " · 快照版"
        else -> ""
    }

    Column(
        modifier = Modifier.padding(vertical = StoreTokens.Space.xs),
        verticalArrangement = Arrangement.spacedBy(StoreTokens.Space.xs),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = "v${release.version}$channelSuffix",
                style = MiuixTheme.textStyles.body1,
                fontWeight = FontWeight.SemiBold,
                color = colors.textPrimary,
            )
            if (dateLabel.isNotEmpty()) {
                Text(
                    text = dateLabel,
                    style = MiuixTheme.textStyles.footnote1,
                    color = colors.textMuted,
                )
            }
        }
        val desc = release.description.resolve(locale)
        if (desc != null && !desc.isEmpty) {
            RichTextContent(richText = desc)
        }
    }
}

private fun formatProvide(p: Provide): String = when (p) {
    is Provide.Binary -> "bin:${p.name}"
    is Provide.Library -> "lib:${p.name}"
    is Provide.MediaType -> "mime:${p.mimeType}"
    is Provide.Font -> "font:${p.name}"
    is Provide.Modalias -> "modalias:${p.pattern}"
    is Provide.Firmware -> "fw:${p.value}"
    is Provide.Python2 -> "py2:${p.module}"
    is Provide.Python3 -> "py3:${p.module}"
    is Provide.DBus -> "dbus:${p.busName}"
    is Provide.ComponentId -> "id:${p.id}"
    is Provide.Unknown -> "${p.kind}:${p.value}"
}

private fun formatRelation(r: Relation): String {
    val desc = when (val item = r.item) {
        is RelationItem.ComponentId -> "id=${item.id} ${item.compare?.specName.orEmpty()} ${item.version.orEmpty()}".trim()
        is RelationItem.Memory -> "memory >= ${item.mebibytes} MiB"
        is RelationItem.Kernel -> "kernel=${item.name} ${item.version.orEmpty()}".trim()
        is RelationItem.Control -> "control=${item.control}"
        is RelationItem.DisplayLength -> "display_length ${item.compare?.specName.orEmpty()} ${item.value}".trim()
        is RelationItem.Internet -> "internet=${item.connectivity}"
        is RelationItem.Modalias -> "modalias=${item.pattern}"
        is RelationItem.Firmware -> "firmware=${item.value}"
        is RelationItem.Unknown -> "${item.tag}=${item.value}"
    }
    return "[${r.kind.specName}] $desc"
}
