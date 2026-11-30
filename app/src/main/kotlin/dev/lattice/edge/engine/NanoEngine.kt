package dev.lattice.edge.engine

// ML Kit GenAI Prompt API (Gemini Nano via AICore) is BETA. Every ML Kit symbol used by this
// app is confined to THIS file. Signatures below were checked with `javap` against
// com.google.mlkit:genai-prompt:1.0.0-beta5 / genai-common:1.0.0-beta5 on 2026-11-30.
// TODO(runtime-verify): whether generateContentStream() emits deltas or cumulative text was not
// confirmed on a device; [deltaOf] handles both.

import com.google.mlkit.genai.common.DownloadStatus
import com.google.mlkit.genai.common.FeatureStatus
import com.google.mlkit.genai.prompt.Generation
import com.google.mlkit.genai.prompt.GenerativeModel
import com.google.mlkit.genai.prompt.TextPart
import com.google.mlkit.genai.prompt.generateContentRequest
import dev.lattice.edge.model.ChatEvent
import dev.lattice.edge.model.ChatMsg
import dev.lattice.edge.model.EngineId
import dev.lattice.edge.model.Role
import dev.lattice.edge.model.ToolSpec
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map

class NanoEngine : ChatEngine {
    override val id: EngineId = EngineId.NANO

    private val model: GenerativeModel by lazy { Generation.getClient() }

    enum class Status { UNAVAILABLE, DOWNLOADABLE, DOWNLOADING, AVAILABLE }

    suspend fun status(): Status = try {
        when (model.checkStatus()) {
            FeatureStatus.AVAILABLE -> Status.AVAILABLE
            FeatureStatus.DOWNLOADING -> Status.DOWNLOADING
            FeatureStatus.DOWNLOADABLE -> Status.DOWNLOADABLE
            else -> Status.UNAVAILABLE
        }
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Status.UNAVAILABLE
    }

    override suspend fun available(): Boolean = status() == Status.AVAILABLE

    /** Asks AICore to fetch Gemini Nano; emits human-readable progress lines. */
    fun download(): Flow<String> = model.download().map { s ->
        when (s) {
            is DownloadStatus.DownloadStarted -> "Download started (${s.bytesToDownload / 1_000_000} MB)"
            is DownloadStatus.DownloadProgress -> "Downloaded ${s.totalBytesDownloaded / 1_000_000} MB"
            is DownloadStatus.DownloadFailed -> "Download failed: ${s.e.message}"
            DownloadStatus.DownloadCompleted -> "Gemini Nano ready"
            else -> s.toString()
        }
    }.catch { emit("Download failed: ${it.message}") }

    override fun stream(history: List<ChatMsg>, tools: List<ToolSpec>): Flow<ChatEvent> = flow {
        val request = generateContentRequest(TextPart(buildPrompt(history))) {}
        var acc = ""
        model.generateContentStream(request).collect { resp ->
            val text = resp.candidates.firstOrNull()?.text.orEmpty()
            val delta = deltaOf(acc, text)
            acc += delta
            if (delta.isNotEmpty()) emit(ChatEvent.Token(delta))
        }
        emit(ChatEvent.Done)
    }.catch { e ->
        if (e is CancellationException) throw e
        emit(ChatEvent.Error("Gemini Nano: ${e.message ?: e.javaClass.simpleName}", e))
    }

    private fun deltaOf(acc: String, chunk: String): String =
        if (acc.isNotEmpty() && chunk.length > acc.length && chunk.startsWith(acc)) chunk.substring(acc.length) else chunk

    /** Nano has a small context: keep the newest turns that fit in ~[MAX_PROMPT_CHARS]. */
    private fun buildPrompt(history: List<ChatMsg>): String {
        val turns = ArrayDeque<String>()
        var size = 0
        for (m in history.asReversed()) {
            val line = when (m.role) {
                Role.USER -> "User: ${m.content}"
                Role.ASSISTANT -> "Assistant: ${m.content}"
                else -> continue
            }
            if (size + line.length > MAX_PROMPT_CHARS && turns.isNotEmpty()) break
            turns.addFirst(line.take(MAX_PROMPT_CHARS)); size += line.length
        }
        return "You are Lattice Edge, Chi's concise personal assistant.\n\n" +
            turns.joinToString("\n") + "\nAssistant:"
    }

    private companion object { const val MAX_PROMPT_CHARS = 4_000 }
}
