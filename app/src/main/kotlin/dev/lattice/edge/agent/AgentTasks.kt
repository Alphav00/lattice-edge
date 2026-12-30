package dev.lattice.edge.agent

import dev.lattice.edge.model.ToolSpec
import dev.lattice.edge.tools.LocalTools

/** The three things the agent does on the phone, one per journey in docs/AGENT_UI.md. */
enum class AgentTask(val title: String) {
    SUMMARY("Summarise a file"),
    NOTES("Answer from my notes"),
    DRAFT("Draft a note, then save it"),
}

/**
 * The three demo chains, written once here so a journey, a test and a screen all run the same steps.
 *
 * - Summary: retrieve passages from the picked file, fill the summary template, then ask the model.
 *   The template tells the model to end every bullet with the source marker it used.
 * - Notes: recall the notes that match the question with the existing `recall` tool, put them in the
 *   answer template, then ask the model to answer and quote the line it used.
 * - Draft: fill the draft template, ask the model for the note, then run `remember` with the draft.
 *   `remember` has a side effect, so the app's tool runner asks the user before it saves.
 */
object AgentTasks {
    val SUMMARY = Chain(
        id = "file-summary",
        title = AgentTask.SUMMARY.title,
        steps = listOf(
            ChainStep.Retrieve("find", topK = 2),
            ChainStep.Prompt("fill", "file-summary", mapOf("document" to "[[probe]]")),
            ChainStep.Model("ask"),
        ),
        inputs = listOf("question"),
    )

    val NOTES = Chain(
        id = "notes-answer",
        title = AgentTask.NOTES.title,
        steps = listOf(
            ChainStep.Tool("recall", LocalTools.RECALL, mapOf("query" to "[[probe]]")),
            ChainStep.Prompt("fill", "notes-answer", mapOf("notes" to "[[probe]]")),
            ChainStep.Model("ask"),
        ),
        inputs = listOf("question"),
    )

    val DRAFT = Chain(
        id = "draft-and-save",
        title = AgentTask.DRAFT.title,
        steps = listOf(
            ChainStep.Prompt("draft", "draft-note"),
            ChainStep.Model("ask"),
            ChainStep.Tool("save", LocalTools.REMEMBER, mapOf("note" to "[[probe]]")),
        ),
        inputs = listOf("topic"),
    )

    fun chain(task: AgentTask): Chain = when (task) {
        AgentTask.SUMMARY -> SUMMARY
        AgentTask.NOTES -> NOTES
        AgentTask.DRAFT -> DRAFT
    }

    /** The tools a chain may use: the on-device tool set, which is what the tool runner can run. */
    val tools: List<ToolSpec> = LocalTools.specs
}
