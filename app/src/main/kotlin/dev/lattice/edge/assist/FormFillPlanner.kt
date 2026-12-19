package dev.lattice.edge.assist

import dev.lattice.edge.AppGraph
import dev.lattice.edge.memory.MemoryContext
import dev.lattice.edge.overlay.FormCapture
import dev.lattice.edge.screen.FillPlan
import dev.lattice.edge.screen.FormFill
import java.time.Instant
import kotlinx.coroutines.CancellationException

/** A plan to show on the HexCore panel, or why there is none. */
sealed interface FormPlanResult {
    data class Ready(val plan: FillPlan, val engine: String) : FormPlanResult
    data class Failed(val message: String, val plan: FillPlan? = null) : FormPlanResult
}

/**
 * Plans one form fill (HexCore acts, Chi 2026-12-17 "enter forms and text", after permission). Everything stays on the
 * phone: memory is found per field with EmbeddingGemma ([FormFill.query], one search per field, best score per
 * memory kept), and the values come from the background model (the loaded Gemma weights, else Gemini Nano).
 * Nothing is typed here: the panel shows the plan and the user approves it once. The debug log gets counts only.
 */
class FormFillPlanner(private val graph: AppGraph) {
    suspend fun plan(capture: FormCapture): FormPlanResult {
        val fields = capture.fields
        val askable = FormFill.askable(fields)
        if (askable.isEmpty()) {
            return FormPlanResult.Failed("Nothing here HexCore may fill: every field is filled or protected.", FormFill.plan(fields, emptyMap()))
        }
        val s = graph.settings.snapshot()
        if (!s.memoryInChat) {
            return FormPlanResult.Failed("Memory is off (Settings > Memory), so HexCore has nothing to fill from.", FormFill.plan(fields, emptyMap()))
        }
        val now = Instant.now()
        val records = graph.memoryStore.list()
        val perField = askable.mapNotNull { f ->
            try {
                graph.memorySearch.relevance(records, FormFill.query(f), now)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                null
            }
        }
        // Nano's cap: the block fits whichever on-device model answers.
        val memory = MemoryContext.blocks(records, now, relevance = FormFill.mergeRelevance(perField)).nano.text
        val prompt = FormFill.prompt(fields, memory, capture.appLabel)
        val answer = graph.backgroundModel.run(prompt, MAX_TOKENS, "formfill")
            ?: return FormPlanResult.Failed("No on-device model could answer. Load LiteRT-LM in Chat, or check that Gemini Nano is ready.", FormFill.plan(fields, emptyMap()))
        val plan = FormFill.plan(fields, FormFill.parse(answer.text, fields))
        graph.debugLog.add(
            "formfill", answer.engine, answer.ms,
            detail = "fields=${fields.size} askable=${askable.size} searched=${perField.size} planned=${plan.steps.size}",
        )
        return if (plan.isEmpty) FormPlanResult.Failed("Nothing in your memory fits these fields.", plan)
        else FormPlanResult.Ready(plan, answer.engine)
    }

    private companion object {
        const val MAX_TOKENS = 240
    }
}
