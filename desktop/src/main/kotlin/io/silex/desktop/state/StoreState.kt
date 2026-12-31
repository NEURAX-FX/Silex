package io.silex.desktop.state

import androidx.compose.runtime.Immutable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import io.silex.appstream.model.BundleType
import io.silex.appstream.model.ComponentType
import io.silex.appstream.pool.SortOrder

/**
 * Curated Freedesktop AppStream top-level categories displayed in the sidebar and Discover page.
 */
@Immutable
data class StoreCategory(
    val id: String,
    val label: String,
    val description: String,
)

object StoreCategories {
    val all: List<StoreCategory> = listOf(
        StoreCategory("Development", "开发工具", "编辑器、IDE、终端与调试工具"),
        StoreCategory("AudioVideo", "影音播放", "视频剪辑、音乐播放与录屏直播"),
        StoreCategory("Graphics", "图形与设计", "矢量绘图、照片处理与 3D 建模"),
        StoreCategory("Network", "网络与通讯", "浏览器、邮件客户端与即时通讯"),
        StoreCategory("Office", "办公效率", "文档编辑、表格、笔记与阅读"),
        StoreCategory("Game", "游戏娱乐", "独立游戏、模拟器与游戏工具"),
        StoreCategory("System", "系统工具", "系统监控、磁盘管理与终端环境"),
        StoreCategory("Utility", "实用工具", "归档、计算、文件同步与日常效率"),
        StoreCategory("Education", "教育与科学", "学习、科研计算与参考资料"),
    )

    fun findById(id: String): StoreCategory? =
        all.firstOrNull { it.id.equals(id, ignoreCase = true) }
}

/**
 * Structured page-stack routes separated by information layer:
 * - L0: Discover, AllApps, Category, Search, AppDetail
 * - L2: Sources, Settings
 * - L3: Diagnostics (nested strictly under Settings -> Advanced -> Diagnostics)
 */
sealed interface StoreRoute {
    enum class Manage(val label: String) : StoreRoute {
        Installed("已安装"), Updates("可用更新"), Import("导入 AppImage"), Queue("任务队列")
    }
    data class Package(val backend: String, val name: String) : StoreRoute
    data object Discover : StoreRoute
    data class Category(val categoryId: String, val label: String) : StoreRoute
    data class Search(val query: String) : StoreRoute
    data object AllApps : StoreRoute
    data class AppDetail(val componentId: String, val titleHint: String) : StoreRoute
    data object Sources : StoreRoute
    data object Settings : StoreRoute
    data object Diagnostics : StoreRoute
}

/**
 * Contextual filter state for browsing and search views.
 * Simple by default (`desktopAppsOnly = true`, no extra filters), expandable for power users.
 */
@Immutable
data class CatalogFilter(
    val desktopAppsOnly: Boolean = true,
    val selectedTypes: Set<ComponentType> = emptySet(),
    val selectedOrigin: String? = null,
    val bundleType: BundleType? = null,
    val sortOrder: SortOrder = SortOrder.RELEVANCE,
) {
    val effectiveTypes: Set<ComponentType>
        get() = when {
            selectedTypes.isNotEmpty() -> selectedTypes
            desktopAppsOnly -> setOf(ComponentType.DESKTOP_APPLICATION, ComponentType.CONSOLE_APPLICATION)
            else -> emptySet()
        }

    val hasAdvancedFilters: Boolean
        get() = selectedTypes.isNotEmpty() || selectedOrigin != null || bundleType != null || !desktopAppsOnly
}

/**
 * Owns the store navigation history (back/forward stack), breadcrumb trail, view mode,
 * and active browse filters.
 */
@Stable
class StoreNavigator(
    initialViewMode: CatalogViewMode = CatalogViewMode.GRID,
    initialDesktopAppsOnly: Boolean = true,
) {
    private val backStack = mutableStateListOf<StoreRoute>(StoreRoute.Discover)
    private val forwardStack = mutableStateListOf<StoreRoute>()

    var viewMode by mutableStateOf(initialViewMode)
    var filter by mutableStateOf(CatalogFilter(desktopAppsOnly = initialDesktopAppsOnly))
    var showAdvancedFilters by mutableStateOf(false)
    var sidebarCollapsed by mutableStateOf(false)

    val currentRoute: StoreRoute
        get() = backStack.last()

    val canGoBack: Boolean
        get() = backStack.size > 1

    val canGoForward: Boolean
        get() = forwardStack.isNotEmpty()

    /** Trail from the active top-level section down to the current child page for BreadcrumbBar. */
    val breadcrumbs: List<StoreRoute>
        get() {
            val topIndex = backStack.indexOfLast { !isChildRoute(it) }.coerceAtLeast(0)
            return backStack.subList(topIndex, backStack.size).toList()
        }

    /** Replaces the top-level section while keeping full browser-style back/forward history. */
    fun selectSection(route: StoreRoute) {
        if (currentRoute == route) return
        forwardStack.clear()
        backStack.add(route)
        trimHistory()
    }

    /** Pushes an app detail page onto the navigation stack. */
    fun openAppDetail(componentId: String, titleHint: String) {
        val target = StoreRoute.AppDetail(componentId = componentId, titleHint = titleHint)
        if (currentRoute == target) return
        forwardStack.clear()
        backStack.add(target)
        trimHistory()
    }

    /** Opens L3 Diagnostics nested under Settings. */
    fun openDiagnostics() {
        if (currentRoute == StoreRoute.Diagnostics) return
        forwardStack.clear()
        if (currentRoute != StoreRoute.Settings) {
            backStack.add(StoreRoute.Settings)
        }
        backStack.add(StoreRoute.Diagnostics)
        trimHistory()
    }

    /** Updates or enters the Search route without spamming back history on every keystroke. */
    fun updateSearch(query: String) {
        val trimmed = query.trim()
        if (trimmed.isEmpty()) {
            if (currentRoute is StoreRoute.Search) {
                if (canGoBack) {
                    goBack()
                } else {
                    backStack[backStack.lastIndex] = StoreRoute.Discover
                }
            }
            return
        }
        val next = StoreRoute.Search(trimmed)
        if (currentRoute is StoreRoute.Search) {
            backStack[backStack.lastIndex] = next
        } else {
            forwardStack.clear()
            backStack.add(next)
            trimHistory()
        }
    }

    fun goBack(): Boolean {
        if (!canGoBack) return false
        val popped = backStack.removeAt(backStack.lastIndex)
        forwardStack.add(popped)
        return true
    }

    fun goForward(): Boolean {
        if (!canGoForward) return false
        val next = forwardStack.removeAt(forwardStack.lastIndex)
        backStack.add(next)
        return true
    }

    /** Jumps back to a specific breadcrumb index inside the current section trail. */
    fun navigateToBreadcrumb(breadcrumbIndex: Int) {
        val trail = breadcrumbs
        if (breadcrumbIndex !in trail.indices || breadcrumbIndex == trail.lastIndex) return
        val topIndex = backStack.indexOfLast { !isChildRoute(it) }.coerceAtLeast(0)
        val targetStackIndex = topIndex + breadcrumbIndex
        if (targetStackIndex < backStack.lastIndex) {
            val popped = backStack.subList(targetStackIndex + 1, backStack.size).toList()
            repeat(popped.size) { backStack.removeAt(backStack.lastIndex) }
            forwardStack.clear()
            forwardStack.addAll(popped.asReversed())
        }
    }

    private fun isChildRoute(route: StoreRoute): Boolean =
        route is StoreRoute.AppDetail || route is StoreRoute.Diagnostics || route is StoreRoute.Package

    fun resetFilters(desktopAppsOnly: Boolean = true) {
        filter = CatalogFilter(desktopAppsOnly = desktopAppsOnly)
    }

    private fun trimHistory() {
        while (backStack.size > MAX_HISTORY) {
            backStack.removeAt(0)
        }
    }

    companion object {
        private const val MAX_HISTORY = 48
    }
}
