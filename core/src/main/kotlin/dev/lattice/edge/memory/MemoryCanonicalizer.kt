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

    fun parseAndVerifyBundle(rawJson: String): MemoryResult<MemoryExportBundle> {
        if (rawJson.startsWith("\uFEFF")) {
            return MemoryResult.Failure(
                MemoryFailure(MemoryErrorCode.ERR_ZERO_PLACEHOLDER_VIOLATION, "IMPORT_PARSE", "UTF-8 BOM is forbidden in bundle"),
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
