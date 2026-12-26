package dev.lattice.edge.context

import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.intOrNull

/**
 * Pure-Kotlin enforcement boundary for `agent-dispatch-contracts` JSON payloads carried inside
 * notification or agent text streams.
 *
 * Extracts clean or markdown-fenced JSON envelopes, validates the strict Draft 2020-12 contract
 * equivalent (closed top-level and `winning_messages` key sets, non-blank strings, unique tools,
 * minimum lengths, and optional double-loop DAG metadata), and decomposes valid payloads into
 * three typed [AgentHandoffPacket] instances (`agent_a`, `agent_b`, `agent_c`).
 *
 * Fails closed: truncated or unparseable envelopes yield [EnforcementResult.Malformed] and
 * schema violations yield [EnforcementResult.Invalid] with exact failing fields and reasons.
 */
object StructuredDispatchEnforcer {
    const val MIN_WINNING_STRATEGY_LEN = 45
    const val MIN_LEAD_GAINING_MOVE_LEN = 42
    const val MIN_GANGSTER_STYLE_MOVE_LEN = 99

    val REQUIRED_TOP_LEVEL_KEYS: Set<String> = linkedSetOf(
        "issued_tools",
        "agent_role",
        "traveling_summary",
        "winning_strategy",
        "lead_gaining_move",
        "gangster_style_move",
        "key_entities",
        "winning_messages",
    )

    val OPTIONAL_DAG_METADATA_KEYS: Set<String> = linkedSetOf(
        "loop_stage",
        "dag_node",
        "parent_hash",
        "verdict",
        "max_retries",
    )

    val ALLOWED_TOP_LEVEL_KEYS: Set<String> = REQUIRED_TOP_LEVEL_KEYS + OPTIONAL_DAG_METADATA_KEYS

    val REQUIRED_AGENT_KEYS: List<String> = listOf("agent_a", "agent_b", "agent_c")
    private val REQUIRED_AGENT_KEY_SET: Set<String> = REQUIRED_AGENT_KEYS.toSet()

    private val strictJson = Json

    private val fencedBlockRegex = Regex(
        """```([^\r\n`]*)\r?\n(.*?)\r?\n[ \t]*```""",
        setOf(RegexOption.DOT_MATCHES_ALL),
    )
    private val unclosedFenceRegex = Regex("""```([^\r\n`]*)""")
    private val jsonObjectStartRegex = Regex("""^\s*\{""")
    private val truncatedJsonObjectRegex = Regex("^\\s*\\{\\s*\"[^\"]+")

    enum class EnforcementStatus {
        VALID,
        INVALID,
        MALFORMED,
        IGNORED,
    }

    data class ValidationViolation(
        val field: String,
        val reason: String,
    )

    data class DagMetadata(
        val loopStage: String? = null,
        val dagNode: String? = null,
        val parentHash: String? = null,
        val verdict: String? = null,
        val maxRetries: Int? = null,
    )

    data class WinningMessages(
        val agentA: String,
        val agentB: String,
        val agentC: String,
    ) {
        fun forAgent(agentKey: String): String = when (agentKey) {
            "agent_a" -> agentA
            "agent_b" -> agentB
            "agent_c" -> agentC
            else -> throw IllegalArgumentException("Unknown agent key: $agentKey")
        }
    }

    data class StructuredDispatchPayload(
        val issuedTools: List<String>,
        val agentRole: String,
        val travelingSummary: String,
        val winningStrategy: String,
        val leadGainingMove: String,
        val gangsterStyleMove: String,
        val keyEntities: Map<String, String>,
        val winningMessages: WinningMessages,
        val dagMetadata: DagMetadata? = null,
    )

    data class AgentHandoffPacket(
        val targetAgent: String,
        val agentRole: String,
        val issuedTools: List<String>,
        val travelingSummary: String,
        val winningStrategy: String,
        val keyEntities: Map<String, String>,
        val winningMessage: String,
        val sourcePackage: String,
        val receivedAtMs: Long,
        val dagMetadata: DagMetadata? = null,
    )

    sealed class EnforcementResult {
        abstract val status: EnforcementStatus
        abstract val sourcePackage: String
        abstract val receivedAtMs: Long

        data class Valid(
            override val sourcePackage: String,
            override val receivedAtMs: Long,
            val payload: StructuredDispatchPayload,
            val packets: List<AgentHandoffPacket>,
        ) : EnforcementResult() {
            override val status: EnforcementStatus = EnforcementStatus.VALID
        }

        data class Invalid(
            override val sourcePackage: String,
            override val receivedAtMs: Long,
            val violations: List<ValidationViolation>,
        ) : EnforcementResult() {
            override val status: EnforcementStatus = EnforcementStatus.INVALID
        }

        data class Malformed(
            override val sourcePackage: String,
            override val receivedAtMs: Long,
            val reason: String,
        ) : EnforcementResult() {
            override val status: EnforcementStatus = EnforcementStatus.MALFORMED
        }

        data class Ignored(
            override val sourcePackage: String,
            override val receivedAtMs: Long,
            val reason: String,
        ) : EnforcementResult() {
            override val status: EnforcementStatus = EnforcementStatus.IGNORED
        }
    }

    /**
     * Inspects an incoming notification or agent text payload for a structured
     * `agent-dispatch-contracts` envelope.
     */
    fun inspectNotification(
        sourcePackage: String,
        rawText: String,
        receivedAtMs: Long,
    ): EnforcementResult {
        val trimmed = rawText.trim()
        if (trimmed.isEmpty()) {
            return EnforcementResult.Ignored(sourcePackage, receivedAtMs, "empty notification text")
        }

        val extracted = extractCandidate(trimmed)
        if (extracted is Extraction.Malformed) {
            return EnforcementResult.Malformed(sourcePackage, receivedAtMs, extracted.reason)
        }
        if (extracted is Extraction.None) {
            return EnforcementResult.Ignored(sourcePackage, receivedAtMs, "non-schema notification text")
        }

        val candidate = (extracted as Extraction.Candidate)
        val element: JsonElement = try {
            strictJson.parseToJsonElement(candidate.json)
        } catch (e: SerializationException) {
            return if (candidate.isLikelyEnvelope()) {
                EnforcementResult.Malformed(
                    sourcePackage,
                    receivedAtMs,
                    "malformed JSON: ${e.message ?: "parse error"}",
                )
            } else {
                EnforcementResult.Ignored(sourcePackage, receivedAtMs, "non-schema text")
            }
        } catch (e: IllegalArgumentException) {
            return if (candidate.isLikelyEnvelope()) {
                EnforcementResult.Malformed(
                    sourcePackage,
                    receivedAtMs,
                    "malformed JSON: ${e.message ?: "invalid syntax"}",
                )
            } else {
                EnforcementResult.Ignored(sourcePackage, receivedAtMs, "non-schema text")
            }
        }

        if (element !is JsonObject) {
            return if (candidate.fromJsonFence || hasEnvelopeMarker(candidate.json)) {
                EnforcementResult.Malformed(
                    sourcePackage,
                    receivedAtMs,
                    "expected top-level JSON object for dispatch envelope",
                )
            } else {
                EnforcementResult.Ignored(sourcePackage, receivedAtMs, "JSON payload is not a dispatch object")
            }
        }

        if (element.keys.none { it in ALLOWED_TOP_LEVEL_KEYS }) {
            return EnforcementResult.Ignored(
                sourcePackage,
                receivedAtMs,
                "JSON object does not match agent-dispatch-contracts envelope",
            )
        }

        return validateEnvelope(sourcePackage, receivedAtMs, element)
    }

    private sealed class Extraction {
        data object None : Extraction()
        data class Malformed(val reason: String) : Extraction()
        data class Candidate(
            val json: String,
            val fromJsonFence: Boolean,
        ) : Extraction() {
            fun isLikelyEnvelope(): Boolean =
                fromJsonFence || hasEnvelopeMarker(json) || truncatedJsonObjectRegex.containsMatchIn(json)
        }
    }

    private fun extractCandidate(trimmed: String): Extraction {
        val fencedMatches = fencedBlockRegex.findAll(trimmed).toList()
        if (fencedMatches.isNotEmpty()) {
            for (match in fencedMatches) {
                val lang = match.groupValues[1].trim().lowercase()
                val body = match.groupValues[2].trim()
                val isJsonFence = lang == "json"
                if (isJsonFence || body.startsWith("{") || hasEnvelopeMarker(body)) {
                    return Extraction.Candidate(body, fromJsonFence = isJsonFence)
                }
            }
            return Extraction.None
        }

        val unclosed = unclosedFenceRegex.find(trimmed)
        if (unclosed != null) {
            val lang = unclosed.groupValues[1].trim().lowercase()
            val remainder = trimmed.substring(unclosed.range.last + 1).trim()
            val isJsonFence = lang == "json"
            if (isJsonFence || remainder.startsWith("{") || hasEnvelopeMarker(remainder)) {
                return Extraction.Malformed("unclosed markdown code fence containing truncated JSON payload")
            }
            return Extraction.None
        }

        if (jsonObjectStartRegex.containsMatchIn(trimmed)) {
            return Extraction.Candidate(trimmed, fromJsonFence = false)
        }

        if (hasEnvelopeMarker(trimmed)) {
            val firstBrace = trimmed.indexOf('{')
            val lastBrace = trimmed.lastIndexOf('}')
            if (firstBrace < 0) {
                return Extraction.Malformed("dispatch envelope keys detected without JSON object opening brace")
            }
            if (lastBrace <= firstBrace) {
                return Extraction.Malformed("truncated JSON payload missing closing brace")
            }
            return Extraction.Candidate(
                trimmed.substring(firstBrace, lastBrace + 1),
                fromJsonFence = false,
            )
        }

        return Extraction.None
    }

    private fun hasEnvelopeMarker(text: String): Boolean =
        ALLOWED_TOP_LEVEL_KEYS.any { key -> text.contains("\"$key\"") }

    private fun validateEnvelope(
        sourcePackage: String,
        receivedAtMs: Long,
        obj: JsonObject,
    ): EnforcementResult {
        val violations = mutableListOf<ValidationViolation>()

        // 1. additionalProperties: false on top-level
        for (unknownKey in (obj.keys - ALLOWED_TOP_LEVEL_KEYS).sorted()) {
            violations += ValidationViolation(unknownKey, "unknown top-level key (additionalProperties: false)")
        }

        // 2. required top-level keys
        for (missingKey in (REQUIRED_TOP_LEVEL_KEYS - obj.keys).sorted()) {
            violations += ValidationViolation(missingKey, "missing required field")
        }

        // 3. issued_tools
        val issuedTools = validateIssuedTools(obj["issued_tools"], violations)

        // 4. required string fields & minLength checks
        val agentRole = validateNonBlankString(obj["agent_role"], "agent_role", violations)
        val travelingSummary = validateNonBlankString(obj["traveling_summary"], "traveling_summary", violations)
        val winningStrategy = validateMinLengthString(
            obj["winning_strategy"],
            "winning_strategy",
            MIN_WINNING_STRATEGY_LEN,
            violations,
        )
        val leadGainingMove = validateMinLengthString(
            obj["lead_gaining_move"],
            "lead_gaining_move",
            MIN_LEAD_GAINING_MOVE_LEN,
            violations,
        )
        val gangsterStyleMove = validateMinLengthString(
            obj["gangster_style_move"],
            "gangster_style_move",
            MIN_GANGSTER_STYLE_MOVE_LEN,
            violations,
        )

        // 5. key_entities: map of non-empty string keys to non-blank string values
        val keyEntities = validateKeyEntities(obj["key_entities"], violations)

        // 6. winning_messages: exact keys agent_a, agent_b, agent_c
        val winningMessages = validateWinningMessages(obj["winning_messages"], violations)

        // 7. optional double-loop DAG metadata
        val dagMetadata = validateDagMetadata(obj, violations)

        if (violations.isNotEmpty()) {
            return EnforcementResult.Invalid(sourcePackage, receivedAtMs, violations)
        }

        val payload = StructuredDispatchPayload(
            issuedTools = issuedTools!!,
            agentRole = agentRole!!,
            travelingSummary = travelingSummary!!,
            winningStrategy = winningStrategy!!,
            leadGainingMove = leadGainingMove!!,
            gangsterStyleMove = gangsterStyleMove!!,
            keyEntities = keyEntities!!,
            winningMessages = winningMessages!!,
            dagMetadata = dagMetadata,
        )

        val packets = REQUIRED_AGENT_KEYS.map { agentKey ->
            AgentHandoffPacket(
                targetAgent = agentKey,
                agentRole = payload.agentRole,
                issuedTools = payload.issuedTools,
                travelingSummary = payload.travelingSummary,
                winningStrategy = payload.winningStrategy,
                keyEntities = payload.keyEntities,
                winningMessage = payload.winningMessages.forAgent(agentKey),
                sourcePackage = sourcePackage,
                receivedAtMs = receivedAtMs,
                dagMetadata = payload.dagMetadata,
            )
        }

        return EnforcementResult.Valid(
            sourcePackage = sourcePackage,
            receivedAtMs = receivedAtMs,
            payload = payload,
            packets = packets,
        )
    }

    private fun validateIssuedTools(
        element: JsonElement?,
        violations: MutableList<ValidationViolation>,
    ): List<String>? {
        if (element == null) return null
        if (element !is JsonArray) {
            violations += ValidationViolation("issued_tools", "must be a JSON array of non-blank strings")
            return null
        }
        if (element.isEmpty()) {
            violations += ValidationViolation("issued_tools", "must contain at least 1 item")
            return null
        }
        val result = ArrayList<String>(element.size)
        val seen = HashSet<String>(element.size)
        for ((index, item) in element.withIndex()) {
            val field = "issued_tools[$index]"
            if (item !is JsonPrimitive || !item.isString) {
                violations += ValidationViolation(field, "must be a string")
                continue
            }
            val value = item.content.trim()
            if (value.isEmpty()) {
                violations += ValidationViolation(field, "must not be empty or whitespace-only")
                continue
            }
            if (!seen.add(value)) {
                violations += ValidationViolation(field, "duplicate tool entry: '$value'")
                continue
            }
            result += value
        }
        return if (result.size == element.size) result else null
    }

    private fun validateNonBlankString(
        element: JsonElement?,
        field: String,
        violations: MutableList<ValidationViolation>,
    ): String? {
        if (element == null) return null
        if (element !is JsonPrimitive || !element.isString) {
            violations += ValidationViolation(field, "must be a string")
            return null
        }
        val trimmed = element.content.trim()
        if (trimmed.isEmpty()) {
            violations += ValidationViolation(field, "must not be empty or whitespace-only")
            return null
        }
        return trimmed
    }

    private fun validateMinLengthString(
        element: JsonElement?,
        field: String,
        minLength: Int,
        violations: MutableList<ValidationViolation>,
    ): String? {
        val value = validateNonBlankString(element, field, violations) ?: return null
        if (value.length < minLength) {
            violations += ValidationViolation(
                field,
                "must be at least $minLength characters (got ${value.length})",
            )
            return null
        }
        return value
    }

    private fun validateKeyEntities(
        element: JsonElement?,
        violations: MutableList<ValidationViolation>,
    ): Map<String, String>? {
        if (element == null) return null
        if (element !is JsonObject) {
            violations += ValidationViolation("key_entities", "must be a JSON object mapping strings to strings")
            return null
        }
        val result = LinkedHashMap<String, String>(element.size)
        var ok = true
        for ((key, value) in element.entries) {
            val trimmedKey = key.trim()
            if (trimmedKey.isEmpty()) {
                violations += ValidationViolation("key_entities.<blank>", "map key must not be empty or whitespace-only")
                ok = false
                continue
            }
            val field = "key_entities.$key"
            if (value !is JsonPrimitive || !value.isString) {
                violations += ValidationViolation(field, "map value must be a string")
                ok = false
                continue
            }
            val trimmedValue = value.content.trim()
            if (trimmedValue.isEmpty()) {
                violations += ValidationViolation(field, "map value must not be empty or whitespace-only")
                ok = false
                continue
            }
            result[key] = trimmedValue
        }
        return if (ok) result else null
    }

    private fun validateWinningMessages(
        element: JsonElement?,
        violations: MutableList<ValidationViolation>,
    ): WinningMessages? {
        if (element == null) return null
        if (element !is JsonObject) {
            violations += ValidationViolation("winning_messages", "must be a JSON object with keys agent_a, agent_b, agent_c")
            return null
        }
        for (extraKey in (element.keys - REQUIRED_AGENT_KEY_SET).sorted()) {
            violations += ValidationViolation(
                "winning_messages.$extraKey",
                "unknown key inside winning_messages (additionalProperties: false)",
            )
        }
        for (missingKey in (REQUIRED_AGENT_KEY_SET - element.keys).sorted()) {
            violations += ValidationViolation(
                "winning_messages.$missingKey",
                "missing required agent message",
            )
        }
        val agentA = validateNonBlankString(element["agent_a"], "winning_messages.agent_a", violations)
        val agentB = validateNonBlankString(element["agent_b"], "winning_messages.agent_b", violations)
        val agentC = validateNonBlankString(element["agent_c"], "winning_messages.agent_c", violations)

        return if (agentA != null && agentB != null && agentC != null && element.keys == REQUIRED_AGENT_KEY_SET) {
            WinningMessages(agentA = agentA, agentB = agentB, agentC = agentC)
        } else {
            null
        }
    }

    private fun validateDagMetadata(
        obj: JsonObject,
        violations: MutableList<ValidationViolation>,
    ): DagMetadata? {
        val present = OPTIONAL_DAG_METADATA_KEYS.filter { it in obj.keys }
        if (present.isEmpty()) return null

        val loopStage = if ("loop_stage" in obj) validateNonBlankString(obj["loop_stage"], "loop_stage", violations) else null
        val dagNode = if ("dag_node" in obj) validateNonBlankString(obj["dag_node"], "dag_node", violations) else null
        val parentHash = if ("parent_hash" in obj) validateNonBlankString(obj["parent_hash"], "parent_hash", violations) else null
        val verdict = if ("verdict" in obj) validateNonBlankString(obj["verdict"], "verdict", violations) else null
        val maxRetries = if ("max_retries" in obj) validateNonNegativeInt(obj["max_retries"], "max_retries", violations) else null

        return DagMetadata(
            loopStage = loopStage,
            dagNode = dagNode,
            parentHash = parentHash,
            verdict = verdict,
            maxRetries = maxRetries,
        )
    }

    private fun validateNonNegativeInt(
        element: JsonElement?,
        field: String,
        violations: MutableList<ValidationViolation>,
    ): Int? {
        if (element == null) return null
        if (element !is JsonPrimitive || element.isString) {
            violations += ValidationViolation(field, "must be a non-negative integer")
            return null
        }
        val value = element.intOrNull
        if (value == null || value < 0) {
            violations += ValidationViolation(field, "must be a non-negative integer")
            return null
        }
        return value
    }
}
