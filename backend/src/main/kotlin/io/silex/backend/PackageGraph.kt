package io.silex.backend

import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.add
import kotlinx.serialization.json.put

/** Presentation links between packages in the solved set. Only DNF decides
 * whether a candidate actually satisfies a versioned or rich requirement. */
class PackageGraph private constructor(
    val relations: Map<String, List<PackageVersion>>,
    private val related: Map<String, Set<String>>,
    private val requirements: Map<String, Set<String>>,
) {
    fun relatedTo(name: String): Set<String> = closure(setOf(name), related)

    internal fun protect(names: Set<String>): Set<String> = closure(names, requirements)

    private fun closure(names: Set<String>, edges: Map<String, Set<String>>): Set<String> {
        val seen = names.toMutableSet()
        val todo = ArrayDeque(names)
        while (todo.isNotEmpty()) {
            for (next in edges[todo.removeFirst()].orEmpty()) if (seen.add(next)) todo.add(next)
        }
        return seen
    }

    companion object {
        val EMPTY = PackageGraph(emptyMap(), emptyMap(), emptyMap())

        internal fun build(rows: List<PackageVersion>): PackageGraph {
            if (rows.isEmpty()) return EMPTY
            val provides = mutableMapOf<String, MutableSet<String>>()
            val related = mutableMapOf<String, MutableSet<String>>()
            val required = mutableMapOf<String, MutableSet<String>>()
            for (row in rows) {
                provides.getOrPut(row.name) { mutableSetOf() }.add(row.name)
                if (row.relation == "provides") {
                    provides.getOrPut(row.description.substringBefore(' ')) { mutableSetOf() }.add(row.name)
                }
            }
            for (row in rows) {
                if (row.relation == "provides") continue
                val capability = row.description.substringBefore(' ')
                for (provider in provides[capability].orEmpty()) {
                    if (provider == row.name) continue
                    val reverse = row.relation == "supplements" || row.relation == "enhances"
                    val from = if (reverse) provider else row.name
                    val to = if (reverse) row.name else provider
                    related.getOrPut(from) { mutableSetOf() }.add(to)
                    if (row.relation == "requires") required.getOrPut(from) { mutableSetOf() }.add(to)
                }
            }
            return PackageGraph(rows.filterNot { it.relation == "provides" }.groupBy { it.name }, related, required)
        }
    }
}

internal fun TransactionPolicy.encode() = buildJsonObject {
    put("clean", cleanUnused)
    put("weak", installWeak)
    put("exclude", excludeWeak.joinToString(","))
}.toString()

internal fun List<TransactionRequest>.withProviders(): List<TransactionRequest> {
    if (none { it.providers.isNotEmpty() }) return this
    val byName = associateByTo(linkedMapOf()) { it.name }
    for (request in this) for (provider in request.providers.values) {
        val old = byName[provider.name]
        check(old == null || (old.action == Action.INSTALL && old.version == provider.version && old.source == provider.source)) {
            "${provider.name} 的版本或操作与所选提供者冲突，请重新选择。"
        }
        if (old == null) byName[provider.name] = TransactionRequest("dnf5", Action.INSTALL, provider.name, provider.version, provider.source)
    }
    return byName.values.toList()
}

internal suspend fun loadGraph(changes: List<Change>, query: suspend (String) -> List<PackageVersion>): PackageGraph {
    val selected = changes.groupBy { it.name }
    val rows = mutableListOf<PackageVersion>()
    for (batch in selected.keys.chunked(96)) {
        val specs = buildJsonArray {
            for (name in batch) for (change in selected.getValue(name)) add("$name-${change.after.ifBlank { change.before }}")
        }
        query(specs.toString()).filterTo(rows) { row ->
            selected[row.name].orEmpty().any { change ->
                row.version == change.after.ifBlank { change.before } &&
                    (if (change.action == Action.REMOVE) row.installed else row.source == change.source)
            }
        }
    }
    return PackageGraph.build(rows)
}

/** DNF's clean switch is session-wide. For selective retention, take only
 * the solver's orphan candidates, omit the retained closure, and submit the
 * remaining exact removals to a fresh goal with automatic cleanup off. */
internal fun TransactionPlan.cleanupRequests(keep: Set<String>): List<TransactionRequest> {
    val protected = graph.protect(keep)
    return changes.filter { it.reason == Reason.UNUSED && it.action == Action.REMOVE && it.name !in protected }
        .map { TransactionRequest(backend, Action.REMOVE, it.name, it.before) }
}

internal fun TransactionPlan.checkedCleanup(base: TransactionPlan, keep: Set<String>): TransactionPlan {
    val allowed = base.changes.filter { it.action == Action.REMOVE }.mapTo(hashSetOf()) { it.name to it.before }
    val unused = base.changes.filter { it.reason == Reason.UNUSED }.mapTo(hashSetOf()) { it.name to it.before }
    return copy(changes = changes.map { change ->
        if (change.action != Action.REMOVE) return@map change
        val key = change.name to change.before
        check(key in allowed && change.name !in keep) { "无法保留指定的软件包：${change.name} 仍需移除。请检查依赖关系。" }
        if (key in unused) change.copy(reason = Reason.UNUSED) else change
    })
}
