package dev.lattice.edge.ui

import dev.lattice.edge.engine.ChatEngine
import dev.lattice.edge.engine.TurnContext
import dev.lattice.edge.model.ChatEvent
import dev.lattice.edge.model.ChatMsg
import dev.lattice.edge.model.EngineId
import dev.lattice.edge.model.ToolSpec
import dev.lattice.edge.runner.LogVerifier
import dev.lattice.edge.runner.MemoryCheckpointStore
import dev.lattice.edge.runner.NodeState
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.abs
import kotlin.math.sqrt
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** A deterministic 256d unit vector: the same words always give the same numbers. */
private fun unitVector(text: String): FloatArray {
    val v = FloatArray(PhiShadowContract.DIM)
    var h = 7
    for (c in text) h = (h * 31 + c.code) and 0x7fffffff
    var sum = 0.0
    for (i in v.indices) {
        h = (h * 1103515245 + 12345) and 0x7fffffff
        v[i] = (((h % 2001) - 1000) / 1000.0).toFloat()
        sum += v[i].toDouble() * v[i].toDouble()
    }
    val norm = sqrt(sum)
    for (i in v.indices) v[i] = (v[i] / norm).toFloat()
    return v
}

/**
 * The R2 shadow scorer (Chi, locked 2026-12-21): one read-only score beside a Phi board draft.
 *
 * Every row here is plain JVM with a deterministic fake embedder. A shadow score never changes a draft,
 * a tile or an Accept or a Reject, a failed pass never blocks the draft, and the board's chained log
 * still verifies.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class PhiShadowScoreTest {
    // ---- the fakes --------------------------------------------------------------------------------

    private enum class Mode { OK, UNAVAILABLE, THROW, HANG, WRONG_SIZE }

    private class FakeEmbedder(private val mode: Mode = Mode.OK) : ShadowEmbedder {
        val seen = mutableListOf<String>()

        override suspend fun signature(): String? = if (mode == Mode.UNAVAILABLE) null else "fake-256"

        override suspend fun embed(text: String): FloatArray? {
            seen += text
            return when (mode) {
                Mode.UNAVAILABLE -> null
                Mode.THROW -> throw IllegalStateException("the embedder fell over")
                Mode.HANG -> awaitCancellation()
                Mode.WRONG_SIZE -> FloatArray(768) { 1f }
                Mode.OK -> unitVector(text)
            }
        }
    }

    /** An embedder that waits at the gate, so a pass can be caught in flight. */
    private class GatedEmbedder(private val gate: CompletableDeferred<Unit>) : ShadowEmbedder {
        override suspend fun signature(): String? = "fake-256"
        override suspend fun embed(text: String): FloatArray? {
            gate.await()
            return unitVector(text)
        }
    }

    /**
     * A fake native call that ignores coroutine cancellation: [CountDownLatch.await] blocks the worker
     * thread until the test releases it. Only the tile and note ending in "A" block, so a later pass can
     * run on the other bounded worker while the first one is still stuck.
     */
    private class BlockingNativeEmbedder(private val release: CountDownLatch) : ShadowEmbedder {
        val calls = AtomicInteger(0)
        val firstPassReturned = CountDownLatch(1)

        override suspend fun signature(): String? = "fake-256"

        override suspend fun embed(text: String): FloatArray? {
            calls.incrementAndGet()
            if (text.endsWith("A") || text.contains("note-A")) {
                // This is a blocking native call. Coroutine cancellation does not wake it.
                release.await(10, TimeUnit.SECONDS)
                if (text.endsWith("note-A")) firstPassReturned.countDown()
            }
            return unitVector(text)
        }
    }

    private class FakeEngine(private val tokens: String? = null, private val hang: Boolean = false) : ChatEngine {
        override val id: EngineId = EngineId.GEMMA
        override suspend fun available(): Boolean = true
        override fun stream(history: List<ChatMsg>, tools: List<ToolSpec>): Flow<ChatEvent> = flow {
            if (hang) awaitCancellation()
            tokens?.let { emit(ChatEvent.Token(it)) }
            emit(ChatEvent.Done)
        }
        override fun stream(history: List<ChatMsg>, tools: List<ToolSpec>, turn: TurnContext): Flow<ChatEvent> =
            stream(history, tools)
    }

    /** A draft turn that waits at [gate], so an edit can land while the turn is in flight. */
    private class GatedEngine(
        private val gate: CompletableDeferred<Unit>,
        private val tokens: String = "{\"note\": \"Ship it\"}",
    ) : ChatEngine {
        override val id: EngineId = EngineId.GEMMA
        override suspend fun available(): Boolean = true
        override fun stream(history: List<ChatMsg>, tools: List<ToolSpec>): Flow<ChatEvent> = flow {
            gate.await()
            emit(ChatEvent.Token(tokens))
            emit(ChatEvent.Done)
        }
        override fun stream(history: List<ChatMsg>, tools: List<ToolSpec>, turn: TurnContext): Flow<ChatEvent> =
            stream(history, tools)
    }

    private fun log(store: MemoryCheckpointStore, scope: TestScope) =
        PhiBoardLog(store, StandardTestDispatcher(scope.testScheduler))

    private fun scorer(embedder: ShadowEmbedder, scope: TestScope, timeoutMs: Long = PhiShadowContract.TIMEOUT_MS) =
        ShadowScorer(embedder, StandardTestDispatcher(scope.testScheduler), timeoutMs)

    // ---- the pure parts ---------------------------------------------------------------------------

    @Test fun the_prefix_is_the_locked_symmetric_one() {
        assertEquals("task: sentence similarity | query: ", PhiShadowContract.PREFIX)
        assertEquals("task: sentence similarity | query: Ship it", PhiShadowMath.prefixed("  Ship it  "))
    }

    @Test fun the_tile_text_is_its_title_sub_and_note() {
        assertEquals("Spec — v1.3.1", PhiShadowMath.tileText("Spec", "v1.3.1", ""))
        assertEquals("Spec\nnote: waiting", PhiShadowMath.tileText(" Spec ", "", " waiting "))
    }

    @Test fun a_contract_vector_is_256d_and_unit_length() {
        assertTrue(PhiShadowMath.isContractVector(unitVector("anything")))
        assertTrue(!PhiShadowMath.isContractVector(FloatArray(768)))
        assertTrue(!PhiShadowMath.isContractVector(FloatArray(PhiShadowContract.DIM) { 1f }))
    }

    @Test fun cosine_of_two_unit_vectors_is_their_dot_product() {
        val a = unitVector("tile words")
        val b = unitVector("draft words")
        var dot = 0.0
        for (i in a.indices) dot += a[i].toDouble() * b[i].toDouble()
        val cos = PhiShadowMath.cosine(a, b)
        assertNotNull(cos)
        assertTrue(abs(cos!! - dot.toFloat()) < 1e-4f)
        assertNull(PhiShadowMath.cosine(a, FloatArray(4)))
        assertNull(PhiShadowMath.cosine(FloatArray(3), FloatArray(3)))
    }

    // ---- the scorer on its own --------------------------------------------------------------------

    @Test fun a_stale_epoch_drops_the_pass() = runTest {
        val score = scorer(FakeEmbedder(), this).score("A2", "tile", "note", epoch = 1L) { 2L }
        assertNull(score)
    }

    @Test fun a_pass_that_never_returns_is_a_timeout() = runTest {
        val score = scorer(FakeEmbedder(Mode.HANG), this, timeoutMs = 50L).score("A2", "tile", "note", 1L) { 1L }
        assertEquals(ShadowStatus.TIMEOUT, score?.status)
        assertNull(score?.cosine)
    }

    @Test fun a_second_pass_skips_while_the_first_is_still_draining() = runTest {
        val s = scorer(FakeEmbedder(Mode.HANG), this, timeoutMs = 10_000L)
        val job = backgroundScope.launch { s.score("A2", "tile", "note", 1L) { 1L } }
        // Only the work already due runs: the first pass reaches its native call and stays there.
        runCurrent()
        val second = s.score("B2", "tile", "note", 1L) { 1L }
        assertEquals(ShadowStatus.SKIPPED_SHADOW_BUSY, second?.status)
        job.cancel()
        s.close()
    }

    @Test fun default_worker_runs_embedder_on_phi_shadow_thread_off_caller() = runBlocking {
        val callerThread = Thread.currentThread().name
        val workerThread = AtomicReference<String?>(null)
        val embedder = object : ShadowEmbedder {
            override suspend fun signature(): String = "fake-256"
            override suspend fun embed(text: String): FloatArray {
                workerThread.compareAndSet(null, Thread.currentThread().name)
                return unitVector(text)
            }
        }
        val s = ShadowScorer(embedder)
        try {
            val score = withTimeout(2_000L) { s.score("A2", "tile", "note", 1L) { 1L } }
            assertEquals(ShadowStatus.OK, score?.status)
            val observed = workerThread.get()
            assertNotNull("embedder should record worker thread name", observed)
            assertNotEquals("embedder must not run on caller thread", callerThread, observed)
            assertTrue("expected phi-shadow-* worker thread, got $observed", observed!!.startsWith("phi-shadow-"))
        } finally {
            s.close()
        }
    }

    @Test fun a_blocking_native_call_times_out_promptly_and_releases_the_lane() = runBlocking {
        val pool = Executors.newFixedThreadPool(2) { r -> Thread(r, "shadow-test").apply { isDaemon = true } }
            .asCoroutineDispatcher()
        val release = CountDownLatch(1)
        val embedder = BlockingNativeEmbedder(release)
        val s = ShadowScorer(embedder, pool, timeoutMs = 50L)
        try {
            val started = System.nanoTime()
            val first = withTimeout(2_000L) { s.score("A2", "tile-A", "note-A", 1L) { 1L } }
            val elapsedMs = (System.nanoTime() - started) / 1_000_000L
            assertEquals(ShadowStatus.TIMEOUT, first?.status)
            assertNull(first?.cosine)
            // Generous 1000ms ceiling avoids CI scheduling jitter while still proving the 10s latch did not block the caller.
            assertTrue("timeout waited $elapsedMs ms", elapsedMs < 1_000L)

            // The lane is free and a second bounded worker runs the next pass while the first is stuck.
            val second = withTimeout(2_000L) { s.score("B2", "tile-B", "note-B", 1L) { 1L } }
            assertEquals(ShadowStatus.OK, second?.status)
            assertNotNull(second?.cosine)
        } finally {
            release.countDown()
            s.close()
            pool.close()
        }
    }

    @Test fun pool_saturation_fails_fast_without_unbounded_queueing_and_recovers_after_drain() = runBlocking {
        val pool = Executors.newFixedThreadPool(2) { r -> Thread(r, "shadow-sat").apply { isDaemon = true } }
            .asCoroutineDispatcher()
        val entered = CountDownLatch(2)
        val release = CountDownLatch(1)
        val calls = AtomicInteger(0)
        val embedder = object : ShadowEmbedder {
            override suspend fun signature(): String = "fake-256"
            override suspend fun embed(text: String): FloatArray {
                calls.incrementAndGet()
                if (text.contains("block-")) {
                    entered.countDown()
                    release.await(10, TimeUnit.SECONDS)
                }
                return unitVector(text)
            }
        }
        val s = ShadowScorer(embedder, pool, timeoutMs = 50L, maxConcurrentWorkers = 2)
        try {
            val first = withTimeout(2_000L) { s.score("A1", "block-1", "note-1", 1L) { 1L } }
            assertEquals(ShadowStatus.TIMEOUT, first?.status)

            val second = withTimeout(2_000L) { s.score("A2", "block-2", "note-2", 1L) { 1L } }
            assertEquals(ShadowStatus.TIMEOUT, second?.status)

            assertTrue("both bounded workers should be occupied", entered.await(2, TimeUnit.SECONDS))
            assertEquals(2, s.activeWorkerCount)

            // Both workers are saturated: a third pass fails fast without queueing on the executor.
            val third = withTimeout(2_000L) { s.score("A3", "tile-3", "note-3", 1L) { 1L } }
            assertEquals(ShadowStatus.SKIPPED_SHADOW_BUSY, third?.status)
            assertTrue("expected saturation detail, got ${third?.detail}", third?.detail?.contains("saturated") == true)
            assertEquals("third pass must not invoke embedder while saturated", 2, calls.get())

            // Once the two stuck native calls drain, activeWorkerCount returns to 0 and a new pass succeeds.
            release.countDown()
            withTimeout(2_000L) {
                while (s.activeWorkerCount > 0) delay(5)
            }
            val fourth = withTimeout(2_000L) { s.score("A4", "tile-4", "note-4", 1L) { 1L } }
            assertEquals(ShadowStatus.OK, fourth?.status)
            assertNotNull(fourth?.cosine)
        } finally {
            release.countDown()
            s.close()
            pool.close()
        }
    }

    @Test fun late_worker_exception_after_timeout_is_surfaced_not_swallowed() = runBlocking {
        val pool = Executors.newFixedThreadPool(2) { r -> Thread(r, "shadow-err").apply { isDaemon = true } }
            .asCoroutineDispatcher()
        val release = CountDownLatch(1)
        val surfaced = CompletableDeferred<Throwable>()
        val embedder = object : ShadowEmbedder {
            override suspend fun signature(): String = "fake-256"
            override suspend fun embed(text: String): FloatArray {
                release.await(10, TimeUnit.SECONDS)
                throw IllegalStateException("late native crash")
            }
        }
        val s = ShadowScorer(
            embedder = embedder,
            dispatcher = pool,
            timeoutMs = 50L,
            onWorkerError = { t -> surfaced.complete(t) },
        )
        try {
            val res = withTimeout(2_000L) { s.score("A2", "tile", "note", 1L) { 1L } }
            assertEquals(ShadowStatus.TIMEOUT, res?.status)

            release.countDown()
            val lateError = withTimeout(2_000L) { surfaced.await() }
            assertTrue(lateError is IllegalStateException)
            assertEquals("late native crash", lateError.message)
        } finally {
            release.countDown()
            s.close()
            pool.close()
        }
    }

    @Test fun close_cancels_worker_scope_and_rejects_further_passes() = runTest {
        val embedder = FakeEmbedder()
        val s = scorer(embedder, this)
        s.close()
        val res = s.score("A2", "tile", "note", 1L) { 1L }
        assertEquals(ShadowStatus.UNAVAILABLE, res?.status)
        assertEquals("shadow scorer closed", res?.detail)
        assertTrue(embedder.seen.isEmpty())
    }

    @Test fun a_late_native_result_is_discarded_and_never_saved() = runBlocking {
        val pool = Executors.newFixedThreadPool(2) { r -> Thread(r, "shadow-test").apply { isDaemon = true } }
            .asCoroutineDispatcher()
        val release = CountDownLatch(1)
        val embedder = BlockingNativeEmbedder(release)
        val scorer = ShadowScorer(embedder, pool, timeoutMs = 50L)
        val controller = PhiBoardDraftController(
            FakeEngine("{\"note\": \"Ship it\", \"proposed_state\": \"DONE\"}"),
            PhiBoardLog(MemoryCheckpointStore(), Dispatchers.IO),
            this,
            scorer,
        )
        try {
            controller.draft("A2", "Spec", "v1.3.1", "WAIT", "note-A")
            withTimeout(5_000L) {
                while (controller.shadowScores["A2"]?.status != ShadowStatus.TIMEOUT) delay(10)
            }
            assertEquals(ShadowStatus.TIMEOUT, controller.shadowScores["A2"]?.status)
            assertNull(controller.shadowScores["A2"]?.cosine)

            // Wait for the first draft turn to clear before issuing B2 once (avoiding repeated redraft races).
            withTimeout(5_000L) {
                while (controller.inFlightTileId != null) delay(10)
            }
            controller.draft("B2", "Core", "tests ok", "DONE", "")
            withTimeout(5_000L) {
                while (controller.pending["B2"] == null) delay(10)
            }
            withTimeout(5_000L) {
                while (controller.shadowScores["B2"]?.status != ShadowStatus.OK) delay(10)
            }
            assertNotNull(controller.shadowScores["B2"]?.cosine)

            // Release the first blocking call and wait deterministically until its worker slot drains.
            release.countDown()
            assertTrue(embedder.firstPassReturned.await(5, TimeUnit.SECONDS))
            withTimeout(2_000L) {
                while (scorer.activeWorkerCount > 0) delay(5)
            }
            assertEquals(ShadowStatus.TIMEOUT, controller.shadowScores["A2"]?.status)
            assertNull(controller.shadowScores["A2"]?.cosine)
            assertNotNull(controller.pending["A2"])
        } finally {
            release.countDown()
            controller.cancel()
            scorer.close()
            pool.close()
        }
    }

    // ---- the controller seam ----------------------------------------------------------------------

    @Test fun a_draft_that_came_back_gets_a_score_and_nothing_else_changes() = runTest {
        val embedder = FakeEmbedder()
        val controller = PhiBoardDraftController(
            FakeEngine("{\"note\": \"Ship the keyboard fixes\", \"proposed_state\": \"DONE\"}"),
            log(MemoryCheckpointStore(), this),
            this,
            scorer(embedder, this),
        )
        controller.draft("A2", "Spec", "v1.3.1", "WAIT", "")
        advanceUntilIdle()
        val score = controller.shadowScores["A2"]
        assertEquals(ShadowStatus.OK, score?.status)
        assertNotNull(score?.cosine)
        assertEquals(PhiShadowContract.DIM, score?.dim)
        // The score changes nothing: the staged draft is exactly what the model said.
        assertEquals("Ship the keyboard fixes", controller.pending["A2"]?.parsed?.note)
        assertEquals("DONE", controller.pending["A2"]?.parsed?.proposedState)
        assertEquals(2, embedder.seen.size)
        assertTrue(embedder.seen.all { it.startsWith(PhiShadowContract.PREFIX) })
    }

    @Test fun a_redraft_clears_the_tiles_old_score_at_once() = runTest {
        val controller = PhiBoardDraftController(
            FakeEngine("{\"note\": \"Ship it\"}"),
            log(MemoryCheckpointStore(), this),
            this,
            scorer(FakeEmbedder(), this),
        )
        controller.draft("A2", "Spec", "v1.3.1", "WAIT", "")
        advanceUntilIdle()
        assertNotNull(controller.shadowScores["A2"])
        controller.draft("A2", "Spec", "v1.3.1", "WAIT", "a new note")
        assertNull(controller.shadowScores["A2"])
        advanceUntilIdle()
    }

    @Test fun an_edit_during_an_in_flight_draft_drops_the_stale_score() = runTest {
        val gate = CompletableDeferred<Unit>()
        val embedder = FakeEmbedder()
        val controller = PhiBoardDraftController(
            GatedEngine(gate),
            log(MemoryCheckpointStore(), this),
            this,
            scorer(embedder, this),
        )
        controller.draft("A2", "Spec", "v1.3.1", "WAIT", "old note")
        runCurrent()
        assertNotNull(controller.inFlightTileId)
        controller.clearShadow("A2")
        gate.complete(Unit)
        advanceUntilIdle()
        assertEquals(setOf("A2"), controller.pending.keys.toSet())
        assertTrue(controller.shadowScores.isEmpty())
        assertTrue(embedder.seen.isEmpty())
    }

    @Test fun an_edit_while_a_shadow_pass_is_in_flight_drops_its_late_score() = runTest {
        val gate = CompletableDeferred<Unit>()
        val controller = PhiBoardDraftController(
            FakeEngine("{\"note\": \"Ship it\"}"),
            log(MemoryCheckpointStore(), this),
            this,
            scorer(GatedEmbedder(gate), this),
        )
        controller.draft("A2", "Spec", "v1.3.1", "WAIT", "")
        runCurrent()
        assertTrue("A2" in controller.pending)
        controller.clearShadow("A2")
        gate.complete(Unit)
        advanceUntilIdle()
        assertTrue(controller.shadowScores.isEmpty())
        assertTrue("A2" in controller.pending)
    }

    @Test fun a_redraft_of_another_tile_does_not_drop_an_in_flight_score() = runTest {
        val gate = CompletableDeferred<Unit>()
        val controller = PhiBoardDraftController(
            FakeEngine("{\"note\": \"Ship it\"}"),
            log(MemoryCheckpointStore(), this),
            this,
            scorer(GatedEmbedder(gate), this),
        )
        controller.draft("A2", "Spec", "v1.3.1", "WAIT", "")
        runCurrent()
        controller.draft("B2", "Core", "tests ok", "WAIT", "")
        runCurrent()
        assertEquals(setOf("A2", "B2"), controller.pending.keys.toSet())
        gate.complete(Unit)
        advanceUntilIdle()
        assertEquals(ShadowStatus.OK, controller.shadowScores["A2"]?.status)
        assertNotNull(controller.shadowScores["B2"])
    }

    @Test fun a_score_never_reaches_the_tile_or_an_accept() = runTest {
        val controller = PhiBoardDraftController(
            FakeEngine("{\"note\": \"Ship it\", \"proposed_state\": \"DONE\"}"),
            log(MemoryCheckpointStore(), this),
            this,
            scorer(FakeEmbedder(), this),
        )
        controller.draft("A2", "Spec", "v1.3.1", "WAIT", "")
        advanceUntilIdle()
        assertNotNull(controller.shadowScores["A2"])
        controller.accept("A2", "DONE", "append", true)
        advanceUntilIdle()
        assertTrue(controller.pending.isEmpty())
        assertTrue(controller.shadowScores.isEmpty())
    }

    @Test fun an_accept_while_a_pass_is_in_flight_leaves_no_ghost_score() = runTest {
        val gate = CompletableDeferred<Unit>()
        val controller = PhiBoardDraftController(
            FakeEngine("{\"note\": \"Ship it\", \"proposed_state\": \"DONE\"}"),
            log(MemoryCheckpointStore(), this),
            this,
            scorer(GatedEmbedder(gate), this),
        )
        controller.draft("A2", "Spec", "v1.3.1", "WAIT", "")
        // The draft is staged and its shadow pass is waiting on the embedder.
        runCurrent()
        assertEquals(setOf("A2"), controller.pending.keys.toSet())
        controller.accept("A2", "DONE", "append", true)
        gate.complete(Unit)
        advanceUntilIdle()
        assertTrue(controller.pending.isEmpty())
        assertTrue(controller.shadowScores.isEmpty())
    }

    @Test fun a_cancel_never_starts_a_shadow_pass() = runTest {
        val embedder = FakeEmbedder()
        val controller = PhiBoardDraftController(
            FakeEngine(hang = true),
            log(MemoryCheckpointStore(), this),
            this,
            scorer(embedder, this),
        )
        controller.draft("C2", "Audit", "wait", "WAIT", "")
        controller.cancel()
        advanceUntilIdle()
        assertTrue(embedder.seen.isEmpty())
        assertTrue(controller.shadowScores.isEmpty())
    }

    @Test fun a_timeout_never_starts_a_shadow_pass() = runTest {
        val embedder = FakeEmbedder()
        val controller = PhiBoardDraftController(
            FakeEngine(hang = true),
            log(MemoryCheckpointStore(), this),
            this,
            scorer(embedder, this),
        )
        controller.draft("B2", "Core", "tests ok", "DONE", "")
        advanceUntilIdle()
        assertEquals(PHI_DRAFT_BUSY, controller.message)
        assertTrue(embedder.seen.isEmpty())
        assertTrue(controller.shadowScores.isEmpty())
    }

    @Test fun an_unavailable_embedder_is_reported_and_the_draft_stands() = runTest {
        val controller = PhiBoardDraftController(
            FakeEngine("{\"note\": \"Ship it\"}"),
            log(MemoryCheckpointStore(), this),
            this,
            scorer(FakeEmbedder(Mode.UNAVAILABLE), this),
        )
        controller.draft("A2", "Spec", "v1.3.1", "WAIT", "")
        advanceUntilIdle()
        assertEquals(ShadowStatus.UNAVAILABLE, controller.shadowScores["A2"]?.status)
        assertEquals("Ship it", controller.pending["A2"]?.parsed?.note)
    }

    @Test fun an_embedder_that_throws_is_an_error_and_the_log_still_verifies() = runTest {
        val store = MemoryCheckpointStore()
        val controller = PhiBoardDraftController(
            FakeEngine("{\"note\": \"Ship it\", \"proposed_state\": \"WAIT\"}"),
            log(store, this),
            this,
            scorer(FakeEmbedder(Mode.THROW), this),
        )
        controller.draft("A2", "Spec", "v1.3.1", "WAIT", "")
        advanceUntilIdle()
        assertEquals(ShadowStatus.ERROR, controller.shadowScores["A2"]?.status)
        assertEquals("WAIT", controller.pending["A2"]?.parsed?.proposedState)
        val records = store.read(PhiBoardLog.THREAD_ID)
        assertTrue(records.any { it.state == NodeState.AWAITING_APPROVAL })
        assertNull(LogVerifier.verify(records))
    }

// ---- the epoch after an accept or a reject ------------------------------------------------------

    @Test fun a_reject_while_a_pass_is_in_flight_leaves_no_ghost_score() = runTest {
        val gate = CompletableDeferred<Unit>()
        val controller = PhiBoardDraftController(
            FakeEngine("{\"note\": \"Ship it\", \"proposed_state\": \"DONE\"}"),
            log(MemoryCheckpointStore(), this),
            this,
            scorer(GatedEmbedder(gate), this),
        )
        controller.draft("A2", "Spec", "v1.3.1", "WAIT", "")
        runCurrent()
        assertEquals(setOf("A2"), controller.pending.keys.toSet())
        controller.reject("A2")
        gate.complete(Unit)
        advanceUntilIdle()
        assertTrue(controller.pending.isEmpty())
        assertTrue(controller.shadowScores.isEmpty())
    }

    @Test fun an_accept_moves_the_epoch_on_so_the_next_pass_is_a_new_one() = runTest {
        val controller = PhiBoardDraftController(
            FakeEngine("{\"note\": \"Ship it\", \"proposed_state\": \"DONE\"}"),
            log(MemoryCheckpointStore(), this),
            this,
            scorer(FakeEmbedder(), this),
        )
        controller.draft("A2", "Spec", "v1.3.1", "WAIT", "")
        advanceUntilIdle()
        val first = controller.shadowScores["A2"]
        assertNotNull(first)
        controller.accept("A2", "DONE", "append", true)
        advanceUntilIdle()
        controller.draft("A2", "Spec", "v1.3.1", "WAIT", "")
        advanceUntilIdle()
        val second = controller.shadowScores["A2"]
        assertNotNull(second)
        // draft() moves the epoch on once, so the second pass would be first + 1 if accept() left it be.
        assertTrue(second!!.epoch >= first!!.epoch + 2)
    }

    @Test fun a_reject_moves_the_epoch_on_so_the_next_pass_is_a_new_one() = runTest {
        val controller = PhiBoardDraftController(
            FakeEngine("{\"note\": \"Ship it\", \"proposed_state\": \"DONE\"}"),
            log(MemoryCheckpointStore(), this),
            this,
            scorer(FakeEmbedder(), this),
        )
        controller.draft("A2", "Spec", "v1.3.1", "WAIT", "")
        advanceUntilIdle()
        val first = controller.shadowScores["A2"]
        assertNotNull(first)
        controller.reject("A2")
        advanceUntilIdle()
        controller.draft("A2", "Spec", "v1.3.1", "WAIT", "")
        advanceUntilIdle()
        val second = controller.shadowScores["A2"]
        assertNotNull(second)
        assertTrue(second!!.epoch >= first!!.epoch + 2)
    }

    @Test fun a_vector_of_the_wrong_size_never_becomes_a_score() = runTest {
        val controller = PhiBoardDraftController(
            FakeEngine("{\"note\": \"Ship it\"}"),
            log(MemoryCheckpointStore(), this),
            this,
            scorer(FakeEmbedder(Mode.WRONG_SIZE), this),
        )
        controller.draft("A2", "Spec", "v1.3.1", "WAIT", "")
        advanceUntilIdle()
        assertEquals(ShadowStatus.ERROR, controller.shadowScores["A2"]?.status)
        assertNull(controller.shadowScores["A2"]?.cosine)
    }

    @Test fun a_board_without_a_scorer_is_unchanged() = runTest {
        val controller = PhiBoardDraftController(FakeEngine("{\"note\": \"Ship it\"}"), log(MemoryCheckpointStore(), this), this)
        controller.draft("A2", "Spec", "v1.3.1", "WAIT", "")
        advanceUntilIdle()
        assertEquals("Ship it", controller.pending["A2"]?.parsed?.note)
        assertTrue(controller.shadowScores.isEmpty())
    }
}
