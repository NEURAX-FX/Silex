@file:OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)

package io.silex.desktop.ui.pages

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import io.silex.backend.*
import io.silex.desktop.state.StoreRoute
import io.silex.desktop.state.StoreRoute.Manage
import io.silex.desktop.theme.LocalReducedMotion
import io.silex.desktop.theme.StoreMotion
import io.silex.desktop.theme.StoreTokens
import io.silex.desktop.theme.StoreTokens.Space
import io.silex.desktop.ui.components.*
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.*
import top.yukonga.miuix.kmp.basic.InfiniteProgressIndicator
import top.yukonga.miuix.kmp.basic.TextField
import top.yukonga.miuix.kmp.basic.TextFieldDefaults
import top.yukonga.miuix.kmp.utils.overScrollVertical

private typealias Navigate = (StoreRoute) -> Unit
private data class Listing(val rows: List<PackageVersion> = emptyList(), val error: String? = null, val loading: Boolean = true)

@Composable
private fun listing(tx: Transactions, backend: String, kind: Query, name: String = "", refresh: Int = 0): Listing {
    val queue by tx.state.collectAsState()
    val available by tx.backends.collectAsState()
    var result by remember(backend, kind, name, queue.generation, refresh) { mutableStateOf(Listing()) }
    LaunchedEffect(backend, kind, name, queue.generation, refresh, available) {
        if (available.isEmpty()) return@LaunchedEffect
        result = try {
            Listing(tx.query(backend, kind, name), loading = false)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            Listing(error = "无法读取${sourceName(backend)}。${failure.message.orEmpty()}", loading = false)
        }
    }
    return result
}

internal data class PackageAction(val label: String, val status: String, val enabled: Boolean, val click: () -> Unit)

@Composable
internal fun rememberPackageAction(tx: Transactions, name: String, title: String, componentId: String, onQueue: () -> Unit): PackageAction {
    val queue by tx.state.collectAsState()
    val versions = listing(tx, "dnf5", Query.VERSIONS, name)
    val installed = versions.rows.firstOrNull { it.installed }
    val updates = if (installed != null) listing(tx, "dnf5", Query.UPDATES, name) else null
    val pending = queue.requests.firstOrNull { it.backend == "dnf5" && it.name == name }
    val action = when {
        installed == null -> Action.INSTALL
        !updates?.rows.isNullOrEmpty() -> Action.UPGRADE
        else -> Action.REMOVE
    }
    val status = when {
        pending != null -> "已加入队列 · ${pending.action.label()}"
        versions.loading -> "正在检查安装状态…"
        versions.error != null -> "暂时无法查询安装状态"
        installed != null -> "已安装 ${installed.version}" + if (action == Action.UPGRADE) " · 可更新" else ""
        versions.rows.isEmpty() -> "当前软件源未提供此软件"
        else -> "来自系统软件源"
    }
    val label = when {
        pending != null -> "查看队列"
        versions.loading || updates?.loading == true -> "检查中"
        versions.rows.isEmpty() -> "不可用"
        else -> action.label()
    }
    return PackageAction(label, status, pending != null || (queue.editable && versions.rows.isNotEmpty() && updates?.loading != true)) {
        if (pending != null) onQueue() else tx.put(TransactionRequest("dnf5", action, name, title = title, componentId = componentId))
    }
}

@Composable
internal fun PackageSources(transactions: Transactions) {
    var expanded by remember { mutableStateOf(false) }
    Column {
        SectionHeader("系统软件源", if (expanded) "收起" else "查看", { expanded = !expanded })
        if (expanded) {
            val sources = listing(transactions, "dnf5", Query.REPOS)
            if (sources.loading) InfiniteProgressIndicator()
            sources.error?.let { InlineStatusBanner(it, isError = true) }
            sources.rows.forEach { KeyValueTableRow(it.name, it.source) }
        }
    }
}

@Composable
internal fun ManagementPage(route: Manage, tx: Transactions, navigate: Navigate, onQueue: () -> Unit) {
    val pages = listOf(Manage.Installed, Manage.Updates, Manage.Import)
    Column(Modifier.fillMaxSize().padding(horizontal = Space.xl, vertical = Space.md),
        verticalArrangement = Arrangement.spacedBy(Space.lg)) {
        SileoUnderlineTabBar(pages.map { it.label }, pages.indexOf(route), { navigate(pages[it]) })
        if (route == Manage.Import) ImportForm(tx, onQueue) else InstalledList(route, tx, navigate, onQueue)
    }
}

@Composable
private fun InstalledList(route: Manage, tx: Transactions, navigate: Navigate, onQueue: () -> Unit) {
    val queue by tx.state.collectAsState()
    val kind = if (route == Manage.Updates) Query.UPDATES else Query.INSTALLED
    var refresh by remember { mutableIntStateOf(0) }
    val apps = listing(tx, "appimage", kind, refresh = refresh)
    val packages = listing(tx, "dnf5", kind, refresh = refresh)
    val filter = rememberTextFieldState()
    val search = filter.text.toString().trim()
    val rows = remember(apps, packages, search) {
        (apps.rows + packages.rows).filter { it.name.contains(search, true) || it.description.contains(search, true) }
    }
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Space.md)) {
        Field(filter, "按名称筛选", Modifier.weight(1f))
        DesktopActionButton("刷新", { refresh++ }, enabled = !apps.loading && !packages.loading)
    }
    LazyColumn(Modifier.fillMaxSize().overScrollVertical(), overscrollEffect = null,
        verticalArrangement = Arrangement.spacedBy(Space.sm)) {
        if (apps.loading || packages.loading) item { InfiniteProgressIndicator() }
        for (error in listOfNotNull(apps.error, packages.error)) item { InlineStatusBanner(error, isError = true) }
        if (rows.isEmpty() && !apps.loading && !packages.loading && apps.error == null && packages.error == null) {
            item { DetailLine(if (kind == Query.UPDATES && search.isEmpty()) "所有软件均为最新版本" else "没有找到匹配的软件") }
        }
        items(rows) { row ->
            val queued = queue.requests.any { it.name == row.name && it.backend == row.backend }
            TaskRow(row.description.ifBlank { row.name }, "${sourceName(row.backend)}   ·   ${row.version}") {
                if (kind == Query.UPDATES) {
                    SileoPillButton(if (queued) "查看队列" else "更新", {
                        if (queued) onQueue() else tx.put(TransactionRequest(row.backend, Action.UPGRADE, row.name, row.version, row.source, title = row.description))
                    }, enabled = queued || queue.editable)
                }
                DesktopActionButton("管理", { navigate(StoreRoute.Package(row.backend, row.name)) })
            }
        }
    }
}

@Composable
internal fun PackagePage(route: StoreRoute.Package, tx: Transactions, onQueue: () -> Unit) {
    val queue by tx.state.collectAsState()
    val (backend, name) = route
    val pending = queue.requests.find { it.backend == backend && it.name == name }
    var retry by remember { mutableIntStateOf(0) }
    val versions = listing(tx, backend, Query.VERSIONS, name, retry)
    val installed = versions.rows.firstOrNull { it.installed }
    val updates = if (installed != null) listing(tx, backend, Query.UPDATES, name, retry) else null
    val update = updates?.rows?.firstOrNull()
    fun add(action: Action, row: PackageVersion? = null) {
        tx.put(TransactionRequest(backend, action, name, row?.version.orEmpty(),
            if (backend == "dnf5") row?.source.orEmpty() else "", title = installed?.description.orEmpty()))
    }
    LazyColumn(Modifier.fillMaxSize().overScrollVertical(), overscrollEffect = null,
        contentPadding = PaddingValues(Space.xl), verticalArrangement = Arrangement.spacedBy(Space.md)) {
        item { SectionHeader(installed?.description?.ifBlank { name } ?: name, "刷新", { retry++ }) }
        if (versions.loading || updates?.loading == true) item { InfiniteProgressIndicator() }
        for (error in listOfNotNull(versions.error, updates?.error)) item { InlineStatusBanner(error, isError = true) }
        if (installed != null) {
            item { DetailLine("已安装 ${installed.version}   ·   ${sourceName(backend)}") }
            item {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(Space.sm), verticalArrangement = Arrangement.spacedBy(Space.sm)) {
                    if (update != null) DesktopActionButton("更新至 ${update.version}", { add(Action.UPGRADE, update) }, primary = true, enabled = queue.editable)
                    if (backend == "appimage" && versions.rows.size > 1) DesktopActionButton("回滚", { add(Action.ROLLBACK) }, enabled = queue.editable)
                    DesktopActionButton("重新安装", { add(Action.REINSTALL) }, enabled = queue.editable)
                    DesktopActionButton("卸载", { add(Action.REMOVE) }, enabled = queue.editable)
                }
            }
        }
        if (pending != null) item { InlineStatusBanner("已加入队列：${pending.action.label()}", actionLabel = "查看队列", onAction = onQueue) }
        item { SectionHeader(if (backend == "appimage") "保留的版本" else "软件源提供的版本") }
        items(versions.rows.filterNot { it.installed }) { version ->
            val action = when {
                installed == null -> Action.INSTALL
                version.version == installed.version -> Action.REINSTALL
                updates?.rows?.any { it.version == version.version } == true -> Action.UPGRADE
                else -> Action.DOWNGRADE
            }
            TaskRow(version.version, version.source) {
                DesktopActionButton(action.label(), { add(action, version) }, enabled = queue.editable && updates?.loading != true)
            }
        }
        if (!versions.loading && versions.rows.none { !it.installed }) item { DetailLine("没有其他可选版本") }
    }
}

@Composable
private fun Field(state: TextFieldState, label: String, modifier: Modifier = Modifier) {
    val colors = StoreTokens.colors()
    TextField(state = state, label = label, lineLimits = TextFieldLineLimits.SingleLine,
        modifier = modifier.fillMaxWidth(), insideMargin = DpSize(12.dp, 10.dp), cornerRadius = StoreTokens.Radius.control,
        colors = TextFieldDefaults.textFieldColors(backgroundColor = colors.searchFieldBackground,
            labelColor = colors.textMuted, borderColor = colors.accent))
}

@Composable
internal fun ImportForm(tx: Transactions, onQueue: () -> Unit, existing: TransactionRequest? = null) {
    val queue by tx.state.collectAsState()
    val settings = remember(existing) { Json.parseToJsonElement(existing?.options?.ifBlank { "{}" } ?: "{}").jsonObject }
    val name = rememberTextFieldState(existing?.takeUnless { it.automaticId }?.name.orEmpty())
    val source = rememberTextFieldState(existing?.source.orEmpty())
    val version = rememberTextFieldState(existing?.version.orEmpty())
    val fields = remember { linkedMapOf("directory" to "安装目录（绝对路径）", "update" to "更新地址或 zsync|地址",
        "github" to "GitHub 仓库（所有者/仓库）", "tag" to "发布标签（默认 latest）", "asset" to "文件名规则（如 *.AppImage）",
        "arch" to "架构（默认自动匹配）", "version" to "版本匹配规则", "sha256" to "SHA-256 校验值", "retain" to "保留旧版本数（0–32）") }
    val values = remember(existing) { fields.keys.associateWith { TextFieldState(settings[it]?.jsonPrimitive?.content.orEmpty()) } }
    var desktop by remember { mutableStateOf(settings["desktop"]?.jsonPrimitive?.boolean ?: true) }
    var advanced by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val reduced = LocalReducedMotion.current
    val form = if (existing == null) Modifier.widthIn(max = StoreTokens.Layout.detailMaxWidth).fillMaxSize().verticalScroll(rememberScrollState()) else Modifier.fillMaxWidth()
    val filename = source.text.toString().trim().substringBefore('?').substringAfterLast('/').removeSuffix(".AppImage")
    val suggestedId = remember(filename) { filename.replace(Regex("[^A-Za-z0-9_.+-]"), "-").trim('.') }
    val id = name.text.toString().trim().ifBlank { suggestedId }
    val duplicate = queue.requests.any { it.backend == "appimage" && it.name == id && it != existing }
    val queued = existing == null && duplicate
    Column(form,
        verticalArrangement = Arrangement.spacedBy(Space.md)) {
        SectionHeader(if (existing == null) "添加 AppImage" else "修改安装选项")
        Field(source, "本地文件绝对路径或 HTTPS 地址")
        SectionHeader("安装与更新选项", if (advanced) "收起" else "展开", { advanced = !advanced })
        AnimatedVisibility(advanced, enter = StoreMotion.Transitions.disclosureEnter(reduced), exit = StoreMotion.Transitions.disclosureExit(reduced)) {
            Column(verticalArrangement = Arrangement.spacedBy(Space.md)) {
                Field(name, "应用标识（默认使用文件名）")
                Field(version, "版本（可选）")
                FilterOptionChip("添加到应用菜单", desktop, { desktop = !desktop })
                fields.forEach { (key, title) -> Field(values.getValue(key), title) }
            }
        }
        error?.let { InlineStatusBanner(it, isError = true) }
        DesktopActionButton(when {
            existing != null -> "保存修改"
            queued -> "查看队列"
            else -> "加入队列"
        }, {
            if (queued) return@DesktopActionButton onQueue()
            val path = source.text.toString().trim()
            val options = values.mapValues { it.value.text.toString().trim() }.filterValues { it.isNotEmpty() }
            error = when {
                duplicate -> "该应用已在队列中，请使用不同的应用标识。"
                !id.matches(Regex("[A-Za-z0-9_+-][A-Za-z0-9_.+-]{0,127}")) -> "请在安装与更新选项中填写应用标识，可包含英文字母、数字、点、加号和横线。"
                path.isEmpty() && "github" !in options -> "请输入文件路径、下载地址或 GitHub 仓库。"
                "retain" in options && options["retain"]?.toIntOrNull() !in 0..32 -> "保留数量须为 0 到 32 的整数。"
                options["sha256"]?.matches(Regex("[a-fA-F0-9]{64}")) == false -> "请检查 SHA-256 校验值。"
                else -> null
            }
            if (error == null) {
                val json = buildJsonObject {
                    put("desktop", desktop)
                    options.forEach { (key, value) -> if (key == "retain") put(key, value.toInt()) else put(key, value) }
                }
                val request = TransactionRequest("appimage", Action.INSTALL, id, version.text.toString().trim(), path, json.toString(),
                    title = filename.ifBlank { id }, automaticId = name.text.isBlank())
                if (existing == null) tx.put(request) else {
                    tx.replace(existing, request)
                    onQueue()
                }
            }
        }, primary = true, enabled = queue.editable)
    }
}
