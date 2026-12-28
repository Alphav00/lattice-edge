package dev.lattice.edge.net

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/** Chat endpoint families whose no-think wire fields differ. */
enum class ChatThinkEndpoint {
    OPENAI_CHAT_COMPLETIONS,
    OLLAMA_API_CHAT,
}

/** Result emitted by the no-think serializer/guard. */
enum class ThinkGuardStatus(val label: String) {
    CLEAN("THK:0"),
    LEAK("THK:LEAK"),
}

/** Health of the 12-second HTTP/2/WebSocket ping keep-alive. */
enum class PingHealth(val label: String) {
    HEALTHY("PING:12s"),
    STALE("STALE"),
}

/** Standalone non-Room storage hook returning free device storage percentage (`0..100`), or `null` if unavailable. */
fun interface FreeStoragePercentProvider {
    fun currentFreePercent(): Int?
}

/**
 * Pure-JVM endpoint-correct no-think serializer and leak guard:
 * - `/v1/chat/completions`: sets `"reasoning_effort": "none"` and removes stray `"think"`.
 * - `/api/chat`: sets top-level `"think": false` and removes stray `"reasoning_effort"`.
 */
object NoThinkGuard {
    private val JSON = Json { ignoreUnknownKeys = true }
    private val THINK_TAG_RE = Regex("""</?\s*think\s*>""", RegexOption.IGNORE_CASE)

    fun detectEndpoint(pathOrUrl: String): ChatThinkEndpoint? {
        val normalized = pathOrUrl.substringBefore('?').substringBefore('#').trimEnd('/').lowercase()
        return when {
            normalized.endsWith("/v1/chat/completions") || normalized.endsWith("/chat/completions") ->
                ChatThinkEndpoint.OPENAI_CHAT_COMPLETIONS
            normalized.endsWith("/api/chat") ->
                ChatThinkEndpoint.OLLAMA_API_CHAT
            else -> null
        }
    }

    fun applyNoThinkFields(payload: JsonObject, endpoint: ChatThinkEndpoint): JsonObject {
        val updated = payload.toMutableMap()
        when (endpoint) {
            ChatThinkEndpoint.OPENAI_CHAT_COMPLETIONS -> {
                updated.remove("think")
                updated["reasoning_effort"] = JsonPrimitive("none")
            }
            ChatThinkEndpoint.OLLAMA_API_CHAT -> {
                updated.remove("reasoning_effort")
                updated["think"] = JsonPrimitive(false)
            }
        }
        return JsonObject(updated)
    }

    fun verifyOutboundPayload(payload: JsonObject, endpoint: ChatThinkEndpoint): ThinkGuardStatus =
        when (endpoint) {
            ChatThinkEndpoint.OPENAI_CHAT_COMPLETIONS -> {
                val effort = payload["reasoning_effort"]?.jsonPrimitive?.contentOrNull
                val hasWrongKey = payload.containsKey("think")
                if (effort == "none" && !hasWrongKey) ThinkGuardStatus.CLEAN else ThinkGuardStatus.LEAK
            }
            ChatThinkEndpoint.OLLAMA_API_CHAT -> {
                val think = payload["think"]?.jsonPrimitive?.booleanOrNull
                val hasWrongKey = payload.containsKey("reasoning_effort")
                if (think == false && !hasWrongKey) ThinkGuardStatus.CLEAN else ThinkGuardStatus.LEAK
            }
        }

    fun inspectResponse(rawBody: String): ThinkGuardStatus {
        if (THINK_TAG_RE.containsMatchIn(rawBody)) return ThinkGuardStatus.LEAK
        val root = runCatching { JSON.parseToJsonElement(rawBody).jsonObject }.getOrNull()
            ?: return ThinkGuardStatus.CLEAN

        if (hasNonBlankString(root["thinking"])) return ThinkGuardStatus.LEAK
        if (hasNonBlankString(root["reasoning"])) return ThinkGuardStatus.LEAK
        if (hasNonBlankString(root["reasoning_content"])) return ThinkGuardStatus.LEAK

        val message = root["message"] as? JsonObject
        if (message != null) {
            if (hasNonBlankString(message["thinking"])) return ThinkGuardStatus.LEAK
            if (hasNonBlankString(message["reasoning"])) return ThinkGuardStatus.LEAK
            if (hasNonBlankString(message["reasoning_content"])) return ThinkGuardStatus.LEAK
            val content = message["content"]?.jsonPrimitive?.contentOrNull
            if (content != null && THINK_TAG_RE.containsMatchIn(content)) return ThinkGuardStatus.LEAK
        }

        val choices = root["choices"]?.let { runCatching { it.jsonArray }.getOrNull() }
        if (choices != null) {
            for (choice in choices) {
                val obj = choice as? JsonObject ?: continue
                val msg = obj["message"] as? JsonObject ?: continue
                if (hasNonBlankString(msg["reasoning_content"])) return ThinkGuardStatus.LEAK
                if (hasNonBlankString(msg["reasoning"])) return ThinkGuardStatus.LEAK
                if (hasNonBlankString(msg["thinking"])) return ThinkGuardStatus.LEAK
                val content = msg["content"]?.jsonPrimitive?.contentOrNull
                if (content != null && THINK_TAG_RE.containsMatchIn(content)) return ThinkGuardStatus.LEAK
            }
        }

        return ThinkGuardStatus.CLEAN
    }

    private fun hasNonBlankString(element: JsonElement?): Boolean {
        val primitive = element as? JsonPrimitive ?: return false
        return primitive.isString && primitive.content.isNotBlank()
    }
}

/** Conflated latest-only telemetry snapshot for the Link-to-Verdict Pulse Strip. */
data class PulseTelemetry(
    val linkIndicator: String = NetworkLinkSnapshot.INDICATOR_NO_VAL,
    val pingHealth: PingHealth = PingHealth.STALE,
    val thinkStatus: ThinkGuardStatus = ThinkGuardStatus.CLEAN,
    val freeStoragePercent: Int? = null,
) {
    companion object {
        val DEFAULT = PulseTelemetry()
    }
}

/** Immutable split-verdict entry retained in FIFO order inside [PulseStripBuffer]. */
data class VerdictSnapshot(
    val id: Long,
    val verdict: String,
    val timestampMs: Long,
    val sha256_12: String,
)

/**
 * Aggregate Link-to-Verdict Pulse Strip state model combining:
 * - `WIFI·VAL / CELL·VAL / NO·VAL` (reusing [NetworkLinkSnapshot])
 * - `PING:12s / STALE`
 * - `THK:0 / THK:LEAK`
 * - `FREE:<X>%` (standalone non-Room hook)
 * - `DROP:<N>` (evicted verdict snapshot count)
 */
data class PulseStripState(
    val linkIndicator: String,
    val pingHealth: PingHealth,
    val thinkStatus: ThinkGuardStatus,
    val freeStoragePercent: Int?,
    val droppedVerdicts: Long,
) {
    val pingLabel: String get() = pingHealth.label
    val thinkLabel: String get() = thinkStatus.label
    val freeLabel: String get() = freeStoragePercent?.coerceIn(0, 100)?.let { "FREE:$it%" } ?: "FREE:--"
    val dropLabel: String get() = "DROP:${droppedVerdicts.coerceAtLeast(0L)}"

    fun toCompactBanner(): String =
        "$linkIndicator | $pingLabel | $thinkLabel | $freeLabel | $dropLabel"
}

/**
 * Thread-safe pure-JVM state container keeping conflated telemetry ([StateFlow]) strictly
 * separated from the ordered, immutable split-verdict snapshot list with `DROP:<N>` accounting.
 */
class PulseStripBuffer(
    private val maxVerdicts: Int = DEFAULT_MAX_VERDICTS,
    initialTelemetry: PulseTelemetry = PulseTelemetry.DEFAULT,
    private val freeStorageProvider: FreeStoragePercentProvider = FreeStoragePercentProvider { null },
) {
    init {
        require(maxVerdicts > 0) { "maxVerdicts must be positive, was $maxVerdicts" }
    }

    private val lock = Any()
    private val _telemetry = MutableStateFlow(initialTelemetry)
    private val _verdicts = MutableStateFlow<List<VerdictSnapshot>>(emptyList())
    private val _droppedCount = MutableStateFlow(0L)

    /** Conflated latest-only telemetry flow. */
    val telemetry: StateFlow<PulseTelemetry> = _telemetry.asStateFlow()

    /** Ordered immutable split-verdict snapshots (oldest first, bounded to [maxVerdicts]). */
    val verdicts: StateFlow<List<VerdictSnapshot>> = _verdicts.asStateFlow()

    /** Monotonic count of evicted verdict snapshots surfaced as `DROP:<N>`. */
    val droppedCount: StateFlow<Long> = _droppedCount.asStateFlow()

    fun updateTelemetry(
        linkSnapshot: NetworkLinkSnapshot? = null,
        pingHealth: PingHealth? = null,
        thinkStatus: ThinkGuardStatus? = null,
        freeStoragePercent: Int? = null,
    ) {
        synchronized(lock) {
            val current = _telemetry.value
            _telemetry.value = current.copy(
                linkIndicator = linkSnapshot?.indicator ?: current.linkIndicator,
                pingHealth = pingHealth ?: current.pingHealth,
                thinkStatus = thinkStatus ?: current.thinkStatus,
                freeStoragePercent = freeStoragePercent ?: freeStorageProvider.currentFreePercent() ?: current.freeStoragePercent,
            )
        }
    }

    fun recordVerdict(snapshot: VerdictSnapshot) {
        synchronized(lock) {
            val current = _verdicts.value
            if (current.size >= maxVerdicts) {
                val overflow = (current.size - maxVerdicts) + 1
                _verdicts.value = current.drop(overflow) + snapshot
                _droppedCount.value = _droppedCount.value + overflow.toLong()
            } else {
                _verdicts.value = current + snapshot
            }
        }
    }

    fun snapshot(): PulseStripState = synchronized(lock) {
        val t = _telemetry.value
        val free = t.freeStoragePercent ?: freeStorageProvider.currentFreePercent()
        PulseStripState(
            linkIndicator = t.linkIndicator,
            pingHealth = t.pingHealth,
            thinkStatus = t.thinkStatus,
            freeStoragePercent = free,
            droppedVerdicts = _droppedCount.value,
        )
    }

    companion object {
        const val DEFAULT_MAX_VERDICTS = 32
    }
}
