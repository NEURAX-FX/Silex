package io.silex.backend

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Collections

private fun <T> Collection<T>.snapshot(): List<T> = Collections.unmodifiableList(toList())
private fun String.bounded() = take(1024)

/** Only [owner] accesses prepared handles. Never hold [gate] across blocking
 * native work: the UI must be able to answer a synchronous plugin question. */
class NativeTransactions : Transactions {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val owner = Mutex()
    private val gate = Any()
    private var closed = false
    private var active: Session? = null
    @Volatile private var ticket = 0L
    private val prepared = mutableMapOf<String, Session>()
    private val catalog = MutableStateFlow<List<Backend>>(emptyList())
    private val queue = MutableStateFlow(QueueState())
    private val stream = MutableSharedFlow<TransactionEvent>(extraBufferCapacity = 48, onBufferOverflow = BufferOverflow.DROP_OLDEST)
    override val backends = catalog.asStateFlow()
    override val state = queue.asStateFlow()
    override val events = stream.asSharedFlow()
    private val registry = scope.async {
        try {
            val lib = System.getProperty("silex.native.dir") ?: System.getenv("SILEX_NATIVE_DIR")
                ?: File(ProcessHandle.current().info().command().orElseThrow()).parentFile.resolve("../lib").canonicalPath
            val directory = File(System.getProperty("silex.plugin.dir", lib)).canonicalFile
            System.load(File(lib, "libsilex.so").canonicalPath)
            val paths = mutableMapOf<String, String>()
            val found = mutableListOf<Backend>()
            val calls = NativeCalls { event ->
                when (event.kind) {
                    NativeCalls.BACKEND -> if (paths.putIfAbsent(event.name, event.source) == null) {
                        found += Backend(event.name, event.total)
                    }
                    NativeCalls.PROBLEM -> found += Backend(File(event.message).name, 0, event.message)
                }
            }
            check(calls.discover(directory.path.utf8()) == 0) { "无法读取软件管理插件目录" }
            catalog.value = found.sortedBy { it.id }
            paths.toMap()
        } catch (e: LinkageError) {
            unavailable(e)
        } catch (e: Exception) {
            unavailable(e)
        }
    }

    private fun unavailable(e: Throwable): Map<String, String> {
        catalog.value = listOf(Backend("silex", 0, e.message ?: "无法载入软件管理服务"))
        return emptyMap()
    }

    override suspend fun query(backend: String, kind: Query, name: String): List<PackageVersion> = withContext(Dispatchers.IO) {
        val path = registry.await()[backend] ?: error("软件源不可用：$backend")
        synchronized(gate) { check(!closed) }
        val rows = mutableListOf<PackageVersion>()
        var problem: String? = null
        val calls = NativeCalls { e ->
            when (e.kind) {
                NativeCalls.PACKAGE -> rows += PackageVersion(backend, e.name, e.after.ifEmpty { e.before }, e.source,
                    e.flags and 2 != 0, e.flags and 4 != 0, e.message, if (kind == Query.RELATIONS) e.before else "")
                NativeCalls.PROBLEM -> problem = e.message
            }
        }
        val handle = calls.open(path.utf8())
        check(handle != 0L) { problem ?: "无法连接到 $backend" }
        try {
            check(calls.query(handle, kind.ordinal + 1, name.utf8()) == 0) { problem ?: "无法查询 $backend 软件包" }
            rows
        } finally {
            calls.destroy(handle)
        }
    }

    private inner class Session(val id: String, val serial: Long) : AutoCloseable {
        var cleanupBase: List<Change>? = null
        private val downloadNames = mutableMapOf<String, String>()
        val rows = mutableListOf<Change>()
        val calls = NativeCalls(::onEvent)
        var handle = 0L
        var revision = 0L
        var reboot = false
        var problem: String? = null

        override fun close() {
            if (handle != 0L) calls.destroy(handle)
            handle = 0L
        }

        fun prepare(path: String, requests: List<TransactionRequest>, policy: TransactionPolicy? = null): TransactionPlan {
            close()
            handle = calls.open(path.utf8())
            check(handle != 0L) { problem ?: "无法连接到 $id" }
            for ((index, r) in requests.withIndex()) {
                val options = if (index == 0 && policy != null) policy.encode() else r.options
                val status = calls.put(handle, r.action.ordinal + 1, r.name.utf8(), r.version.utf8(), r.source.utf8(), options.utf8())
                check(status == 0) { "$id 不支持此操作：${r.name}" }
            }
            revision = runActive { calls.resolve(handle) }
            if (revision <= 0) throw OperationError((-revision).toInt(), problem ?: "无法生成 $id 的变更计划")
            val plan = TransactionPlan(id, revision, rows.snapshot())
            rows.clear()
            return plan
        }

        fun apply(plan: TransactionPlan): Int = runActive { calls.execute(handle, plan.revision) }

        private inline fun <T> runActive(operation: () -> T): T {
            synchronized(gate) {
                check(!closed && serial == ticket)
                active = this
            }
            return try { operation() } finally { synchronized(gate) { active = null } }
        }

        private fun onEvent(e: NativeEvent) = synchronized(gate) { receiveCurrent(e) }

        private fun receiveCurrent(e: NativeEvent) {
            if (serial != ticket) {
                if (e.kind == NativeCalls.QUESTION || e.kind == NativeCalls.STAGE) calls.cancel(handle)
                return
            }
            if (e.kind == NativeCalls.CHANGE) {
                rows += Change(e.name, Action.entries[e.action - 1], Reason.entries[e.reason], e.before, e.after,
                    e.source, e.download, e.disk, e.message)
                return
            }
            if (e.kind == NativeCalls.STAGE && e.stage == Stage.QUEUED) return
            if (e.kind == NativeCalls.STAGE && e.stage != Stage.DOWNLOADING) downloadNames.clear()
            val item = if (id == "dnf5" && e.kind == NativeCalls.PROGRESS && e.name.startsWith("package:")) {
                if (e.current == 0L && e.message.isNotBlank()) downloadNames[e.name] = e.message.bounded()
                val name = downloadNames[e.name].orEmpty()
                if (e.total > 0 && e.current == e.total) downloadNames.remove(e.name)
                name
            } else e.name.bounded()
            val event = TransactionEvent(id, e.stage, item, e.message.bounded(), e.current, e.total, e.code)
            stream.tryEmit(event)
            when (e.kind) {
                NativeCalls.STAGE, NativeCalls.QUESTION -> {
                    val waiting = e.kind == NativeCalls.QUESTION
                    queue.update { it.copy(activeBackend = id, stage = e.stage, cancellable = e.flags and 1 != 0,
                        activeItem = if (it.activeBackend == id) it.activeItem else null,
                        progress = if (it.stage == e.stage && it.activeBackend == id) it.progress else emptyList(),
                        question = if (waiting) e.message else null) }
                    if (closed) calls.cancel(handle)
                }
                NativeCalls.PROGRESS -> queue.update { s ->
                    // Updating a fast range must not move it below its slower siblings.
                    val progress = s.progress.filterTo(ArrayList(32)) { it.backend == id && it.stage == event.stage }
                    val index = progress.indexOfFirst { it.name == event.name }
                    if (index >= 0) progress[index] = event else {
                        if (progress.size == 32) progress.removeAt(0)
                        progress.add(event)
                    }
                    s.copy(progress = Collections.unmodifiableList(progress), activeItem = event.name)
                }
                NativeCalls.PROBLEM -> {
                    problem = event.message
                    queue.update { it.copy(problems = it.problems.takeLast(63) + event.message) }
                }
                NativeCalls.LOG -> queue.update { it.copy(logs = it.logs.takeLast(127) + event.message) }
                NativeCalls.RESULT -> reboot = e.flags and 8 != 0
            }
        }
    }

    private class OperationError(val code: Int, message: String) : IllegalStateException(message)

    override fun put(request: TransactionRequest) = edit {
        require(request.action != Action.MARK_USER) { "Use markManual for a separate reason change" }
        val frozen = request.copy(providers = Collections.unmodifiableMap(request.providers.toMap()))
        val index = indexOfFirst { it.backend == request.backend && it.name == request.name }
        if (index < 0) add(frozen) else this[index] = frozen
    }
    override fun replace(previous: TransactionRequest, request: TransactionRequest) = edit {
        require(previous.backend == request.backend && request.action != Action.MARK_USER)
        val index = indexOf(previous)
        if (index >= 0 && none { it != previous && it.backend == request.backend && it.name == request.name }) {
            this[index] = request.copy(providers = Collections.unmodifiableMap(request.providers.toMap()))
        }
    }
    override fun remove(backend: String, name: String) = edit { removeAll { it.backend == backend && it.name == name } }
    override fun clear() = edit { this.clear() }
    override fun retry() = edit { }
    override fun setPolicy(policy: TransactionPolicy) = edit(policy) { }

    private fun edit(policy: TransactionPolicy? = null, change: MutableList<TransactionRequest>.() -> Unit) {
        synchronized(gate) {
            val state = queue.value
            if (closed || !state.editable) return
            val requests = state.requests.toMutableList().apply(change).snapshot()
            val next = policy ?: if (state.requests.isEmpty()) TransactionPolicy() else state.policy
            val rpm = requests.filter { it.backend == "dnf5" }
            val removing = rpm.any { it.action == Action.REMOVE }
            val installing = rpm.any { it.action != Action.REMOVE }
            val effective = TransactionPolicy(
                cleanUnused = !removing || next.cleanUnused,
                installWeak = !installing || next.installWeak,
                keep = if (removing && next.cleanUnused) Collections.unmodifiableSet(next.keep.toSet()) else emptySet(),
                excludeWeak = if (installing && next.installWeak) Collections.unmodifiableSet(next.excludeWeak.toSet()) else emptySet(),
            )
            val serial = ++ticket
            active?.let { it.calls.cancel(it.handle) }
            queue.value = QueueState(requests = requests, policy = effective, generation = state.generation,
                stage = if (requests.isEmpty()) Stage.QUEUED else Stage.RESOLVING, busy = requests.isNotEmpty())
            scope.launch {
                if (requests.isNotEmpty()) delay(150)
                owner.withLock {
                    if (serial != ticket) return@withLock
                    if (requests.isEmpty()) discard() else prepare(requests, effective, serial)
                }
            }
        }
    }

    private fun discard() {
        prepared.values.forEach { it.close() }
        prepared.clear()
    }

    private suspend fun rpmPlan(session: Session, path: String, requests: List<TransactionRequest>, policy: TransactionPolicy): TransactionPlan {
        val goal = requests.withProviders()
        val specified = requests.flatMap { it.providers.values }
        val initial = session.prepare(path, goal, policy)
        val graph = loadGraph(initial.changes) {
            check(session.serial == ticket)
            query("dnf5", Query.RELATIONS, it)
        }
        val base = initial.copy(graph = graph)
        val keep = policy.keep.intersect(base.changes.filter { it.reason == Reason.UNUSED }.map { it.name }.toSet())
        val result = if (keep.isEmpty()) base else {
            val extra = base.cleanupRequests(keep)
            check(extra.distinctBy { it.name }.size == extra.size) { "同名软件包包含多个架构，请关闭自动清理。" }
            session.cleanupBase = base.changes
            val resolved = session.prepare(path, goal + extra, policy.copy(cleanUnused = false))
                .checkedCleanup(base, keep)
            resolved.copy(graph = loadGraph(resolved.changes) { query("dnf5", Query.RELATIONS, it) })
        }
        for (provider in specified) {
            check(result.changes.any { it.name == provider.name && it.after == provider.version && it.source == provider.source }) {
                "${provider.name} 的指定版本未能加入计划，请改选其他提供者。"
            }
        }
        val blocked = result.changes.firstOrNull { it.action == Action.REMOVE && it.name in policy.keep }
        check(blocked == null) { "${blocked?.name} 与卸载请求冲突，请撤销保留或移出相关应用。" }
        return result.copy(changes = result.changes.snapshot())
    }

    private suspend fun prepare(requests: List<TransactionRequest>, policy: TransactionPolicy, serial: Long) {
        discard()
        val plans = mutableListOf<TransactionPlan>()
        try {
            val paths = registry.await()
            for ((id, group) in requests.groupBy { it.backend }) {
                if (serial != ticket) return
                val session = Session(id, serial)
                prepared[id] = session
                val path = paths[id] ?: error("软件源不可用：$id")
                plans += if (id == "dnf5") rpmPlan(session, path, group, policy) else session.prepare(path, group)
            }
            synchronized(gate) {
                if (serial == ticket) queue.update { it.copy(plans = plans.snapshot(), stage = Stage.PREPARED,
                    busy = false, executing = false, cancellable = false, question = null, activeBackend = null,
                    activeItem = null, progress = emptyList()) }
            }
        } catch (e: Exception) {
            discard()
            synchronized(gate) {
                if (serial != ticket) return
                val cancelled = e is OperationError && e.code == NativeCalls.CANCELLED
                queue.update { s -> s.copy(stage = if (cancelled) Stage.CANCELLED else Stage.FAILED,
                    problems = if (cancelled || s.problems.isNotEmpty()) s.problems else listOf(e.message ?: "无法生成变更计划"),
                    executing = false, busy = false, cancellable = false, activeBackend = null, question = null) }
            }
        }
    }

    // An explicit, separately confirmed reason change invalidates the removal plan.
    override fun markManual(change: Change) {
        synchronized(gate) {
            val state = queue.value
            if (closed || state.busy || state.stage != Stage.PREPARED || change.reason != Reason.UNUSED ||
                change.action != Action.REMOVE || state.plans.none { it.backend == "dnf5" && change in it.changes }) return
            val serial = ++ticket
            queue.value = state.copy(plans = emptyList(), executing = true, busy = true, stage = Stage.AUTHORIZING, problems = emptyList())
            scope.launch { owner.withLock {
                discard()
                try {
                    val request = TransactionRequest("dnf5", Action.MARK_USER, change.name, change.before)
                    Session("dnf5", serial).use { session ->
                        val plan = session.prepare(registry.await().getValue("dnf5"), listOf(request))
                        check(session.apply(plan) == 0) { session.problem ?: "标记失败，未执行卸载。" }
                    }
                    queue.update { it.copy(generation = it.generation + 1, logs = it.logs + "${change.name} 已标为手动安装") }
                } catch (e: Exception) {
                    queue.update { it.copy(problems = listOf(e.message ?: "无法标记为手动安装")) }
                }
                prepare(state.requests, state.policy, serial)
            } }
        }
    }

    override fun confirm(plans: List<TransactionPlan>) {
        synchronized(gate) {
            val s = queue.value
            if (closed || s.busy || s.stage != Stage.PREPARED || s.plans !== plans || plans.isEmpty()) return
            queue.value = s.copy(stage = Stage.AUTHORIZING, busy = true, executing = true, reviewed = s.requests, problems = emptyList())
            scope.launch { owner.withLock { execute(s.plans) } }
        }
    }

    private suspend fun execute(plans: List<TransactionPlan>) {
        var terminal = Stage.COMPLETED
        var stale = false
        try {
            for (plan in plans) {
                val session = prepared.getValue(plan.backend)
                // An orphan may have acquired a user or a new consumer since review.
                // Recheck the original automatic goal before applying explicit cleanups.
                session.cleanupBase?.let { baseline ->
                    val current = queue.value
                    val rpm = current.requests.filter { it.backend == "dnf5" }.withProviders()
                    val fresh = Session(plan.backend, ticket).use { checkSession ->
                        checkSession.prepare(registry.await().getValue(plan.backend), rpm, current.policy)
                    }
                    stale = baseline.groupingBy { it }.eachCount() != fresh.changes.groupingBy { it }.eachCount()
                }
                if (stale) break
                val status = session.apply(plan)
                if (status == NativeCalls.STALE) {
                    stale = true
                    break
                }
                val stage = when (status) {
                    0 -> Stage.COMPLETED
                    NativeCalls.CANCELLED -> Stage.CANCELLED
                    else -> Stage.FAILED
                }
                val message = when (stage) {
                    Stage.COMPLETED -> "已完成"
                    Stage.CANCELLED -> "已取消"
                    else -> session.problem ?: "操作失败（$status）"
                }
                val result = TransactionResult(plan.backend, stage, message, session.reboot)
                queue.update { s -> s.copy(results = s.results + result,
                    requests = if (status == 0) s.requests.filterNot { it.backend == plan.backend }.snapshot() else s.requests,
                    progress = emptyList(), activeItem = null, question = null, cancellable = false, generation = s.generation + 1) }
                session.close()
                if (status != 0) {
                    terminal = stage
                    break // do not start further groups after a failure or a user cancellation
                }
            }
        } catch (e: Exception) {
            terminal = Stage.FAILED
            queue.update { it.copy(problems = it.problems + (e.message ?: "操作失败")) }
        } finally {
            discard()
        }
        if (stale) {
            queue.update { it.copy(problems = listOf("软件状态已变化，请重新确认变更。"), plans = emptyList(),
                progress = emptyList(), generation = it.generation + 1) }
            prepare(queue.value.requests, queue.value.policy, ticket)
        } else {
            queue.update { it.copy(stage = terminal, busy = false, executing = false, cancellable = false, activeBackend = null, question = null) }
        }
    }

    override fun cancel() {
        synchronized(gate) { active?.let { it.calls.cancel(it.handle) } }
    }
    override fun answer(yes: Boolean) {
        synchronized(gate) { active?.let { it.calls.answer(it.handle, yes) } }
    }
    override fun close() {
        synchronized(gate) {
            if (closed) return
            closed = true
            active?.let { it.calls.cancel(it.handle) }
            scope.launch {
                owner.withLock { discard() }
                scope.cancel()
            }
        }
    }
}
