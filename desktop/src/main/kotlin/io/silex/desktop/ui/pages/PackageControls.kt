package io.silex.desktop.ui.pages

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import io.silex.backend.*
import io.silex.desktop.theme.StoreTokens
import io.silex.desktop.theme.StoreTokens.Space
import io.silex.desktop.ui.components.DesktopActionButton
import io.silex.desktop.ui.components.FilterOptionChip
import io.silex.desktop.ui.components.InlineStatusBanner
import io.silex.desktop.ui.components.SectionHeader
import kotlinx.coroutines.CancellationException
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.theme.MiuixTheme

private fun Reason.label() = when (this) {
    Reason.USER -> "指定操作"
    Reason.DEPENDENCY -> "必要依赖"
    Reason.WEAK_DEPENDENCY -> "推荐依赖"
    Reason.UNUSED -> "不再需要"
    Reason.REPLACEMENT -> "被替换"
    Reason.INDIRECT -> "关联变更"
}

@Composable
internal fun ChangeLine(change: Change) {
    val version = listOf(change.before, change.after).filter(String::isNotBlank).joinToString(" → ")
    val source = if (change.source == "@System") "已安装" else change.source
    val details = listOf(change.reason.label(), version, source,
        change.download?.takeIf { it > 0 }?.let { "下载 ${bytes(it)}" }.orEmpty(),
        change.disk?.takeIf { it != 0L }?.let { (if (it < 0) "释放 " else "占用 ") + bytes(it) }.orEmpty())
    TaskRow("${change.action.label()}  ${change.name}", details.filter(String::isNotBlank).joinToString(" · "))
}

@Composable
internal fun PackageChange(tx: Transactions, state: QueueState, change: Change) {
    ChangeLine(change)
    if (state.busy || state.stage != Stage.PREPARED) return
    val policy = state.policy
    if (change.reason == Reason.UNUSED && change.action == Action.REMOVE) {
        var confirm by remember(change) { mutableStateOf(false) }
        if (confirm) DetailLine("这会立即将 ${change.name} 标为手动安装，以后也不会自动清理。不会执行队列中的卸载。")
        Row(horizontalArrangement = Arrangement.spacedBy(Space.sm)) {
            if (confirm) {
                DesktopActionButton("取消", { confirm = false })
                DesktopActionButton("确认标记", { confirm = false; tx.markManual(change) }, primary = true)
            } else {
                DesktopActionButton("本次保留", { tx.setPolicy(policy.copy(keep = policy.keep + change.name)) })
                DesktopActionButton("标为手动安装", { confirm = true })
            }
        }
    } else if (change.reason == Reason.WEAK_DEPENDENCY && change.action == Action.INSTALL) {
        DesktopActionButton("本次不安装", { tx.setPolicy(policy.copy(excludeWeak = policy.excludeWeak + change.name)) })
    }
}

@Composable
private fun Lookup(tx: Transactions, kind: Query, spec: String, generation: Long, content: @Composable (List<PackageVersion>) -> Unit) {
    var rows by remember(kind, spec, generation) { mutableStateOf<List<PackageVersion>?>(null) }
    var failure by remember(kind, spec, generation) { mutableStateOf<String?>(null) }
    LaunchedEffect(kind, spec, generation) {
        try {
            rows = tx.query("dnf5", kind, spec)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            failure = e.message ?: "无法查询关联的软件包"
        }
    }
    val loaded = rows
    if (loaded != null) content(loaded) else DetailLine(failure ?: "正在读取软件包…")
}

private val relationLabels = mapOf(
    "requires" to "必要依赖", "recommends" to "推荐", "suggests" to "建议",
    "supplements" to "补充", "enhances" to "增强", "conflicts" to "冲突", "obsoletes" to "替换",
)

@Composable
private fun Disclosure(title: String, content: @Composable () -> Unit) {
    var open by remember { mutableStateOf(false) }
    SectionHeader(title, if (open) "收起" else "展开", { open = !open })
    if (open) content()
}

@Composable
private fun RelationOptions(tx: Transactions, state: QueueState, request: TransactionRequest, row: PackageVersion) {
    val capability = row.description
    val kind = relationLabels[row.relation] ?: row.relation
    if (row.relation !in setOf("requires", "recommends", "suggests")) {
        DetailLine("$kind · $capability")
        return
    }
    var open by remember(row) { mutableStateOf(false) }
    Text("$kind · $capability  ${if (open) "⌄" else "›"}", color = StoreTokens.colors().accent,
        style = MiuixTheme.textStyles.footnote1,
        modifier = Modifier.fillMaxWidth().clickable { open = !open }.padding(vertical = 4.dp))
    if (!open) return
    Lookup(tx, Query.PROVIDERS, capability, state.generation) { providers ->
        if (providers.isEmpty()) DetailLine("没有可单独选择的提供者，依赖关系由系统检查。")
        for (provider in providers) {
            val name = provider.name
            TaskRow(name, "${provider.version} · ${provider.source}") {
                if (provider.installed) DetailLine("已安装")
                else if (request.action != Action.REMOVE && state.editable && request in state.requests) {
                    val selected = request.providers[capability] == provider
                    DesktopActionButton(if (selected) "取消指定" else "指定", {
                        val choices = if (selected) request.providers - capability else request.providers + (capability to provider)
                        tx.put(request.copy(providers = choices))
                    })
                }
            }
            if (provider.installed) Disclosure("使用 $name 的软件") {
                Lookup(tx, Query.REQUIRED_BY, "$name-${provider.version}", state.generation) { consumers ->
                    val removed = state.plans.filter { it.backend == "dnf5" }.flatMap { it.changes }
                        .filter { it.action == Action.REMOVE }.map { it.name }.toSet()
                    val other = consumers.map { it.name }.distinct().filterNot { it == name || it in removed }
                    if (other.isNotEmpty()) DetailLine("仍被 ${other.joinToString("、")} 使用")
                    else DetailLine("未发现其他已安装软件需要此包")
                }
            }
        }
    }
}

@Composable
private fun VersionChoices(tx: Transactions, request: TransactionRequest, versions: List<PackageVersion>,
                           installed: PackageVersion?, updates: List<PackageVersion>) {
    for (version in versions.filterNot { it.installed }) {
        val selected = version.version == request.version && version.source == request.source
        val action = when {
            installed == null -> Action.INSTALL
            installed.version == version.version -> Action.REINSTALL
            updates.any { it.version == version.version } -> Action.UPGRADE
            else -> Action.DOWNGRADE
        }
        TaskRow(version.version, version.source) {
            DesktopActionButton(if (selected) "已选" else action.label(), {
                tx.put(request.copy(version = version.version, source = version.source, providers = emptyMap(), action = action))
            }, enabled = !selected)
        }
    }
}

@Composable
internal fun PackageControls(tx: Transactions, state: QueueState, request: TransactionRequest,
                            plan: TransactionPlan?, related: List<Change>) {
    val editable = state.editable && request in state.requests
    val removing = request.action == Action.REMOVE
    val policy = state.policy
    if (editable) {
        DetailLine("以下选项适用于本次所有系统软件包")
        if (removing) {
            FilterOptionChip("清理不再需要的依赖", policy.cleanUnused, {
                tx.setPolicy(policy.copy(cleanUnused = !policy.cleanUnused))
            })
            if (!policy.cleanUnused) DetailLine("本次保留不再需要的依赖")
        } else {
            FilterOptionChip("安装推荐依赖", policy.installWeak, {
                tx.setPolicy(policy.copy(installWeak = !policy.installWeak))
            })
        }
        for (name in if (removing) policy.keep else policy.excludeWeak) {
            TaskRow(name, if (removing) "本次保留" else "不作为推荐依赖安装") {
                DesktopActionButton("撤销", { tx.setPolicy(if (removing) policy.copy(keep = policy.keep - name)
                    else policy.copy(excludeWeak = policy.excludeWeak - name)) })
            }
        }
        for ((capability, selected) in request.providers) {
            TaskRow(selected.name, "为 $capability 指定 · ${selected.version}") {
                DesktopActionButton("撤销", { tx.put(request.copy(providers = request.providers - capability)) })
            }
        }
        if (!removing) Disclosure("版本与来源") {
            Lookup(tx, Query.VERSIONS, request.name, state.generation) { versions ->
                val installed = versions.firstOrNull { it.installed }
                if (versions.none { !it.installed }) DetailLine("没有其他可用版本")
                if (installed != null) Lookup(tx, Query.UPDATES, request.name, state.generation) { updates ->
                    VersionChoices(tx, request, versions, installed, updates)
                } else VersionChoices(tx, request, versions, null, emptyList())
            }
        }
    }
    val ordered = remember(related, request.name) { related.sortedBy { it.name != request.name } }
    for (change in ordered) key(change) { PackageChange(tx, state, change) }
    if (plan == null) return
    Disclosure("依赖关系") {
        if (removing) Lookup(tx, Query.REQUIRED_BY, request.name, state.generation) { consumers ->
            val dependents = consumers.map { it.name }.distinct().filterNot { it == request.name }
            if (dependents.isNotEmpty()) InlineStatusBanner("以下软件依赖此包：${dependents.joinToString("、")}")
        }
        val rows = plan.graph.relations[request.name].orEmpty()
        if (rows.isEmpty()) DetailLine("未列出其他依赖关系")
        for (row in rows) key(row) { RelationOptions(tx, state, request, row) }
    }
}
