package io.silex.desktop.ui.pages

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.progressSemantics
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import io.silex.backend.*
import io.silex.desktop.state.StoreRoute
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
}

internal fun sourceName(id: String) = when (id) {
    "dnf5" -> "系统软件源"
    "appimage" -> "AppImage"
    else -> id
}

private fun Stage.label() = when (this) {
    Stage.QUEUED -> "等待检查"
    Stage.RESOLVING -> "正在检查变更"
    Stage.PREPARED -> "请确认以下变更"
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
    val text = when {
        state.busy -> state.stage.label()
        state.stage == Stage.PREPARED -> "等待确认"
        state.stage == Stage.FAILED -> "任务未完成"
        state.requests.isNotEmpty() -> "队列 · ${state.requests.size}"
        state.results.isNotEmpty() -> "任务结果"
        else -> "任务队列"
    }
    SileoPillButton(text, onQueue, prominent = state.requests.isNotEmpty(), compact = true,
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

private fun bytes(value: Long): String {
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
    val colors = StoreTokens.colors()
    val name = event.name.ifBlank { event.stage.label() }
    if (event.total <= 0) {
        DetailLine(name)
        return
    }
    val fraction = (event.current.toFloat() / event.total).coerceIn(0f, 1f)
    val animated by StoreMotion.animateFloat(fraction, label = "task-progress")
    Column(verticalArrangement = Arrangement.spacedBy(Space.xxs)) {
        DetailLine("$name   ·   ${(fraction * 100).toInt()}%")
        Box(Modifier.progressSemantics(fraction).fillMaxWidth().height(4.dp).background(colors.divider)) {
            Box(Modifier.fillMaxWidth(animated).fillMaxHeight().background(colors.accent))
        }
    }
}

@Composable
private fun PreviewRow(change: Change) {
    val reason = when (change.reason) {
        Reason.USER -> "你的选择"
        Reason.DEPENDENCY -> "所需依赖"
        Reason.REPLACEMENT -> "被替换"
        Reason.INDIRECT -> "关联变更"
    }
    val version = listOf(change.before, change.after).filter(String::isNotBlank).joinToString(" → ")
    val details = listOf(reason, version, change.source).filter(String::isNotBlank).joinToString("   ·   ")
    TaskRow("${change.action.label()}  ${change.name}", details) {
        DetailLine(sizes(change.download, change.disk))
    }
}

@Composable
internal fun QueuePage(transactions: Transactions, navigate: (StoreRoute) -> Unit) {
    val state by transactions.state.collectAsState()
    val changes = remember(state.plans) { state.plans.flatMap { it.changes } }
    var expanded by remember { mutableStateOf(false) }
    val ready = state.stage == Stage.PREPARED && !state.busy
    val partial = state.results.any { it.stage == Stage.COMPLETED } && state.requests.isNotEmpty()
    if (state.requests.isEmpty() && state.results.isEmpty()) {
        PlaceholderMessage(title = "队列中没有任务", explanation = "选择要安装、更新或卸载的软件，再到这里确认变更。",
            actionLabel = "查看已安装软件", onAction = { navigate(StoreRoute.Manage.Installed) })
        return
    }
    Column(Modifier.fillMaxSize().padding(horizontal = Space.xl, vertical = Space.lg),
        verticalArrangement = Arrangement.spacedBy(Space.md)) {
        SectionHeader(if (partial) "部分操作已完成" else state.stage.label(),
            actionLabel = if (!state.busy && state.requests.isNotEmpty()) "清空队列" else null,
            onAction = transactions::clear)
        LazyColumn(Modifier.weight(1f).fillMaxWidth().overScrollVertical(), overscrollEffect = null,
            verticalArrangement = Arrangement.spacedBy(Space.md)) {
            items(state.results) { result ->
                TaskRow(sourceName(result.backend), result.message + if (result.reboot) "，请重新启动系统。" else "")
            }
            items(state.problems.distinct()) { InlineStatusBanner(it, isError = true) }
            if (state.busy) {
                items(state.progress, key = { "progress:${it.backend}:${it.stage}:${it.name}" }) { Progress(it) }
            } else if (ready) {
                for (plan in state.plans) {
                    item { SectionHeader("${sourceName(plan.backend)} · ${plan.changes.size} 项变更") }
                    items(plan.changes) { PreviewRow(it) }
                }
            } else {
                items(state.requests, key = { "${it.backend}:${it.name}" }) { r ->
                    val details = listOf(sourceName(r.backend), r.version, r.source).filter(String::isNotBlank).joinToString("   ·   ")
                    TaskRow("${r.action.label()}  ${r.name}", details) {
                        DesktopActionButton("修改", {
                            navigate(StoreRoute.Package(r.backend, r.name))
                        })
                        DesktopActionButton("移出", { transactions.remove(r.backend, r.name) })
                    }
                }
            }
            if (state.logs.isNotEmpty()) {
                item { SectionHeader("操作日志", if (expanded) "收起" else "展开", { expanded = !expanded }) }
                if (expanded) items(state.logs) { SelectionContainer { DetailLine(it) } }
            }
        }
        InsetHairlineDivider()
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(Space.md)) {
            Box(Modifier.weight(1f)) {
                when {
                    ready -> DetailLine(sizes(
                        if (changes.any { it.download == null }) null else changes.sumOf { it.download!! },
                        if (changes.any { it.disk == null }) null else changes.sumOf { it.disk!! },
                    ))
                    state.busy -> DetailLine(state.activeBackend?.let(::sourceName).orEmpty())
                    state.requests.isNotEmpty() -> DetailLine("${state.requests.size} 个待处理操作")
                }
            }
            when {
                state.busy -> if (state.cancellable) DesktopActionButton("取消", transactions::cancel)
                ready -> {
                    DesktopActionButton("返回修改", transactions::editQueue)
                    val reviewed = state.plans
                    DesktopActionButton("确认执行", { transactions.confirm(reviewed) }, primary = true)
                }
                state.requests.isNotEmpty() -> DesktopActionButton("检查变更", transactions::resolve, primary = true)
                else -> DesktopActionButton("完成", transactions::clear, primary = true)
            }
        }
    }
}
