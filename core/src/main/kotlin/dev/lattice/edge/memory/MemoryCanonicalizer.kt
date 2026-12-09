package dev.lattice.edge.memory

import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.encodeToJsonElement
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.util.TreeMap

object MemoryCanonicalizer {
    val strictJson: Json = Json {
        ignoreUnknownKeys = false
        isLenient = false
        explicitNulls = true
        encodeDefaults = true
    }

    val prettyJson: Json = Json {
        ignoreUnknownKeys = false
        isLenient = false
        explicitNulls = true
        encodeDefaults = true
        prettyPrint = true
        prettyPrintIndent = "  "
    }

    fun sha256Hex(bytes: ByteArray): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(bytes)
        return buildString(digest.size * 2) {
            for (b in digest) {
                append(((b.toInt() ushr 4) and 0xF).toString(16))
                append((b.toInt() and 0xF).toString(16))
            }
        }
    }

    fun sha256Hex(text: String): String = sha256Hex(text.toByteArray(StandardCharsets.UTF_8))

    fun sha256_12(text: String): String = sha256Hex(text).take(12)

    fun canonicalizeElement(element: JsonElement): JsonElement = when (element) {
        is JsonObject -> {
            val sorted = TreeMap<String, JsonElement>()
            for ((k, v) in element) {
                sorted[k] = canonicalizeElement(v)
            }
            buildJsonObject {
                for ((k, v) in sorted) {
                    put(k, v)
                }
            }
        }
        is JsonArray -> buildJsonArray {
            for (item in element) {
                add(canonicalizeElement(item))
            }
        }
        is JsonPrimitive, JsonNull -> element
    }

    fun canonicalJsonString(element: JsonElement): String =
        strictJson.encodeToString(JsonElement.serializer(), canonicalizeElement(element))

    fun canonicalizeRecord(record: MemoryRecord): MemoryRecord =
        record.copy(value = canonicalizeElement(record.value))

    fun sortRecords(records: List<MemoryRecord>): List<MemoryRecord> =
        records
            .map(::canonicalizeRecord)
            .sortedWith(compareBy<MemoryRecord>({ it.namespace }, { it.key }, { it.recordId }))

    fun computeRecordStateHash(
        namespace: String,
        key: String,
        canonicalValue: JsonElement,
        version: Int,
        active: Boolean,
        tags: List<String>,
        ttlSeconds: Int?,
    ): String {
        val stateObj = buildJsonObject {
            put("active", JsonPrimitive(active))
            put("key", JsonPrimitive(key))
            put("namespace", JsonPrimitive(namespace))
            put("tags", buildJsonArray { tags.forEach { add(JsonPrimitive(it)) } })
            put("ttl_seconds", ttlSeconds?.let { JsonPrimitive(it) } ?: JsonNull)
            put("value", canonicalizeElement(canonicalValue))
            put("version", JsonPrimitive(version))
        }
        return sha256Hex(canonicalJsonString(stateObj))
    }

    fun computeRecordsArraySha256(records: List<MemoryRecord>): String {
        val sorted = sortRecords(records)
        val arrayEl = buildJsonArray {
            for (rec in sorted) {
                add(canonicalizeElement(strictJson.encodeToJsonElement(MemoryRecord.serializer(), rec)))
            }
        }
        return sha256Hex(canonicalJsonString(arrayEl))
    }

    fun buildExportBundle(
        records: List<MemoryRecord>,
        exportedAt: String,
        bundleId: String,
    ): MemoryExportBundle {
        val sorted = sortRecords(records)
        val bundleSha = computeRecordsArraySha256(sorted)
        return MemoryExportBundle(
            schemaVersion = "1.0.0",
            bundleId = bundleId,
            exportedAt = exportedAt,
            recordCount = sorted.size,
            bundleSha256 = bundleSha,
            records = sorted,
        )
    }

    fun encodeBundle(bundle: MemoryExportBundle): String {
        val sortedBundle = bundle.copy(
            records = sortRecords(bundle.records),
            recordCount = bundle.records.size,
        )
        val el = canonicalizeElement(strictJson.encodeToJsonElement(MemoryExportBundle.serializer(), sortedBundle))
        return prettyJson.encodeToString(JsonElement.serializer(), el)
            .replace("\r\n", "\n")
            .trimEnd('\n') + "\n"
    }

    private val BUNDLE_ID_PATTERN = Regex("^bnd_[a-f0-9]{16}$")
    private val SEMVER_PATTERN = Regex("^(\\d+)\\.(\\d+)\\.(\\d+)$")

    /** Largest bundle accepted by [parseAndVerifyBundle], in UTF-8 bytes (4 MiB). */
    const val MAX_BUNDLE_BYTES = 4 * 1024 * 1024

    /**
     * Deepest array and object nesting accepted in a bundle's text: bundle object, records array and
     * record object (3), plus the deepest allowed record value ([MemoryValidationGate.MAX_VALUE_DEPTH]).
     */
    const val MAX_BUNDLE_NESTING_DEPTH = MemoryValidationGate.MAX_VALUE_DEPTH + 3

    /** UTF-8 byte length of [text], counted without allocating the encoded bytes. */
    fun utf8Length(text: String): Long {
        var bytes = 0L
        var i = 0
        while (i < text.length) {
            val c = text[i]
            when {
                c.code < 0x80 -> bytes += 1
                c.code < 0x800 -> bytes += 2
                Character.isHighSurrogate(c) && i + 1 < text.length && Character.isLowSurrogate(text[i + 1]) -> {
                    bytes += 4
                    i++
                }
                else -> bytes += 3
            }
            i++
        }
        return bytes
    }

    /**
     * True when the JSON text nests arrays or objects deeper than [limit]. A linear scan that skips
     * string contents, run before parsing so no recursive walk ever sees a too-deep document.
     */
    fun jsonTextNestingExceeds(text: String, limit: Int): Boolean {
        var depth = 0
        var inString = false
        var escaped = false
        for (c in text) {
            if (inString) {
                when {
                    escaped -> escaped = false
                    c == '\\' -> escaped = true
                    c == '"' -> inString = false
                }
                continue
            }
            when (c) {
                '"' -> inString = true
                '[', '{' -> {
                    depth++
                    if (depth > limit) return true
                }
                ']', '}' -> if (depth > 0) depth--
            }
        }
        return false
    }

    /**
     * Parses and checks an export bundle: size and nesting limits, SemVer major 1, G1 on every raw
     * record object (before serializer defaults could fill a missing field), bundle_id format,
     * record_count and bundle_sha256. It does not check each record's state_hash or verification
     * receipt; the repository's import re-runs the record gates and recomputes the state hash.
     */
    fun parseAndVerifyBundle(rawJson: String): MemoryResult<MemoryExportBundle> {
        if (rawJson.length > MAX_BUNDLE_BYTES || utf8Length(rawJson) > MAX_BUNDLE_BYTES) {
            return MemoryResult.Failure(
                MemoryFailure(MemoryErrorCode.ERR_SCHEMA_INVALID, "IMPORT_PARSE", "Bundle exceeds the $MAX_BUNDLE_BYTES-byte limit"),
            )
        }
        if (rawJson.startsWith("\uFEFF")) {
            return MemoryResult.Failure(
                MemoryFailure(MemoryErrorCode.ERR_ZERO_PLACEHOLDER_VIOLATION, "IMPORT_PARSE", "UTF-8 BOM is forbidden in bundle"),
            )
        }
        if (jsonTextNestingExceeds(rawJson, MAX_BUNDLE_NESTING_DEPTH)) {
            return MemoryResult.Failure(
                MemoryFailure(
                    MemoryErrorCode.ERR_SCHEMA_INVALID,
                    "IMPORT_PARSE",
                    "Bundle nesting depth exceeds $MAX_BUNDLE_NESTING_DEPTH (record values may nest at most ${MemoryValidationGate.MAX_VALUE_DEPTH} levels)",
                ),
            )
        }
        val cleanJson = rawJson.replace("\r\n", "\n")
        val rootEl = try {
            strictJson.parseToJsonElement(cleanJson)
        } catch (e: Exception) {
            return MemoryResult.Failure(
                MemoryFailure(MemoryErrorCode.ERR_SCHEMA_INVALID, "IMPORT_PARSE", "Malformed JSON bundle: ${e.message}"),
            )
        }
        val root = rootEl as? JsonObject ?: return MemoryResult.Failure(
            MemoryFailure(MemoryErrorCode.ERR_SCHEMA_INVALID, "IMPORT_PARSE", "Bundle root must be a JSON object"),
        )
        val schemaVersion = root["schema_version"]?.jsonPrimitive?.takeIf { it.isString }?.content
            ?: return MemoryResult.Failure(
                MemoryFailure(MemoryErrorCode.ERR_SCHEMA_INVALID, "IMPORT_PARSE", "Missing schema_version"),
            )
        val semverMatch = SEMVER_PATTERN.matchEntire(schemaVersion)
            ?: return MemoryResult.Failure(
                MemoryFailure(MemoryErrorCode.ERR_UNSUPPORTED_SCHEMA_VERSION, "IMPORT_PARSE", "Invalid SemVer schema_version: $schemaVersion"),
            )
        val major = semverMatch.groupValues[1].toIntOrNull() ?: -1
        if (major != 1) {
            return MemoryResult.Failure(
                MemoryFailure(MemoryErrorCode.ERR_UNSUPPORTED_SCHEMA_VERSION, "IMPORT_PARSE", "Unsupported major schema_version: $schemaVersion"),
            )
        }

        val rawRecords = root["records"] as? JsonArray ?: return MemoryResult.Failure(
            MemoryFailure(MemoryErrorCode.ERR_SCHEMA_INVALID, "IMPORT_PARSE", "Bundle 'records' must be an array"),
        )
        rawRecords.forEachIndexed { index, el ->
            val recObj = el as? JsonObject ?: return MemoryResult.Failure(
                MemoryFailure(MemoryErrorCode.ERR_SCHEMA_INVALID, "IMPORT_PARSE", "records[$index] must be an object"),
            )
            val g1 = MemoryValidationGate.validateJsonObjectG1(recObj)
            if (g1 is MemoryResult.Failure) {
                return MemoryResult.Failure(g1.failure.copy(stage = "IMPORT_PARSE", message = "records[$index]: ${g1.failure.message}"))
            }
        }

        val bundle = try {
            strictJson.decodeFromJsonElement(MemoryExportBundle.serializer(), root)
        } catch (e: Exception) {
            return MemoryResult.Failure(
                MemoryFailure(MemoryErrorCode.ERR_SCHEMA_INVALID, "IMPORT_PARSE", "Bundle decode failed: ${e.message}"),
            )
        }

        if (!BUNDLE_ID_PATTERN.matches(bundle.bundleId)) {
            return MemoryResult.Failure(
                MemoryFailure(MemoryErrorCode.ERR_SCHEMA_INVALID, "IMPORT_PARSE", "Invalid bundle_id format: ${bundle.bundleId}"),
            )
        }
        if (bundle.recordCount != bundle.records.size) {
            return MemoryResult.Failure(
                MemoryFailure(MemoryErrorCode.ERR_BUNDLE_CHECKSUM_MISMATCH, "IMPORT_PARSE", "record_count (${bundle.recordCount}) does not match records.size (${bundle.records.size})"),
            )
        }
        val expectedSha = computeRecordsArraySha256(bundle.records)
        if (bundle.bundleSha256 != expectedSha) {
            return MemoryResult.Failure(
                MemoryFailure(
                    MemoryErrorCode.ERR_BUNDLE_CHECKSUM_MISMATCH,
                    "IMPORT_PARSE",
                    "bundle_sha256 mismatch: expected $expectedSha, got ${bundle.bundleSha256}",
                ),
            )
        }
        return MemoryResult.Success(bundle.copy(records = sortRecords(bundle.records)))
    }
}
