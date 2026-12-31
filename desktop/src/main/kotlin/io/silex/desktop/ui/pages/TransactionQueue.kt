package io.silex.desktop.ui.pages

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.progressSemantics
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import io.silex.backend.*
import io.silex.desktop.daemon.SilexCatalogDaemon
import io.silex.desktop.media.StoreMediaLoader
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.IconButton
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.symbol.Close1
import top.yukonga.miuix.kmp.symbol.rememberSymbolPainter
import io.silex.desktop.theme.StoreMotion
import io.silex.desktop.theme.StoreTokens
import io.silex.desktop.theme.StoreTokens.Space
import io.silex.desktop.ui.DialogFocus
import io.silex.desktop.ui.components.*
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.overlay.OverlayDialog
import top.yukonga.miuix.kmp.theme.MiuixTheme
import top.yukonga.miuix.kmp.utils.overScrollVertical
import java.util.Locale
import kotlin.math.abs

internal fun Action.label() = when (this) {
    Action.INSTALL -> "安装"
    Action.REMOVE -> "卸载"
    Action.UPGRADE -> "更新"
    Action.DOWNGRADE -> "降级"
    Action.REINSTALL -> "重新安装"
    Action.ROLLBACK -> "回滚"
    Action.MARK_USER -> "标记为手动安装"
}

internal fun sourceName(id: String) = when (id) {
    "dnf5" -> "系统软件源"
    "appimage" -> "AppImage"
    else -> id
}

private fun Stage.label() = when (this) {
    Stage.QUEUED -> "等待检查"
    Stage.RESOLVING -> "正在检查变更"
    Stage.PREPARED -> "待确认"
    Stage.AUTHORIZING -> "正在请求授权"
    Stage.DOWNLOADING -> "正在下载"
    Stage.VERIFYING -> "正在校验文件"
    Stage.EXECUTING -> "正在应用变更"
    Stage.FINALIZING -> "正在完成操作"
    Stage.COMPLETED -> "所有操作已完成"
    Stage.FAILED -> "操作未完成"
    Stage.CANCELLED -> "已取消"
    Stage.WAITING_FOR_INPUT -> "等待你的选择"
}

@Composable
internal fun QueueButton(transactions: Transactions, onQueue: () -> Unit, modifier: Modifier) {
    val state by transactions.state.collectAsState()
    if (state.visibleRequests.isEmpty()) return
    val text = when {
        state.busy -> state.stage.label()
        state.stage == Stage.FAILED -> "任务未完成"
        state.stage == Stage.CANCELLED -> "已取消"
        state.requests.isNotEmpty() -> "${state.requests.size} 项待确认"
        else -> "${state.reviewed.size} 项已完成"
    }
    SileoPillButton(text, onQueue, prominent = !state.busy && state.requests.isNotEmpty(), compact = true,
        modifier = modifier.semantics { liveRegion = LiveRegionMode.Polite })
}

@Composable
internal fun TransactionQuestion(transactions: Transactions, focus: DialogFocus) {
    val queue by transactions.state.collectAsState()
    val question = queue.question
    val decline = { transactions.answer(false) }
    OverlayDialog(show = question != null, title = "需要你的确认", onDismissRequest = decline,
        onDismissFinished = focus::restore) {
        focus.Panel(show = question != null, onDismiss = decline) {
            SelectionContainer { Text(question.orEmpty(), color = StoreTokens.colors().textPrimary) }
            Spacer(Modifier.height(Space.lg))
            Row(horizontalArrangement = Arrangement.spacedBy(Space.sm)) {
                DesktopActionButton("拒绝", decline, modifier = Modifier.weight(1f).focusRequester(focus.close))
                DesktopActionButton("允许", { transactions.answer(true) }, primary = true, modifier = Modifier.weight(1f))
            }
        }
    }
}

internal fun bytes(value: Long): String {
    val amount = abs(value)
    return when {
        amount >= 1L shl 30 -> String.format(Locale.ROOT, "%.2f GiB", amount / 1073741824.0)
        amount >= 1L shl 20 -> String.format(Locale.ROOT, "%.1f MiB", amount / 1048576.0)
        amount >= 1024 -> String.format(Locale.ROOT, "%.1f KiB", amount / 1024.0)
        else -> "$amount B"
    }
}

private fun sizes(download: Long?, disk: Long?) = listOf(
    download?.let { "下载 ${bytes(it)}" } ?: "下载量未知",
    disk?.let { if (it < 0) "释放 ${bytes(it)}" else "占用 ${bytes(it)}" } ?: "空间变化未知",
).joinToString("   ·   ")

@Composable
internal fun DetailLine(text: String) {
    Text(text, style = MiuixTheme.textStyles.footnote1, color = StoreTokens.colors().textSecondary)
}

@Composable
internal fun TaskRow(title: String, subtitle: String, controls: @Composable RowScope.() -> Unit = {}) {
    val colors = StoreTokens.colors()
    Row(Modifier.fillMaxWidth().padding(vertical = Space.xxs),
        horizontalArrangement = Arrangement.spacedBy(Space.sm), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(Space.xxs)) {
            Text(title, style = MiuixTheme.textStyles.body2, fontWeight = FontWeight.SemiBold, color = colors.textPrimary)
            if (subtitle.isNotBlank()) DetailLine(subtitle)
        }
        controls()
    }
}

@Composable
private fun Progress(event: TransactionEvent) {
    if (event.total <= 0) return
    val colors = StoreTokens.colors()
    val fraction = (event.current.toFloat() / event.total).coerceIn(0f, 1f)
    val animated by StoreMotion.animateFloat(fraction, label = "task-progress")
    Box(Modifier.progressSemantics(fraction).fillMaxWidth().height(3.dp).background(colors.divider)) {
        Box(Modifier.fillMaxWidth(animated.coerceIn(0f, 1f)).fillMaxHeight().background(colors.accent))
    }
}

private fun QueueState.statusFor(request: TransactionRequest, event: TransactionEvent?): String {
    results.firstOrNull { it.backend == request.backend }?.let {
        return if (it.stage == Stage.COMPLETED) "已${request.action.label()}" else it.message
    }
    if (!executing) return ""
    if (activeBackend != request.backend) return "等待中"
    if (event != null && event.total > 0) {
        val value = if (stage == Stage.DOWNLOADING && request.backend == "appimage") {
            "${bytes(event.current)} / ${bytes(event.total)}"
        } else "${(event.current * 100.0 / event.total).toInt()}%"
        return "${stage.label()} · $value"
    }
    if (stage == Stage.DOWNLOADING && request.backend == "appimage" && activeItem != request.name) return "等待中"
    return stage.label()
}

@Composable
private fun ApplicationRow(
    tx: Transactions, state: QueueState, request: TransactionRequest,
    daemon: SilexCatalogDaemon, media: StoreMediaLoader,
) {
    val colors = StoreTokens.colors()
    val plan = state.plans.find { it.backend == request.backend }
    val summary = remember(request, daemon) {
        when {
            request.componentId.isNotEmpty() -> daemon.getSummary(request.componentId)
            request.backend == "dnf5" -> daemon.applicationForPackage(request.name)
            else -> daemon.getSummary(request.name)
        }
    }
    val title = summary?.localizedName(daemon.localePreference) ?: request.title.ifBlank { request.name }
    val related = remember(plan, request, state.visibleRequests) {
        val names = plan?.graph?.relatedTo(request.name).orEmpty()
        val only = state.visibleRequests.count { it.backend == request.backend } == 1
        plan?.changes.orEmpty().filter { only || it.name in names || it.name == request.name }
    }
    val direct = related.firstOrNull { it.name == request.name && it.reason != Reason.REPLACEMENT }
    val progressNames = remember(related, request) {
        buildSet {
            add(request.name)
            if (request.backend == "dnf5") for (change in related) {
                val version = change.after.ifBlank { change.before }
                add("${change.name}-$version")
                if (':' !in version) add("${change.name}-0:$version")
            }
        }
    }
    val event = state.progress.firstOrNull { it.backend == request.backend && it.name in progressNames && it.current < it.total }
        ?: state.progress.lastOrNull { it.backend == request.backend && it.name in progressNames }
    val status = state.statusFor(request, event)
    val subtitle = status.ifBlank {
        listOf(direct?.after?.ifBlank { direct.before } ?: request.version, sourceName(request.backend),
            if (related.size > 1) "另有 ${related.size - 1} 项关联变更" else "").filter(String::isNotBlank).joinToString(" · ")
    }
    var expanded by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(Space.sm)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Space.sm)) {
            Row(Modifier.weight(1f).clickable(onClickLabel = if (expanded) "收起变更" else "展开变更") { expanded = !expanded }
                .padding(vertical = Space.sm), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(Space.sm)) {
                Text(if (expanded) "⌄" else "›", color = colors.textSecondary)
                if (summary != null) AppIconView(summary, media, daemon.localePreference, size = 40.dp)
                else AppIconFrame(null, title, request.name, 40.dp, StoreTokens.iconCornerRadius(40.dp))
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(Space.xxs)) {
                    Text(title, style = MiuixTheme.textStyles.body2, fontWeight = FontWeight.SemiBold, color = colors.textPrimary)
                    DetailLine(subtitle)
                    if (event != null) Progress(event)
                }
            }
            if (state.editable && request in state.requests) {
                IconButton(onClick = { tx.remove(request.backend, request.name) }) {
                    Icon(painter = rememberSymbolPainter(MiuixIcons.Symbol.Close1), contentDescription = "移出 $title",
                        tint = colors.textSecondary, modifier = Modifier.size(16.dp))
                }
            }
        }
        if (expanded) {
            Column(Modifier.padding(start = Space.lg), verticalArrangement = Arrangement.spacedBy(Space.md)) {
                if (request.backend == "dnf5") {
                    PackageControls(tx, state, request, plan, related)
                } else {
                    var editing by remember(request) { mutableStateOf(false) }
                    if (state.editable && request in state.requests && request.action == Action.INSTALL) {
                        if (editing) ImportForm(tx, { editing = false }, request)
                        else DesktopActionButton("修改安装选项", { editing = true })
                    }
                    val source = direct?.source?.ifBlank { request.source } ?: request.source
                    if (!editing) {
                        if (request.name != title) DetailLine("应用标识：${request.name}")
                        if (source.isNotBlank()) SelectionContainer { DetailLine(source) }
                    }
                }
            }
        }
    }
}

@Composable
internal fun QueuePanel(tx: Transactions, daemon: SilexCatalogDaemon, media: StoreMediaLoader, onDismiss: () -> Unit) {
    val state by tx.state.collectAsState()
    val close = remember { FocusRequester() }
    val requests = state.visibleRequests
    val groups = remember(requests) { requests.groupBy { it.action } }
    val changes = remember(state.plans) { state.plans.flatMap { it.changes } }
    val risks = remember(state.plans) { state.plans.flatMap { plan ->
        val incoming = plan.changes.filter { it.action != Action.REMOVE }.mapTo(hashSetOf()) { it.name }
        plan.changes.filter { change ->
            change.action == Action.DOWNGRADE || (change.action == Action.REMOVE && change.reason != Reason.USER &&
                change.reason != Reason.UNUSED && !(change.reason == Reason.REPLACEMENT && change.name in incoming))
        }
    } }
    val ready = state.stage == Stage.PREPARED && !state.busy
    val completed = !state.busy && state.stage == Stage.COMPLETED
    val totals = remember(changes) {
        sizes(if (changes.any { it.download == null }) null else changes.sumOf { it.download!! },
            if (changes.any { it.disk == null }) null else changes.sumOf { it.disk!! })
    }
    val title = when {
        state.busy -> state.stage.label()
        state.results.any { it.stage == Stage.COMPLETED } && state.requests.isNotEmpty() -> "部分操作已完成"
        requests.isEmpty() -> "任务队列"
        else -> state.stage.label()
    }
    var logs by remember { mutableStateOf(false) }
    var allChanges by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { close.requestFocus() }
    Column(Modifier.fillMaxSize().focusGroup().padding(horizontal = Space.lg, vertical = Space.md),
        verticalArrangement = Arrangement.spacedBy(Space.sm)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(title, style = MiuixTheme.textStyles.title3, fontWeight = FontWeight.Bold,
                color = StoreTokens.colors().textPrimary, modifier = Modifier.weight(1f).semantics { liveRegion = LiveRegionMode.Polite })
            if (state.editable && state.requests.size > 1) DesktopActionButton("清空", tx::clear)
            IconButton(onClick = onDismiss, modifier = Modifier.focusRequester(close)) {
                Icon(painter = rememberSymbolPainter(MiuixIcons.Symbol.Close1), contentDescription = "收起任务队列",
                    tint = StoreTokens.colors().textPrimary, modifier = Modifier.size(18.dp))
            }
        }
        InsetHairlineDivider()
        if (requests.isEmpty()) {
            Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) { DetailLine("暂无待处理的任务") }
            return@Column
        }
        LazyColumn(Modifier.weight(1f).fillMaxWidth().overScrollVertical(), overscrollEffect = null,
            verticalArrangement = Arrangement.spacedBy(Space.sm)) {
            items(state.problems.distinct().filterNot { p -> state.results.any { it.message == p } }) {
                InlineStatusBanner(it, isError = true)
            }
            if (state.results.any { it.reboot }) item { InlineStatusBanner("请重新启动系统以完成变更。") }
            for ((action, apps) in groups) {
                item(key = action) { SectionHeader("${action.label()} · ${apps.size}") }
                items(apps, key = { "${it.backend}:${it.name}" }) { request ->
                    ApplicationRow(tx, state, request, daemon, media)
                }
            }
            if (changes.size > 1 && requests.size > 1) {
                item { SectionHeader("全部变更 · ${changes.size}", if (allChanges) "收起" else "查看", { allChanges = !allChanges }) }
                if (allChanges) items(changes) { change -> PackageChange(tx, state, change) }
            }
            if (state.logs.isNotEmpty()) {
                item { SectionHeader("操作日志", if (logs) "收起" else "展开", { logs = !logs }) }
                if (logs) items(state.logs) { SelectionContainer { DetailLine(it) } }
            }
        }
        if (ready && risks.isNotEmpty()) {
            val first = risks.take(2).joinToString("、") { "${it.action.label()} ${it.name}" }
            InlineStatusBanner(if (risks.size > 2) "$first 等 ${risks.size} 项高风险变更，请展开查看。" else "请注意：$first", isError = true)
        }
        InsetHairlineDivider()
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(Space.sm)) {
            Box(Modifier.weight(1f)) {
                if (ready) DetailLine(totals)
                else if (state.busy && state.activeBackend == "dnf5" && !state.activeItem.isNullOrBlank()) {
                    DetailLine(state.activeItem.orEmpty())
                }
            }
            when {
                state.busy -> if (state.cancellable) DesktopActionButton("取消", tx::cancel)
                ready -> {
                    val reviewed = state.plans
                    val action = groups.keys.singleOrNull()?.label() ?: "变更"
                    DesktopActionButton("确认$action", { tx.confirm(reviewed) }, primary = true)
                }
                completed -> DesktopActionButton("完成", { tx.clear(); onDismiss() }, primary = true)
                else -> DesktopActionButton("重新检查", tx::retry, primary = true)
            }
        }
    }
}
