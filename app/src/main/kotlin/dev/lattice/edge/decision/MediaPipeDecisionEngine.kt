package dev.lattice.edge.decision

import android.content.Context
import com.google.mediapipe.tasks.decision.BooleanQuestion
import com.google.mediapipe.tasks.decision.ChoiceQuestion
import com.google.mediapipe.tasks.decision.DecisionContext
import com.google.mediapipe.tasks.decision.DecisionMaker
import com.google.mediapipe.tasks.decision.DecisionMakerDelegate
import com.google.mediapipe.tasks.decision.DecisionMakerOptions
import com.google.mediapipe.tasks.decision.ScoreQuestion
import java.io.File

/**
 * The on-device decision engine: MediaPipe Decision Maker (`tasks-decision` 1.3.0) running the
 * EmbeddingGemma 2 `.litertlm` bundle in the app's own process. Every MediaPipe symbol the app uses for
 * decisions is confined to this file; the argument checks, the answer format and the idle release are
 * in :core ([DecisionArgs], [DecisionFormat], [DecisionHost]).
 *
 * Settings follow the Decision Maker best practices for a bi-encoder: option descriptions come from the
 * caller, prior normalization is on for choices, and the temperature is left at its default so the
 * model's own calibrated temperature applies. A schema is prewarmed the first time it is seen, and
 * the same question object is reused when an agent sends the same schema again.
 */
class MediaPipeDecisionEngine private constructor(private val maker: DecisionMaker) : DecisionEngine {
    private val choices = LinkedHashMap<Map<String, String>, ChoiceQuestion>()
    private val conditions = LinkedHashMap<String, BooleanQuestion>()
    private val prewarmedJson = LinkedHashSet<String>()

    override fun decide(request: DecisionRequest): DecisionAnswer = when (request) {
        is DecisionRequest.Choice -> {
            val q = choices.getOrPut(request.options) {
                ChoiceQuestion(criteria = request.options, normalizePrior = true).also { maker.prewarm(it) }
            }
            if (choices.size > MAX_CACHED) choices.remove(choices.keys.first())
            val r = maker.evaluate(request.situation, q)
            DecisionAnswer.Pick(r.selectedKey, r.confidence, r.probabilities, r.predictionSet)
        }
        is DecisionRequest.YesNo -> {
            // The model gets the task's default threshold, so one prewarmed question serves every slider
            // position; the verdict is read here at the request's own threshold.
            val q = conditions.getOrPut(request.condition) {
                BooleanQuestion(condition = request.condition).also { maker.prewarm(it) }
            }
            if (conditions.size > MAX_CACHED) conditions.remove(conditions.keys.first())
            val r = maker.evaluate(request.situation, q)
            DecisionAnswer.Verdict(r.probabilityTrue >= request.threshold, r.probabilityTrue, r.confidence)
        }
        is DecisionRequest.Score -> {
            // No prewarm overload takes a ScoreQuestion in 1.3.0; the rubric is embedded on this call.
            val r = maker.evaluate(request.situation, ScoreQuestion(rubric = request.levels))
            DecideMath.scored(r.probabilities, r.confidence)
        }
    }

    /**
     * A photo decision: the only call in 1.3.0 that takes an image is `evaluateJson(DecisionContext, schema)`,
     * as in Google's Photo Check. The schema is built and the answer read in :core ([DecideSchema]).
     */
    override fun decidePhoto(jpeg: ByteArray, request: DecisionRequest): DecisionAnswer {
        val schema = DecideSchema.build(request)
        if (prewarmedJson.add(schema)) {
            runCatching { maker.prewarmJson(schema) }
            if (prewarmedJson.size > MAX_CACHED) prewarmedJson.remove(prewarmedJson.first())
        }
        val out = maker.evaluateJson(DecisionContext(text = request.situation, imageBytes = jpeg), schema)
        return DecideSchema.parse(out, request)
    }

    override fun close() {
        choices.clear()
        conditions.clear()
        prewarmedJson.clear()
        maker.close()
    }

    companion object {
        /** Schemas kept prewarmed; the oldest is dropped past this many. */
        private const val MAX_CACHED = 16

        /**
         * Token window, set to the value every Decision Maker quickstart uses and EmbeddingGemma 2's own
         * budget. A longer situation is not cut at this size: the task chunks it into overlapping spans
         * of this many tokens (documented for up to 2,048 tokens).
         */
        internal const val MAX_TOKENS = 512

        /** Opens [file] on the CPU (the documented default delegate). Blocking; throws when the model cannot load. */
        fun open(context: Context, file: File): DecisionEngine {
            val options = DecisionMakerOptions.builder()
                .setModelPath(file.absolutePath)
                .setMaxNumTokens(MAX_TOKENS)
                .setDelegate(DecisionMakerDelegate.CPU)
                .build()
            return MediaPipeDecisionEngine(DecisionMaker.createFromOptions(context, options))
        }
    }
}
