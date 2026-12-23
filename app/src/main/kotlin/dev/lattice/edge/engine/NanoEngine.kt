package dev.lattice.edge.engine

// ML Kit GenAI Prompt API (Gemini Nano via AICore) is BETA. Every ML Kit symbol used by this
// app is confined to THIS file. Signatures below were checked with `javap` against
// com.google.mlkit:genai-prompt:1.0.0-beta5 / genai-common:1.0.0-beta5 on 2026-11-30.
// Runtime verification note: confirm on a Pixel that generateContentStream() emits deltas, as the docs sample
// assumes (`fullResponse += newChunkReceived`, https://developers.google.com/ml-kit/genai/prompt/android/get-started).
// StreamChunkNormalizer reads chunks as deltas unless the stream shows strong evidence of cumulative text.

import com.google.mlkit.genai.common.DownloadStatus
import com.google.mlkit.genai.common.FeatureStatus
import com.google.mlkit.genai.prompt.Generation
import com.google.mlkit.genai.prompt.GenerativeModel
import com.google.mlkit.genai.prompt.ImagePart
import com.google.mlkit.genai.prompt.TextPart
import com.google.mlkit.genai.prompt.generateContentRequest
import android.graphics.Bitmap
import dev.lattice.edge.model.ChatEvent
import dev.lattice.edge.model.ChatMsg
import dev.lattice.edge.model.EngineId
import dev.lattice.edge.model.ToolSpec
import dev.lattice.edge.tools.ToolBinding
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map

/**
 * [policyProvider] gives the default system text (the identity line from Settings) and prompt budget;
 * it is read for each prompt, so a Settings change takes effect on the next reply. Tools bind through
 * [ToolBinding.forNano].
 * [optionsProvider] gives the sampling settings for the current chat (#52): Nano takes temperature,
 * topK, seed and max tokens.
 */
class NanoEngine(
    private val policyProvider: () -> NanoPolicy = { NanoPolicy() },
    private val optionsProvider: () -> GenerationOptions = { GenerationOptions() },
    /**
     * Called with a short reason when an AICore status check throws (#265). Only for a new reason, so a
     * screen that checks again on every resume cannot flood the Debug log.
     */
    private val onCheckFailed: (String) -> Unit = {},
) : ChatEngine {
    override val id: EngineId = EngineId.NANO

    private val model: GenerativeModel by lazy { Generation.getClient() }

    /** The last failure reason already reported; null after a check that did not throw. */
    @Volatile private var reportedFailure: String? = null

    /**
     * AICore's answer, or [NanoStatus.CheckFailed] with the reason when the check itself threw (#265): a
     * short-lived AICore problem must not read as "this phone cannot run Gemini Nano".
     */
    suspend fun status(): NanoStatus {
        val result = NanoCheck.probe {
            when (model.checkStatus()) {
                FeatureStatus.AVAILABLE -> NanoFeature.AVAILABLE
                FeatureStatus.DOWNLOADING -> NanoFeature.DOWNLOADING
                FeatureStatus.DOWNLOADABLE -> NanoFeature.DOWNLOADABLE
                else -> NanoFeature.UNAVAILABLE
            }
        }
        val reason = (result as? NanoStatus.CheckFailed)?.reason
        if (reason != reportedFailure) {
            reportedFailure = reason
            if (reason != null) runCatching { onCheckFailed(reason) }
        }
        return result
    }

    /** Routing treats a failed check like any other "not available now" (#265). */
    override suspend fun available(): Boolean = status() == NanoStatus.Available

    /** Asks AICore to fetch Gemini Nano; emits human-readable progress lines. */
    fun download(): Flow<String> = model.download().map { s ->
        when (s) {
            is DownloadStatus.DownloadStarted -> "Download started (${s.bytesToDownload / 1_000_000} MB)"
            is DownloadStatus.DownloadProgress -> "Downloaded ${s.totalBytesDownloaded / 1_000_000} MB"
            is DownloadStatus.DownloadFailed -> "Download failed: ${s.e.message}"
            DownloadStatus.DownloadCompleted -> "Gemini Nano ready"
        }
    }.catch { emit("Download failed: ${it.message}") }

    override fun stream(history: List<ChatMsg>, tools: List<ToolSpec>): Flow<ChatEvent> =
        stream(history, tools, TurnContext())

    override fun stream(history: List<ChatMsg>, tools: List<ToolSpec>, turn: TurnContext): Flow<ChatEvent> = flow {
        // Nano's adapter binds none of [tools] (ToolBinding.NANO_BINDABLE is empty), so the request stays
        // text-only. The check fails loudly if NANO_BINDABLE gains a name this adapter does not wire up.
        check(ToolBinding.forNano(tools).bound.isEmpty()) { "Nano adapter has no tool-calling path" }
        val o = (turn.options ?: optionsProvider()).cappedAt(turn.maxTokens).withThinking(turn.thinking).clamped()
        val request = generateContentRequest(TextPart(buildPrompt(history))) {
            o.temperature?.let { temperature = it.toFloat() }
            o.topK?.let { topK = it }
            o.seed?.let { seed = it }
            o.maxTokens?.let { maxOutputTokens = it }
        }
        val chunks = StreamChunkNormalizer()
        var emitting = false
        try {
            model.generateContentStream(request).collect { resp ->
                val delta = chunks.next(resp.candidates.firstOrNull()?.text.orEmpty())
                if (delta.isNotEmpty()) {
                    emitting = true
                    emit(ChatEvent.Token(delta))
                    emitting = false
                }
            }
        } catch (e: Throwable) {
            // Upstream failure: emit held text before the error. Skipped for cancellation and for
            // failures raised by a downstream emit, where emitting again is not allowed.
            if (e !is CancellationException && !emitting) {
                chunks.finish().takeIf { it.isNotEmpty() }?.let { emit(ChatEvent.Token(it)) }
            }
            throw e
        }
        chunks.finish().takeIf { it.isNotEmpty() }?.let { emit(ChatEvent.Token(it)) }
        emit(ChatEvent.Done)
    }.catch { e ->
        if (e is CancellationException) throw e
        emit(ChatEvent.Error("Gemini Nano: ${e.message ?: e.javaClass.simpleName}", e))
    }

    /**
     * Gemini Nano's answer to [prompt] about [image], or null when Nano is not available now or the call
     * fails. One request, no history, no tools. Used to describe a screenshot (HexCore sees and acts); the
     * caller owns [image] and its timeout.
     */
    suspend fun describeImage(
        image: Bitmap,
        prompt: String,
        maxTokens: Int,
        onError: ((String) -> Unit)? = null,
    ): String? {
        if (!available()) {
            onError?.invoke("nano_unavailable")
            return null
        }
        return try {
            val request = generateContentRequest(ImagePart(image), TextPart(prompt)) {
                maxOutputTokens = maxTokens
                temperature = 0.2f
            }
            val text = model.generateContent(request).candidates.firstOrNull()?.text?.trim()?.takeIf { it.isNotEmpty() }
            if (text == null) onError?.invoke("empty_response")
            text
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            val msg = e.message?.replace(Regex("\\s+"), " ")?.trim()?.take(120).orEmpty()
            onError?.invoke(if (msg.isNotEmpty()) "${e.javaClass.simpleName}: $msg" else e.javaClass.simpleName)
            null
        }
    }

    /** Nano has a small context: keep the newest turns that fit in ~[NanoPolicy.maxPromptChars]. */
    private fun buildPrompt(history: List<ChatMsg>): String {
        val policy = policyProvider()
        return LocalPrompt.nano(history, policy.defaultSystem, policy.maxPromptChars)
    }
}
