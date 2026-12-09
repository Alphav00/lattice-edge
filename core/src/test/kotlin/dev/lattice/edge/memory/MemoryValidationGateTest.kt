package dev.lattice.edge.memory

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.encodeToJsonElement
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.charset.StandardCharsets

class MemoryValidationGateTest {

    private fun sampleRecord(
        recordId: String = "mem_0123456789abcdef",
        namespace: String = "user.preferences",
        key: String = "theme_mode",
        version: Int = 1,
        active: Boolean = true,
    ): MemoryRecord {
        val value = buildJsonObject {
            put("zebra", JsonPrimitive(1))
            put("alpha", JsonPrimitive("dark"))
        }
        val stateHash = MemoryCanonicalizer.computeRecordStateHash(
            namespace = namespace,
            key = key,
            canonicalValue = value,
            version = version,
            active = active,
            tags = listOf("ui", "pref"),
            ttlSeconds = 3600,
        )
        return MemoryRecord(
            recordId = recordId,
            namespace = namespace,
            key = key,
            value = value,
            version = version,
            active = active,
            tags = listOf("ui", "pref"),
            ttlSeconds = 3600,
            provenance = MemoryProvenance(
                sourceType = MemorySourceType.EXPLICIT_USER_INPUT,
                sourceRef = "settings_panel",
                actorRole = "user",
                stateHash = stateHash,
            ),
            verification = MemoryVerificationReceipt(
                status = MemoryVerificationStatus.VERIFIED,
                artifactRef = "sqlite://lattice-edge.db/memory_staging_buffer/stg_0123456789abcdef",
                sha256 = stateHash,
                verifiedAt = "2026-12-08T21:00:00Z",
            ),
            createdAt = "2026-12-08T21:00:00Z",
            updatedAt = "2026-12-08T21:00:00Z",
        )
    }

    @Test
    fun g1_valid_record_passes() {
        val rec = sampleRecord()
        val res = MemoryValidationGate.validateRecordSchemaG1(rec)
        assertTrue(res is MemoryResult.Success)
    }

    @Test
    fun g1_rejects_invalid_record_id_and_additional_properties() {
        val badId = sampleRecord(recordId = "bad_123")
        val res1 = MemoryValidationGate.validateRecordSchemaG1(badId)
        assertTrue(res1 is MemoryResult.Failure)
        assertEquals(MemoryErrorCode.ERR_SCHEMA_INVALID, (res1 as MemoryResult.Failure).failure.code)

        val validObj = MemoryCanonicalizer.strictJson.encodeToJsonElement(MemoryRecord.serializer(), sampleRecord()) as JsonObject
        val withExtra = JsonObject(validObj + ("extra_field" to JsonPrimitive("nope")))
        val res2 = MemoryValidationGate.validateJsonObjectG1(withExtra)
        assertTrue(res2 is MemoryResult.Failure)
        assertEquals(MemoryErrorCode.ERR_SCHEMA_INVALID, (res2 as MemoryResult.Failure).failure.code)
    }

    @Test
    fun g1_rejects_null_value_and_out_of_range_ttl() {
        val validObj = MemoryCanonicalizer.strictJson.encodeToJsonElement(MemoryRecord.serializer(), sampleRecord()) as JsonObject
        val nullValue = JsonObject(validObj + ("value" to JsonNull))
        val res1 = MemoryValidationGate.validateJsonObjectG1(nullValue)
        assertTrue(res1 is MemoryResult.Failure)
        assertEquals(MemoryErrorCode.ERR_SCHEMA_INVALID, (res1 as MemoryResult.Failure).failure.code)

        val badTtl = JsonObject(validObj + ("ttl_seconds" to JsonPrimitive(30)))
        val res2 = MemoryValidationGate.validateJsonObjectG1(badTtl)
        assertTrue(res2 is MemoryResult.Failure)
        assertEquals(MemoryErrorCode.ERR_SCHEMA_INVALID, (res2 as MemoryResult.Failure).failure.code)
    }

    @Test
    fun g2_rejects_placeholders_bom_html_entities_and_dummy_domains() {
        val base = sampleRecord()
        val cases = listOf(
            base.copy(value = JsonPrimitive("finish TODO later")),
            base.copy(value = JsonPrimitive("{{unresolved_var}}")),
            base.copy(value = JsonPrimitive("A &amp; B")),
            base.copy(value = JsonPrimitive("\uFEFFbom_start")),
            base.copy(value = JsonPrimitive("https://api.example.com/v1")),
        )
        for (c in cases) {
            val res = MemoryValidationGate.validateZeroPlaceholderG2(c)
            assertTrue("Expected failure for ${c.value}", res is MemoryResult.Failure)
            assertEquals(MemoryErrorCode.ERR_ZERO_PLACEHOLDER_VIOLATION, (res as MemoryResult.Failure).failure.code)
        }
    }

    @Test
    fun g3_detects_state_oscillation() {
        val rec = sampleRecord()
        val fp = MemoryValidationGate.computeAttemptFingerprint(rec.recordId, rec.value, rec.verification.status)
        val res = MemoryValidationGate.validateOscillationG3(rec.recordId, rec.value, rec.verification.status, fp)
        assertTrue(res is MemoryResult.Failure)
        assertEquals(MemoryErrorCode.ERR_STATE_OSCILLATION, (res as MemoryResult.Failure).failure.code)
    }

    @Test
    fun g4_verifies_readback_digest_and_evidence() {
        val rec = sampleRecord()
        val bytes = "canonical-staged-payload".toByteArray(StandardCharsets.UTF_8)
        val sha = MemoryCanonicalizer.sha256Hex(bytes)

        val pass = MemoryValidationGate.validateReadBackG4(bytes, sha, rec.verification.copy(sha256 = sha), rec.recordId)
        assertTrue(pass is MemoryResult.Success)

        val mismatch = MemoryValidationGate.validateReadBackG4("tampered".toByteArray(StandardCharsets.UTF_8), sha, rec.verification, rec.recordId)
        assertTrue(mismatch is MemoryResult.Failure)
        assertEquals(MemoryErrorCode.ERR_READBACK_UNVERIFIED, (mismatch as MemoryResult.Failure).failure.code)

        val unverified = MemoryValidationGate.validateReadBackG4(
            bytes,
            sha,
            rec.verification.copy(status = MemoryVerificationStatus.UNVERIFIED),
            rec.recordId,
        )
        assertTrue(unverified is MemoryResult.Failure)
        assertEquals(MemoryErrorCode.ERR_MISSING_VERIFICATION_EVIDENCE, (unverified as MemoryResult.Failure).failure.code)
    }

    @Test
    fun manual_edit_blocks_protected_field_mutation() {
        val existing = sampleRecord()
        val obj = MemoryCanonicalizer.strictJson.encodeToJsonElement(MemoryRecord.serializer(), existing) as JsonObject
        val mutatedVersion = JsonObject(obj + ("version" to JsonPrimitive(99)))
        val res = MemoryValidationGate.validateManualEditProtectedFields(existing, mutatedVersion)
        assertTrue(res is MemoryResult.Failure)
        assertEquals(MemoryErrorCode.ERR_PROTECTED_FIELD_MUTATION, (res as MemoryResult.Failure).failure.code)
    }

    @Test
    fun bundle_export_import_round_trip_is_deterministic() {
        val r1 = sampleRecord(recordId = "mem_bbbbbbbbbbbbbbbb", namespace = "z.domain", key = "k2")
        val r2 = sampleRecord(recordId = "mem_aaaaaaaaaaaaaaaa", namespace = "a.domain", key = "k1")

        val bundle1 = MemoryCanonicalizer.buildExportBundle(listOf(r1, r2), "2026-12-08T21:00:00Z", "bnd_0123456789abcdef")
        val encoded1 = MemoryCanonicalizer.encodeBundle(bundle1)
        val parsed = MemoryCanonicalizer.parseAndVerifyBundle(encoded1)
        assertTrue(parsed is MemoryResult.Success)

        val decodedBundle = (parsed as MemoryResult.Success).value
        assertEquals("a.domain", decodedBundle.records[0].namespace)
        assertEquals("z.domain", decodedBundle.records[1].namespace)
        assertEquals(bundle1.bundleSha256, decodedBundle.bundleSha256)

        val tampered = encoded1.replace(bundle1.bundleSha256, "0".repeat(64))
        val badRes = MemoryCanonicalizer.parseAndVerifyBundle(tampered)
        assertTrue(badRes is MemoryResult.Failure)
        assertEquals(MemoryErrorCode.ERR_BUNDLE_CHECKSUM_MISMATCH, (badRes as MemoryResult.Failure).failure.code)

        val badVer = encoded1.replace("\"schema_version\": \"1.0.0\"", "\"schema_version\": \"2.0.0\"")
        val verRes = MemoryCanonicalizer.parseAndVerifyBundle(badVer)
        assertTrue(verRes is MemoryResult.Failure)
        assertEquals(MemoryErrorCode.ERR_UNSUPPORTED_SCHEMA_VERSION, (verRes as MemoryResult.Failure).failure.code)
    }

    @Test
    fun g1_rejects_value_nested_deeper_than_the_limit() {
        var deep: JsonElement = JsonPrimitive("dark")
        repeat(MemoryValidationGate.MAX_VALUE_DEPTH + 1) { deep = JsonArray(listOf(deep)) }
        val obj = MemoryCanonicalizer.strictJson.encodeToJsonElement(MemoryRecord.serializer(), sampleRecord()) as JsonObject
        val res = MemoryValidationGate.validateJsonObjectG1(JsonObject(obj + ("value" to deep)))
        assertTrue(res is MemoryResult.Failure)
        assertEquals(MemoryErrorCode.ERR_SCHEMA_INVALID, (res as MemoryResult.Failure).failure.code)
    }

    @Test
    fun bundle_parse_rejects_missing_required_field_and_deep_nesting() {
        val bundle = MemoryCanonicalizer.buildExportBundle(listOf(sampleRecord()), "2026-12-08T21:00:00Z", "bnd_0123456789abcdef")
        val root = MemoryCanonicalizer.strictJson.encodeToJsonElement(MemoryExportBundle.serializer(), bundle) as JsonObject
        val rec = (root.getValue("records") as JsonArray).single() as JsonObject
        val stripped = JsonObject(root + ("records" to JsonArray(listOf(JsonObject(rec - "version")))))
        val missing = MemoryCanonicalizer.parseAndVerifyBundle(
            MemoryCanonicalizer.strictJson.encodeToString(JsonElement.serializer(), stripped),
        )
        assertTrue(missing is MemoryResult.Failure)
        assertEquals(MemoryErrorCode.ERR_SCHEMA_INVALID, (missing as MemoryResult.Failure).failure.code)

        val deep = MemoryCanonicalizer.parseAndVerifyBundle("{".repeat(50_000))
        assertTrue(deep is MemoryResult.Failure)
        assertEquals(MemoryErrorCode.ERR_SCHEMA_INVALID, (deep as MemoryResult.Failure).failure.code)
        assertTrue(MemoryCanonicalizer.jsonTextNestingExceeds("{\"a\": \"[[[[\"}", 1).not())
    }
}
