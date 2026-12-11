package dev.lattice.edge.data.memory

import android.database.SQLException
import android.database.sqlite.SQLiteConstraintException
import androidx.room.withTransaction
import dev.lattice.edge.data.AppDatabase
import dev.lattice.edge.memory.MemoryAuditStatus
import dev.lattice.edge.memory.MemoryCanonicalizer
import dev.lattice.edge.memory.MemoryCreateRequest
import dev.lattice.edge.memory.MemoryErrorCode
import dev.lattice.edge.memory.MemoryExportBundle
import dev.lattice.edge.memory.MemoryFailure
import dev.lattice.edge.memory.MemoryGateStatus
import dev.lattice.edge.memory.MemoryImportConflictPolicy
import dev.lattice.edge.memory.MemoryImportReport
import dev.lattice.edge.memory.MemoryManualEditRequest
import dev.lattice.edge.memory.MemoryProvenance
import dev.lattice.edge.memory.MemoryRecord
import dev.lattice.edge.memory.MemoryResult
import dev.lattice.edge.memory.MemorySourceType
import dev.lattice.edge.memory.MemoryStagingOperation
import dev.lattice.edge.memory.MemoryUpdateRequest
import dev.lattice.edge.memory.MemoryValidationGate
import dev.lattice.edge.memory.MemoryVerificationReceipt
import dev.lattice.edge.memory.MemoryVerificationStatus
import dev.lattice.edge.tools.ConfirmationBroker
import dev.lattice.edge.tools.ToolCallApprovals
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.nio.charset.StandardCharsets
import java.time.Instant
import java.time.OffsetDateTime
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.time.format.DateTimeParseException
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/**
 * On-device persistent memory store (issue #124).
 *
 * Every write stages a candidate, runs gates G1 (schema), G2 (zero-placeholder scan), G3 (repeat of
 * the last failed attempt) and G4 (staging read-back digest), and then commits in one transaction.
 *
 * Concurrency: update, manual edit and soft delete take an `expectedVersion`. Inside the commit
 * transaction the row is written by MemoryRecordDao.updateIfVersion, whose WHERE clause is
 * `record_id = ? AND version = ?`; 0 changed rows is ERR_VERSION_CONFLICT (or ERR_RECORD_NOT_FOUND),
 * so of two writers holding the same version exactly one commits. Uniqueness of the active (namespace, key) and of record_id is checked inside
 * the same transaction and backed by the database triggers and primary key; a constraint error from
 * SQLite is returned as ERR_DUPLICATE_RECORD_KEY or ERR_DUPLICATE_RECORD_ID, never thrown.
 *
 * The verification receipt on a local write is issued by this class (see G4 in MemoryValidationGate).
 */
class MemoryStoreRepository(
    private val db: AppDatabase,
    private val broker: ConfirmationBroker,
    private val clock: () -> Instant = { Instant.now() },
    private val uuidHexGenerator: () -> String = { UUID.randomUUID().toString().replace("-", "") },
) {
    private val recordDao = db.memoryRecordDao()
    private val stagingDao = db.memoryStagingDao()
    private val auditDao = db.memoryAuditLogDao()
    private val bundleDao = db.memoryBundleVersionDao()

    private val lastFailedFingerprintByRecord = ConcurrentHashMap<String, String>()

    private class AbortImportTransactionException(val failure: MemoryFailure) : RuntimeException(failure.message)

    /** Thrown inside a commit transaction to roll it back and report [failure]. */
    private class CommitAbortException(val failure: MemoryFailure) : RuntimeException(failure.message)

    /** The bundle record an import is working on, so a failure can be quarantined with its payload. */
    private data class ImportInFlight(val stageId: String, val recordId: String, val payload: String)

    fun observeActive(): Flow<List<MemoryRecord>> =
        recordDao.observeActive().map { entities ->
            val now = clock()
            entities.map(::entityToRecord).filter { !isExpired(it, now) }
        }

    suspend fun create(request: MemoryCreateRequest): MemoryResult<MemoryRecord> {
        MemoryValidationGate.checkValueLimits(request.value, "CREATE")?.let { return MemoryResult.Failure(it) }
        val nowIso = formatUtc(clock())
        val recordId = "mem_" + uuidHexGenerator().take(16)
        val stageId = newStageId()

        // Fast path only; runGatesAndCommit checks both again inside the commit transaction.
        if (recordDao.getById(recordId) != null) {
            return MemoryResult.Failure(duplicateIdFailure("CREATE", recordId))
        }
        if (recordDao.getActiveByNamespaceKey(request.namespace, request.key) != null) {
            return MemoryResult.Failure(duplicateKeyFailure("CREATE", request.namespace, request.key, recordId))
        }

        val canonicalVal = MemoryCanonicalizer.canonicalizeElement(request.value)
        val stateHash = MemoryCanonicalizer.computeRecordStateHash(
            namespace = request.namespace,
            key = request.key,
            canonicalValue = canonicalVal,
            version = 1,
            active = true,
            tags = request.tags,
            ttlSeconds = request.ttlSeconds,
        )
        val candidate = MemoryRecord(
            recordId = recordId,
            namespace = request.namespace,
            key = request.key,
            value = canonicalVal,
            version = 1,
            active = true,
            tags = request.tags,
            ttlSeconds = request.ttlSeconds,
            provenance = MemoryProvenance(
                sourceType = request.sourceType,
                sourceRef = request.sourceRef,
                actorRole = request.actorRole,
                stateHash = stateHash,
            ),
            verification = localReceipt(stagingArtifactRef(stageId), nowIso),
            createdAt = nowIso,
            updatedAt = nowIso,
        )

        return runGatesAndCommit(
            candidateWithoutDigest = candidate,
            stageId = stageId,
            operation = MemoryStagingOperation.CREATE,
            fromVersion = 0,
            isNewRecord = true,
            nowIso = nowIso,
        )
    }

    suspend fun get(recordId: String, includeTombstones: Boolean = false): MemoryResult<MemoryRecord> {
        val entity = recordDao.getById(recordId)
            ?: return MemoryResult.Failure(
                MemoryFailure(MemoryErrorCode.ERR_RECORD_NOT_FOUND, "READ", "Record not found: $recordId", recordId = recordId),
            )
        val record = entityToRecord(entity)
        if (!includeTombstones && (!record.active || isExpired(record, clock()))) {
            return MemoryResult.Failure(
                MemoryFailure(MemoryErrorCode.ERR_RECORD_NOT_FOUND, "READ", "Record inactive or expired: $recordId", recordId = recordId),
            )
        }
        return MemoryResult.Success(record)
    }

    suspend fun list(namespace: String? = null, includeTombstones: Boolean = false): List<MemoryRecord> {
        val now = clock()
        val raw = if (includeTombstones) recordDao.listAll() else recordDao.listActive()
        return raw.map(::entityToRecord)
            .filter { namespace == null || it.namespace == namespace }
            .filter { includeTombstones || (it.active && !isExpired(it, now)) }
    }

    suspend fun update(request: MemoryUpdateRequest): MemoryResult<MemoryRecord> {
        val existingEntity = recordDao.getById(request.recordId)
            ?: return MemoryResult.Failure(notFoundFailure("UPDATE", request.recordId))
        val current = entityToRecord(existingEntity)
        if (current.version != request.expectedVersion) {
            return MemoryResult.Failure(versionConflictFailure("UPDATE", request.recordId, request.expectedVersion, current.version))
        }
        if (!current.active) {
            return MemoryResult.Failure(inactiveFailure("UPDATE", request.recordId))
        }
        MemoryValidationGate.checkValueLimits(request.value, "UPDATE", request.recordId)?.let { return MemoryResult.Failure(it) }

        val nowIso = formatUtc(clock())
        val nextVersion = current.version + 1
        val stageId = newStageId()
        val canonicalVal = MemoryCanonicalizer.canonicalizeElement(request.value)
        val stateHash = MemoryCanonicalizer.computeRecordStateHash(
            namespace = current.namespace,
            key = current.key,
            canonicalValue = canonicalVal,
            version = nextVersion,
            active = current.active,
            tags = request.tags,
            ttlSeconds = request.ttlSeconds,
        )
        val candidate = current.copy(
            value = canonicalVal,
            version = nextVersion,
            tags = request.tags,
            ttlSeconds = request.ttlSeconds,
            provenance = MemoryProvenance(
                sourceType = request.sourceType,
                sourceRef = request.sourceRef,
                actorRole = request.actorRole,
                stateHash = stateHash,
            ),
            verification = localReceipt(stagingArtifactRef(stageId), nowIso),
            updatedAt = nowIso,
        )

        return runGatesAndCommit(
            candidateWithoutDigest = candidate,
            stageId = stageId,
            operation = MemoryStagingOperation.UPDATE,
            fromVersion = current.version,
            isNewRecord = false,
            nowIso = nowIso,
        )
    }

    suspend fun manualEditFromJson(
        recordId: String,
        expectedVersion: Int,
        candidateJsonObj: JsonObject,
        actorRole: String,
        sourceRef: String = "manual_editor",
    ): MemoryResult<MemoryRecord> {
        val existingEntity = recordDao.getById(recordId)
            ?: return MemoryResult.Failure(notFoundFailure("MANUAL_EDIT", recordId))
        val current = entityToRecord(existingEntity)
        if (current.version != expectedVersion) {
            return MemoryResult.Failure(versionConflictFailure("MANUAL_EDIT", recordId, expectedVersion, current.version))
        }

        when (val guard = MemoryValidationGate.validateManualEditProtectedFields(current, candidateJsonObj)) {
            is MemoryResult.Failure -> return guard
            is MemoryResult.Success -> Unit
        }

        val parsed = when (val g1 = MemoryValidationGate.validateJsonObjectG1(candidateJsonObj)) {
            is MemoryResult.Failure -> return g1
            is MemoryResult.Success -> g1.value
        }

        return manualEdit(
            MemoryManualEditRequest(
                recordId = recordId,
                expectedVersion = expectedVersion,
                namespace = parsed.namespace,
                key = parsed.key,
                value = parsed.value,
                tags = parsed.tags,
                ttlSeconds = parsed.ttlSeconds,
                actorRole = actorRole,
                sourceRef = sourceRef,
            ),
        )
    }

    suspend fun manualEdit(request: MemoryManualEditRequest): MemoryResult<MemoryRecord> {
        val existingEntity = recordDao.getById(request.recordId)
            ?: return MemoryResult.Failure(notFoundFailure("MANUAL_EDIT", request.recordId))
        val current = entityToRecord(existingEntity)
        if (current.version != request.expectedVersion) {
            return MemoryResult.Failure(versionConflictFailure("MANUAL_EDIT", request.recordId, request.expectedVersion, current.version))
        }
        MemoryValidationGate.checkValueLimits(request.value, "MANUAL_EDIT", request.recordId)?.let { return MemoryResult.Failure(it) }

        // Fast path only; the update trigger rejects the move at commit if another writer took the key.
        if (current.active && (request.namespace != current.namespace || request.key != current.key)) {
            val conflict = recordDao.getActiveByNamespaceKey(request.namespace, request.key)
            if (conflict != null && conflict.recordId != current.recordId) {
                return MemoryResult.Failure(duplicateKeyFailure("MANUAL_EDIT", request.namespace, request.key, request.recordId))
            }
        }

        val nowIso = formatUtc(clock())
        val nextVersion = current.version + 1
        val stageId = newStageId()
        val canonicalVal = MemoryCanonicalizer.canonicalizeElement(request.value)
        val stateHash = MemoryCanonicalizer.computeRecordStateHash(
            namespace = request.namespace,
            key = request.key,
            canonicalValue = canonicalVal,
            version = nextVersion,
            active = current.active,
            tags = request.tags,
            ttlSeconds = request.ttlSeconds,
        )
        val candidate = current.copy(
            namespace = request.namespace,
            key = request.key,
            value = canonicalVal,
            version = nextVersion,
            tags = request.tags,
            ttlSeconds = request.ttlSeconds,
            provenance = MemoryProvenance(
                sourceType = MemorySourceType.EXPLICIT_USER_INPUT,
                sourceRef = request.sourceRef,
                actorRole = request.actorRole,
                stateHash = stateHash,
            ),
            verification = localReceipt(stagingArtifactRef(stageId), nowIso),
            updatedAt = nowIso,
        )

        return runGatesAndCommit(
            candidateWithoutDigest = candidate,
            stageId = stageId,
            operation = MemoryStagingOperation.MANUAL_EDIT,
            fromVersion = current.version,
            isNewRecord = false,
            nowIso = nowIso,
        )
    }

    suspend fun softDelete(recordId: String, expectedVersion: Int, actorRole: String): MemoryResult<MemoryRecord> {
        val existingEntity = recordDao.getById(recordId)
            ?: return MemoryResult.Failure(notFoundFailure("DELETE", recordId))
        val current = entityToRecord(existingEntity)
        if (current.version != expectedVersion) {
            return MemoryResult.Failure(versionConflictFailure("DELETE", recordId, expectedVersion, current.version))
        }
        if (!current.active) {
            return MemoryResult.Failure(inactiveFailure("DELETE", recordId))
        }

        val nowIso = formatUtc(clock())
        val stageId = newStageId()
        val candidate = tombstoneOf(current, actorRole, stagingArtifactRef(stageId), nowIso)

        return runGatesAndCommit(
            candidateWithoutDigest = candidate,
            stageId = stageId,
            operation = MemoryStagingOperation.DELETE,
            fromVersion = current.version,
            isNewRecord = false,
            nowIso = nowIso,
        )
    }

    /**
     * Brings a record back from the Deleted list (board 2c). A tombstone becomes active again; an
     * active record whose time to live has run out gets a fresh updated_at, so its TTL starts over.
     * Either way the version goes up by one and the candidate goes through G1 to G4 and the
     * version-checked commit like any other write, with a RESTORE audit row. A tombstone whose
     * (namespace, key) another active record now holds fails with ERR_DUPLICATE_RECORD_KEY; a record
     * that is neither deleted nor expired fails with ERR_RECORD_NOT_FOUND.
     */
    suspend fun restore(recordId: String, expectedVersion: Int, actorRole: String): MemoryResult<MemoryRecord> {
        val existingEntity = recordDao.getById(recordId)
            ?: return MemoryResult.Failure(notFoundFailure("RESTORE", recordId))
        val current = entityToRecord(existingEntity)
        if (current.version != expectedVersion) {
            return MemoryResult.Failure(versionConflictFailure("RESTORE", recordId, expectedVersion, current.version))
        }
        val now = clock()
        if (current.active && !isExpired(current, now)) {
            return MemoryResult.Failure(
                MemoryFailure(MemoryErrorCode.ERR_RECORD_NOT_FOUND, "RESTORE", "Record is neither deleted nor expired: $recordId", recordId = recordId),
            )
        }
        // Fast path only; the update trigger rejects it at commit if another writer took the key.
        if (!current.active) {
            val holder = recordDao.getActiveByNamespaceKey(current.namespace, current.key)
            if (holder != null && holder.recordId != recordId) {
                return MemoryResult.Failure(duplicateKeyFailure("RESTORE", current.namespace, current.key, recordId))
            }
        }

        val nowIso = formatUtc(now)
        val stageId = newStageId()
        val nextVersion = current.version + 1
        val stateHash = MemoryCanonicalizer.computeRecordStateHash(
            namespace = current.namespace,
            key = current.key,
            canonicalValue = current.value,
            version = nextVersion,
            active = true,
            tags = current.tags,
            ttlSeconds = current.ttlSeconds,
        )
        val candidate = current.copy(
            version = nextVersion,
            active = true,
            provenance = current.provenance.copy(actorRole = actorRole, stateHash = stateHash),
            verification = localReceipt(stagingArtifactRef(stageId), nowIso),
            updatedAt = nowIso,
        )
        return runGatesAndCommit(
            candidateWithoutDigest = candidate,
            stageId = stageId,
            operation = MemoryStagingOperation.RESTORE,
            fromVersion = current.version,
            isNewRecord = false,
            nowIso = nowIso,
        )
    }

    /** Audit rows for [recordId], newest first: the History list on the Record screen (board 2). */
    suspend fun history(recordId: String): List<MemoryHistoryEntry> =
        auditDao.listForRecord(recordId).map { row ->
            MemoryHistoryEntry(
                seq = row.seq,
                operation = row.operation,
                fromVersion = row.fromVersion,
                toVersion = row.toVersion,
                stateSha12 = row.stateSha25612,
                actorRole = row.actorRole,
                status = row.status,
                errorCode = row.errorCode,
                timestamp = row.timestamp,
            )
        }

    /**
     * Live checks 1 to 3 for a draft in the editor (boards 4, 4b, 5), without staging or writing
     * anything. Each check runs on its own, so one failure does not hide another (re-review N8):
     * - G1 parses [valueText] as JSON and validates the record shape (namespace, key, tags, TTL).
     * - G2 scans namespace, key, tags and the value (the raw text when it is not valid JSON).
     * - G3 compares the draft with the last failed attempt on [recordId]; it does not run until the
     *   value is valid JSON, and always passes for a new record.
     * G4 (read-back) and G5 (commit) run only inside a save. Pure apart from reading the clock and
     * the in-memory G3 fingerprints, so the caller can run it off the main thread on every keystroke.
     */
    fun preflight(
        namespace: String,
        key: String,
        valueText: String,
        tags: List<String> = emptyList(),
        ttlSeconds: Int? = null,
        recordId: String? = null,
    ): List<MemoryCheckResult> {
        val probeId = recordId ?: PREFLIGHT_RECORD_ID
        val nowIso = formatUtc(clock())
        val parsed: JsonElement? = parseDraftValue(valueText)
        val parseError: String? = when {
            valueText.isBlank() -> "Value is empty. Type a JSON value, such as \"dark\" or {\"size\": 14}."
            parsed == null && MemoryCanonicalizer.jsonTextNestingExceeds(valueText, MemoryValidationGate.MAX_VALUE_DEPTH) ->
                "Value nests deeper than ${MemoryValidationGate.MAX_VALUE_DEPTH} levels."
            parsed == null -> "Value is not valid JSON. Put text in double quotes."
            else -> null
        }

        val g1 = if (parseError != null) {
            MemoryCheckResult(MemoryCheck.G1_SHAPE, MemoryCheckState.FAILED, parseError)
        } else {
            val probe = preflightRecord(probeId, namespace, key, requireNotNull(parsed), tags, ttlSeconds, nowIso)
            val obj = MemoryCanonicalizer.strictJson.encodeToJsonElement(MemoryRecord.serializer(), probe) as JsonObject
            when (val res = MemoryValidationGate.validateJsonObjectG1(obj)) {
                is MemoryResult.Success -> MemoryCheckResult(MemoryCheck.G1_SHAPE, MemoryCheckState.PASSED)
                is MemoryResult.Failure -> MemoryCheckResult(MemoryCheck.G1_SHAPE, MemoryCheckState.FAILED, res.failure.message)
            }
        }

        val g2Record = preflightRecord(probeId, namespace, key, parsed ?: JsonPrimitive(valueText), tags, ttlSeconds, nowIso)
        val g2 = when (val res = MemoryValidationGate.validateZeroPlaceholderG2(g2Record)) {
            is MemoryResult.Success -> MemoryCheckResult(MemoryCheck.G2_PLACEHOLDERS, MemoryCheckState.PASSED)
            is MemoryResult.Failure ->
                MemoryCheckResult(MemoryCheck.G2_PLACEHOLDERS, MemoryCheckState.FAILED, res.failure.message.replace("$probeId.", ""))
        }

        val g3 = when {
            parsed == null -> MemoryCheckResult(MemoryCheck.G3_REPEAT, MemoryCheckState.NOT_RUN, "Runs once the value is valid JSON.")
            recordId == null -> MemoryCheckResult(MemoryCheck.G3_REPEAT, MemoryCheckState.PASSED)
            else -> {
                val previous = lastFailedFingerprintByRecord[recordId]
                val res = MemoryValidationGate.validateOscillationG3(
                    recordId = recordId,
                    canonicalValue = MemoryCanonicalizer.canonicalizeElement(parsed),
                    status = MemoryVerificationStatus.VERIFIED,
                    previousFailedFingerprint = previous,
                )
                when (res) {
                    is MemoryResult.Success -> MemoryCheckResult(MemoryCheck.G3_REPEAT, MemoryCheckState.PASSED)
                    is MemoryResult.Failure -> MemoryCheckResult(
                        MemoryCheck.G3_REPEAT,
                        MemoryCheckState.FAILED,
                        "This is the same change that failed last time. Change the value first.",
                    )
                }
            }
        }
        return listOf(g1, g2, g3)
    }

    /** Tombstones and expired records, most recently removed first (board 2c). Recomputed on each change. */
    fun observeRemoved(): Flow<List<MemoryRemovedEntry>> =
        recordDao.observeAll().map { entities -> memoryRemovedEntries(entities.map(::entityToRecord), clock()) }

    /** One-shot form of [observeRemoved]. */
    suspend fun listRemoved(): List<MemoryRemovedEntry> =
        memoryRemovedEntries(recordDao.listAll().map(::entityToRecord), clock())

    /** When [record] expires, or that it has, at the repository clock's now. */
    fun expiryOf(record: MemoryRecord): MemoryExpiry = memoryExpiryOf(record, clock())

    /**
     * Deletes the listed records for good: per-row Purge and "Purge all" on the Deleted list. Only a
     * tombstone or an expired record is deleted; any other id is skipped. Needs confirmation through
     * [ConfirmationBroker], as [hardPurgeTombstones] does. Pass [inAppConfirmation] only after the
     * user confirmed in the app's own dialog: the broker then logs a pre-approved receipt instead of
     * showing a second prompt. Tools and model paths must never pass one. Writes one PURGE audit row
     * per deleted record, and a fresh bundle snapshot when an expired (still active) record went, so
     * the latest snapshot cannot bring it back. Returns how many went.
     */
    suspend fun purge(
        recordIds: Collection<String>,
        actorRole: String,
        inAppConfirmation: InAppPurgeConfirmation? = null,
        sessionId: String = "default",
    ): MemoryResult<Int> {
        val ids = recordIds.distinct()
        if (ids.isEmpty()) return MemoryResult.Success(0)
        val outcome = broker.confirmWithOutcome(
            tool = "memory_purge",
            summary = "Permanently delete ${ids.size} deleted or expired memories",
            sessionId = sessionId,
            preApproved = inAppConfirmation != null,
            // The summary shows only a count, so bind the approval to which records go.
            arguments = ToolCallApprovals.idSetArguments(ids),
        )
        if (!outcome.allowed) {
            return MemoryResult.Failure(
                MemoryFailure(
                    MemoryErrorCode.ERR_CONFIRMATION_REQUIRED,
                    "PURGE",
                    "User confirmation required for purge (${outcome.status})",
                ),
            )
        }
        val now = clock()
        val nowIso = formatUtc(now)
        val purged = db.withTransaction {
            val eligible = ids.mapNotNull { id ->
                recordDao.getById(id)?.let(::entityToRecord)?.takeIf { !it.active || isExpired(it, now) }
            }
            var count = 0
            for (chunk in eligible.chunked(PURGE_CHUNK)) {
                count += recordDao.deleteByIds(chunk.map { it.recordId })
            }
            for (rec in eligible) {
                auditDao.append(
                    MemoryAuditLogEntity(
                        recordId = rec.recordId,
                        operation = MemoryStagingOperation.PURGE.name,
                        fromVersion = rec.version,
                        toVersion = rec.version,
                        stateSha25612 = rec.provenance.stateHash.take(12),
                        actorRole = actorRole,
                        status = MemoryAuditStatus.VERIFIED.name,
                        errorCode = null,
                        timestamp = nowIso,
                    ),
                )
            }
            if (eligible.any { it.active }) recordBundleSnapshotLocked(nowIso)
            count
        }
        return MemoryResult.Success(purged)
    }

    /**
     * Permanently deletes tombstones whose updated_at is before [retentionCutoffIso]. The cutoff must
     * be an RFC 3339 timestamp with an offset and not in the future; timestamps are compared as
     * instants, not as strings. Needs user confirmation through [ConfirmationBroker].
     */
    suspend fun hardPurgeTombstones(
        retentionCutoffIso: String,
        actorRole: String,
        sessionId: String = "default",
    ): MemoryResult<Int> {
        val cutoff = parseInstantOrNull(retentionCutoffIso)
            ?: return MemoryResult.Failure(
                MemoryFailure(
                    MemoryErrorCode.ERR_SCHEMA_INVALID,
                    "HARD_PURGE",
                    "Retention cutoff must be an RFC 3339 timestamp with an offset, such as 2026-01-31T00:00:00Z",
                ),
            )
        if (cutoff.isAfter(clock())) {
            return MemoryResult.Failure(
                MemoryFailure(MemoryErrorCode.ERR_SCHEMA_INVALID, "HARD_PURGE", "Retention cutoff ${formatUtc(cutoff)} is in the future"),
            )
        }
        val cutoffUtc = formatUtc(cutoff)
        val outcome = broker.confirmWithOutcome(
            tool = "memory_hard_purge",
            summary = "Permanently delete memory tombstones last changed before $cutoffUtc",
            sessionId = sessionId,
            arguments = mapOf("retention_cutoff" to cutoffUtc),
        )
        if (!outcome.allowed) {
            return MemoryResult.Failure(
                MemoryFailure(
                    MemoryErrorCode.ERR_CONFIRMATION_REQUIRED,
                    "HARD_PURGE",
                    "User confirmation required for tombstone hard purge (${outcome.status})",
                ),
            )
        }
        val nowIso = formatUtc(clock())
        val purged = db.withTransaction {
            val ids = recordDao.listTombstones()
                .filter { entity -> parseInstantOrNull(entity.updatedAt)?.isBefore(cutoff) == true }
                .map { it.recordId }
            var count = 0
            for (chunk in ids.chunked(PURGE_CHUNK)) {
                count += recordDao.deleteTombstonesByIds(chunk)
            }
            auditDao.append(
                MemoryAuditLogEntity(
                    recordId = "mem_purge_batch",
                    operation = MemoryStagingOperation.DELETE.name,
                    fromVersion = 0,
                    toVersion = 0,
                    stateSha25612 = MemoryCanonicalizer.sha256_12("purge:$cutoffUtc:$count"),
                    actorRole = actorRole,
                    status = MemoryAuditStatus.VERIFIED.name,
                    errorCode = null,
                    timestamp = nowIso,
                ),
            )
            count
        }
        return MemoryResult.Success(purged)
    }

    suspend fun exportBundle(): MemoryExportBundle {
        val activeRecords = list(includeTombstones = false)
        val nowIso = formatUtc(clock())
        val bundleId = "bnd_" + uuidHexGenerator().take(16)
        return MemoryCanonicalizer.buildExportBundle(activeRecords, nowIso, bundleId)
    }

    suspend fun exportBundleJson(): String = MemoryCanonicalizer.encodeBundle(exportBundle())

    /**
     * Imports an export bundle in one transaction: either every record is applied or nothing is.
     *
     * Each record must pass G1 on its raw JSON (in parseAndVerifyBundle), G1 and G2 on the decoded
     * record, a recomputed state_hash that equals the one in the bundle, and carry status VERIFIED.
     * The bundle's receipt is then replaced by a fresh local one, staged and checked by G4 like any
     * local write. A record "conflicts" when its record_id exists or another active record holds its
     * (namespace, key):
     * - REJECT_ON_CONFLICT: any conflict aborts the import.
     * - SKIP_IDENTICAL: a record whose record_id exists with the same state hash is skipped; any
     *   other conflict aborts.
     * - OVERWRITE_IF_NEWER_VERSION: a newer version replaces the record with the same record_id, or,
     *   when a different record holds the (namespace, key), tombstones that record and inserts the
     *   bundle record. An older or equal version is skipped. A record whose record_id exists while a
     *   different record holds its new (namespace, key) aborts the import.
     * A failure writes one QUARANTINED staging row and one REJECTED audit row after the rollback.
     */
    suspend fun importBundle(
        rawJson: String,
        conflictPolicy: MemoryImportConflictPolicy = MemoryImportConflictPolicy.REJECT_ON_CONFLICT,
        actorRole: String = "bundle_importer",
    ): MemoryResult<MemoryImportReport> {
        val parsed = when (val res = MemoryCanonicalizer.parseAndVerifyBundle(rawJson)) {
            is MemoryResult.Failure -> return res
            is MemoryResult.Success -> res.value
        }

        val nowIso = formatUtc(clock())
        var importedCount = 0
        var skippedCount = 0
        var overwrittenCount = 0
        var inFlight: ImportInFlight? = null

        try {
            val bundleVersion = db.withTransaction {
                for (rec in parsed.records) {
                    val stageId = newStageId()
                    val bundleJson = MemoryCanonicalizer.strictJson.encodeToString(MemoryRecord.serializer(), rec)
                    inFlight = ImportInFlight(stageId, rec.recordId, bundleJson)

                    fun abort(failure: MemoryFailure): Nothing =
                        throw AbortImportTransactionException(failure.copy(stageId = stageId, recordId = failure.recordId ?: rec.recordId))

                    fun conflict(message: String): Nothing =
                        abort(MemoryFailure(MemoryErrorCode.ERR_IMPORT_CONFLICT, "IMPORT", message, recordId = rec.recordId))

                    val g1 = MemoryValidationGate.validateRecordSchemaG1(rec)
                    if (g1 is MemoryResult.Failure) abort(g1.failure)
                    val g2 = MemoryValidationGate.validateZeroPlaceholderG2(rec)
                    if (g2 is MemoryResult.Failure) abort(g2.failure)

                    val recomputedHash = stateHashOf(rec)
                    if (recomputedHash != rec.provenance.stateHash) {
                        abort(
                            MemoryFailure(
                                MemoryErrorCode.ERR_BUNDLE_CHECKSUM_MISMATCH,
                                "IMPORT",
                                "state_hash of ${rec.recordId} does not match its content",
                                recordId = rec.recordId,
                            ),
                        )
                    }
                    if (rec.verification.status != MemoryVerificationStatus.VERIFIED) {
                        abort(
                            MemoryFailure(
                                MemoryErrorCode.ERR_MISSING_VERIFICATION_EVIDENCE,
                                "IMPORT",
                                "Bundle record ${rec.recordId} has verification status ${rec.verification.status}",
                                recordId = rec.recordId,
                            ),
                        )
                    }

                    val (local, stagedJson) = sealCandidate(rec.copy(verification = localReceipt(stagingArtifactRef(stageId), nowIso)))
                    stagingDao.upsert(
                        MemoryStagingEntity(
                            stageId = stageId,
                            targetRecordId = rec.recordId,
                            operation = MemoryStagingOperation.IMPORT.name,
                            candidateJson = stagedJson,
                            gateStatus = MemoryGateStatus.PENDING.name,
                            errorCode = null,
                            createdAt = nowIso,
                        ),
                    )
                    val readBack = stagingDao.getById(stageId)
                    val g4 = MemoryValidationGate.validateReadBackG4(
                        stagedBytes = readBack?.candidateJson?.toByteArray(StandardCharsets.UTF_8),
                        expectedCandidateSha256 = MemoryCanonicalizer.sha256Hex(stagedJson),
                        verification = local.verification,
                        recordId = rec.recordId,
                    )
                    if (g4 is MemoryResult.Failure) abort(g4.failure)

                    val existingById = recordDao.getById(rec.recordId)?.let(::entityToRecord)
                    val occupant = if (local.active) {
                        recordDao.getActiveByNamespaceKey(local.namespace, local.key)
                            ?.takeIf { it.recordId != rec.recordId }
                            ?.let(::entityToRecord)
                    } else {
                        null
                    }

                    if (existingById == null && occupant == null) {
                        recordDao.insert(recordToEntity(local))
                        stagingDao.updateGateStatus(stageId, MemoryGateStatus.PASSED.name, null)
                        appendImportAudit(local.recordId, 0, local.version, local.provenance.stateHash, actorRole, nowIso)
                        importedCount++
                        continue
                    }

                    when (conflictPolicy) {
                        MemoryImportConflictPolicy.REJECT_ON_CONFLICT ->
                            conflict("Conflict on record_id=${rec.recordId} or (${rec.namespace}, ${rec.key})")

                        MemoryImportConflictPolicy.SKIP_IDENTICAL -> {
                            if (existingById != null && occupant == null && stateHashOf(existingById) == recomputedHash) {
                                stagingDao.updateGateStatus(stageId, MemoryGateStatus.PASSED.name, null)
                                skippedCount++
                            } else {
                                conflict("Non-identical conflict on ${rec.recordId} under SKIP_IDENTICAL")
                            }
                        }

                        MemoryImportConflictPolicy.OVERWRITE_IF_NEWER_VERSION -> {
                            if (existingById != null) {
                                if (rec.version <= existingById.version) {
                                    stagingDao.updateGateStatus(stageId, MemoryGateStatus.PASSED.name, null)
                                    skippedCount++
                                } else if (occupant != null) {
                                    conflict(
                                        "${rec.recordId} would move onto (${rec.namespace}, ${rec.key}), " +
                                            "which active record ${occupant.recordId} holds",
                                    )
                                } else {
                                    val rows = updateIfVersion(recordToEntity(local), existingById.version)
                                    if (rows != 1) conflict("${rec.recordId} changed during import")
                                    stagingDao.updateGateStatus(stageId, MemoryGateStatus.PASSED.name, null)
                                    appendImportAudit(local.recordId, existingById.version, local.version, local.provenance.stateHash, actorRole, nowIso)
                                    overwrittenCount++
                                }
                            } else {
                                val holder = requireNotNull(occupant)
                                if (rec.version <= holder.version) {
                                    stagingDao.updateGateStatus(stageId, MemoryGateStatus.PASSED.name, null)
                                    skippedCount++
                                } else {
                                    // Replace: tombstone the record that holds the key, then insert the bundle record.
                                    val tombstone = tombstoneOf(holder, actorRole, stagingArtifactRef(stageId), nowIso)
                                    val rows = updateIfVersion(recordToEntity(tombstone), holder.version)
                                    if (rows != 1) conflict("${holder.recordId} changed during import")
                                    appendImportAudit(tombstone.recordId, holder.version, tombstone.version, tombstone.provenance.stateHash, actorRole, nowIso)
                                    recordDao.insert(recordToEntity(local))
                                    stagingDao.updateGateStatus(stageId, MemoryGateStatus.PASSED.name, null)
                                    appendImportAudit(local.recordId, 0, local.version, local.provenance.stateHash, actorRole, nowIso)
                                    overwrittenCount++
                                }
                            }
                        }
                    }
                }
                inFlight = null
                recordBundleSnapshotLocked(nowIso)
            }

            return MemoryResult.Success(
                MemoryImportReport(
                    importedCount = importedCount,
                    skippedCount = skippedCount,
                    overwrittenCount = overwrittenCount,
                    bundleSha256 = parsed.bundleSha256,
                    bundleVersion = bundleVersion,
                ),
            )
        } catch (abort: AbortImportTransactionException) {
            return quarantineImport(abort.failure, inFlight, rawJson, actorRole, nowIso)
        } catch (e: SQLException) {
            if (!isConstraintError(e)) throw e
            val current = inFlight
            val failure = constraintFailure(e, "IMPORT", current?.recordId).copy(stageId = current?.stageId)
            return quarantineImport(failure, current, rawJson, actorRole, nowIso)
        }
    }

    /**
     * Restores the active set of a stored bundle snapshot. Needs user confirmation through
     * [ConfirmationBroker], as a hard purge does. Nothing is deleted: active records that are not in
     * the snapshot become tombstones (version + 1), and snapshot records are written back as they were
     * stored (their versions can be lower than the versions they replace). Audit rows use operation
     * ROLLBACK with status ROLLED_BACK.
     */
    suspend fun rollbackToBundleVersion(
        bundleVersion: Long,
        actorRole: String,
        sessionId: String = "default",
    ): MemoryResult<Long> {
        val target = bundleDao.getByVersion(bundleVersion)
            ?: return MemoryResult.Failure(
                MemoryFailure(MemoryErrorCode.ERR_RECORD_NOT_FOUND, "ROLLBACK", "Bundle version not found: $bundleVersion"),
            )
        val parsed = when (val res = MemoryCanonicalizer.parseAndVerifyBundle(target.snapshotJson)) {
            is MemoryResult.Failure -> return res
            is MemoryResult.Success -> res.value
        }
        val outcome = broker.confirmWithOutcome(
            tool = "memory_rollback",
            summary = "Roll back memory to bundle version $bundleVersion (${parsed.records.size} records); " +
                "active records not in it become tombstones",
            sessionId = sessionId,
            arguments = mapOf("bundle_version" to bundleVersion.toString()),
        )
        if (!outcome.allowed) {
            return MemoryResult.Failure(
                MemoryFailure(
                    MemoryErrorCode.ERR_CONFIRMATION_REQUIRED,
                    "ROLLBACK",
                    "User confirmation required for rollback (${outcome.status})",
                ),
            )
        }

        val nowIso = formatUtc(clock())
        val artifactRef = "sqlite://lattice-edge.db/memory_bundle_versions/$bundleVersion"
        return try {
            val newBundleVersion = db.withTransaction {
                val snapshotIds = parsed.records.map { it.recordId }.toSet()
                // Phase 1: no row stays active, so phase 2 cannot trip the (namespace, key) trigger.
                for (entity in recordDao.listActive()) {
                    val current = entityToRecord(entity)
                    if (current.recordId in snapshotIds) {
                        recordDao.deactivate(current.recordId)
                    } else {
                        val tombstone = tombstoneOf(current, actorRole, artifactRef, nowIso)
                        if (updateIfVersion(recordToEntity(tombstone), current.version) != 1) {
                            throw CommitAbortException(versionConflictFailure("ROLLBACK", current.recordId, current.version, null))
                        }
                        appendRollbackAudit(tombstone.recordId, current.version, tombstone.version, tombstone.provenance.stateHash, actorRole, nowIso)
                    }
                }
                // Phase 2: write the snapshot rows back.
                for (rec in parsed.records) {
                    val existing = recordDao.getById(rec.recordId)
                    if (existing == null) {
                        recordDao.insert(recordToEntity(rec))
                    } else if (recordDao.update(recordToEntity(rec)) != 1) {
                        throw CommitAbortException(versionConflictFailure("ROLLBACK", rec.recordId, existing.version, null))
                    }
                    appendRollbackAudit(rec.recordId, existing?.version ?: 0, rec.version, rec.provenance.stateHash, actorRole, nowIso)
                }
                recordBundleSnapshotLocked(nowIso)
            }
            MemoryResult.Success(newBundleVersion)
        } catch (e: CommitAbortException) {
            MemoryResult.Failure(e.failure)
        } catch (e: SQLException) {
            if (!isConstraintError(e)) throw e
            MemoryResult.Failure(constraintFailure(e, "ROLLBACK", null))
        }
    }

    /** G1 to G4 on a staged candidate, then the commit (insert, or version-checked update) in one transaction. */
    private suspend fun runGatesAndCommit(
        candidateWithoutDigest: MemoryRecord,
        stageId: String,
        operation: MemoryStagingOperation,
        fromVersion: Int,
        isNewRecord: Boolean,
        nowIso: String,
    ): MemoryResult<MemoryRecord> {
        val (candidate, stagedJson) = sealCandidate(candidateWithoutDigest)

        stagingDao.upsert(
            MemoryStagingEntity(
                stageId = stageId,
                targetRecordId = candidate.recordId,
                operation = operation.name,
                candidateJson = stagedJson,
                gateStatus = MemoryGateStatus.PENDING.name,
                errorCode = null,
                createdAt = nowIso,
            ),
        )

        val g1 = MemoryValidationGate.validateRecordSchemaG1(candidate)
        if (g1 is MemoryResult.Failure) {
            return quarantineAndReject(stageId, candidate, operation, fromVersion, g1.failure, nowIso)
        }

        val g2 = MemoryValidationGate.validateZeroPlaceholderG2(candidate)
        if (g2 is MemoryResult.Failure) {
            return quarantineAndReject(stageId, candidate, operation, fromVersion, g2.failure, nowIso)
        }

        val prevFailedFp = lastFailedFingerprintByRecord[candidate.recordId]
        val g3 = MemoryValidationGate.validateOscillationG3(
            recordId = candidate.recordId,
            canonicalValue = candidate.value,
            status = candidate.verification.status,
            previousFailedFingerprint = prevFailedFp,
        )
        if (g3 is MemoryResult.Failure) {
            return quarantineAndReject(stageId, candidate, operation, fromVersion, g3.failure, nowIso)
        }

        val readBack = stagingDao.getById(stageId)
        val readBackBytes = readBack?.candidateJson?.toByteArray(StandardCharsets.UTF_8)
        val g4 = MemoryValidationGate.validateReadBackG4(
            stagedBytes = readBackBytes,
            expectedCandidateSha256 = MemoryCanonicalizer.sha256Hex(stagedJson),
            verification = candidate.verification,
            recordId = candidate.recordId,
        )
        if (g4 is MemoryResult.Failure) {
            return quarantineAndReject(stageId, candidate, operation, fromVersion, g4.failure, nowIso)
        }

        val commitFailure: MemoryFailure? = try {
            db.withTransaction {
                val entity = recordToEntity(candidate)
                if (isNewRecord) {
                    if (recordDao.getById(candidate.recordId) != null) {
                        throw CommitAbortException(duplicateIdFailure(operation.name, candidate.recordId))
                    }
                    if (candidate.active && recordDao.getActiveByNamespaceKey(candidate.namespace, candidate.key) != null) {
                        throw CommitAbortException(duplicateKeyFailure(operation.name, candidate.namespace, candidate.key, candidate.recordId))
                    }
                    recordDao.insert(entity)
                } else if (updateIfVersion(entity, fromVersion) != 1) {
                    val now = recordDao.getById(candidate.recordId)
                    throw CommitAbortException(
                        if (now == null) {
                            notFoundFailure(operation.name, candidate.recordId)
                        } else {
                            versionConflictFailure(operation.name, candidate.recordId, fromVersion, now.version)
                        },
                    )
                }
                stagingDao.updateGateStatus(stageId, MemoryGateStatus.PASSED.name, null)
                auditDao.append(
                    MemoryAuditLogEntity(
                        recordId = candidate.recordId,
                        operation = operation.name,
                        fromVersion = fromVersion,
                        toVersion = candidate.version,
                        stateSha25612 = candidate.provenance.stateHash.take(12),
                        actorRole = candidate.provenance.actorRole,
                        status = MemoryAuditStatus.VERIFIED.name,
                        errorCode = null,
                        timestamp = nowIso,
                    ),
                )
                recordBundleSnapshotLocked(nowIso)
            }
            null
        } catch (e: CommitAbortException) {
            e.failure
        } catch (e: SQLException) {
            if (!isConstraintError(e)) throw e
            constraintFailure(e, operation.name, candidate.recordId)
        }
        if (commitFailure != null) {
            // A lost race is not a failed state transition: keep it out of the G3 fingerprint so the
            // caller can re-read and retry the same value.
            return quarantineAndReject(stageId, candidate, operation, fromVersion, commitFailure, nowIso, recordFingerprint = false)
        }
        lastFailedFingerprintByRecord.remove(candidate.recordId)
        return MemoryResult.Success(candidate)
    }

    private suspend fun quarantineAndReject(
        stageId: String,
        candidate: MemoryRecord,
        operation: MemoryStagingOperation,
        fromVersion: Int,
        failure: MemoryFailure,
        nowIso: String,
        recordFingerprint: Boolean = true,
    ): MemoryResult<MemoryRecord> {
        if (recordFingerprint) {
            lastFailedFingerprintByRecord[candidate.recordId] = MemoryValidationGate.computeAttemptFingerprint(
                candidate.recordId,
                candidate.value,
                candidate.verification.status,
            )
        }
        stagingDao.updateGateStatus(stageId, MemoryGateStatus.QUARANTINED.name, failure.code.name)
        auditDao.append(
            MemoryAuditLogEntity(
                recordId = candidate.recordId,
                operation = operation.name,
                fromVersion = fromVersion,
                toVersion = candidate.version,
                stateSha25612 = candidate.provenance.stateHash.take(12),
                actorRole = candidate.provenance.actorRole,
                status = MemoryAuditStatus.REJECTED.name,
                errorCode = failure.code.name,
                timestamp = nowIso,
            ),
        )
        return MemoryResult.Failure(failure.copy(stageId = stageId))
    }

    /** Runs after the import transaction rolled back: one QUARANTINED staging row and one REJECTED audit row. */
    private suspend fun quarantineImport(
        failure: MemoryFailure,
        inFlight: ImportInFlight?,
        rawJson: String,
        actorRole: String,
        nowIso: String,
    ): MemoryResult<MemoryImportReport> {
        val stageId = inFlight?.stageId ?: newStageId()
        val payload = inFlight?.payload ?: rawJson
        stagingDao.upsert(
            MemoryStagingEntity(
                stageId = stageId,
                targetRecordId = inFlight?.recordId,
                operation = MemoryStagingOperation.IMPORT.name,
                candidateJson = payload,
                gateStatus = MemoryGateStatus.QUARANTINED.name,
                errorCode = failure.code.name,
                createdAt = nowIso,
            ),
        )
        auditDao.append(
            MemoryAuditLogEntity(
                recordId = inFlight?.recordId ?: "mem_import_batch",
                operation = MemoryStagingOperation.IMPORT.name,
                fromVersion = 0,
                toVersion = 0,
                stateSha25612 = MemoryCanonicalizer.sha256_12(payload),
                actorRole = actorRole,
                status = MemoryAuditStatus.REJECTED.name,
                errorCode = failure.code.name,
                timestamp = nowIso,
            ),
        )
        return MemoryResult.Failure(failure.copy(stageId = stageId))
    }

    private suspend fun recordBundleSnapshotLocked(nowIso: String): Long {
        val activeRecords = recordDao.listActive().map(::entityToRecord)
        val bundleId = "bnd_" + uuidHexGenerator().take(16)
        val bundle = MemoryCanonicalizer.buildExportBundle(activeRecords, nowIso, bundleId)
        val snapshotJson = MemoryCanonicalizer.encodeBundle(bundle)
        return bundleDao.insert(
            MemoryBundleVersionEntity(
                schemaVersion = bundle.schemaVersion,
                bundleSha256 = bundle.bundleSha256,
                recordCount = bundle.recordCount,
                snapshotJson = snapshotJson,
                createdAt = nowIso,
            ),
        )
    }

    private suspend fun updateIfVersion(entity: MemoryRecordEntity, expectedVersion: Int): Int =
        recordDao.updateIfVersion(
            recordId = entity.recordId,
            expectedVersion = expectedVersion,
            namespace = entity.namespace,
            key = entity.key,
            valueJson = entity.valueJson,
            newVersion = entity.version,
            active = entity.active,
            tagsJson = entity.tagsJson,
            ttlSeconds = entity.ttlSeconds,
            provenanceJson = entity.provenanceJson,
            verificationJson = entity.verificationJson,
            updatedAt = entity.updatedAt,
        )

    private suspend fun appendImportAudit(
        recordId: String,
        fromVersion: Int,
        toVersion: Int,
        stateHash: String,
        actorRole: String,
        nowIso: String,
    ) {
        auditDao.append(
            MemoryAuditLogEntity(
                recordId = recordId,
                operation = MemoryStagingOperation.IMPORT.name,
                fromVersion = fromVersion,
                toVersion = toVersion,
                stateSha25612 = stateHash.take(12),
                actorRole = actorRole,
                status = MemoryAuditStatus.VERIFIED.name,
                errorCode = null,
                timestamp = nowIso,
            ),
        )
    }

    private suspend fun appendRollbackAudit(
        recordId: String,
        fromVersion: Int,
        toVersion: Int,
        stateHash: String,
        actorRole: String,
        nowIso: String,
    ) {
        auditDao.append(
            MemoryAuditLogEntity(
                recordId = recordId,
                operation = MemoryStagingOperation.ROLLBACK.name,
                fromVersion = fromVersion,
                toVersion = toVersion,
                stateSha25612 = stateHash.take(12),
                actorRole = actorRole,
                status = MemoryAuditStatus.ROLLED_BACK.name,
                errorCode = null,
                timestamp = nowIso,
            ),
        )
    }

    /** The draft as a record with valid placeholder system fields, so G1 and G2 judge only what the user typed. */
    private fun preflightRecord(
        recordId: String,
        namespace: String,
        key: String,
        value: JsonElement,
        tags: List<String>,
        ttlSeconds: Int?,
        nowIso: String,
    ) = MemoryRecord(
        recordId = recordId,
        namespace = namespace,
        key = key,
        value = value,
        version = 1,
        active = true,
        tags = tags,
        ttlSeconds = ttlSeconds,
        provenance = MemoryProvenance(
            sourceType = MemorySourceType.EXPLICIT_USER_INPUT,
            sourceRef = "memory_editor",
            actorRole = "user",
            stateHash = ZERO_SHA256,
        ),
        verification = MemoryVerificationReceipt(
            status = MemoryVerificationStatus.VERIFIED,
            artifactRef = "sqlite://lattice-edge.db/memory_staging_buffer/preflight",
            sha256 = ZERO_SHA256,
            verifiedAt = nowIso,
        ),
        createdAt = nowIso,
        updatedAt = nowIso,
    )

    /** Parses the editor text as one JSON value, or null when it is blank, malformed or nested too deep. */
    private fun parseDraftValue(text: String): JsonElement? {
        if (text.isBlank()) return null
        if (MemoryCanonicalizer.jsonTextNestingExceeds(text, MemoryValidationGate.MAX_VALUE_DEPTH)) return null
        val el = try {
            MemoryCanonicalizer.strictJson.parseToJsonElement(text)
        } catch (_: Exception) {
            return null
        }
        return if (el is JsonNull) null else el
    }

    /** [current] as a tombstone: version + 1, inactive, recomputed state hash and a sealed local receipt. */
    private fun tombstoneOf(current: MemoryRecord, actorRole: String, artifactRef: String, nowIso: String): MemoryRecord {
        val nextVersion = current.version + 1
        val stateHash = MemoryCanonicalizer.computeRecordStateHash(
            namespace = current.namespace,
            key = current.key,
            canonicalValue = current.value,
            version = nextVersion,
            active = false,
            tags = current.tags,
            ttlSeconds = current.ttlSeconds,
        )
        val unsealed = current.copy(
            version = nextVersion,
            active = false,
            provenance = current.provenance.copy(actorRole = actorRole, stateHash = stateHash),
            verification = localReceipt(artifactRef, nowIso),
            updatedAt = nowIso,
        )
        return sealCandidate(unsealed).first
    }

    /**
     * Sets verification.sha256 to the SHA-256 of the record encoded with an all-zero sha256, and
     * returns the sealed record with its encoded JSON (what gets staged and read back by G4).
     */
    private fun sealCandidate(candidate: MemoryRecord): Pair<MemoryRecord, String> {
        val preJson = MemoryCanonicalizer.strictJson.encodeToString(
            MemoryRecord.serializer(),
            candidate.copy(verification = candidate.verification.copy(sha256 = ZERO_SHA256)),
        )
        val sealed = candidate.copy(
            verification = candidate.verification.copy(sha256 = MemoryCanonicalizer.sha256Hex(preJson)),
        )
        return sealed to MemoryCanonicalizer.strictJson.encodeToString(MemoryRecord.serializer(), sealed)
    }

    private fun localReceipt(artifactRef: String, nowIso: String) = MemoryVerificationReceipt(
        status = MemoryVerificationStatus.VERIFIED,
        artifactRef = artifactRef,
        sha256 = "",
        verifiedAt = nowIso,
    )

    private fun stagingArtifactRef(stageId: String) = "sqlite://lattice-edge.db/memory_staging_buffer/$stageId"

    private fun newStageId() = "stg_" + uuidHexGenerator().take(16)

    private fun stateHashOf(r: MemoryRecord): String = MemoryCanonicalizer.computeRecordStateHash(
        namespace = r.namespace,
        key = r.key,
        canonicalValue = r.value,
        version = r.version,
        active = r.active,
        tags = r.tags,
        ttlSeconds = r.ttlSeconds,
    )

    private fun notFoundFailure(stage: String, recordId: String) =
        MemoryFailure(MemoryErrorCode.ERR_RECORD_NOT_FOUND, stage, "Record not found: $recordId", recordId = recordId)

    private fun inactiveFailure(stage: String, recordId: String) =
        MemoryFailure(MemoryErrorCode.ERR_RECORD_NOT_FOUND, stage, "Record is a tombstone: $recordId", recordId = recordId)

    private fun versionConflictFailure(stage: String, recordId: String, expected: Int, current: Int?) =
        MemoryFailure(
            MemoryErrorCode.ERR_VERSION_CONFLICT,
            stage,
            "Version conflict for $recordId: expected $expected, current ${current ?: "changed"}",
            recordId = recordId,
        )

    private fun duplicateIdFailure(stage: String, recordId: String) =
        MemoryFailure(MemoryErrorCode.ERR_DUPLICATE_RECORD_ID, stage, "Duplicate record_id: $recordId", recordId = recordId)

    private fun duplicateKeyFailure(stage: String, namespace: String, key: String, recordId: String) =
        MemoryFailure(
            MemoryErrorCode.ERR_DUPLICATE_RECORD_KEY,
            stage,
            "Active record already exists for ($namespace, $key)",
            recordId = recordId,
        )

    /**
     * SQLite constraint errors (SQLiteConstraintException, or a wrapper whose message names the
     * SQLITE_CONSTRAINT result code). Other SQL errors are not ours to map and are rethrown.
     */
    private fun isConstraintError(e: SQLException): Boolean =
        e is SQLiteConstraintException ||
            e.message?.contains("constraint", ignoreCase = true) == true ||
            e.message?.contains(MemoryErrorCode.ERR_DUPLICATE_RECORD_KEY.name) == true

    /** The (namespace, key) triggers raise ERR_DUPLICATE_RECORD_KEY; anything else here is the record_id primary key. */
    private fun constraintFailure(e: SQLException, stage: String, recordId: String?): MemoryFailure {
        val isKey = e.message?.contains(MemoryErrorCode.ERR_DUPLICATE_RECORD_KEY.name) == true
        return MemoryFailure(
            code = if (isKey) MemoryErrorCode.ERR_DUPLICATE_RECORD_KEY else MemoryErrorCode.ERR_DUPLICATE_RECORD_ID,
            stage = stage,
            message = if (isKey) "Another active record holds this (namespace, key)" else "record_id already exists",
            recordId = recordId,
        )
    }

    private fun parseInstantOrNull(value: String): Instant? = try {
        OffsetDateTime.parse(value).toInstant()
    } catch (_: DateTimeParseException) {
        null
    }

    private fun recordToEntity(r: MemoryRecord): MemoryRecordEntity = MemoryRecordEntity(
        recordId = r.recordId,
        namespace = r.namespace,
        key = r.key,
        valueJson = MemoryCanonicalizer.canonicalJsonString(r.value),
        version = r.version,
        active = r.active,
        tagsJson = MemoryCanonicalizer.strictJson.encodeToString(ListSerializer(String.serializer()), r.tags),
        ttlSeconds = r.ttlSeconds,
        provenanceJson = MemoryCanonicalizer.strictJson.encodeToString(MemoryProvenance.serializer(), r.provenance),
        verificationJson = MemoryCanonicalizer.strictJson.encodeToString(MemoryVerificationReceipt.serializer(), r.verification),
        createdAt = r.createdAt,
        updatedAt = r.updatedAt,
    )

    private fun entityToRecord(e: MemoryRecordEntity): MemoryRecord = MemoryRecord(
        recordId = e.recordId,
        namespace = e.namespace,
        key = e.key,
        value = MemoryCanonicalizer.strictJson.parseToJsonElement(e.valueJson),
        version = e.version,
        active = e.active,
        tags = MemoryCanonicalizer.strictJson.decodeFromString(ListSerializer(String.serializer()), e.tagsJson),
        ttlSeconds = e.ttlSeconds,
        provenance = MemoryCanonicalizer.strictJson.decodeFromString(MemoryProvenance.serializer(), e.provenanceJson),
        verification = MemoryCanonicalizer.strictJson.decodeFromString(MemoryVerificationReceipt.serializer(), e.verificationJson),
        createdAt = e.createdAt,
        updatedAt = e.updatedAt,
    )

    private fun isExpired(record: MemoryRecord, now: Instant): Boolean {
        val ttl = record.ttlSeconds ?: return false
        val updated = OffsetDateTime.parse(record.updatedAt).toInstant()
        return updated.plusSeconds(ttl.toLong()).isBefore(now)
    }

    private fun formatUtc(instant: Instant): String =
        DateTimeFormatter.ISO_OFFSET_DATE_TIME.format(instant.atOffset(ZoneOffset.UTC))

    private companion object {
        val ZERO_SHA256: String = "0".repeat(64)

        /** Ids per DELETE, well under SQLite's bound-parameter limit. */
        const val PURGE_CHUNK = 500

        /** Record id used for a new record's draft in [preflight]; matches the record_id pattern. */
        const val PREFLIGHT_RECORD_ID = "mem_preflight_draft"
    }
}

/**
 * Proof that the user confirmed a purge in the Memory Store's own dialog (MemoryPurgeDialog), so
 * [MemoryStoreRepository.purge] may log a pre-approved receipt instead of prompting again. Only the
 * Memory Store UI makes one, right after that dialog; tools and model paths must not.
 */
class InAppPurgeConfirmation internal constructor()
