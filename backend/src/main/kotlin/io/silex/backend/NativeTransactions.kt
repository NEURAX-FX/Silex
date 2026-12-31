package io.silex.backend

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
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
                    e.flags and 2 != 0, e.flags and 4 != 0, e.message)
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

    private inner class Session(val id: String) : AutoCloseable {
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

        fun prepare(path: String, requests: List<TransactionRequest>): TransactionPlan {
            handle = calls.open(path.utf8())
            check(handle != 0L) { problem ?: "无法连接到 $id" }
            for (r in requests) {
                val status = calls.put(handle, r.action.ordinal + 1, r.name.utf8(), r.version.utf8(), r.source.utf8(), r.options.utf8())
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
                check(!closed)
                active = this
            }
            return try { operation() } finally { synchronized(gate) { active = null } }
        }

        private fun onEvent(e: NativeEvent) {
            if (e.kind == NativeCalls.CHANGE) {
                rows += Change(e.name, Action.entries[e.action - 1], Reason.entries[e.reason], e.before, e.after,
                    e.source, e.download, e.disk, e.message)
                return
            }
            if (e.kind == NativeCalls.STAGE && e.stage == Stage.QUEUED) return
            val event = TransactionEvent(id, e.stage, e.name.bounded(), e.message.bounded(), e.current, e.total, e.code)
            stream.tryEmit(event)
            when (e.kind) {
                NativeCalls.STAGE, NativeCalls.QUESTION -> synchronized(gate) {
                    val waiting = e.kind == NativeCalls.QUESTION
                    queue.update { it.copy(activeBackend = id, stage = e.stage, cancellable = e.flags and 1 != 0,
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
                    s.copy(progress = Collections.unmodifiableList(progress))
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
        val index = indexOfFirst { it.backend == request.backend && it.name == request.name }
        if (index < 0) add(request) else this[index] = request
    }
    override fun remove(backend: String, name: String) = edit { removeAll { it.backend == backend && it.name == name } }
    override fun clear() = edit { this.clear() }
    override fun editQueue() = edit { }

    private fun edit(change: MutableList<TransactionRequest>.() -> Unit) {
        synchronized(gate) {
            val state = queue.value
            if (closed || state.busy) return
            val requests = state.requests.toMutableList().apply(change)
            queue.value = QueueState(requests = requests.snapshot(), generation = state.generation)
            if (state.plans.isNotEmpty()) scope.launch { owner.withLock { discard(state.plans) } }
        }
    }

    // Only release handles belonging to the edited snapshot. A new resolve
    // may have reached the IO dispatcher before this cleanup coroutine.
    private fun discard(plans: List<TransactionPlan>? = null) {
        val iterator = prepared.values.iterator()
        while (iterator.hasNext()) {
            val session = iterator.next()
            if (plans == null || plans.any { it.backend == session.id && it.revision == session.revision }) {
                session.close()
                iterator.remove()
            }
        }
    }

    override fun resolve() {
        synchronized(gate) {
            val s = queue.value
            if (closed || s.busy || s.requests.isEmpty()) return
            queue.value = QueueState(requests = s.requests, stage = Stage.RESOLVING, busy = true, generation = s.generation)
            scope.launch { owner.withLock { prepare(s.requests) } }
        }
    }

    private suspend fun prepare(requests: List<TransactionRequest>) {
        discard()
        val plans = mutableListOf<TransactionPlan>()
        try {
            val paths = registry.await()
            for ((id, group) in requests.groupBy { it.backend }) {
                val session = Session(id)
                prepared[id] = session
                plans += session.prepare(paths[id] ?: error("软件源不可用：$id"), group)
            }
            queue.update { it.copy(plans = plans.snapshot(), stage = Stage.PREPARED, busy = false,
                cancellable = false, question = null, activeBackend = null, progress = emptyList()) }
        } catch (e: Exception) {
            discard()
            val cancelled = e is OperationError && e.code == NativeCalls.CANCELLED
            queue.update { s -> s.copy(stage = if (cancelled) Stage.CANCELLED else Stage.FAILED,
                problems = if (cancelled || s.problems.isNotEmpty()) s.problems else listOf(e.message ?: "无法生成变更计划"),
                busy = false, cancellable = false, activeBackend = null, question = null) }
        }
    }

    override fun confirm(plans: List<TransactionPlan>) {
        synchronized(gate) {
            val s = queue.value
            if (closed || s.busy || s.stage != Stage.PREPARED || s.plans != plans || plans.isEmpty()) return
            queue.value = s.copy(stage = Stage.AUTHORIZING, busy = true, plans = emptyList(), problems = emptyList())
            scope.launch { owner.withLock { execute(s.plans) } }
        }
    }

    private suspend fun execute(plans: List<TransactionPlan>) {
        var terminal = Stage.COMPLETED
        var stale = false
        try {
            for (plan in plans) {
                val session = prepared.getValue(plan.backend)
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
                    progress = emptyList(), question = null, cancellable = false, generation = s.generation + 1) }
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
            queue.update { it.copy(problems = listOf("软件状态已变化，请重新确认变更。"), progress = emptyList(), generation = it.generation + 1) }
            prepare(queue.value.requests)
        } else {
            queue.update { it.copy(stage = terminal, busy = false, cancellable = false, activeBackend = null, question = null) }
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
