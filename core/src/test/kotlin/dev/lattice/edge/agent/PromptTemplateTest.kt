package dev.lattice.edge.agent

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PromptTemplateTest {
    private val template = PromptTemplate(
        id = "greet",
        version = 1,
        title = "Greeting",
        body = "Hello [[name]], your note is [[note]].",
    )

    @Test
    fun holes_are_found_once_in_order() {
        assertEquals(listOf("name", "note"), template.variables)
        assertEquals(listOf("a"), TemplateSyntax.variableNames("[[a]] [[a]] [[ a ]]"))
    }

    @Test
    fun render_fills_every_hole() {
        val out = TemplateSyntax.render(template.body, mapOf("name" to "Chi", "note" to "milk"))
        assertEquals(Rendered.Ok("Hello Chi, your note is milk.", listOf("name", "note")), out)
    }

    @Test
    fun a_missing_hole_reports_its_name_and_renders_nothing() {
        val out = TemplateSyntax.render(template.body, mapOf("name" to "Chi"))
        assertEquals(Rendered.Missing(listOf("note")), out)
    }

    @Test
    fun plain_braces_and_json_are_not_holes() {
        val body = "Return {\"a\": 1} and [name] and [[name]]."
        assertEquals(listOf("name"), TemplateSyntax.variableNames(body))
        val out = TemplateSyntax.render(body, mapOf("name" to "x"))
        assertEquals("Return {\"a\": 1} and [name] and x.", (out as Rendered.Ok).text)
    }

    @Test
    fun examples_are_appended_after_the_body() {
        val withExample = template.copy(examples = listOf(PromptExample("in", "out")))
        val text = (TemplateSyntax.renderAll(withExample, mapOf("name" to "A", "note" to "B")) as Rendered.Ok).text
        assertTrue(text, text.startsWith("Hello A, your note is B."))
        assertTrue(text, text.contains("ask: in"))
        assertTrue(text, text.contains("answer: out"))
    }

    @Test
    fun the_store_refuses_bad_ids_blank_bodies_and_older_versions() {
        val store = InMemoryTemplateStore()
        assertEquals(PutResult.Stored, store.put(template))
        assertEquals(PutResult.Refused(TemplateRefusal.BAD_ID), store.put(template.copy(id = "Bad Id")))
        assertEquals(PutResult.Refused(TemplateRefusal.BLANK_BODY), store.put(template.copy(body = "  ")))
        assertEquals(PutResult.Refused(TemplateRefusal.BAD_VERSION), store.put(template.copy(version = 0)))
        assertEquals(PutResult.Stored, store.put(template.copy(version = 2, body = "new")))
        assertEquals(PutResult.Refused(TemplateRefusal.STALE_VERSION), store.put(template.copy(version = 1, body = "old")))
        assertEquals("new", store.get("greet")?.body)
        assertTrue(store.remove("greet"))
        assertEquals(null, store.get("greet"))
    }

    @Test
    fun the_json_store_saves_and_reads_back_a_whole_document() {
        var saved: String? = null
        val first = JsonTemplateStore(read = { saved }, write = { saved = it })
        assertEquals(PutResult.Stored, first.put(template))
        assertEquals(PutResult.Stored, first.put(StarterTemplates.NOTES))
        assertTrue(saved.orEmpty().contains("\"greet\""))

        val second = JsonTemplateStore(read = { saved }, write = { saved = it })
        assertEquals(2, second.all().size)
        assertEquals("Greeting", second.get("greet")?.label)
        assertTrue(second.remove("greet"))
        assertEquals(1, JsonTemplateStore(read = { saved }, write = { saved = it }).all().size)
    }

    @Test
    fun a_broken_document_gives_an_empty_library_not_a_crash() {
        val store = JsonTemplateStore(read = { "not json" }, write = {})
        assertTrue(store.all().isEmpty())
        assertEquals(PutResult.Stored, store.put(template))
    }

    @Test
    fun the_starter_library_holds_the_three_demo_templates() {
        assertEquals(listOf("file-summary", "notes-answer", "draft-note"), StarterTemplates.all.map { it.id })
        assertEquals(listOf("document", "question"), StarterTemplates.SUMMARY.variables)
    }
}
