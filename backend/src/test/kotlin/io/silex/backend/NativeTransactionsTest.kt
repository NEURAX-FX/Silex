package io.silex.backend

import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertFailsWith
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

class NativeTransactionsTest {
    private fun scenario(block: suspend NativeTransactions.() -> Unit) = runBlocking {
        withTimeout(10_000) {
            NativeTransactions().use { engine ->
                val found = engine.backends.first { it.isNotEmpty() }
                assertEquals(setOf("mock", "other"), found.map { it.id }.toSet(), found.toString())
                assertTrue(found.all { it.supports(Action.DOWNGRADE) })
                engine.block()
            }
        }
    }

    private suspend fun NativeTransactions.review(): List<TransactionPlan> {
        val s = state.first { !it.busy }
        assertEquals(Stage.PREPARED, s.stage, s.problems.toString())
        return s.plans
    }

    @Test fun `package query and change preview are distinct from execution`() = scenario {
        val versions = query("mock", Query.VERSIONS, "demo")
        assertEquals("1", versions.single { it.installed }.version)
        assertEquals("2", versions.single { it.update }.version)
        assertTrue(query("mock", Query.VERSIONS, "missing").isEmpty())
        put(TransactionRequest("mock", Action.UPGRADE, "demo"))
        put(TransactionRequest("mock", Action.INSTALL, "old"))
        put(TransactionRequest("mock", Action.REMOVE, "old"))
        val preview = review()
        val rows = preview.single().changes
        assertEquals("libdemo", rows.single { it.reason == Reason.DEPENDENCY }.name)
        assertEquals(-512L, rows.single { it.action == Action.REMOVE }.disk)
        remove("mock", "old")
        confirm(preview)
        val remaining = review().single().changes
        assertEquals(setOf("demo", "libdemo"), remaining.map { it.name }.toSet())
        val source = "本地\u001f源\n\uD842\uDFB7"
        put(TransactionRequest("mock", Action.DOWNGRADE, "demo", "0.8", source))
        val changed = review()
        assertEquals(source, changed.single().changes.first().source)
        assertEquals("0.8", changed.single().changes.first().after)
        confirm(preview)
        assertFalse(state.value.busy)
        confirm(changed)
        val done = state.first { !it.busy }
        assertEquals(Stage.COMPLETED, done.stage)
        assertTrue(done.requests.isEmpty())
        assertEquals("demo", done.visibleRequests.single().name)
        assertEquals(changed, done.plans)
        confirm(changed)
        assertEquals(done, state.value)
    }

    @Test fun `a new edit supersedes pending solves and an old confirmation cannot commit`() = scenario {
        put(TransactionRequest("mock", Action.INSTALL, "demo"))
        val first = review()
        put(TransactionRequest("other", Action.INSTALL, "broken"))
        remove("mock", "demo")
        remove("other", "broken")
        put(TransactionRequest("mock", Action.REMOVE, "old"))
        confirm(first)
        val last = review().single()
        assertEquals("old", last.changes.single().name)
        assertEquals(Action.REMOVE, last.changes.single().action)
        assertTrue(state.value.results.isEmpty())
        clear()
        assertTrue(state.value.visibleRequests.isEmpty())
    }

    @Test fun `retaining an orphan keeps its transitive requirements but not optional siblings`() {
        fun edge(name: String, kind: String, target: String) = PackageVersion("dnf5", name, "1", "@System", true, false, target, kind)
        val graph = PackageGraph.build(listOf(
            edge("a", "requires", "shared >= 1"), edge("b", "requires", "shared"),
            edge("shared", "requires", "abi.so.1"), edge("provider", "provides", "abi.so.1"),
            edge("provider", "requires", "shared"), edge("a", "recommends", "addon"),
            edge("addon", "supplements", "a"),
        ))
        assertEquals(setOf("a", "shared", "provider", "addon"), graph.relatedTo("a"))
        assertEquals(setOf("b", "shared", "provider"), graph.relatedTo("b"))
        fun cleanup(name: String) = Change(name, Action.REMOVE, Reason.UNUSED, "1", "", "@System", 0, -10)
        val base = TransactionPlan("dnf5", 1, listOf(cleanup("shared"), cleanup("provider"), cleanup("addon")), graph)
        assertEquals("addon", base.cleanupRequests(setOf("shared")).single().name)
        assertFailsWith<IllegalStateException> { base.checkedCleanup(base, setOf("shared")) }
        assertFailsWith<IllegalStateException> { base.copy(changes = listOf(cleanup("extra"))).checkedCleanup(base, emptySet()) }
    }

    @Test fun `provider selections follow their owning app and conflicting versions cannot silently overwrite`() {
        val provider = PackageVersion("dnf5", "codec", "1", "repo", false, false)
        val a = TransactionRequest("dnf5", Action.INSTALL, "a", providers = mapOf("video" to provider))
        val b = a.copy(name = "b")
        assertEquals(listOf("a", "b", "codec"), listOf(a, b).withProviders().map { it.name })
        assertEquals(listOf("b", "codec"), listOf(b).withProviders().map { it.name })
        val conflict = b.copy(providers = mapOf("video" to provider.copy(version = "2")))
        assertFailsWith<IllegalStateException> { listOf(a, conflict).withProviders() }
    }

    @Test fun `editing a source replaces the old identity without submitting both`() = scenario {
        val initial = TransactionRequest("mock", Action.INSTALL, "broken")
        put(initial)
        assertEquals(Stage.FAILED, state.first { !it.busy }.stage)
        replace(initial, initial.copy(name = "demo"))
        val resolved = review().single()
        assertEquals(listOf("demo", "libdemo"), resolved.changes.map { it.name })
        assertEquals("demo", state.value.requests.single().name)
    }

    @Test fun `modified backend plan needs new approval`() = scenario {
        put(TransactionRequest("mock", Action.INSTALL, "stale"))
        val original = review()
        confirm(original)
        val s = state.first { !it.busy }
        assertEquals(Stage.PREPARED, s.stage)
        assertNotEquals(original.single().revision, s.plans.single().revision)
        assertTrue(s.results.isEmpty())
        assertTrue(s.problems.isNotEmpty())
    }

    @Test fun `input and cancellation cross threads without releasing live handles`() = scenario {
        put(TransactionRequest("mock", Action.INSTALL, "ask"))
        put(TransactionRequest("mock", Action.INSTALL, "reboot"))
        confirm(review())
        assertEquals("Trust this key?", state.first { it.question != null }.question)
        answer(true)
        assertTrue(state.first { !it.busy }.results.single().reboot)
        put(TransactionRequest("mock", Action.INSTALL, "slow"))
        confirm(review())
        state.first { it.stage == Stage.DOWNLOADING && it.cancellable && it.progress.isNotEmpty() }
        cancel()
        val stopped = state.first { !it.busy }
        assertEquals(Stage.CANCELLED, stopped.stage)
        assertEquals("slow", stopped.requests.single().name)
        clear()
        put(TransactionRequest("mock", Action.INSTALL, "ask"))
        confirm(review())
        state.first { it.question != null }
        close()
        assertEquals(Stage.CANCELLED, state.first { !it.busy }.stage)
    }

    @Test fun `solver failure and partially applied queue retain only pending changes`() = scenario {
        put(TransactionRequest("mock", Action.INSTALL, "broken"))
        val failed = state.first { !it.busy }
        assertEquals(Stage.FAILED, failed.stage)
        assertTrue("missing dependency" in failed.problems)
        assertTrue(failed.plans.isEmpty())
        clear()
        put(TransactionRequest("mock", Action.INSTALL, "spam"))
        put(TransactionRequest("other", Action.INSTALL, "fail"))
        confirm(review())
        val result = state.first { !it.busy }
        assertEquals(listOf(Stage.COMPLETED, Stage.FAILED), result.results.map { it.stage })
        assertEquals("fail", result.requests.single().name)
        assertTrue(result.logs.size in 1..128)
        assertTrue(result.logs.last().contains("执行中"))
        assertEquals("execution failed", result.results.last().message)
    }
}
