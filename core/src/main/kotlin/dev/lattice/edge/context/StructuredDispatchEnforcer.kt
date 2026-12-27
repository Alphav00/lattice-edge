package dev.lattice.edge.context

import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.intOrNull

/**
 * Pure-Kotlin enforcement boundary for `agent-dispatch-contracts.v2.2` JSON payloads carried
 * inside notification or agent text streams.
 *
 * Performs pre-parse invisible-Unicode ingest hygiene on untrusted wrapper text (stripping
 * `U+200B`, `U+200C`, `U+200D`, and `U+FEFF` while recording exact stripped counts/code points,
 * and failing closed without mutation on signed payloads), validates the closed Draft 2020-12
 * v2.1 contract (including canonical seats, full 40-hex `commit_sha`, full 64-hex
 * `parent_trace_sha256`, conditional `PASS` receipt fields, and runtime anti-self-certification),
 * and decomposes valid payloads into typed [AgentHandoffPacket] instances (one per present
 * canonical seat key in `winning_messages`).
 *
 * Fails closed: truncated or unparseable envelopes yield [EnforcementResult.Malformed] and
 * schema violations yield [EnforcementResult.Invalid] with exact failing fields and reasons.
 */
object StructuredDispatchEnforcer {
    const val SCHEMA_VERSION = "agent-dispatch-contracts.v2.2"
    const val LEGACY_SCHEMA_VERSION_V21 = "agent-dispatch-contracts.v2.1"
    const val LEGACY_GANGSTER_STYLE_MOVE_KEY = "gangster_style_move"
    const val UNKNOWN_SCHEMA_CODE = "UNKNOWN_SCHEMA"
    const val UNKNOWN_SEAT_CODE = "UNKNOWN_SEAT"
    const val INVALID_PASS_AUDITOR_CODE = "INVALID_PASS_AUDITOR"
    const val INVALID_BOLD_MOVE_CODE = "INVALID_BOLD_MOVE"
    const val SELF_CERTIFICATION_CODE = "SELF_CERTIFICATION"

    const val MIN_WINNING_STRATEGY_LEN = 45
    const val MIN_LEAD_GAINING_MOVE_LEN = 42
    const val MIN_BOLD_MOVE_LEN = 1
    const val MAX_BOLD_MOVE_LEN = 1024
    const val MIN_MAX_RETRIES = 0
    const val MAX_MAX_RETRIES = 3

    val INVISIBLE_UNICODE_CODE_POINTS: Map<Char, String> = linkedMapOf(
        '\u200B' to "U+200B",
        '\u200C' to "U+200C",
        '\u200D' to "U+200D",
        '\uFEFF' to "U+FEFF",
    )

    val CANONICAL_SEATS: List<String> = listOf(
        "S1_BUILDER",
        "S2_DEBUGGER",
        "S3_RESEARCHER",
        "S4_AUDITOR",
        "S5_WEAVER",
        "S6_ORCHESTRATOR",
        "HUMAN_AUTHORITY",
    )
    val CANONICAL_SEAT_SET: Set<String> = CANONICAL_SEATS.toSet()
    val PASS_AUDITOR_SEATS: Set<String> = setOf("S4_AUDITOR", "HUMAN_AUTHORITY")

    val VALID_LOOP_STAGES: Set<String> = linkedSetOf("loop1_build", "loop2_audit")
    val VALID_VERDICTS: Set<String> = linkedSetOf(
        "PASS",
        "HOLD",
        "NOT_VERIFIED",
        "FAIL_CLOSED",
        "NEEDS_FIXES",
    )

    val REQUIRED_TOP_LEVEL_KEYS: Set<String> = linkedSetOf(
        "schema_version",
        "loop_stage",
        "dag_node",
        "commit_sha",
        "parent_trace_sha256",
        "verdict",
        "max_retries",
        "issued_tools",
        "agent_role",
        "traveling_summary",
        "winning_strategy",
        "lead_gaining_move",
        "key_entities",
        "winning_messages",
    )

    val CONDITIONAL_PASS_KEYS: Set<String> = linkedSetOf(
        "receipt_id",
        "timestamp",
        "auditor_id",
    )

    val OPTIONAL_TOP_LEVEL_KEYS: Set<String> = linkedSetOf("bold_move")
    val ALLOWED_TOP_LEVEL_KEYS: Set<String> = REQUIRED_TOP_LEVEL_KEYS + CONDITIONAL_PASS_KEYS + OPTIONAL_TOP_LEVEL_KEYS

    private val strictJson = Json

    private val commitShaRegex = Regex("^[a-f0-9]{40}$")
    private val sha256Regex = Regex("^[a-f0-9]{64}$")
    private val isoUtcTimestampRegex = Regex(
        """^[0-9]{4}-[0-9]{2}-[0-9]{2}T[0-9]{2}:[0-9]{2}:[0-9]{2}(\.[0-9]+)?Z$""",
    )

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

    data class StrippedUnicodeMetadata(
        val strippedCount: Int = 0,
        val codePoints: List<String> = emptyList(),
        val countsByCodePoint: Map<String, Int> = emptyMap(),
    )

    data class ValidationViolation(
        val field: String,
        val reason: String,
        val code: String? = null,
    )

    data class DagMetadata(
        val schemaVersion: String,
        val loopStage: String,
        val dagNode: String,
        val commitSha: String,
        val parentTraceSha256: String,
        val verdict: String,
        val maxRetries: Int,
        val receiptId: String? = null,
        val timestamp: String? = null,
        val auditorId: String? = null,
    )

    data class StructuredDispatchPayload(
        val schemaVersion: String,
        val loopStage: String,
        val dagNode: String,
        val commitSha: String,
        val parentTraceSha256: String,
        val verdict: String,
        val maxRetries: Int,
        val receiptId: String?,
        val timestamp: String?,
        val auditorId: String?,
        val issuedTools: List<String>,
        val agentRole: String,
        val travelingSummary: String,
        val winningStrategy: String,
        val leadGainingMove: String,
        val boldMove: String?,
        val keyEntities: List<String>,
        val winningMessages: Map<String, String>,
        val dagMetadata: DagMetadata,
        val strippedUnicode: StrippedUnicodeMetadata,
    )

    data class AgentHandoffPacket(
        val targetAgent: String,
        val agentRole: String,
        val commitSha: String,
        val parentTraceSha256: String,
        val issuedTools: List<String>,
        val travelingSummary: String,
        val winningStrategy: String,
        val keyEntities: List<String>,
        val winningMessage: String,
        val sourcePackage: String,
        val receivedAtMs: Long,
        val dagMetadata: DagMetadata,
        val strippedUnicode: StrippedUnicodeMetadata,
    )

    sealed class EnforcementResult {
        abstract val status: EnforcementStatus
        abstract val sourcePackage: String
        abstract val receivedAtMs: Long
        abstract val strippedUnicode: StrippedUnicodeMetadata

        data class Valid(
            override val sourcePackage: String,
            override val receivedAtMs: Long,
            val payload: StructuredDispatchPayload,
            val packets: List<AgentHandoffPacket>,
            override val strippedUnicode: StrippedUnicodeMetadata = payload.strippedUnicode,
            val legacyHits: List<String> = emptyList(),
        ) : EnforcementResult() {
            override val status: EnforcementStatus = EnforcementStatus.VALID
        }

        data class Invalid(
            override val sourcePackage: String,
            override val receivedAtMs: Long,
            val violations: List<ValidationViolation>,
            override val strippedUnicode: StrippedUnicodeMetadata = StrippedUnicodeMetadata(),
        ) : EnforcementResult() {
            override val status: EnforcementStatus = EnforcementStatus.INVALID
        }

        data class Malformed(
            override val sourcePackage: String,
            override val receivedAtMs: Long,
            val reason: String,
            override val strippedUnicode: StrippedUnicodeMetadata = StrippedUnicodeMetadata(),
        ) : EnforcementResult() {
            override val status: EnforcementStatus = EnforcementStatus.MALFORMED
        }

        data class Ignored(
            override val sourcePackage: String,
            override val receivedAtMs: Long,
            val reason: String,
            override val strippedUnicode: StrippedUnicodeMetadata = StrippedUnicodeMetadata(),
        ) : EnforcementResult() {
            override val status: EnforcementStatus = EnforcementStatus.IGNORED
        }
    }

    /**
     * Strips invisible Unicode characters (`U+200B`, `U+200C`, `U+200D`, `U+FEFF`) from [text]
     * and returns the sanitized string alongside exact stripped counts and code points.
     */
    fun stripInvisibleUnicode(text: String): Pair<String, StrippedUnicodeMetadata> {
        var strippedCount = 0
        val counts = LinkedHashMap<String, Int>()
        val sb = StringBuilder(text.length)
        for (ch in text) {
            val codePoint = INVISIBLE_UNICODE_CODE_POINTS[ch]
            if (codePoint != null) {
                strippedCount += 1
                counts[codePoint] = (counts[codePoint] ?: 0) + 1
            } else {
                sb.append(ch)
            }
        }
        val metadata = StrippedUnicodeMetadata(
            strippedCount = strippedCount,
            codePoints = counts.keys.toList(),
            countsByCodePoint = counts,
        )
        return sb.toString() to metadata
    }

    /**
     * Inspects an incoming notification or agent text payload for a structured
     * `agent-dispatch-contracts.v2.2` envelope.
     *
     * When [isSignedPayload] is true, invisible Unicode is never silently mutated; any
     * detected invisible character fails closed as [EnforcementResult.Invalid].
     */
    fun inspectNotification(
        sourcePackage: String,
        rawText: String,
        receivedAtMs: Long,
        isSignedPayload: Boolean = false,
        onLegacyHit: (String) -> Unit = { System.err.println("LEGACY_DISPATCH_HIT: $it") },
    ): EnforcementResult {
        val (sanitizedText, strippedMeta) = stripInvisibleUnicode(rawText)
        if (isSignedPayload && strippedMeta.strippedCount > 0) {
            return EnforcementResult.Invalid(
                sourcePackage = sourcePackage,
                receivedAtMs = receivedAtMs,
                violations = listOf(
                    ValidationViolation(
                        field = "raw_text",
                        reason = "FAIL_CLOSED: signed payload contains ${strippedMeta.strippedCount} invisible Unicode character(s): ${strippedMeta.codePoints.joinToString(",")}",
                        code = "SIGNED_PAYLOAD_INVISIBLE_UNICODE",
                    ),
                ),
                strippedUnicode = strippedMeta,
            )
        }

        val effectiveText = if (isSignedPayload) rawText else sanitizedText
        val trimmed = effectiveText.trim()
        if (trimmed.isEmpty()) {
            return EnforcementResult.Ignored(
                sourcePackage = sourcePackage,
                receivedAtMs = receivedAtMs,
                reason = "empty notification text",
                strippedUnicode = strippedMeta,
            )
        }

        val extracted = extractCandidate(trimmed)
        if (extracted is Extraction.Malformed) {
            return EnforcementResult.Malformed(
                sourcePackage = sourcePackage,
                receivedAtMs = receivedAtMs,
                reason = extracted.reason,
                strippedUnicode = strippedMeta,
            )
        }
        if (extracted is Extraction.None) {
            return EnforcementResult.Ignored(
                sourcePackage = sourcePackage,
                receivedAtMs = receivedAtMs,
                reason = "non-schema notification text",
                strippedUnicode = strippedMeta,
            )
        }

        val candidate = extracted as Extraction.Candidate
        val element: JsonElement = try {
            strictJson.parseToJsonElement(candidate.json)
        } catch (e: SerializationException) {
            return if (candidate.isLikelyEnvelope()) {
                EnforcementResult.Malformed(
                    sourcePackage = sourcePackage,
                    receivedAtMs = receivedAtMs,
                    reason = "malformed JSON: ${e.message ?: "parse error"}",
                    strippedUnicode = strippedMeta,
                )
            } else {
                EnforcementResult.Ignored(
                    sourcePackage = sourcePackage,
                    receivedAtMs = receivedAtMs,
                    reason = "non-schema text",
                    strippedUnicode = strippedMeta,
                )
            }
        } catch (e: IllegalArgumentException) {
            return if (candidate.isLikelyEnvelope()) {
                EnforcementResult.Malformed(
                    sourcePackage = sourcePackage,
                    receivedAtMs = receivedAtMs,
                    reason = "malformed JSON: ${e.message ?: "invalid syntax"}",
                    strippedUnicode = strippedMeta,
                )
            } else {
                EnforcementResult.Ignored(
                    sourcePackage = sourcePackage,
                    receivedAtMs = receivedAtMs,
                    reason = "non-schema text",
                    strippedUnicode = strippedMeta,
                )
            }
        }

        if (element !is JsonObject) {
            return if (candidate.fromJsonFence || hasEnvelopeMarker(candidate.json)) {
                EnforcementResult.Malformed(
                    sourcePackage = sourcePackage,
                    receivedAtMs = receivedAtMs,
                    reason = "expected top-level JSON object for dispatch envelope",
                    strippedUnicode = strippedMeta,
                )
            } else {
                EnforcementResult.Ignored(
                    sourcePackage = sourcePackage,
                    receivedAtMs = receivedAtMs,
                    reason = "JSON payload is not a dispatch object",
                    strippedUnicode = strippedMeta,
                )
            }
        }

        if (element.keys.none { it in ALLOWED_TOP_LEVEL_KEYS }) {
            return EnforcementResult.Ignored(
                sourcePackage = sourcePackage,
                receivedAtMs = receivedAtMs,
                reason = "JSON object does not match agent-dispatch-contracts.v2.2 envelope",
                strippedUnicode = strippedMeta,
            )
        }

        val rawBoldMoveHasInvisible = hasInvisibleUnicodeInRawField(rawText, "bold_move")
        return validateEnvelope(sourcePackage, receivedAtMs, element, strippedMeta, rawBoldMoveHasInvisible, onLegacyHit)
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

    private fun hasInvisibleUnicodeInRawField(rawText: String, fieldName: String): Boolean {
        val m = Regex(""""$fieldName"\s*:\s*"((?:\\.|[^"\\])*)"""").find(rawText) ?: return false
        val rawVal = m.groupValues[1]
        if (INVISIBLE_UNICODE_CODE_POINTS.keys.any { it in rawVal }) return true
        return Regex("""\\u(200[bBcCdD]|[fF][eE][fF][fF])""").containsMatchIn(rawVal)
    }

    private fun validateEnvelope(
        sourcePackage: String,
        receivedAtMs: Long,
        obj: JsonObject,
        strippedUnicode: StrippedUnicodeMetadata,
        rawBoldMoveHasInvisible: Boolean,
        onLegacyHit: (String) -> Unit,
    ): EnforcementResult {
        val violations = mutableListOf<ValidationViolation>()
        val legacyHits = mutableListOf<String>()

        // One-transition-cycle legacy normalizer: accept v2.1/legacy shapes, normalize to v2.2, log every hit.
        val normalizedMap = LinkedHashMap<String, JsonElement>(obj.size + 1)
        for ((k, v) in obj) {
            if (k == LEGACY_GANGSTER_STYLE_MOVE_KEY) {
                legacyHits += "field:gangster_style_move->bold_move"
                if ("bold_move" !in obj) {
                    normalizedMap["bold_move"] = v
                } else {
                    normalizedMap[k] = v
                }
            } else if (k == "schema_version" && v is JsonPrimitive && v.isString && v.content == LEGACY_SCHEMA_VERSION_V21) {
                legacyHits += "schema_version:v2.1->v2.2"
                normalizedMap[k] = JsonPrimitive(SCHEMA_VERSION)
            } else if (k == "key_entities" && v is JsonObject) {
                legacyHits += "type:key_entities:object->array"
                val entries = v.entries.mapNotNull { (ek, ev) ->
                    val ekClean = ek.trim()
                    val evClean = if (ev is JsonPrimitive && ev.isString) ev.content.trim() else ev.toString().trim()
                    if (ekClean.isEmpty()) null
                    else JsonPrimitive(if (evClean.isEmpty()) ekClean else "$ekClean:$evClean")
                }
                normalizedMap[k] = JsonArray(entries)

            } else {
                normalizedMap[k] = v
            }
        }
        val normObj = JsonObject(normalizedMap)

        // 1. additionalProperties: false on root
        for (unknownKey in (normObj.keys - ALLOWED_TOP_LEVEL_KEYS).sorted()) {
            violations += ValidationViolation(
                field = unknownKey,
                reason = "unknown top-level key (additionalProperties: false)",
            )
        }

        // 2. schema_version locked to v2.2 (fail closed as UNKNOWN_SCHEMA)
        val schemaVersion = validateSchemaVersion(normObj["schema_version"], violations)

        // 3. required top-level keys (excluding schema_version, already reported with UNKNOWN_SCHEMA)
        for (missingKey in (REQUIRED_TOP_LEVEL_KEYS - normObj.keys - "schema_version").sorted()) {
            violations += ValidationViolation(missingKey, "missing required field")
        }

        // 4. DAG metadata & hashes
        val loopStage = validateEnumString(normObj["loop_stage"], "loop_stage", VALID_LOOP_STAGES, violations)
        val dagNode = validateNonBlankString(normObj["dag_node"], "dag_node", violations)
        val commitSha = validateRegexString(
            normObj["commit_sha"],
            "commit_sha",
            commitShaRegex,
            "must be a full 40-character lowercase hex Git commit SHA",
            violations,
        )
        val parentTraceSha256 = validateRegexString(
            normObj["parent_trace_sha256"],
            "parent_trace_sha256",
            sha256Regex,
            "must be a full 64-character lowercase hex SHA-256 digest",
            violations,
        )
        val verdict = validateEnumString(normObj["verdict"], "verdict", VALID_VERDICTS, violations)
        val maxRetries = validateBoundedInt(normObj["max_retries"], "max_retries", MIN_MAX_RETRIES, MAX_MAX_RETRIES, violations)

        // 5. issued_tools and key_entities (both unique non-empty arrays of non-blank strings)
        val issuedTools = validateUniqueStringArray(normObj["issued_tools"], "issued_tools", violations)
        val keyEntities = validateUniqueStringArray(normObj["key_entities"], "key_entities", violations)

        // 6. agent_role (canonical seat enum)
        val agentRole = validateCanonicalSeat(normObj["agent_role"], "agent_role", violations)

        // 7. conditional PASS receipt fields & optional format checks when present
        val receiptId = if ("receipt_id" in normObj) {
            validateNonBlankString(normObj["receipt_id"], "receipt_id", violations)
        } else {
            null
        }
        val timestamp = if ("timestamp" in normObj) {
            validateRegexString(
                normObj["timestamp"],
                "timestamp",
                isoUtcTimestampRegex,
                "must be an ISO-8601 UTC timestamp ending in Z",
                violations,
            )
        } else {
            null
        }
        val auditorId = if ("auditor_id" in normObj) {
            validateCanonicalSeat(normObj["auditor_id"], "auditor_id", violations)
        } else {
            null
        }

        if (verdict == "PASS") {
            if ("receipt_id" !in normObj) {
                violations += ValidationViolation("receipt_id", "required when verdict is PASS")
            }
            if ("timestamp" !in normObj) {
                violations += ValidationViolation("timestamp", "required when verdict is PASS")
            }
            if ("auditor_id" !in normObj) {
                violations += ValidationViolation("auditor_id", "required when verdict is PASS")
            }
            if (auditorId != null && auditorId !in PASS_AUDITOR_SEATS) {
                violations += ValidationViolation(
                    field = "auditor_id",
                    reason = "$INVALID_PASS_AUDITOR_CODE: auditor_id must be S4_AUDITOR or HUMAN_AUTHORITY when verdict is PASS (got '$auditorId')",
                    code = INVALID_PASS_AUDITOR_CODE,
                )
            }
            if (auditorId != null && agentRole != null && auditorId == agentRole) {
                violations += ValidationViolation(
                    field = "auditor_id",
                    reason = "$SELF_CERTIFICATION_CODE: auditor_id must differ from agent_role ($agentRole) when verdict is PASS",
                    code = SELF_CERTIFICATION_CODE,
                )
            }
        }

        // 8. required text fields & minLength boundaries
        val travelingSummary = validateNonBlankString(normObj["traveling_summary"], "traveling_summary", violations)
        val winningStrategy = validateMinLengthString(
            normObj["winning_strategy"],
            "winning_strategy",
            MIN_WINNING_STRATEGY_LEN,
            violations,
        )
        val leadGainingMove = validateMinLengthString(
            normObj["lead_gaining_move"],
            "lead_gaining_move",
            MIN_LEAD_GAINING_MOVE_LEN,
            violations,
        )
        val boldMove = if ("bold_move" in normObj) {
            validateBoldMove(normObj["bold_move"], rawBoldMoveHasInvisible, violations)
        } else {
            null
        }

        // 9. winning_messages: non-empty map of canonical seat IDs -> non-blank strings
        val winningMessages = validateWinningMessages(normObj["winning_messages"], violations)

        if (violations.isNotEmpty()) {
            return EnforcementResult.Invalid(
                sourcePackage = sourcePackage,
                receivedAtMs = receivedAtMs,
                violations = violations,
                strippedUnicode = strippedUnicode,
            )
        }

        val dagMetadata = DagMetadata(
            schemaVersion = schemaVersion!!,
            loopStage = loopStage!!,
            dagNode = dagNode!!,
            commitSha = commitSha!!,
            parentTraceSha256 = parentTraceSha256!!,
            verdict = verdict!!,
            maxRetries = maxRetries!!,
            receiptId = receiptId,
            timestamp = timestamp,
            auditorId = auditorId,
        )

        val payload = StructuredDispatchPayload(
            schemaVersion = schemaVersion,
            loopStage = loopStage,
            dagNode = dagNode,
            commitSha = commitSha,
            parentTraceSha256 = parentTraceSha256,
            verdict = verdict,
            maxRetries = maxRetries,
            receiptId = receiptId,
            timestamp = timestamp,
            auditorId = auditorId,
            issuedTools = issuedTools!!,
            agentRole = agentRole!!,
            travelingSummary = travelingSummary!!,
            winningStrategy = winningStrategy!!,
            leadGainingMove = leadGainingMove!!,
            boldMove = boldMove,
            keyEntities = keyEntities!!,
            winningMessages = winningMessages!!,
            dagMetadata = dagMetadata,
            strippedUnicode = strippedUnicode,
        )

        val packets = winningMessages.entries.map { (seatId, message) ->
            AgentHandoffPacket(
                targetAgent = seatId,
                agentRole = payload.agentRole,
                commitSha = payload.commitSha,
                parentTraceSha256 = payload.parentTraceSha256,
                issuedTools = payload.issuedTools,
                travelingSummary = payload.travelingSummary,
                winningStrategy = payload.winningStrategy,
                keyEntities = payload.keyEntities,
                winningMessage = message,
                sourcePackage = sourcePackage,
                receivedAtMs = receivedAtMs,
                dagMetadata = dagMetadata,
                strippedUnicode = strippedUnicode,
            )
        }

        legacyHits.forEach(onLegacyHit)
        return EnforcementResult.Valid(
            sourcePackage = sourcePackage,
            receivedAtMs = receivedAtMs,
            payload = payload,
            packets = packets,
            strippedUnicode = strippedUnicode,
            legacyHits = legacyHits.toList(),
        )
    }

    private fun validateSchemaVersion(
        element: JsonElement?,
        violations: MutableList<ValidationViolation>,
    ): String? {
        if (element == null) {
            violations += ValidationViolation(
                field = "schema_version",
                reason = "$UNKNOWN_SCHEMA_CODE: missing required schema_version (expected '$SCHEMA_VERSION')",
                code = UNKNOWN_SCHEMA_CODE,
            )
            return null
        }
        if (element !is JsonPrimitive || !element.isString) {
            violations += ValidationViolation(
                field = "schema_version",
                reason = "$UNKNOWN_SCHEMA_CODE: must be string '$SCHEMA_VERSION'",
                code = UNKNOWN_SCHEMA_CODE,
            )
            return null
        }
        val value = element.content.trim()
        if (value != SCHEMA_VERSION) {
            violations += ValidationViolation(
                field = "schema_version",
                reason = "$UNKNOWN_SCHEMA_CODE: unsupported schema_version '$value' (expected '$SCHEMA_VERSION')",
                code = UNKNOWN_SCHEMA_CODE,
            )
            return null
        }
        return value
    }

    private fun validateUniqueStringArray(
        element: JsonElement?,
        field: String,
        violations: MutableList<ValidationViolation>,
    ): List<String>? {
        if (element == null) return null
        if (element !is JsonArray) {
            violations += ValidationViolation(field, "must be a JSON array of non-blank strings")
            return null
        }
        if (element.isEmpty()) {
            violations += ValidationViolation(field, "must contain at least 1 item")
            return null
        }
        val result = ArrayList<String>(element.size)
        val seen = HashSet<String>(element.size)
        for ((index, item) in element.withIndex()) {
            val itemField = "$field[$index]"
            if (item !is JsonPrimitive || !item.isString) {
                violations += ValidationViolation(itemField, "must be a string")
                continue
            }
            val value = item.content.trim()
            if (value.isEmpty()) {
                violations += ValidationViolation(itemField, "must not be empty or whitespace-only")
                continue
            }
            if (!seen.add(value)) {
                violations += ValidationViolation(itemField, "duplicate entry: '$value'")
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

    private fun validateBoldMove(
        element: JsonElement?,
        rawHasInvisible: Boolean,
        violations: MutableList<ValidationViolation>,
    ): String? {
        if (element == null) return null
        if (element !is JsonPrimitive || !element.isString) {
            violations += ValidationViolation(
                field = "bold_move",
                reason = "$INVALID_BOLD_MOVE_CODE: must be a string",
                code = INVALID_BOLD_MOVE_CODE,
            )
            return null
        }
        val raw = element.content
        if (rawHasInvisible || INVISIBLE_UNICODE_CODE_POINTS.keys.any { it in raw }) {
            violations += ValidationViolation(
                field = "bold_move",
                reason = "$INVALID_BOLD_MOVE_CODE: bold_move must contain zero invisible Unicode",
                code = INVALID_BOLD_MOVE_CODE,
            )
            return null
        }
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) {
            violations += ValidationViolation(
                field = "bold_move",
                reason = "$INVALID_BOLD_MOVE_CODE: must not be empty or whitespace-only",
                code = INVALID_BOLD_MOVE_CODE,
            )
            return null
        }
        if (raw.length < MIN_BOLD_MOVE_LEN || raw.length > MAX_BOLD_MOVE_LEN) {
            violations += ValidationViolation(
                field = "bold_move",
                reason = "$INVALID_BOLD_MOVE_CODE: length must be $MIN_BOLD_MOVE_LEN..$MAX_BOLD_MOVE_LEN (got ${raw.length})",
                code = INVALID_BOLD_MOVE_CODE,
            )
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

    private fun validateEnumString(
        element: JsonElement?,
        field: String,
        allowed: Set<String>,
        violations: MutableList<ValidationViolation>,
    ): String? {
        val value = validateNonBlankString(element, field, violations) ?: return null
        if (value !in allowed) {
            violations += ValidationViolation(
                field,
                "must be one of ${allowed.joinToString(", ")} (got '$value')",
            )
            return null
        }
        return value
    }

    private fun validateCanonicalSeat(
        element: JsonElement?,
        field: String,
        violations: MutableList<ValidationViolation>,
    ): String? {
        val value = validateNonBlankString(element, field, violations) ?: return null
        if (value !in CANONICAL_SEAT_SET) {
            violations += ValidationViolation(
                field = field,
                reason = "$UNKNOWN_SEAT_CODE: must be a canonical seat ID (${CANONICAL_SEATS.joinToString(", ")}); got '$value'",
                code = UNKNOWN_SEAT_CODE,
            )
            return null
        }
        return value
    }

    private fun validateRegexString(
        element: JsonElement?,
        field: String,
        regex: Regex,
        requirement: String,
        violations: MutableList<ValidationViolation>,
    ): String? {
        val value = validateNonBlankString(element, field, violations) ?: return null
        if (!regex.matches(value)) {
            violations += ValidationViolation(field, "$requirement (got '$value')")
            return null
        }
        return value
    }

    private fun validateBoundedInt(
        element: JsonElement?,
        field: String,
        min: Int,
        max: Int,
        violations: MutableList<ValidationViolation>,
    ): Int? {
        if (element == null) return null
        if (
            element !is JsonPrimitive ||
            element.isString ||
            element.content.contains('.') ||
            element.content.contains('e', ignoreCase = true)
        ) {
            violations += ValidationViolation(field, "must be an integer between $min and $max")
            return null
        }
        val value = element.intOrNull
        if (value == null || value !in min..max) {
            violations += ValidationViolation(field, "must be an integer between $min and $max")
            return null
        }
        return value
    }

    private fun validateWinningMessages(
        element: JsonElement?,
        violations: MutableList<ValidationViolation>,
    ): Map<String, String>? {
        if (element == null) return null
        if (element !is JsonObject) {
            violations += ValidationViolation(
                "winning_messages",
                "must be a JSON object keyed by canonical seat IDs",
            )
            return null
        }
        if (element.isEmpty()) {
            violations += ValidationViolation(
                "winning_messages",
                "must contain at least 1 canonical seat message (minProperties: 1)",
            )
            return null
        }
        val result = LinkedHashMap<String, String>(element.size)
        var ok = true
        for ((seatKey, value) in element.entries) {
            val field = "winning_messages.$seatKey"
            if (seatKey !in CANONICAL_SEAT_SET) {
                violations += ValidationViolation(
                    field = field,
                    reason = "$UNKNOWN_SEAT_CODE: non-canonical seat key '$seatKey' inside winning_messages (additionalProperties: false)",
                    code = UNKNOWN_SEAT_CODE,
                )
                ok = false
                continue
            }
            val msg = validateNonBlankString(value, field, violations)
            if (msg == null) {
                ok = false
                continue
            }
            result[seatKey] = msg
        }
        return if (ok && result.isNotEmpty()) result else null
    }
}
