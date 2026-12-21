package dev.lattice.edge.decision

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

class DecisionHostTest {
    @get:Rule val tmp = TemporaryFolder()

    private class FakeEngine(private val fail: Boolean = false) : DecisionEngine {
        var closed = false
        val asked = mutableListOf<DecisionRequest>()
        override fun decide(request: DecisionRequest): DecisionAnswer {
            asked += request
            if (fail) throw IllegalStateException("native crash")
            return when (request) {
                is DecisionRequest.Choice -> DecisionAnswer.Pick(request.options.keys.first(), 0.9f, request.options.keys.associateWith { 0.5f }, emptyList())
                is DecisionRequest.YesNo -> DecisionAnswer.Verdict(true, 0.8f, 0.7f)
                is DecisionRequest.Score -> DecideMath.scored(request.levels.map { 1f / request.levels.size })
            }
        }
        override fun close() { closed = true }
    }

    private val args = mapOf("situation" to "s", "options" to "a: first thing\nb: second thing")

    @Test fun a_missing_model_says_so_and_never_opens_anything() = runBlocking {
        var opened = 0
        val host = DecisionHost({ null }, { opened++; FakeEngine() })
        assertEquals(DecisionHost.NOT_INSTALLED, host.run(args))
        assertEquals(0, opened)
    }

    @Test fun bad_arguments_are_refused_before_the_model_loads() = runBlocking {
        var opened = 0
        val host = DecisionHost({ tmp.newFile() }, { opened++; FakeEngine() })
        assertTrue(host.run(mapOf("situation" to "s")).startsWith("Not run:"))
        assertEquals(0, opened)
    }

    @Test fun the_engine_loads_once_and_answers_in_json() = runBlocking {
        val file = tmp.newFile("m.litertlm")
        val engines = mutableListOf<FakeEngine>()
        val host = DecisionHost({ file }, { FakeEngine().also { engines.add(it) } })
        val first = Json.parseToJsonElement(host.run(args)).jsonObject
        host.run(args)
        assertEquals("a", first.getValue("pick").jsonPrimitive.content)
        assertEquals(1, engines.size)
        assertEquals(2, engines[0].asked.size)
    }

    @Test fun a_failure_is_text_and_the_next_call_loads_a_fresh_engine() = runBlocking {
        val file = tmp.newFile("m.litertlm")
        val engines = mutableListOf<FakeEngine>()
        val host = DecisionHost({ file }, { FakeEngine(fail = engines.isEmpty()).also { engines.add(it) } })
        val out = host.run(args)
        assertTrue(out, out.startsWith("The decision model failed: native crash"))
        assertTrue(engines[0].closed)
        assertTrue(host.run(args).contains("\"pick\""))
        assertEquals(2, engines.size)
    }

    @Test fun an_idle_engine_is_released_and_a_busy_one_is_not() = runBlocking {
        val file = tmp.newFile("m.litertlm")
        var now = 1_000L
        val engines = mutableListOf<FakeEngine>()
        val host = DecisionHost({ file }, { FakeEngine().also { engines.add(it) } }, idleMillis = 500L, clock = { now })
        host.run(args)
        now += 100
        assertFalse(host.releaseIfIdle())
        assertFalse(engines[0].closed)
        now += 500
        assertTrue(host.releaseIfIdle())
        assertTrue(engines[0].closed)
        host.run(args)
        assertEquals(2, engines.size)
    }

    @Test fun a_replaced_model_file_loads_a_new_engine() = runBlocking {
        val file = tmp.newFile("m.litertlm")
        val engines = mutableListOf<FakeEngine>()
        val host = DecisionHost({ file }, { FakeEngine().also { engines.add(it) } })
        host.run(args)
        file.writeText("a different size")
        host.run(args)
        assertEquals(2, engines.size)
        assertTrue(engines[0].closed)
    }

    /** An engine that is slow and counts how many calls overlap, or that is cancelled mid-decision. */
    private class ProbeEngine(private val cancelled: Boolean = false) : DecisionEngine {
        val active = AtomicInteger()
        val maxActive = AtomicInteger()
        @Volatile var closed = false
        override fun decide(request: DecisionRequest): DecisionAnswer {
            val now = active.incrementAndGet()
            maxActive.accumulateAndGet(now) { a, b -> maxOf(a, b) }
            try {
                if (cancelled) throw CancellationException("caller stopped")
                Thread.sleep(30)
            } finally {
                active.decrementAndGet()
            }
            return DecisionAnswer.Verdict(true, 0.8f, 0.7f)
        }
        override fun close() { closed = true }
    }

    @Test fun decisions_run_one_at_a_time() = runBlocking {
        val file = tmp.newFile("m.litertlm")
        val engines = mutableListOf<ProbeEngine>()
        val host = DecisionHost({ file }, { ProbeEngine().also { engines.add(it) } })
        val yesNo = mapOf("situation" to "s", "question" to "The user is hungry.")
        (1..6).map { async(Dispatchers.Default) { host.run(yesNo) } }.awaitAll()
        assertEquals(1, engines.size)
        assertEquals(1, engines[0].maxActive.get())
    }

    @Test fun a_cancelled_call_is_rethrown_and_the_engine_is_still_released_when_idle() = runBlocking {
        val file = tmp.newFile("m.litertlm")
        val engines = mutableListOf<ProbeEngine>()
        val ticks = AtomicLong(0)
        val host = DecisionHost({ file }, { ProbeEngine(cancelled = true).also { engines.add(it) } }, idleMillis = 100L, clock = { ticks.getAndAdd(30) })
        try {
            host.run(mapOf("situation" to "s", "question" to "The user is hungry."))
            fail("the cancellation must reach the caller")
        } catch (e: CancellationException) {
            // expected: a stopped call is not a model failure
        }
        assertEquals(1, engines.size)
        assertFalse("a cancelled call is not a failure, so the engine stays", engines[0].closed)
        withTimeout(3_000) { host.releaseWhenIdle() }
        assertTrue("the idle wait must still free the engine", engines[0].closed)
    }

    @Test fun a_clock_that_goes_backwards_cannot_keep_the_engine_loaded() = runBlocking {
        val file = tmp.newFile("m.litertlm")
        val engines = mutableListOf<FakeEngine>()
        val ticks = AtomicLong(1_000)
        val host = DecisionHost({ file }, { FakeEngine().also { engines.add(it) } }, idleMillis = 100L, clock = { ticks.getAndAdd(40) })
        host.run(args)
        ticks.set(0)
        withTimeout(2_000) { host.releaseWhenIdle() }
        assertTrue(engines[0].closed)
    }

    @Test fun waiting_for_idle_returns_at_once_when_nothing_is_loaded() = runBlocking {
        val host = DecisionHost({ null }, { FakeEngine() })
        withTimeout(1_000) { host.releaseWhenIdle() }
    }
}

/** #266 item 5: the idle release is armed after every call, so reverting the finally fails here. */
class DecisionHostArmTest {
    @get:org.junit.Rule val tmp = org.junit.rules.TemporaryFolder()

    private class Engine(private val fail: Boolean) : DecisionEngine {
        @Volatile var closed = false
        override fun decide(request: DecisionRequest): DecisionAnswer {
            if (fail) throw IllegalStateException("boom")
            return DecisionAnswer.Verdict(true, 0.8f, 0.7f)
        }
        override fun close() { closed = true }
    }

    private val args = mapOf("situation" to "s", "options" to "a: first thing\nb: second thing")

    @Test fun a_finished_call_arms_the_idle_release() = runBlocking {
        val file = tmp.newFile("m.litertlm")
        val engines = mutableListOf<Engine>()
        val host = DecisionHost({ file }, { Engine(false).also { engines += it } }, idleMillis = 50L)
        val scope = kotlinx.coroutines.CoroutineScope(Dispatchers.Default)
        host.runThenArm(args, scope)
        withTimeout(3_000) { while (!engines[0].closed) kotlinx.coroutines.delay(10) }
        assertTrue(engines[0].closed)
    }

    @Test fun a_cancelled_call_still_arms_the_idle_release() = runBlocking {
        val file = tmp.newFile("m.litertlm")
        val engines = mutableListOf<Engine>()
        val host = DecisionHost({ file }, { Engine(false).also { engines += it } }, idleMillis = 50L)
        val scope = kotlinx.coroutines.CoroutineScope(Dispatchers.Default)
        host.run(args) // loads the engine
        // Runs until the call suspends inside run, then is cancelled there.
        val job = scope.launch(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) { host.runThenArm(args, scope) }
        job.cancel()
        job.join()
        withTimeout(3_000) { while (!engines[0].closed) kotlinx.coroutines.delay(10) }
        assertTrue(engines[0].closed)
    }

    @Test fun arming_twice_keeps_one_waiter() = runBlocking {
        val file = tmp.newFile("m.litertlm")
        val engines = mutableListOf<Engine>()
        val host = DecisionHost({ file }, { Engine(false).also { engines += it } }, idleMillis = 50L)
        val scope = kotlinx.coroutines.CoroutineScope(Dispatchers.Default)
        host.run(args)
        repeat(5) { host.armIdleRelease(scope) }
        withTimeout(3_000) { while (!engines[0].closed) kotlinx.coroutines.delay(10) }
        assertEquals(1, engines.size)
    }
}
