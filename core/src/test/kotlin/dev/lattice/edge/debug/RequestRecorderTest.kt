package dev.lattice.edge.debug

import dev.lattice.edge.model.ChatEvent
import dev.lattice.edge.model.ChatMsg
import dev.lattice.edge.model.EngineId
import dev.lattice.edge.model.Role
import dev.lattice.edge.model.ToolSpec
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/** #357: the last few requests and replies per engine, only while switched on. */
class RequestRecorderTest {
    @get:Rule val tmp = TemporaryFolder()

    private val history = listOf(
        ChatMsg(Role.SYSTEM, "You are HexCore."),
        ChatMsg(Role.SYSTEM, "Chi likes tea.", memory = true),
        ChatMsg(Role.SYSTEM, "Card 4111 1111 1111 1111 on screen", screen = true),
        ChatMsg(Role.USER, "hello"),
    )

    private fun turn(r: RequestRecorder, engine: EngineId = EngineId.GEMMA, reply: String = "hi") {
        val t = r.begin(engine, history, listOf(ToolSpec("get_time", "time")))!!
        t.onEvent(ChatEvent.Thinking("hmm"))
        t.onEvent(ChatEvent.Token(reply))
        t.onEvent(ChatEvent.Done)
        t.end(null)
    }

    @Test fun off_records_nothing_and_writes_no_file() {
        val dir = File(tmp.root, "debug-requests")
        val r = RequestRecorder(dir)
        assertNull(r.begin(EngineId.GEMMA, history, emptyList()))
        assertFalse(dir.exists())
    }

    @Test fun a_record_holds_the_prompt_blocks_tools_settings_and_reply() {
        val dir = File(tmp.root, "debug-requests")
        val r = RequestRecorder(dir, enabled = true, settings = { mapOf("thinking" to "off") })
        turn(r)
        val line = File(dir, "gemma.jsonl").readLines().single()
        val o = Json.parseToJsonElement(line).jsonObject
        assertEquals("GEMMA", o["engine"]!!.jsonPrimitive.content)
        assertEquals("off", o["settings"]!!.jsonObject["thinking"]!!.jsonPrimitive.content)
        assertEquals("get_time", o["tools"]!!.jsonArray[0].jsonPrimitive.content)
        val msgs = o["messages"]!!.jsonArray
        assertEquals(4, msgs.size)
        assertEquals("memory", msgs[1].jsonObject["block"]!!.jsonPrimitive.content)
        assertFalse("screen text is masked", msgs[2].jsonObject["content"]!!.jsonPrimitive.content.contains("4111 1111 1111 1111"))
        assertEquals("hi", o["reply"]!!.jsonPrimitive.content)
        assertEquals("hmm", o["thinking"]!!.jsonPrimitive.content)
    }

    @Test fun only_the_last_five_per_engine_are_kept() {
        val dir = File(tmp.root, "debug-requests")
        val r = RequestRecorder(dir, enabled = true)
        repeat(7) { turn(r, reply = "r$it") }
        turn(r, EngineId.NANO)
        val lines = File(dir, "gemma.jsonl").readLines()
        assertEquals(5, lines.size)
        assertTrue(lines.last().contains("\"r6\""))
        assertTrue(lines.first().contains("\"r2\""))
        assertEquals(1, File(dir, "nano.jsonl").readLines().size)
    }

    @Test fun switching_off_deletes_the_records() {
        val dir = File(tmp.root, "debug-requests")
        val r = RequestRecorder(dir, enabled = true)
        turn(r)
        r.setEnabled(false)
        assertFalse(dir.exists())
    }

    @Test fun a_failed_stream_records_why_and_writes_once() {
        val dir = File(tmp.root, "debug-requests")
        val r = RequestRecorder(dir, enabled = true)
        val t = r.begin(EngineId.NANO, history, emptyList())!!
        t.end("no reply within 20 s")
        t.end(null)
        val o = Json.parseToJsonElement(File(dir, "nano.jsonl").readLines().single()).jsonObject
        assertEquals("no reply within 20 s", o["outcome"]!!.jsonPrimitive.content)
    }
}
