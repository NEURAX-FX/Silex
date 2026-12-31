package io.silex.backend

import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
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
        resolve()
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
        assertEquals(Stage.QUEUED, state.value.stage)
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
        confirm(changed)
        assertEquals(done, state.value)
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
        resolve()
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
