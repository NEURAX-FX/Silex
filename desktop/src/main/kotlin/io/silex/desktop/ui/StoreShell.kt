package io.silex.desktop.ui

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.clearText
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isAltPressed
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import io.silex.appstream.model.ComponentSummary
import io.silex.backend.Transactions
import io.silex.desktop.state.StoreRoute.Manage
import io.silex.desktop.ui.pages.ManagementPage
import io.silex.desktop.ui.pages.PackagePage
import io.silex.desktop.ui.pages.QueueButton
import io.silex.desktop.ui.pages.QueuePanel
import io.silex.desktop.ui.pages.TransactionQuestion
import top.yukonga.miuix.kmp.icon.symbol.Device
import io.silex.desktop.daemon.DaemonStatus
import io.silex.desktop.daemon.SilexCatalogDaemon
import io.silex.desktop.media.StoreMediaLoader
import io.silex.desktop.state.DesktopPreferences
import io.silex.desktop.state.PreferencesUpdate
import io.silex.desktop.state.StoreCategories
import io.silex.desktop.state.StoreCategory
import io.silex.desktop.state.StoreNavigator
import io.silex.desktop.state.StoreRoute
import io.silex.desktop.theme.LocalReducedMotion
import io.silex.desktop.theme.StoreMotion
import io.silex.desktop.theme.StoreTokens
import io.silex.desktop.ui.components.InlineStatusBanner
import io.silex.desktop.ui.components.InsetHairlineDivider
import io.silex.desktop.ui.components.categoryIcon
import io.silex.desktop.ui.pages.AppDetailPage
import io.silex.desktop.ui.pages.CatalogBrowsePage
import io.silex.desktop.ui.pages.DiagnosticsPage
import io.silex.desktop.ui.pages.DiscoverPage
import io.silex.desktop.ui.pages.SettingsPage
import io.silex.desktop.ui.pages.SourcesPage
import top.yukonga.miuix.kmp.basic.BreadcrumbBar
import top.yukonga.miuix.kmp.basic.BreadcrumbItem
import top.yukonga.miuix.kmp.basic.HorizontalDivider
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.IconButton
import top.yukonga.miuix.kmp.basic.NavigationBar
import top.yukonga.miuix.kmp.basic.NavigationBarItem
import top.yukonga.miuix.kmp.basic.Scaffold
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextField
import top.yukonga.miuix.kmp.basic.TextFieldDefaults
import top.yukonga.miuix.kmp.basic.VerticalDivider
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.symbol.AppSettings
import top.yukonga.miuix.kmp.icon.symbol.ArrowLeft
import top.yukonga.miuix.kmp.icon.symbol.ArrowRight
import top.yukonga.miuix.kmp.icon.symbol.Close1
import top.yukonga.miuix.kmp.icon.symbol.Compass
import top.yukonga.miuix.kmp.icon.symbol.FilePackage
import top.yukonga.miuix.kmp.icon.symbol.Refresh
import top.yukonga.miuix.kmp.icon.symbol.Search
import top.yukonga.miuix.kmp.icon.symbol.SidebarCollapse
import top.yukonga.miuix.kmp.icon.symbol.SidebarExpand
import top.yukonga.miuix.kmp.icon.symbol.Store
import top.yukonga.miuix.kmp.material.isRuntimeShaderSupported
import top.yukonga.miuix.kmp.squircle.squircleSurface
import top.yukonga.miuix.kmp.symbol.VariableSymbol
import top.yukonga.miuix.kmp.symbol.rememberSymbolPainter
import top.yukonga.miuix.kmp.symbol.toImageVector
import top.yukonga.miuix.kmp.theme.MiuixTheme
import top.yukonga.miuix.kmp.utils.overScrollVertical

/**
 * Primary desktop software store shell aligned with DESIGN.md:
 * - Solid semantic surfaces (no decorative blur/glassmorphism or gradients)
 * - Clean user-goal navigation (Discover, All Apps, Categories, Sources, Settings)
 * - Zero persistent L3 infrastructure/daemon status widgets in the main window
 * - Actionable inline notice shown ONLY when an anomaly impacts user tasks
 */
@Composable
fun SilexStoreShell(
    transactions: Transactions,
    closeBlocked: Boolean,
    onCloseNotice: () -> Unit,
    daemon: SilexCatalogDaemon,
    mediaLoader: StoreMediaLoader,
    preferences: DesktopPreferences,
    onPreferencesChange: (PreferencesUpdate) -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = StoreTokens.colors()
    val snapshot by daemon.snapshot.collectAsState()
    val navigator = remember {
        StoreNavigator(
            initialViewMode = preferences.defaultViewMode,
            initialDesktopAppsOnly = preferences.desktopAppsOnlyByDefault,
        )
    }

    LaunchedEffect(preferences.defaultViewMode) {
        navigator.viewMode = preferences.defaultViewMode
    }
    LaunchedEffect(preferences.desktopAppsOnlyByDefault) {
        if (navigator.filter.selectedTypes.isEmpty()) {
            navigator.filter = navigator.filter.copy(desktopAppsOnly = preferences.desktopAppsOnlyByDefault)
        }
    }

    val searchState = rememberTextFieldState()
    val searchFocusRequester = remember { FocusRequester() }
    var compactDrawerOpen by remember { mutableStateOf(false) }
    var queueOpen by remember { mutableStateOf(false) }
    val openQueue: () -> Unit = remember { { compactDrawerOpen = false; queueOpen = true } }
    var watcherNoticeDismissed by remember { mutableStateOf(false) }
    val navigate: (StoreRoute) -> Unit = remember {
        { route ->
            compactDrawerOpen = false
            navigator.selectSection(route)
        }
    }
    val pageFocus = remember { FocusRequester() }
    val questionFocus = remember { DialogFocus(pageFocus) }
    LaunchedEffect(navigator.currentRoute) {
        if (!queueOpen && navigator.currentRoute !is StoreRoute.Search && transactions.state.value.question == null) {
            pageFocus.requestFocus()
        }
    }
    TransactionQuestion(transactions, questionFocus)
    LaunchedEffect(closeBlocked) {
        if (closeBlocked) {
            openQueue()
            onCloseNotice()
        }
    }

    LaunchedEffect(snapshot.watcherUnavailable) {
        if (!snapshot.watcherUnavailable) {
            watcherNoticeDismissed = false
        }
    }

    val searchText = searchState.text.toString()
    LaunchedEffect(searchText) {
        navigator.updateSearch(searchText)
    }

    val discoverListState = rememberLazyListState()
    val browseListState = rememberLazyListState()
    val sourcesListState = rememberLazyListState()
    val settingsListState = rememberLazyListState()
    val diagnosticsListState = rememberLazyListState()

    val runtimeShaderSupported = remember { isRuntimeShaderSupported() }
    val smoothCornersActive = preferences.smoothCorners && runtimeShaderSupported

    val openApp: (ComponentSummary) -> Unit = remember(daemon) {
        { summary ->
            navigator.openAppDetail(
                componentId = summary.id,
                titleHint = summary.localizedName(daemon.localePreference),
            )
        }
    }
    val openCategory: (StoreCategory) -> Unit = remember {
        { cat ->
            searchState.clearText()
            navigator.selectSection(StoreRoute.Category(cat.id, cat.label))
            compactDrawerOpen = false
        }
    }
    val openCategoryById: (String) -> Unit = remember {
        { rawId ->
            val known = StoreCategories.findById(rawId)
            val label = known?.label ?: rawId
            searchState.clearText()
            navigator.selectSection(StoreRoute.Category(known?.id ?: rawId, label))
        }
    }

    Scaffold(
        containerColor = colors.canvas,
        contentWindowInsets = WindowInsets(0),
        modifier = modifier
            .fillMaxSize()
            .then(questionFocus.background)
            .onPreviewKeyEvent { event ->
                if (event.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                when {
                    event.isCtrlPressed && event.key == Key.J -> {
                        if (queueOpen) queueOpen = false else openQueue()
                        true
                    }
                    queueOpen && event.key == Key.Escape -> { queueOpen = false; true }
                    queueOpen -> false
                    event.isCtrlPressed && event.key == Key.I -> { navigate(Manage.Import); true }
                    event.isCtrlPressed && event.key == Key.U -> { navigate(Manage.Updates); true }
                    event.isCtrlPressed && event.key == Key.P -> { navigate(Manage.Installed); true }
                    event.isCtrlPressed && event.key == Key.F -> {
                        navigator.sidebarCollapsed = false
                        compactDrawerOpen = true
                        try { searchFocusRequester.requestFocus() } catch (_: Throwable) {}
                        true
                    }
                    event.isCtrlPressed && event.key == Key.R -> {
                        daemon.triggerRefresh("shortcut-ctrl-r")
                        true
                    }
                    event.key == Key.F5 -> {
                        daemon.triggerRefresh("shortcut-f5")
                        true
                    }
                    event.isAltPressed && event.key == Key.DirectionLeft -> {
                        navigator.goBack()
                    }
                    event.isAltPressed && event.key == Key.DirectionRight -> {
                        navigator.goForward()
                    }
                    event.isCtrlPressed && event.key == Key.One -> {
                        searchState.clearText()
                        navigator.selectSection(StoreRoute.Discover)
                        true
                    }
                    event.isCtrlPressed && event.key == Key.Two -> {
                        searchState.clearText()
                        navigator.selectSection(StoreRoute.AllApps)
                        true
                    }
                    event.isCtrlPressed && event.key == Key.Three -> {
                        navigator.selectSection(StoreRoute.Sources)
                        true
                    }
                    event.isCtrlPressed && event.key == Key.Four -> {
                        navigator.selectSection(StoreRoute.Settings)
                        true
                    }
                    event.key == Key.Escape -> {
                        when {
                            compactDrawerOpen -> {
                                compactDrawerOpen = false
                                true
                            }
                            searchState.text.isNotEmpty() -> {
                                searchState.clearText()
                                true
                            }
                            navigator.canGoBack -> navigator.goBack()
                            else -> false
                        }
                    }
                    else -> false
                }
            }
            .focusRequester(pageFocus)
            .focusable(),
    ) { _ ->
        val reducedMotion = LocalReducedMotion.current
        BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
            val isWide = maxWidth >= StoreTokens.Layout.compactSidebarBreakpoint
            val showSidebar = isWide && !navigator.sidebarCollapsed

            val panelWidth = if (isWide) 444.dp else maxWidth
            val background = if (queueOpen) Modifier.focusProperties { canFocus = false; onEnter = { cancelFocusChange() } }
                .clearAndSetSemantics { } else Modifier
            Column(modifier = Modifier.fillMaxSize().then(background)) {
                Row(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth(),
                ) {
                    AnimatedVisibility(
                        visible = showSidebar,
                        enter = StoreMotion.Transitions.sidebarEnter(reducedMotion),
                        exit = StoreMotion.Transitions.sidebarExit(reducedMotion),
                    ) {
                        Row(modifier = Modifier.fillMaxHeight()) {
                            StoreSidebar(
                                queue = { if (!queueOpen) QueueButton(transactions, openQueue, questionFocus.triggerModifier().fillMaxWidth()) },
                                currentRoute = navigator.currentRoute,
                                searchState = searchState,
                                searchFocusRequester = searchFocusRequester,
                                onSelectDiscover = {
                                    searchState.clearText()
                                    navigator.selectSection(StoreRoute.Discover)
                                },
                                onSelectAllApps = {
                                    searchState.clearText()
                                    navigator.selectSection(StoreRoute.AllApps)
                                },
                                onSelectCategory = openCategory,
                                onManage = { navigate(Manage.Installed) },
                                onSelectSources = { navigator.selectSection(StoreRoute.Sources) },
                                onSelectSettings = { navigator.selectSection(StoreRoute.Settings) },
                                modifier = Modifier
                                    .width(StoreTokens.Layout.sidebarWidth)
                                    .fillMaxHeight(),
                            )
                            VerticalDivider(thickness = 0.75.dp, color = colors.divider)
                        }
                    }

                    // Main Content Pane
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxHeight()
                            .clipToBounds()
                            .background(colors.canvas),
                    ) {
                        Column(modifier = Modifier.fillMaxSize()) {
                            StoreTopToolbar(
                                transactions = transactions,
                                onQueue = if (showSidebar || queueOpen) null else openQueue,
                                questionFocus = questionFocus,
                                navigator = navigator,
                                isWide = isWide,
                                sidebarVisible = showSidebar,
                                isIndexing = snapshot.status == DaemonStatus.INDEXING,
                                onToggleSidebar = {
                                    if (isWide) {
                                        navigator.sidebarCollapsed = !navigator.sidebarCollapsed
                                    } else {
                                        compactDrawerOpen = !compactDrawerOpen
                                    }
                                },
                                onRefresh = { daemon.triggerRefresh("toolbar") },
                            )
                            InsetHairlineDivider()

                            val showErrorBanner =
                                snapshot.status == DaemonStatus.ERROR && navigator.currentRoute !is StoreRoute.Diagnostics
                            val showWatcherBanner =
                                !showErrorBanner &&
                                    preferences.autoWatchDaemon &&
                                    snapshot.watcherUnavailable &&
                                    !watcherNoticeDismissed &&
                                    navigator.currentRoute !is StoreRoute.Diagnostics

                            // Surface infrastructure anomalies ONLY when they impact user tasks
                            AnimatedVisibility(
                                visible = showErrorBanner || showWatcherBanner,
                                enter = StoreMotion.Transitions.disclosureEnter(reducedMotion),
                                exit = StoreMotion.Transitions.disclosureExit(reducedMotion),
                            ) {
                                if (showErrorBanner) {
                                    InlineStatusBanner(
                                        message = "无法刷新软件目录，请手动重试。",
                                        isError = true,
                                        actionLabel = "重试",
                                        onAction = { daemon.triggerRefresh("error-banner") },
                                        modifier = Modifier.padding(
                                            horizontal = StoreTokens.Space.xl,
                                            vertical = StoreTokens.Space.sm,
                                        ),
                                    )
                                } else {
                                    InlineStatusBanner(
                                        message = "无法自动刷新软件目录，请手动刷新。",
                                        isError = false,
                                        actionLabel = "手动刷新",
                                        onAction = { daemon.triggerRefresh("watcher-fallback") },
                                        dismissLabel = "忽略",
                                        onDismiss = { watcherNoticeDismissed = true },
                                        modifier = Modifier.padding(
                                            horizontal = StoreTokens.Space.xl,
                                            vertical = StoreTokens.Space.sm,
                                        ),
                                    )
                                }
                            }

                            AnimatedContent(
                                targetState = navigator.currentRoute,
                                transitionSpec = { StoreMotion.Transitions.pageSwitch(reducedMotion) },
                                contentKey = { routeTransitionKey(it) },
                                label = "store-route-transition",
                                modifier = Modifier
                                    .weight(1f)
                                    .fillMaxWidth(),
                            ) { route ->
                                when (route) {
                                    StoreRoute.Discover -> DiscoverPage(
                                        daemon = daemon,
                                        snapshot = snapshot,
                                        mediaLoader = mediaLoader,
                                        loadRemoteScreenshots = preferences.loadRemoteScreenshots,
                                        listState = discoverListState,
                                        showCategoryShortcuts = !showSidebar,
                                        onOpenApp = openApp,
                                        onOpenCategory = openCategory,
                                        onOpenAllApps = { navigator.selectSection(StoreRoute.AllApps) },
                                    )

                                    StoreRoute.AllApps -> CatalogBrowsePage(
                                        title = "全部软件",
                                        searchQuery = null,
                                        categoryId = null,
                                        daemon = daemon,
                                        snapshot = snapshot,
                                        mediaLoader = mediaLoader,
                                        viewMode = navigator.viewMode,
                                        onViewModeChange = { mode ->
                                            navigator.viewMode = mode
                                            onPreferencesChange { it.copy(defaultViewMode = mode) }
                                        },
                                        filter = navigator.filter,
                                        onFilterChange = { navigator.filter = it },
                                        showAdvancedFilters = navigator.showAdvancedFilters,
                                        onToggleAdvancedFilters = {
                                            navigator.showAdvancedFilters = !navigator.showAdvancedFilters
                                        },
                                        onResetFilters = {
                                            navigator.resetFilters(preferences.desktopAppsOnlyByDefault)
                                        },
                                        listState = browseListState,
                                        onOpenApp = openApp,
                                    )

                                    is StoreRoute.Category -> CatalogBrowsePage(
                                        title = route.label,
                                        searchQuery = null,
                                        categoryId = route.categoryId,
                                        daemon = daemon,
                                        snapshot = snapshot,
                                        mediaLoader = mediaLoader,
                                        viewMode = navigator.viewMode,
                                        onViewModeChange = { mode ->
                                            navigator.viewMode = mode
                                            onPreferencesChange { it.copy(defaultViewMode = mode) }
                                        },
                                        filter = navigator.filter,
                                        onFilterChange = { navigator.filter = it },
                                        showAdvancedFilters = navigator.showAdvancedFilters,
                                        onToggleAdvancedFilters = {
                                            navigator.showAdvancedFilters = !navigator.showAdvancedFilters
                                        },
                                        onResetFilters = {
                                            navigator.resetFilters(preferences.desktopAppsOnlyByDefault)
                                        },
                                        listState = browseListState,
                                        onOpenApp = openApp,
                                    )

                                    is StoreRoute.Search -> CatalogBrowsePage(
                                        title = "搜索“${route.query}”",
                                        searchQuery = route.query,
                                        categoryId = null,
                                        daemon = daemon,
                                        snapshot = snapshot,
                                        mediaLoader = mediaLoader,
                                        viewMode = navigator.viewMode,
                                        onViewModeChange = { mode ->
                                            navigator.viewMode = mode
                                            onPreferencesChange { it.copy(defaultViewMode = mode) }
                                        },
                                        filter = navigator.filter,
                                        onFilterChange = { navigator.filter = it },
                                        showAdvancedFilters = navigator.showAdvancedFilters,
                                        onToggleAdvancedFilters = {
                                            navigator.showAdvancedFilters = !navigator.showAdvancedFilters
                                        },
                                        onResetFilters = {
                                            navigator.resetFilters(preferences.desktopAppsOnlyByDefault)
                                        },
                                        listState = browseListState,
                                        onOpenApp = openApp,
                                    )

                                    is StoreRoute.AppDetail -> AppDetailPage(
                                        transactions = transactions,
                                        onQueue = openQueue,
                                        navigate = navigate,
                                        componentId = route.componentId,
                                        daemon = daemon,
                                        revision = snapshot.revision,
                                        mediaLoader = mediaLoader,
                                        loadRemoteScreenshots = preferences.loadRemoteScreenshots,
                                        onOpenRelatedApp = openApp,
                                        onOpenCategory = openCategoryById,
                                    )

                                    is Manage -> ManagementPage(route, transactions, navigate, openQueue)
                                    is StoreRoute.Package -> PackagePage(route, transactions, openQueue)
                                    StoreRoute.Sources -> SourcesPage(
                                        transactions = transactions,
                                        snapshot = snapshot,
                                        listState = sourcesListState,
                                        onRefreshNow = { daemon.triggerRefresh("sources-page") },
                                    )

                                    StoreRoute.Settings -> SettingsPage(
                                        preferences = preferences,
                                        runtimeShaderSupported = runtimeShaderSupported,
                                        smoothCornersActive = smoothCornersActive,
                                        onPreferencesChange = onPreferencesChange,
                                        onOpenDiagnostics = { navigator.openDiagnostics() },
                                        listState = settingsListState,
                                    )

                                    StoreRoute.Diagnostics -> DiagnosticsPage(
                                        snapshot = snapshot,
                                        mediaLoader = mediaLoader,
                                        listState = diagnosticsListState,
                                        onRefreshNow = { daemon.triggerRefresh("diagnostics") },
                                        onClearCaches = {
                                            daemon.clearDetailCache()
                                            mediaLoader.clearCaches()
                                        },
                                    )
                                }
                            }
                        }

                        androidx.compose.animation.AnimatedVisibility(
                            visible = !isWide && compactDrawerOpen,
                            enter = StoreMotion.Transitions.drawerBackdropEnter(reducedMotion),
                            exit = StoreMotion.Transitions.drawerBackdropExit(reducedMotion),
                        ) {
                            Box(
                                modifier = Modifier
                                    .fillMaxSize()
                                    .background(Color.Black.copy(alpha = 0.42f))
                                    .clickable { compactDrawerOpen = false },
                            ) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxHeight()
                                        .animateEnterExit(
                                            enter = StoreMotion.Transitions.drawerPanelEnter(reducedMotion),
                                            exit = StoreMotion.Transitions.drawerPanelExit(reducedMotion),
                                        ),
                                ) {
                                    StoreSidebar(
                                        queue = {},
                                        currentRoute = navigator.currentRoute,
                                        searchState = searchState,
                                        searchFocusRequester = searchFocusRequester,
                                        onSelectDiscover = {
                                            searchState.clearText()
                                            navigator.selectSection(StoreRoute.Discover)
                                            compactDrawerOpen = false
                                        },
                                        onSelectAllApps = {
                                            searchState.clearText()
                                            navigator.selectSection(StoreRoute.AllApps)
                                            compactDrawerOpen = false
                                        },
                                        onSelectCategory = openCategory,
                                        onManage = { navigate(Manage.Installed) },
                                        onSelectSources = {
                                            navigator.selectSection(StoreRoute.Sources)
                                            compactDrawerOpen = false
                                        },
                                        onSelectSettings = {
                                            navigator.selectSection(StoreRoute.Settings)
                                            compactDrawerOpen = false
                                        },
                                        modifier = Modifier
                                            .width(StoreTokens.Layout.sidebarWidth)
                                            .fillMaxHeight()
                                            .clickable(enabled = false) {},
                                    )
                                    VerticalDivider(thickness = 0.75.dp, color = colors.divider)
                                }
                            }
                        }
                    }
                }

                if (!isWide) {
                    val discoverIcon = remember { MiuixIcons.Symbol.Compass.toImageVector() }
                    val allAppsIcon = remember { MiuixIcons.Symbol.Store.toImageVector() }
                    val sourcesIcon = remember { MiuixIcons.Symbol.FilePackage.toImageVector() }
                    val installedIcon = remember { MiuixIcons.Symbol.Device.toImageVector() }
                    val settingsIcon = remember { MiuixIcons.Symbol.AppSettings.toImageVector() }
                    val route = navigator.currentRoute

                    HorizontalDivider()
                    NavigationBar(
                        color = colors.sidebarBackground,
                        defaultWindowInsetsPadding = false,
                    ) {
                        NavigationBarItem(
                            selected = route is StoreRoute.Discover,
                            onClick = {
                                searchState.clearText()
                                navigator.selectSection(StoreRoute.Discover)
                            },
                            icon = discoverIcon,
                            label = "探索",
                        )
                        NavigationBarItem(
                            selected = route is StoreRoute.AllApps || route is StoreRoute.Category || route is StoreRoute.Search,
                            onClick = {
                                searchState.clearText()
                                navigator.selectSection(StoreRoute.AllApps)
                            },
                            icon = allAppsIcon,
                            label = "全部",
                        )
                        NavigationBarItem(
                            selected = route is Manage,
                            onClick = { navigate(Manage.Installed) },
                            icon = installedIcon,
                            label = "管理",
                        )
                        NavigationBarItem(
                            selected = route is StoreRoute.Sources,
                            onClick = { navigator.selectSection(StoreRoute.Sources) },
                            icon = sourcesIcon,
                            label = "软件源",
                        )
                        NavigationBarItem(
                            selected = route is StoreRoute.Settings || route is StoreRoute.Diagnostics,
                            onClick = { navigator.selectSection(StoreRoute.Settings) },
                            icon = settingsIcon,
                            label = "设置",
                        )
                    }
                }
            }
            // Overlay rather than a navigation destination: keep scroll, form and search state alive.
            if (queueOpen) {
                Box(Modifier.fillMaxSize().clickable(interactionSource = null, indication = null) { queueOpen = false })
            }
            androidx.compose.animation.AnimatedVisibility(
                visible = queueOpen,
                modifier = Modifier.align(Alignment.CenterEnd),
                enter = StoreMotion.Transitions.drawerPanelEnter(reducedMotion, fromEnd = true),
                exit = StoreMotion.Transitions.drawerPanelExit(reducedMotion, fromEnd = true),
            ) {
                Row(Modifier.width(panelWidth).fillMaxHeight().background(colors.canvas)
                    .clickable(enabled = false, interactionSource = null, indication = null) {}) {
                    if (isWide) VerticalDivider(thickness = 0.75.dp, color = colors.divider)
                    QueuePanel(transactions, daemon, mediaLoader, onDismiss = { queueOpen = false })
                }
            }
            LaunchedEffect(queueOpen) {
                if (!queueOpen && transactions.state.value.question == null) pageFocus.requestFocus()
            }
        }
    }
}

@Composable
private fun StoreTopToolbar(
    transactions: Transactions,
    onQueue: (() -> Unit)?,
    questionFocus: DialogFocus,
    navigator: StoreNavigator,
    isWide: Boolean,
    sidebarVisible: Boolean,
    isIndexing: Boolean,
    onToggleSidebar: () -> Unit,
    onRefresh: () -> Unit,
) {
    val colors = StoreTokens.colors()
    val breadcrumbs = navigator.breadcrumbs
    val breadcrumbItems = remember(breadcrumbs) {
        breadcrumbs.map { route ->
            BreadcrumbItem(text = routeLabel(route), path = route.toString())
        }
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(StoreTokens.Layout.topToolbarHeight)
            .background(colors.canvas)
            .padding(horizontal = StoreTokens.Space.md),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(StoreTokens.Space.xs),
    ) {
        IconButton(
            onClick = onToggleSidebar,
            modifier = Modifier.pointerHoverIcon(PointerIcon.Hand),
        ) {
            val sidebarSymbol = if (isWide && sidebarVisible) {
                MiuixIcons.Symbol.SidebarCollapse
            } else {
                MiuixIcons.Symbol.SidebarExpand
            }
            Icon(
                painter = rememberSymbolPainter(sidebarSymbol),
                contentDescription = if (sidebarVisible) "收起侧边栏" else "展开侧边栏",
                tint = colors.textPrimary,
                modifier = Modifier.size(StoreTokens.IconSize.smallMedium),
            )
        }

        IconButton(
            onClick = { navigator.goBack() },
            enabled = navigator.canGoBack,
            modifier = Modifier.pointerHoverIcon(if (navigator.canGoBack) PointerIcon.Hand else PointerIcon.Default),
        ) {
            Icon(
                painter = rememberSymbolPainter(MiuixIcons.Symbol.ArrowLeft),
                contentDescription = "后退",
                tint = if (navigator.canGoBack) colors.textPrimary else colors.textMuted.copy(alpha = 0.4f),
                modifier = Modifier.size(StoreTokens.IconSize.smallMedium),
            )
        }

        IconButton(
            onClick = { navigator.goForward() },
            enabled = navigator.canGoForward,
            modifier = Modifier.pointerHoverIcon(if (navigator.canGoForward) PointerIcon.Hand else PointerIcon.Default),
        ) {
            Icon(
                painter = rememberSymbolPainter(MiuixIcons.Symbol.ArrowRight),
                contentDescription = "前进",
                tint = if (navigator.canGoForward) colors.textPrimary else colors.textMuted.copy(alpha = 0.4f),
                modifier = Modifier.size(StoreTokens.IconSize.smallMedium),
            )
        }

        Spacer(Modifier.width(StoreTokens.Space.xs))

        Box(modifier = Modifier.weight(1f)) {
            if (breadcrumbItems.size > 1) {
                BreadcrumbBar(
                    items = breadcrumbItems,
                    onItemClick = { index -> navigator.navigateToBreadcrumb(index) },
                )
            } else {
                Text(
                    text = breadcrumbItems.firstOrNull()?.text ?: "探索",
                    style = MiuixTheme.textStyles.headline2,
                    fontWeight = FontWeight.SemiBold,
                    color = colors.textPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }

        if (onQueue != null) QueueButton(transactions, onQueue, questionFocus.triggerModifier())
        IconButton(
            onClick = onRefresh,
            enabled = !isIndexing,
            modifier = Modifier.pointerHoverIcon(if (!isIndexing) PointerIcon.Hand else PointerIcon.Default),
        ) {
            Icon(
                painter = rememberSymbolPainter(MiuixIcons.Symbol.Refresh),
                contentDescription = "刷新软件目录",
                tint = if (isIndexing) colors.accent else colors.textPrimary,
                modifier = Modifier.size(StoreTokens.IconSize.smallMedium),
            )
        }
    }
}

@Composable
private fun StoreSidebar(
    queue: @Composable () -> Unit,
    currentRoute: StoreRoute,
    searchState: androidx.compose.foundation.text.input.TextFieldState,
    searchFocusRequester: FocusRequester,
    onSelectDiscover: () -> Unit,
    onSelectAllApps: () -> Unit,
    onSelectCategory: (StoreCategory) -> Unit,
    onManage: () -> Unit,
    onSelectSources: () -> Unit,
    onSelectSettings: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = StoreTokens.colors()

    Column(
        modifier = modifier
            .background(colors.sidebarBackground)
            .padding(horizontal = StoreTokens.Space.md, vertical = StoreTokens.Space.md),
    ) {
        TextField(
            state = searchState,
            label = "搜索软件",
            useLabelAsPlaceholder = true,
            colors = TextFieldDefaults.textFieldColors(
                backgroundColor = colors.searchFieldBackground,
                labelColor = colors.textMuted,
                borderColor = colors.accent,
            ),
            insideMargin = DpSize(10.dp, 9.dp),
            cornerRadius = StoreTokens.Radius.control,
            lineLimits = TextFieldLineLimits.SingleLine,
            leadingIcon = {
                Icon(
                    painter = rememberSymbolPainter(MiuixIcons.Symbol.Search),
                    contentDescription = null,
                    tint = colors.textMuted,
                    modifier = Modifier
                        .padding(start = 10.dp, end = 6.dp)
                        .size(StoreTokens.IconSize.small),
                )
            },
            trailingIcon = if (searchState.text.isNotEmpty()) {
                {
                    IconButton(
                        onClick = { searchState.clearText() },
                        modifier = Modifier
                            .size(28.dp)
                            .pointerHoverIcon(PointerIcon.Hand),
                    ) {
                        Icon(
                            painter = rememberSymbolPainter(MiuixIcons.Symbol.Close1),
                            contentDescription = "清空搜索",
                            tint = colors.textMuted,
                            modifier = Modifier.size(14.dp),
                        )
                    }
                }
            } else {
                null
            },
            modifier = Modifier
                .fillMaxWidth()
                .focusRequester(searchFocusRequester),
        )

        Spacer(Modifier.height(StoreTokens.Space.md))

        LazyColumn(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .overScrollVertical(),
            overscrollEffect = null,
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            item(key = "nav-discover") {
                SidebarNavItem(
                    label = "探索",
                    icon = MiuixIcons.Symbol.Compass,
                    selected = currentRoute is StoreRoute.Discover,
                    onClick = onSelectDiscover,
                )
            }
            item(key = "nav-all") {
                SidebarNavItem(
                    label = "全部软件",
                    icon = MiuixIcons.Symbol.Store,
                    selected = currentRoute is StoreRoute.AllApps,
                    onClick = onSelectAllApps,
                )
            }

            item(key = "nav-manage") {
                SidebarNavItem(
                    label = "软件管理",
                    icon = MiuixIcons.Symbol.Device,
                    selected = currentRoute is Manage,
                    onClick = onManage,
                )
            }
            item(key = "nav-cat-header") {
                Text(
                    text = "分类",
                    style = MiuixTheme.textStyles.footnote2,
                    fontWeight = FontWeight.Medium,
                    color = colors.textMuted,
                    modifier = Modifier.padding(
                        start = StoreTokens.Space.sm,
                        top = StoreTokens.Space.lg,
                        bottom = StoreTokens.Space.xs,
                    ),
                )
            }

            items(StoreCategories.all, key = { "cat-${it.id}" }) { cat ->
                SidebarNavItem(
                    label = cat.label,
                    icon = categoryIcon(cat.id),
                    selected = currentRoute is StoreRoute.Category &&
                        currentRoute.categoryId.equals(cat.id, ignoreCase = true),
                    onClick = { onSelectCategory(cat) },
                )
            }
        }

        Spacer(Modifier.height(StoreTokens.Space.sm))
        InsetHairlineDivider()
        Spacer(Modifier.height(StoreTokens.Space.sm))

        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
            queue()
            SidebarNavItem(
                label = "软件源",
                icon = MiuixIcons.Symbol.FilePackage,
                selected = currentRoute is StoreRoute.Sources,
                onClick = onSelectSources,
            )
            SidebarNavItem(
                label = "设置",
                icon = MiuixIcons.Symbol.AppSettings,
                selected = currentRoute is StoreRoute.Settings || currentRoute is StoreRoute.Diagnostics,
                onClick = onSelectSettings,
            )
        }
    }
}

@Composable
private fun SidebarNavItem(
    label: String,
    icon: VariableSymbol,
    selected: Boolean,
    onClick: () -> Unit,
) {
    val colors = StoreTokens.colors()
    val interaction = remember { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()

    val bg by StoreMotion.animateColor(
        targetValue = when {
            selected -> colors.sidebarItemSelected
            hovered -> colors.sidebarItemHover
            else -> Color.Transparent
        },
        label = "sidebar-item-bg",
    )
    val fg by StoreMotion.animateColor(
        targetValue = when {
            selected -> colors.textPrimary
            hovered -> colors.textPrimary
            else -> colors.textPrimary.copy(alpha = 0.86f)
        },
        label = "sidebar-item-fg",
    )
    val iconTint by StoreMotion.animateColor(
        targetValue = when {
            selected -> colors.accent
            hovered -> colors.textPrimary
            else -> colors.textSecondary
        },
        label = "sidebar-item-icon",
    )
    val indicatorHeight by StoreMotion.animateDp(
        targetValue = if (selected) 16.dp else 0.dp,
        label = "sidebar-indicator-height",
    )
    val indicatorAlpha by StoreMotion.animateFloat(
        targetValue = if (selected) 1f else 0f,
        label = "sidebar-indicator-alpha",
    )

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .squircleSurface(color = bg, cornerRadius = StoreTokens.Radius.control)
            .hoverable(interaction)
            .pointerHoverIcon(PointerIcon.Hand)
            .clickable(onClick = onClick)
            .padding(start = 4.dp, end = 10.dp, top = 8.dp, bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier = Modifier
                .width(3.dp)
                .height(indicatorHeight)
                .alpha(indicatorAlpha)
                .clip(CircleShape)
                .background(colors.accent),
        )
        Spacer(Modifier.width(7.dp))
        Icon(
            painter = rememberSymbolPainter(icon),
            contentDescription = null,
            tint = iconTint,
            modifier = Modifier.size(StoreTokens.IconSize.smallMedium),
        )
        Spacer(Modifier.width(10.dp))
        Text(
            text = label,
            color = fg,
            style = MiuixTheme.textStyles.body2,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
    }
}

private fun routeTransitionKey(route: StoreRoute): Any = when (route) {
    is StoreRoute.Search -> "search"
    else -> route
}

private fun routeLabel(route: StoreRoute): String = when (route) {
    is Manage -> route.label
    is StoreRoute.Package -> route.name
    StoreRoute.Discover -> "探索"
    StoreRoute.AllApps -> "全部软件"
    is StoreRoute.Category -> route.label
    is StoreRoute.Search -> "搜索“${route.query}”"
    is StoreRoute.AppDetail -> route.titleHint
    StoreRoute.Sources -> "软件源"
    StoreRoute.Settings -> "设置"
    StoreRoute.Diagnostics -> "诊断"
}
