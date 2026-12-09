package dev.lattice.edge.memory

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonElement

@Serializable
enum class MemorySourceType {
    @SerialName("explicit_user_input")
    EXPLICIT_USER_INPUT,

    @SerialName("verified_tool_readback")
    VERIFIED_TOOL_READBACK,

    @SerialName("derived_deterministic")
    DERIVED_DETERMINISTIC,
}

@Serializable
enum class MemoryVerificationStatus {
    VERIFIED,
    UNVERIFIED,
    FAILED,
}

@Serializable
data class MemoryProvenance(
    @SerialName("source_type") val sourceType: MemorySourceType,
    @SerialName("source_ref") val sourceRef: String,
    @SerialName("actor_role") val actorRole: String,
    @SerialName("state_hash") val stateHash: String,
)

@Serializable
data class MemoryVerificationReceipt(
    val status: MemoryVerificationStatus,
    @SerialName("artifact_ref") val artifactRef: String,
    val sha256: String,
    @SerialName("verified_at") val verifiedAt: String,
)

@Serializable
data class MemoryRecord(
    @SerialName("record_id") val recordId: String,
    val namespace: String,
    val key: String,
    val value: JsonElement,
    val version: Int = 1,
    val active: Boolean = true,
    val tags: List<String> = emptyList(),
    @SerialName("ttl_seconds") val ttlSeconds: Int? = null,
    val provenance: MemoryProvenance,
    val verification: MemoryVerificationReceipt,
    @SerialName("created_at") val createdAt: String,
    @SerialName("updated_at") val updatedAt: String,
)

enum class MemoryStagingOperation {
    CREATE,
    UPDATE,
    DELETE,
    IMPORT,
    MANUAL_EDIT,
    ROLLBACK,

    /** A tombstone made active again, or an expired record given a fresh time to live. */
    RESTORE,

    /** A tombstone or expired record deleted for good (one audit row per record). */
    PURGE,
}

enum class MemoryGateStatus {
    PENDING,
    PASSED,
    QUARANTINED,
}

enum class MemoryAuditStatus {
    VERIFIED,
    REJECTED,
    ROLLED_BACK,
}

enum class MemoryImportConflictPolicy {
    REJECT_ON_CONFLICT,
    SKIP_IDENTICAL,
    OVERWRITE_IF_NEWER_VERSION,
}

enum class MemoryErrorCode {
    ERR_DUPLICATE_RECORD_KEY,
    ERR_DUPLICATE_RECORD_ID,
    ERR_RECORD_NOT_FOUND,
    ERR_VERSION_CONFLICT,
    ERR_STATE_OSCILLATION,
    ERR_UNSUPPORTED_SCHEMA_VERSION,
    ERR_PROTECTED_FIELD_MUTATION,
    ERR_SCHEMA_INVALID,
    ERR_ZERO_PLACEHOLDER_VIOLATION,
    ERR_READBACK_UNVERIFIED,
    ERR_MISSING_VERIFICATION_EVIDENCE,
    ERR_EPHEMERAL_ONLY_WRITE,
    ERR_IMPORT_CONFLICT,
    ERR_BUNDLE_CHECKSUM_MISMATCH,
    ERR_CONFIRMATION_REQUIRED,
}

@Serializable
data class MemoryExportBundle(
    @SerialName("schema_version") val schemaVersion: String,
    @SerialName("bundle_id") val bundleId: String,
    @SerialName("exported_at") val exportedAt: String,
    @SerialName("record_count") val recordCount: Int,
    @SerialName("bundle_sha256") val bundleSha256: String,
    val records: List<MemoryRecord>,
)

data class MemoryFailure(
    val code: MemoryErrorCode,
    val stage: String,
    val message: String,
    val stageId: String? = null,
    val recordId: String? = null,
)

sealed class MemoryResult<out T> {
    data class Success<T>(val value: T) : MemoryResult<T>()
    data class Failure(val failure: MemoryFailure) : MemoryResult<Nothing>()
}

data class MemoryCreateRequest(
    val namespace: String,
    val key: String,
    val value: JsonElement,
    val tags: List<String> = emptyList(),
    val ttlSeconds: Int? = null,
    val sourceType: MemorySourceType,
    val sourceRef: String,
    val actorRole: String,
)

data class MemoryUpdateRequest(
    val recordId: String,
    val expectedVersion: Int,
    val value: JsonElement,
    val tags: List<String> = emptyList(),
    val ttlSeconds: Int? = null,
    val sourceType: MemorySourceType,
    val sourceRef: String,
    val actorRole: String,
)

data class MemoryManualEditRequest(
    val recordId: String,
    val expectedVersion: Int,
    val namespace: String,
    val key: String,
    val value: JsonElement,
    val tags: List<String> = emptyList(),
    val ttlSeconds: Int? = null,
    val actorRole: String,
    val sourceRef: String = "manual_editor",
)

data class MemoryImportReport(
    val importedCount: Int,
    val skippedCount: Int,
    val overwrittenCount: Int,
    val bundleSha256: String,
    val bundleVersion: Long,
)
