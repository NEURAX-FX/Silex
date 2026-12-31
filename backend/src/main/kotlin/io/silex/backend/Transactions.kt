package io.silex.backend

import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow

enum class Action { INSTALL, REMOVE, UPGRADE, DOWNGRADE, REINSTALL, ROLLBACK, MARK_USER }
enum class Reason { USER, DEPENDENCY, REPLACEMENT, INDIRECT, WEAK_DEPENDENCY, UNUSED }
enum class Stage {
    QUEUED, RESOLVING, PREPARED, AUTHORIZING, DOWNLOADING, VERIFYING, EXECUTING,
    FINALIZING, COMPLETED, FAILED, CANCELLED, WAITING_FOR_INPUT
}

data class Backend(val id: String, val capabilities: Long, val error: String? = null) {
    fun supports(action: Action) = capabilities and (1L shl (action.ordinal + 1)) != 0L
}

data class PackageVersion(
    val backend: String, val name: String, val version: String, val source: String,
    val installed: Boolean, val update: Boolean, val description: String = "",
    val relation: String = "",
)

enum class Query { VERSIONS, INSTALLED, UPDATES, REPOS, RELATIONS, PROVIDERS, REQUIRED_BY }

data class TransactionPolicy(
    val cleanUnused: Boolean = true,
    val installWeak: Boolean = true,
    val keep: Set<String> = emptySet(),
    val excludeWeak: Set<String> = emptySet(),
)

data class TransactionRequest(
    val backend: String, val action: Action, val name: String, val version: String = "",
    val source: String = "", val options: String = "",
    val title: String = "", val componentId: String = "",
    val providers: Map<String, PackageVersion> = emptyMap(),
    val automaticId: Boolean = false,
)

data class Change(
    val name: String, val action: Action, val reason: Reason, val before: String,
    val after: String, val source: String, val download: Long?, val disk: Long?, val message: String = "",
)

data class TransactionPlan(
    val backend: String, val revision: Long, val changes: List<Change>,
    val graph: PackageGraph = PackageGraph.EMPTY,
)
data class TransactionEvent(
    val backend: String, val stage: Stage, val name: String, val message: String,
    val current: Long = 0, val total: Long = 0, val code: Int = 0,
)
data class TransactionResult(val backend: String, val stage: Stage, val message: String, val reboot: Boolean = false)
data class QueueState(
    val requests: List<TransactionRequest> = emptyList(),
    val policy: TransactionPolicy = TransactionPolicy(),
    val executing: Boolean = false,
    val reviewed: List<TransactionRequest> = emptyList(),
    val plans: List<TransactionPlan> = emptyList(),
    val stage: Stage = Stage.QUEUED,
    val activeBackend: String? = null,
    val activeItem: String? = null,
    val busy: Boolean = false,
    val cancellable: Boolean = false,
    val question: String? = null,
    val problems: List<String> = emptyList(),
    val progress: List<TransactionEvent> = emptyList(),
    val logs: List<String> = emptyList(),
    val results: List<TransactionResult> = emptyList(),
    val generation: Long = 0, // invalidates package queries after execution
) {
    val editable get() = !executing && question == null
    val visibleRequests get() = reviewed.ifEmpty { requests }
}

interface Transactions : AutoCloseable {
    val backends: StateFlow<List<Backend>>
    val state: StateFlow<QueueState>
    val events: SharedFlow<TransactionEvent>
    suspend fun query(backend: String, kind: Query, name: String = ""): List<PackageVersion>
    fun put(request: TransactionRequest)
    fun replace(previous: TransactionRequest, request: TransactionRequest)
    fun remove(backend: String, name: String)
    fun clear()
    fun setPolicy(policy: TransactionPolicy)
    fun markManual(change: Change)
    fun retry()
    fun confirm(plans: List<TransactionPlan>)
    fun cancel()
    fun answer(yes: Boolean)
}
