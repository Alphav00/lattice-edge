package dev.lattice.edge.decision

import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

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
}
