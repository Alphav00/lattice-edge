package dev.lattice.edge.memory

import dev.lattice.edge.gate.ZeroPlaceholderGate
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.encodeToJsonElement
import kotlinx.serialization.json.intOrNull
import java.time.OffsetDateTime
import java.time.format.DateTimeParseException

object MemoryValidationGate {
    private val RECORD_ID_PATTERN = Regex("^mem_[a-zA-Z0-9_-]{8,64}$")
    private val NAMESPACE_PATTERN = Regex("^[a-z0-9][a-z0-9._:/-]{0,127}$")
    private val SHA256_PATTERN = Regex("^[a-f0-9]{64}$")
    private val HTML_ENTITY_PATTERN = Regex("&(amp|lt|gt|quot|apos|nbsp);|&#[0-9]{1,7};|&#x[0-9a-fA-F]{1,6};")
    private val DUMMY_DOMAIN_PATTERN = Regex("""\b([a-z0-9-]+\.)?example\.(com|org|net)\b|\bdummy\.local\b""", RegexOption.IGNORE_CASE)
    private val BRACKETED_TEMPLATE_TOKEN_PATTERN = Regex("""\[(recipient|name|date|topic|details|email|phone|address|company|title|subject|time|location)\]""", RegexOption.IGNORE_CASE)

    private val ROOT_REQUIRED = setOf(
        "record_id", "namespace", "key", "value", "version",
        "active", "provenance", "verification", "created_at", "updated_at",
    )
    private val ROOT_ALLOWED = ROOT_REQUIRED + setOf("tags", "ttl_seconds")
    private val PROVENANCE_KEYS = setOf("source_type", "source_ref", "actor_role", "state_hash")
    private val VERIFICATION_KEYS = setOf("status", "artifact_ref", "sha256", "verified_at")
    private val VALID_SOURCE_TYPES = setOf("explicit_user_input", "verified_tool_readback", "derived_deterministic")
    private val VALID_VERIFICATION_STATUSES = setOf("VERIFIED", "UNVERIFIED", "FAILED")

    /**
     * Deepest allowed nesting of arrays and objects inside a record's `value` (a scalar is depth 0,
     * `{"a": 1}` is depth 1). The canonicalizer and the G2 scan walk values recursively, so this
     * bound keeps them far from a StackOverflowError, which `catch (e: Exception)` would not catch.
     */
    const val MAX_VALUE_DEPTH = 32

    /** True when [element] nests arrays or objects deeper than [limit]. Iterative, so any input is safe. */
    fun valueDepthExceeds(element: JsonElement, limit: Int): Boolean {
        val stack = ArrayDeque<Pair<JsonElement, Int>>()
        stack.addLast(element to 0)
        while (stack.isNotEmpty()) {
            val (el, parentDepth) = stack.removeLast()
            when (el) {
                is JsonObject -> {
                    val depth = parentDepth + 1
                    if (depth > limit) return true
                    for (child in el.values) stack.addLast(child to depth)
                }
                is JsonArray -> {
                    val depth = parentDepth + 1
                    if (depth > limit) return true
                    for (child in el) stack.addLast(child to depth)
                }
                is JsonPrimitive, JsonNull -> Unit
            }
        }
        return false
    }

    /** Fails with ERR_SCHEMA_INVALID when a caller-supplied value is nested deeper than [MAX_VALUE_DEPTH]. */
    fun checkValueLimits(value: JsonElement, stage: String, recordId: String? = null): MemoryFailure? =
        if (valueDepthExceeds(value, MAX_VALUE_DEPTH)) {
            MemoryFailure(MemoryErrorCode.ERR_SCHEMA_INVALID, stage, "'value' nesting depth exceeds $MAX_VALUE_DEPTH", recordId = recordId)
        } else {
            null
        }

    /** G1: Validate raw JSON object against Draft 2020-12 lattice-edge-memory-store.v1.schema.json. */
    fun validateJsonSchemaG1(rawJson: String): MemoryResult<MemoryRecord> {
        val el = try {
            MemoryCanonicalizer.strictJson.parseToJsonElement(rawJson)
        } catch (e: Exception) {
            return MemoryResult.Failure(
                MemoryFailure(MemoryErrorCode.ERR_SCHEMA_INVALID, "G1", "Malformed JSON: ${e.message}"),
            )
        }
        val obj = el as? JsonObject ?: return MemoryResult.Failure(
            MemoryFailure(MemoryErrorCode.ERR_SCHEMA_INVALID, "G1", "Root must be a JSON object"),
        )
        return validateJsonObjectG1(obj)
    }

    /** G1: Validate a MemoryRecord against Draft 2020-12 schema constraints. */
    fun validateRecordSchemaG1(record: MemoryRecord): MemoryResult<MemoryRecord> {
        val obj = MemoryCanonicalizer.strictJson.encodeToJsonElement(MemoryRecord.serializer(), record) as JsonObject
        return validateJsonObjectG1(obj)
    }

    fun validateJsonObjectG1(obj: JsonObject): MemoryResult<MemoryRecord> {
        val extraRoot = obj.keys - ROOT_ALLOWED
        if (extraRoot.isNotEmpty()) {
            return MemoryResult.Failure(
                MemoryFailure(MemoryErrorCode.ERR_SCHEMA_INVALID, "G1", "Unexpected root properties: $extraRoot"),
            )
        }
        val missingRoot = ROOT_REQUIRED - obj.keys
        if (missingRoot.isNotEmpty()) {
            return MemoryResult.Failure(
                MemoryFailure(MemoryErrorCode.ERR_SCHEMA_INVALID, "G1", "Missing required properties: $missingRoot"),
            )
        }

        val recordId = (obj["record_id"] as? JsonPrimitive)?.takeIf { it.isString }?.content
            ?: return failG1("'record_id' must be a string")
        if (!RECORD_ID_PATTERN.matches(recordId)) {
            return failG1("'record_id' fails pattern ^mem_[a-zA-Z0-9_-]{8,64}$", recordId)
        }

        val namespace = (obj["namespace"] as? JsonPrimitive)?.takeIf { it.isString }?.content
            ?: return failG1("'namespace' must be a string", recordId)
        if (namespace.isEmpty() || namespace.length > 128 || !NAMESPACE_PATTERN.matches(namespace)) {
            return failG1("'namespace' invalid: $namespace", recordId)
        }

        val key = (obj["key"] as? JsonPrimitive)?.takeIf { it.isString }?.content
            ?: return failG1("'key' must be a string", recordId)
        if (key.isEmpty() || key.length > 256) {
            return failG1("'key' length must be in 1..256", recordId)
        }

        val valueEl = obj["value"]
        if (valueEl == null || valueEl is JsonNull) {
            return failG1("'value' must be object, array, string, number, or boolean (not null)", recordId)
        }
        if (valueDepthExceeds(valueEl, MAX_VALUE_DEPTH)) {
            return failG1("'value' nesting depth exceeds $MAX_VALUE_DEPTH", recordId)
        }

        val versionPrim = obj["version"] as? JsonPrimitive
        val version = if (versionPrim != null && !versionPrim.isString) versionPrim.intOrNull else null
        if (version == null || version < 1) {
            return failG1("'version' must be an integer >= 1", recordId)
        }

        val activePrim = obj["active"] as? JsonPrimitive
        val active = if (activePrim != null && !activePrim.isString) activePrim.booleanOrNull else null
        if (active == null) {
            return failG1("'active' must be a boolean", recordId)
        }

        val tagsEl = obj["tags"]
        if (tagsEl != null && tagsEl !is JsonNull) {
            val arr = tagsEl as? JsonArray ?: return failG1("'tags' must be an array", recordId)
            val seen = HashSet<String>(arr.size)
            for (item in arr) {
                val p = item as? JsonPrimitive
                if (p == null || !p.isString) return failG1("'tags' items must be strings", recordId)
                if (p.content.isEmpty() || p.content.length > 64) {
                    return failG1("tag length must be in 1..64", recordId)
                }
                if (!seen.add(p.content)) {
                    return failG1("duplicate tag '${p.content}'", recordId)
                }
            }
        }

        val ttlEl = obj["ttl_seconds"]
        if (ttlEl != null && ttlEl !is JsonNull) {
            val ttlPrim = ttlEl as? JsonPrimitive
            val ttl = if (ttlPrim != null && !ttlPrim.isString) ttlPrim.intOrNull else null
            if (ttl == null || ttl < 60 || ttl > 31536000) {
                return failG1("'ttl_seconds' must be null or integer in 60..31536000", recordId)
            }
        }

        val provObj = obj["provenance"] as? JsonObject ?: return failG1("'provenance' must be an object", recordId)
        if (provObj.keys != PROVENANCE_KEYS) {
            return failG1("'provenance' keys mismatch", recordId)
        }
        val sourceType = (provObj["source_type"] as? JsonPrimitive)?.takeIf { it.isString }?.content
            ?: return failG1("'provenance.source_type' must be string", recordId)
        if (sourceType !in VALID_SOURCE_TYPES) return failG1("invalid 'provenance.source_type': $sourceType", recordId)
        val sourceRef = (provObj["source_ref"] as? JsonPrimitive)?.takeIf { it.isString }?.content
            ?: return failG1("'provenance.source_ref' must be string", recordId)
        if (sourceRef.isEmpty() || sourceRef.length > 512) return failG1("'provenance.source_ref' length must be 1..512", recordId)
        val actorRole = (provObj["actor_role"] as? JsonPrimitive)?.takeIf { it.isString }?.content
            ?: return failG1("'provenance.actor_role' must be string", recordId)
        if (actorRole.isEmpty() || actorRole.length > 128) return failG1("'provenance.actor_role' length must be 1..128", recordId)
        val stateHash = (provObj["state_hash"] as? JsonPrimitive)?.takeIf { it.isString }?.content
            ?: return failG1("'provenance.state_hash' must be string", recordId)
        if (!SHA256_PATTERN.matches(stateHash)) return failG1("'provenance.state_hash' must be 64-char hex", recordId)

        val verObj = obj["verification"] as? JsonObject ?: return failG1("'verification' must be an object", recordId)
        if (verObj.keys != VERIFICATION_KEYS) {
            return failG1("'verification' keys mismatch", recordId)
        }
        val verStatus = (verObj["status"] as? JsonPrimitive)?.takeIf { it.isString }?.content
            ?: return failG1("'verification.status' must be string", recordId)
        if (verStatus !in VALID_VERIFICATION_STATUSES) return failG1("invalid 'verification.status': $verStatus", recordId)
        val artifactRef = (verObj["artifact_ref"] as? JsonPrimitive)?.takeIf { it.isString }?.content
            ?: return failG1("'verification.artifact_ref' must be string", recordId)
        if (artifactRef.isEmpty() || artifactRef.length > 512) return failG1("'verification.artifact_ref' length must be 1..512", recordId)
        val verSha = (verObj["sha256"] as? JsonPrimitive)?.takeIf { it.isString }?.content
            ?: return failG1("'verification.sha256' must be string", recordId)
        if (!SHA256_PATTERN.matches(verSha)) return failG1("'verification.sha256' must be 64-char hex", recordId)
        val verifiedAt = (verObj["verified_at"] as? JsonPrimitive)?.takeIf { it.isString }?.content
            ?: return failG1("'verification.verified_at' must be string", recordId)
        if (!isValidRfc3339(verifiedAt)) return failG1("'verification.verified_at' is not valid RFC3339", recordId)

        val createdAt = (obj["created_at"] as? JsonPrimitive)?.takeIf { it.isString }?.content
            ?: return failG1("'created_at' must be string", recordId)
        if (!isValidRfc3339(createdAt)) return failG1("'created_at' is not valid RFC3339", recordId)

        val updatedAt = (obj["updated_at"] as? JsonPrimitive)?.takeIf { it.isString }?.content
            ?: return failG1("'updated_at' must be string", recordId)
        if (!isValidRfc3339(updatedAt)) return failG1("'updated_at' is not valid RFC3339", recordId)

        val decoded = try {
            MemoryCanonicalizer.strictJson.decodeFromJsonElement(MemoryRecord.serializer(), obj)
        } catch (e: Exception) {
            return failG1("Schema decode failed: ${e.message}", recordId)
        }
        return MemoryResult.Success(MemoryCanonicalizer.canonicalizeRecord(decoded))
    }

    /** G2: ZP-01..06 Zero-Placeholder, BOM, HTML entity, and dummy-domain scan. */
    fun validateZeroPlaceholderG2(record: MemoryRecord): MemoryResult<MemoryRecord> {
        scanStringG2(record.namespace, "${record.recordId}.namespace", record.recordId)?.let { return MemoryResult.Failure(it) }
        scanStringG2(record.key, "${record.recordId}.key", record.recordId)?.let { return MemoryResult.Failure(it) }
        scanStringG2(record.provenance.sourceRef, "${record.recordId}.provenance.source_ref", record.recordId)?.let { return MemoryResult.Failure(it) }
        scanStringG2(record.provenance.actorRole, "${record.recordId}.provenance.actor_role", record.recordId)?.let { return MemoryResult.Failure(it) }
        scanStringG2(record.verification.artifactRef, "${record.recordId}.verification.artifact_ref", record.recordId)?.let { return MemoryResult.Failure(it) }
        record.tags.forEachIndexed { idx, tag ->
            scanStringG2(tag, "${record.recordId}.tags[$idx]", record.recordId)?.let { return MemoryResult.Failure(it) }
        }
        scanElementG2(record.value, "${record.recordId}.value", record.recordId)?.let { return MemoryResult.Failure(it) }
        return MemoryResult.Success(record)
    }

    private fun scanElementG2(el: JsonElement, path: String, recordId: String): MemoryFailure? = when (el) {
        is JsonObject -> {
            for ((k, v) in el) {
                scanStringG2(k, "$path.$k", recordId)?.let { return it }
                scanElementG2(v, "$path.$k", recordId)?.let { return it }
            }
            null
        }
        is JsonArray -> {
            el.forEachIndexed { i, item ->
                scanElementG2(item, "$path[$i]", recordId)?.let { return it }
            }
            null
        }
        is JsonPrimitive -> if (el.isString) scanStringG2(el.content, path, recordId) else null
        JsonNull -> null
    }

    private fun scanStringG2(text: String, targetId: String, recordId: String): MemoryFailure? {
        if ('\uFEFF' in text) {
            return MemoryFailure(MemoryErrorCode.ERR_ZERO_PLACEHOLDER_VIOLATION, "G2", "UTF-8 BOM detected in $targetId", recordId = recordId)
        }
        HTML_ENTITY_PATTERN.find(text)?.let {
            return MemoryFailure(MemoryErrorCode.ERR_ZERO_PLACEHOLDER_VIOLATION, "G2", "HTML entity '${it.value}' detected in $targetId", recordId = recordId)
        }
        DUMMY_DOMAIN_PATTERN.find(text)?.let {
            return MemoryFailure(MemoryErrorCode.ERR_ZERO_PLACEHOLDER_VIOLATION, "G2", "Dummy domain '${it.value}' detected in $targetId", recordId = recordId)
        }
        BRACKETED_TEMPLATE_TOKEN_PATTERN.find(text)?.let {
            return MemoryFailure(MemoryErrorCode.ERR_ZERO_PLACEHOLDER_VIOLATION, "G2", "Unfilled template token '${it.value}' detected in $targetId", recordId = recordId)
        }
        ZeroPlaceholderGate.scanText(text, targetId)?.let { failure ->
            return MemoryFailure(
                MemoryErrorCode.ERR_ZERO_PLACEHOLDER_VIOLATION,
                "G2",
                "${failure.code}: ${failure.message}",
                recordId = recordId,
            )
        }
        return null
    }

    /** G3: State oscillation check against immediately preceding failed attempt. */
    fun computeAttemptFingerprint(
        recordId: String,
        canonicalValue: JsonElement,
        status: MemoryVerificationStatus,
    ): String {
        val canonicalValStr = MemoryCanonicalizer.canonicalJsonString(canonicalValue)
        return MemoryCanonicalizer.sha256Hex("$recordId||$canonicalValStr||${status.name}")
    }

    fun validateOscillationG3(
        recordId: String,
        canonicalValue: JsonElement,
        status: MemoryVerificationStatus,
        previousFailedFingerprint: String?,
    ): MemoryResult<String> {
        val fp = computeAttemptFingerprint(recordId, canonicalValue, status)
        if (previousFailedFingerprint != null && previousFailedFingerprint == fp) {
            return MemoryResult.Failure(
                MemoryFailure(
                    MemoryErrorCode.ERR_STATE_OSCILLATION,
                    "G3",
                    "Identical failed state transition repeated for $recordId",
                    recordId = recordId,
                ),
            )
        }
        return MemoryResult.Success(fp)
    }

    /** Manual Edit Protected Field Guard: rejects mutations to system-computed fields. */
    fun validateManualEditProtectedFields(
        existing: MemoryRecord,
        editedCandidate: JsonObject,
    ): MemoryResult<Unit> {
        fun stringOf(obj: JsonObject, key: String): String? =
            (obj[key] as? JsonPrimitive)?.takeIf { it.isString }?.content

        stringOf(editedCandidate, "record_id")?.let {
            if (it != existing.recordId) return protectedFail("record_id", existing.recordId)
        }
        (editedCandidate["version"] as? JsonPrimitive)?.takeIf { !it.isString }?.intOrNull?.let {
            if (it != existing.version) return protectedFail("version", existing.recordId)
        }
        (editedCandidate["active"] as? JsonPrimitive)?.takeIf { !it.isString }?.booleanOrNull?.let {
            if (it != existing.active) return protectedFail("active", existing.recordId)
        }
        stringOf(editedCandidate, "created_at")?.let {
            if (it != existing.createdAt) return protectedFail("created_at", existing.recordId)
        }
        stringOf(editedCandidate, "updated_at")?.let {
            if (it != existing.updatedAt) return protectedFail("updated_at", existing.recordId)
        }
        (editedCandidate["provenance"] as? JsonObject)?.let { prov ->
            stringOf(prov, "state_hash")?.let {
                if (it != existing.provenance.stateHash) return protectedFail("provenance.state_hash", existing.recordId)
            }
        }
        (editedCandidate["verification"] as? JsonObject)?.let { ver ->
            stringOf(ver, "status")?.let {
                if (it != existing.verification.status.name) return protectedFail("verification.status", existing.recordId)
            }
            stringOf(ver, "artifact_ref")?.let {
                if (it != existing.verification.artifactRef) return protectedFail("verification.artifact_ref", existing.recordId)
            }
            stringOf(ver, "sha256")?.let {
                if (it != existing.verification.sha256) return protectedFail("verification.sha256", existing.recordId)
            }
            stringOf(ver, "verified_at")?.let {
                if (it != existing.verification.verifiedAt) return protectedFail("verification.verified_at", existing.recordId)
            }
        }
        return MemoryResult.Success(Unit)
    }

    /**
     * G4: Read-back digest and verification evidence check.
     *
     * On local writes the repository issues the receipt itself (status VERIFIED, artifact_ref pointing
     * at the staging row, sha256 of the staged candidate) before this runs. So G4 proves only that the
     * staging row reads back byte-identical to what was staged; it is not evidence from a second party.
     */
    fun validateReadBackG4(
        stagedBytes: ByteArray?,
        expectedCandidateSha256: String,
        verification: MemoryVerificationReceipt,
        recordId: String,
    ): MemoryResult<Unit> {
        if (stagedBytes == null) {
            return MemoryResult.Failure(
                MemoryFailure(MemoryErrorCode.ERR_READBACK_UNVERIFIED, "G4", "Staging read-back returned null for $recordId", recordId = recordId),
            )
        }
        val readBackSha = MemoryCanonicalizer.sha256Hex(stagedBytes)
        if (readBackSha != expectedCandidateSha256) {
            return MemoryResult.Failure(
                MemoryFailure(
                    MemoryErrorCode.ERR_READBACK_UNVERIFIED,
                    "G4",
                    "Read-back digest mismatch for $recordId: expected $expectedCandidateSha256, got $readBackSha",
                    recordId = recordId,
                ),
            )
        }
        if (verification.status != MemoryVerificationStatus.VERIFIED) {
            return MemoryResult.Failure(
                MemoryFailure(
                    MemoryErrorCode.ERR_MISSING_VERIFICATION_EVIDENCE,
                    "G4",
                    "Verification status must be VERIFIED, got ${verification.status}",
                    recordId = recordId,
                ),
            )
        }
        if (verification.artifactRef.isBlank() || verification.verifiedAt.isBlank()) {
            return MemoryResult.Failure(
                MemoryFailure(
                    MemoryErrorCode.ERR_MISSING_VERIFICATION_EVIDENCE,
                    "G4",
                    "Missing verification artifact_ref or verified_at for $recordId",
                    recordId = recordId,
                ),
            )
        }
        return MemoryResult.Success(Unit)
    }

    private fun failG1(message: String, recordId: String? = null): MemoryResult<MemoryRecord> =
        MemoryResult.Failure(MemoryFailure(MemoryErrorCode.ERR_SCHEMA_INVALID, "G1", message, recordId = recordId))

    private fun protectedFail(field: String, recordId: String): MemoryResult<Unit> =
        MemoryResult.Failure(
            MemoryFailure(
                MemoryErrorCode.ERR_PROTECTED_FIELD_MUTATION,
                "MANUAL_EDIT",
                "Cannot mutate protected field '$field' in manual edit mode",
                recordId = recordId,
            ),
        )

    private fun isValidRfc3339(value: String): Boolean = try {
        OffsetDateTime.parse(value)
        true
    } catch (_: DateTimeParseException) {
        false
    }
}
