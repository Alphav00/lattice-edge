package dev.lattice.edge.agent

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * One reusable prompt, the LangChain "prompt template" of this agent: a fixed body with named
 * holes, an optional set of worked examples, and a version. Bodies are plain text; the only
 * special syntax is a double square bracket around a name, like `[[question]]`, for a hole.
 * Everything else is copied through unchanged.
 */
@Serializable
data class PromptTemplate(
    val id: String,
    val version: Int = 1,
    val title: String = "",
    val body: String,
    /** Worked input/output pairs, shown after the body in the order given. */
    val examples: List<PromptExample> = emptyList(),
) {
    /** The hole names in [body], in the order they first appear, without duplicates. */
    val variables: List<String> get() = TemplateSyntax.variableNames(body)

    /** The title shown to the user: [title] when set, else the id. */
    val label: String get() = title.ifBlank { id }
}

/** One worked example of a [PromptTemplate]. */
@Serializable
data class PromptExample(val input: String, val output: String)

/** The result of rendering a template: the text, or the names the caller did not supply. */
sealed interface Rendered {
    /** [used] lists the holes that were filled, in body order. */
    data class Ok(val text: String, val used: List<String>) : Rendered

    /** [names] were not supplied; nothing was rendered. */
    data class Missing(val names: List<String>) : Rendered
}

/**
 * The hole syntax: `[[name]]`. A name holds letters, digits, `_`, `.` and `-`, and starts with a
 * letter or `_`. Square brackets that are not a hole (`[1]`, `[[ ]]`, `]`) are copied through as
 * ordinary text, so a body may talk about a list or JSON without needing an escape. Curly braces are
 * never special here: the repo's static gate refuses a curly-brace template marker in source.
 */
object TemplateSyntax {
    const val OPEN = "[["
    const val CLOSE = "]]"
    private val HOLE = Regex("\\[\\[\\s*([A-Za-z_][A-Za-z0-9_.-]*)\\s*]]")

    /** Hole names in [body], first appearance order, no duplicates. */
    fun variableNames(body: String): List<String> =
        HOLE.findAll(body).map { it.groupValues[1] }.distinct().toList()

    /** Fills every hole from [values]. A hole with no value (or a null one) fails the render. */
    fun render(body: String, values: Map<String, String?>): Rendered {
        val names = variableNames(body)
        val missing = names.filter { values[it] == null }
        if (missing.isNotEmpty()) return Rendered.Missing(missing)
        val text = HOLE.replace(body) { m -> values[m.groupValues[1]].orEmpty() }
        return Rendered.Ok(text, names)
    }

    /** The template body with its examples appended, hole-rendered from the same [values]. */
    fun renderAll(template: PromptTemplate, values: Map<String, String?>): Rendered {
        val rendered = render(template.body, values)
        if (rendered is Rendered.Missing) return rendered
        val body = rendered as Rendered.Ok
        if (template.examples.isEmpty()) return body
        val text = buildString {
            append(body.text)
            append("\n\nExamples:")
            for (example in template.examples) {
                append("\n- ask: ").append(example.input)
                append("\n  answer: ").append(example.output)
            }
        }
        return Rendered.Ok(text, body.used)
    }
}

/** Why a template was refused by a [TemplateStore]. */
enum class TemplateRefusal { BAD_ID, BAD_VERSION, BLANK_BODY, STALE_VERSION }

/** The outcome of [TemplateStore.put]. */
sealed interface PutResult {
    data object Stored : PutResult
    data class Refused(val reason: TemplateRefusal) : PutResult
}

/** The prompt library: read, add, replace, remove. */
interface TemplateStore {
    fun all(): List<PromptTemplate>
    fun get(id: String): PromptTemplate?
    fun put(template: PromptTemplate): PutResult
    fun remove(id: String): Boolean

    companion object {
        private val ID = Regex("[a-z0-9][a-z0-9_-]{0,63}")

        /** The rule [put] applies to every store: a lower-case id, a version of 1 or more, a body with text. */
        fun check(template: PromptTemplate, existing: PromptTemplate?): PutResult = when {
            !ID.matches(template.id) -> PutResult.Refused(TemplateRefusal.BAD_ID)
            template.version < 1 -> PutResult.Refused(TemplateRefusal.BAD_VERSION)
            template.body.isBlank() -> PutResult.Refused(TemplateRefusal.BLANK_BODY)
            existing != null && template.version < existing.version -> PutResult.Refused(TemplateRefusal.STALE_VERSION)
            else -> PutResult.Stored
        }
    }
}

/** A store kept in memory; the fake every test uses, and the shape the JSON store serves. */
class InMemoryTemplateStore(initial: List<PromptTemplate> = emptyList()) : TemplateStore {
    private val items = LinkedHashMap<String, PromptTemplate>()

    init {
        initial.forEach { items[it.id] = it }
    }

    override fun all(): List<PromptTemplate> = items.values.toList()

    override fun get(id: String): PromptTemplate? = items[id]

    override fun put(template: PromptTemplate): PutResult =
        TemplateStore.check(template, items[template.id]).also {
            if (it == PutResult.Stored) items[template.id] = template
        }

    override fun remove(id: String): Boolean = items.remove(id) != null
}

/**
 * A store backed by one JSON document the caller reads and writes (in the app: a file in app
 * storage). [read] returns null or an empty string before the first save. A document that does not
 * parse yields an empty library rather than a crash: a broken file must not stop the agent, and the
 * next [put] writes a whole good document.
 */
class JsonTemplateStore(
    private val read: () -> String?,
    private val write: (String) -> Unit,
    private val json: Json = Json { ignoreUnknownKeys = true; encodeDefaults = true },
) : TemplateStore {
    private val inner = InMemoryTemplateStore(load())

    private fun load(): List<PromptTemplate> {
        val text = read()?.takeIf { it.isNotBlank() } ?: return emptyList()
        return runCatching { json.decodeFromString(ListSerializer, text) }.getOrDefault(emptyList())
    }

    private fun save() {
        write(json.encodeToString(ListSerializer, inner.all()))
    }

    override fun all(): List<PromptTemplate> = inner.all()

    override fun get(id: String): PromptTemplate? = inner.get(id)

    override fun put(template: PromptTemplate): PutResult =
        inner.put(template).also { if (it == PutResult.Stored) save() }

    override fun remove(id: String): Boolean = inner.remove(id).also { if (it) save() }

    private companion object {
        val ListSerializer = kotlinx.serialization.builtins.ListSerializer(PromptTemplate.serializer())
    }
}

/**
 * The templates the agent starts with. Three, one per demo task: a summary of a picked file, a
 * question answered from the user's own notes, and a two step note draft that ends in a tool call
 * the user must approve.
 */
object StarterTemplates {
    val SUMMARY = PromptTemplate(
        id = "file-summary",
        version = 1,
        title = "Summary of a file",
        body = "You summarise one document for its owner.\n" +
            "Use only the text between the source markers. Never add facts from outside it.\n" +
            "Write exactly three bullet points. End each bullet with its source line in brackets,\n" +
            "copied from the nearest marker above it, like [source bread.txt part 1].\n\n" +
            "Document:\n[[document]]\n\n" +
            "Question about it: [[question]]",
        examples = listOf(
            PromptExample(
                input = "[source cat.txt part 1] The cat sat on the mat. It was grey.",
                output = "- A grey cat sat on a mat. [source cat.txt part 1]",
            ),
        ),
    )

    val NOTES = PromptTemplate(
        id = "notes-answer",
        version = 1,
        title = "Answer from my notes",
        body = "You answer one question from the owner's saved notes and nothing else.\n" +
            "Quote the note line you used, word for word, after your answer.\n" +
            "If the notes do not hold the answer, say so in one sentence and quote nothing.\n\n" +
            "Notes:\n[[notes]]\n\n" +
            "Question: [[question]]",
    )

    val DRAFT_NOTE = PromptTemplate(
        id = "draft-note",
        version = 1,
        title = "Draft a note, then save it",
        body = "Write one short note for the owner to save. Plain words, two sentences at most.\n" +
            "Do not save it yourself; the owner approves the save.\n\n" +
            "What the note is about: [[topic]]",
    )

    val all: List<PromptTemplate> = listOf(SUMMARY, NOTES, DRAFT_NOTE)
}
