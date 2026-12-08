package dev.lattice.edge.data.memory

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
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import java.nio.charset.StandardCharsets
import java.time.Instant
import java.time.OffsetDateTime
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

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

    fun observeActive(): Flow<List<MemoryRecord>> =
        recordDao.observeActive().map { entities ->
            val now = clock()
            entities.map(::entityToRecord).filter { !isExpired(it, now) }
        }

    suspend fun create(request: MemoryCreateRequest): MemoryResult<MemoryRecord> {
        val nowIso = formatUtc(clock())
        val recordId = "mem_" + uuidHexGenerator().take(16)
        val stageId = "stg_" + uuidHexGenerator().take(16)

        if (recordDao.getById(recordId) != null) {
            return MemoryResult.Failure(
                MemoryFailure(MemoryErrorCode.ERR_DUPLICATE_RECORD_ID, "CREATE", "Duplicate record_id: $recordId", recordId = recordId),
            )
        }
        if (recordDao.getActiveByNamespaceKey(request.namespace, request.key) != null) {
            return MemoryResult.Failure(
                MemoryFailure(
                    MemoryErrorCode.ERR_DUPLICATE_RECORD_KEY,
                    "CREATE",
                    "Active record already exists for (${request.namespace}, ${request.key})",
                    recordId = recordId,
                ),
            )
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
            verification = MemoryVerificationReceipt(
                status = MemoryVerificationStatus.VERIFIED,
                artifactRef = "sqlite://lattice-edge.db/memory_staging_buffer/$stageId",
                sha256 = "",
                verifiedAt = nowIso,
            ),
            createdAt = nowIso,
            updatedAt = nowIso,
        )

        return runFiveStageGateAndCommit(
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
            ?: return MemoryResult.Failure(
                MemoryFailure(MemoryErrorCode.ERR_RECORD_NOT_FOUND, "UPDATE", "Record not found: ${request.recordId}", recordId = request.recordId),
            )
        val current = entityToRecord(existingEntity)
        if (current.version != request.expectedVersion) {
            return MemoryResult.Failure(
                MemoryFailure(
                    MemoryErrorCode.ERR_VERSION_CONFLICT,
                    "UPDATE",
                    "Version conflict for ${request.recordId}: expected ${request.expectedVersion}, current ${current.version}",
                    recordId = request.recordId,
                ),
            )
        }

        val nowIso = formatUtc(clock())
        val nextVersion = current.version + 1
        val stageId = "stg_" + uuidHexGenerator().take(16)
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
            verification = MemoryVerificationReceipt(
                status = MemoryVerificationStatus.VERIFIED,
                artifactRef = "sqlite://lattice-edge.db/memory_staging_buffer/$stageId",
                sha256 = "",
                verifiedAt = nowIso,
            ),
            updatedAt = nowIso,
        )

        return runFiveStageGateAndCommit(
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
            ?: return MemoryResult.Failure(
                MemoryFailure(MemoryErrorCode.ERR_RECORD_NOT_FOUND, "MANUAL_EDIT", "Record not found: $recordId", recordId = recordId),
            )
        val current = entityToRecord(existingEntity)
        if (current.version != expectedVersion) {
            return MemoryResult.Failure(
                MemoryFailure(
                    MemoryErrorCode.ERR_VERSION_CONFLICT,
                    "MANUAL_EDIT",
                    "Version conflict for $recordId: expected $expectedVersion, current ${current.version}",
                    recordId = recordId,
                ),
            )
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
            ?: return MemoryResult.Failure(
                MemoryFailure(MemoryErrorCode.ERR_RECORD_NOT_FOUND, "MANUAL_EDIT", "Record not found: ${request.recordId}", recordId = request.recordId),
            )
        val current = entityToRecord(existingEntity)
        if (current.version != request.expectedVersion) {
            return MemoryResult.Failure(
                MemoryFailure(
                    MemoryErrorCode.ERR_VERSION_CONFLICT,
                    "MANUAL_EDIT",
                    "Version conflict for ${request.recordId}: expected ${request.expectedVersion}, current ${current.version}",
                    recordId = request.recordId,
                ),
            )
        }

        if (current.active && (request.namespace != current.namespace || request.key != current.key)) {
            val conflict = recordDao.getActiveByNamespaceKey(request.namespace, request.key)
            if (conflict != null && conflict.recordId != current.recordId) {
                return MemoryResult.Failure(
                    MemoryFailure(
                        MemoryErrorCode.ERR_DUPLICATE_RECORD_KEY,
                        "MANUAL_EDIT",
                        "Active record already exists for (${request.namespace}, ${request.key})",
                        recordId = request.recordId,
                    ),
                )
            }
        }

        val nowIso = formatUtc(clock())
        val nextVersion = current.version + 1
        val stageId = "stg_" + uuidHexGenerator().take(16)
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
            verification = MemoryVerificationReceipt(
                status = MemoryVerificationStatus.VERIFIED,
                artifactRef = "sqlite://lattice-edge.db/memory_staging_buffer/$stageId",
                sha256 = "",
                verifiedAt = nowIso,
            ),
            updatedAt = nowIso,
        )

        return runFiveStageGateAndCommit(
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
            ?: return MemoryResult.Failure(
                MemoryFailure(MemoryErrorCode.ERR_RECORD_NOT_FOUND, "DELETE", "Record not found: $recordId", recordId = recordId),
            )
        val current = entityToRecord(existingEntity)
        if (current.version != expectedVersion) {
            return MemoryResult.Failure(
                MemoryFailure(
                    MemoryErrorCode.ERR_VERSION_CONFLICT,
                    "DELETE",
                    "Version conflict for $recordId: expected $expectedVersion, current ${current.version}",
                    recordId = recordId,
                ),
            )
        }

        val nowIso = formatUtc(clock())
        val nextVersion = current.version + 1
        val stageId = "stg_" + uuidHexGenerator().take(16)
        val stateHash = MemoryCanonicalizer.computeRecordStateHash(
            namespace = current.namespace,
            key = current.key,
            canonicalValue = current.value,
            version = nextVersion,
            active = false,
            tags = current.tags,
            ttlSeconds = current.ttlSeconds,
        )
        val candidate = current.copy(
            version = nextVersion,
            active = false,
            provenance = current.provenance.copy(actorRole = actorRole, stateHash = stateHash),
            verification = MemoryVerificationReceipt(
                status = MemoryVerificationStatus.VERIFIED,
                artifactRef = "sqlite://lattice-edge.db/memory_staging_buffer/$stageId",
                sha256 = "",
                verifiedAt = nowIso,
            ),
            updatedAt = nowIso,
        )

        return runFiveStageGateAndCommit(
            candidateWithoutDigest = candidate,
            stageId = stageId,
            operation = MemoryStagingOperation.DELETE,
            fromVersion = current.version,
            isNewRecord = false,
            nowIso = nowIso,
        )
    }

    suspend fun hardPurgeTombstones(
        retentionCutoffIso: String,
        actorRole: String,
        sessionId: String = "default",
    ): MemoryResult<Int> {
        val outcome = broker.confirmWithOutcome(
            tool = "memory_hard_purge",
            summary = "Hard-purge inactive memory tombstones updated before $retentionCutoffIso",
            sessionId = sessionId,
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
            val count = recordDao.purgeTombstonesBefore(retentionCutoffIso)
            auditDao.append(
                MemoryAuditLogEntity(
                    recordId = "mem_purge_batch",
                    operation = MemoryStagingOperation.DELETE.name,
                    fromVersion = 0,
                    toVersion = 0,
                    stateSha25612 = MemoryCanonicalizer.sha256_12("purge:$retentionCutoffIso:$count"),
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
        var quarantinedRecordId: String? = null
        var quarantinedPayload: String? = null
        var quarantinedStageId: String? = null

        try {
            val bundleVersion = db.withTransaction {
                for (rec in parsed.records) {
                    val stageId = "stg_" + uuidHexGenerator().take(16)
                    val stagedJson = MemoryCanonicalizer.strictJson.encodeToString(MemoryRecord.serializer(), rec)

                    val g1 = MemoryValidationGate.validateRecordSchemaG1(rec)
                    if (g1 is MemoryResult.Failure) {
                        quarantinedStageId = stageId
                        quarantinedRecordId = rec.recordId
                        quarantinedPayload = stagedJson
                        throw AbortImportTransactionException(g1.failure.copy(stageId = stageId))
                    }
                    val g2 = MemoryValidationGate.validateZeroPlaceholderG2(rec)
                    if (g2 is MemoryResult.Failure) {
                        quarantinedStageId = stageId
                        quarantinedRecordId = rec.recordId
                        quarantinedPayload = stagedJson
                        throw AbortImportTransactionException(g2.failure.copy(stageId = stageId))
                    }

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
                    val expectedSha = MemoryCanonicalizer.sha256Hex(stagedJson)
                    val g4 = MemoryValidationGate.validateReadBackG4(
                        stagedBytes = readBack?.candidateJson?.toByteArray(StandardCharsets.UTF_8),
                        expectedCandidateSha256 = expectedSha,
                        verification = rec.verification,
                        recordId = rec.recordId,
                    )
                    if (g4 is MemoryResult.Failure) {
                        quarantinedStageId = stageId
                        quarantinedRecordId = rec.recordId
                        quarantinedPayload = stagedJson
                        throw AbortImportTransactionException(g4.failure.copy(stageId = stageId))
                    }

                    val existingById = recordDao.getById(rec.recordId)?.let(::entityToRecord)
                    val existingByNsKey = if (rec.active) {
                        recordDao.getActiveByNamespaceKey(rec.namespace, rec.key)?.let(::entityToRecord)
                    } else {
                        null
                    }
                    val existing = existingById ?: existingByNsKey

                    if (existing != null) {
                        when (conflictPolicy) {
                            MemoryImportConflictPolicy.REJECT_ON_CONFLICT -> {
                                quarantinedStageId = stageId
                                quarantinedRecordId = rec.recordId
                                quarantinedPayload = stagedJson
                                throw AbortImportTransactionException(
                                    MemoryFailure(
                                        MemoryErrorCode.ERR_IMPORT_CONFLICT,
                                        "IMPORT",
                                        "Conflict on record_id=${rec.recordId} or (${rec.namespace}, ${rec.key})",
                                        stageId = stageId,
                                        recordId = rec.recordId,
                                    ),
                                )
                            }
                            MemoryImportConflictPolicy.SKIP_IDENTICAL -> {
                                if (existing.recordId == rec.recordId && existing.provenance.stateHash == rec.provenance.stateHash) {
                                    stagingDao.updateGateStatus(stageId, MemoryGateStatus.PASSED.name, null)
                                    skippedCount++
                                    continue
                                } else {
                                    quarantinedStageId = stageId
                                    quarantinedRecordId = rec.recordId
                                    quarantinedPayload = stagedJson
                                    throw AbortImportTransactionException(
                                        MemoryFailure(
                                            MemoryErrorCode.ERR_IMPORT_CONFLICT,
                                            "IMPORT",
                                            "Non-identical conflict on ${rec.recordId} under SKIP_IDENTICAL",
                                            stageId = stageId,
                                            recordId = rec.recordId,
                                        ),
                                    )
                                }
                            }
                            MemoryImportConflictPolicy.OVERWRITE_IF_NEWER_VERSION -> {
                                if (rec.version > existing.version) {
                                    recordDao.update(recordToEntity(rec))
                                    stagingDao.updateGateStatus(stageId, MemoryGateStatus.PASSED.name, null)
                                    auditDao.append(
                                        MemoryAuditLogEntity(
                                            recordId = rec.recordId,
                                            operation = MemoryStagingOperation.IMPORT.name,
                                            fromVersion = existing.version,
                                            toVersion = rec.version,
                                            stateSha25612 = rec.provenance.stateHash.take(12),
                                            actorRole = actorRole,
                                            status = MemoryAuditStatus.VERIFIED.name,
                                            errorCode = null,
                                            timestamp = nowIso,
                                        ),
                                    )
                                    overwrittenCount++
                                } else {
                                    stagingDao.updateGateStatus(stageId, MemoryGateStatus.PASSED.name, null)
                                    skippedCount++
                                }
                            }
                        }
                    } else {
                        recordDao.insert(recordToEntity(rec))
                        stagingDao.updateGateStatus(stageId, MemoryGateStatus.PASSED.name, null)
                        auditDao.append(
                            MemoryAuditLogEntity(
                                recordId = rec.recordId,
                                operation = MemoryStagingOperation.IMPORT.name,
                                fromVersion = 0,
                                toVersion = rec.version,
                                stateSha25612 = rec.provenance.stateHash.take(12),
                                actorRole = actorRole,
                                status = MemoryAuditStatus.VERIFIED.name,
                                errorCode = null,
                                timestamp = nowIso,
                            ),
                        )
                        importedCount++
                    }
                }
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
            val qStageId = quarantinedStageId ?: ("stg_" + uuidHexGenerator().take(16))
            stagingDao.upsert(
                MemoryStagingEntity(
                    stageId = qStageId,
                    targetRecordId = quarantinedRecordId,
                    operation = MemoryStagingOperation.IMPORT.name,
                    candidateJson = quarantinedPayload ?: rawJson,
                    gateStatus = MemoryGateStatus.QUARANTINED.name,
                    errorCode = abort.failure.code.name,
                    createdAt = nowIso,
                ),
            )
            auditDao.append(
                MemoryAuditLogEntity(
                    recordId = quarantinedRecordId ?: "mem_import_batch",
                    operation = MemoryStagingOperation.IMPORT.name,
                    fromVersion = 0,
                    toVersion = 0,
                    stateSha25612 = MemoryCanonicalizer.sha256_12(quarantinedPayload ?: rawJson),
                    actorRole = actorRole,
                    status = MemoryAuditStatus.REJECTED.name,
                    errorCode = abort.failure.code.name,
                    timestamp = nowIso,
                ),
            )
            return MemoryResult.Failure(abort.failure)
        }
    }

    suspend fun rollbackToBundleVersion(bundleVersion: Long, actorRole: String): MemoryResult<Long> {
        val target = bundleDao.getByVersion(bundleVersion)
            ?: return MemoryResult.Failure(
                MemoryFailure(MemoryErrorCode.ERR_RECORD_NOT_FOUND, "ROLLBACK", "Bundle version not found: $bundleVersion"),
            )
        val parsed = when (val res = MemoryCanonicalizer.parseAndVerifyBundle(target.snapshotJson)) {
            is MemoryResult.Failure -> return res
            is MemoryResult.Success -> res.value
        }

        val nowIso = formatUtc(clock())
        val newBundleVersion = db.withTransaction {
            recordDao.deleteAll()
            for (rec in parsed.records) {
                recordDao.insert(recordToEntity(rec))
                auditDao.append(
                    MemoryAuditLogEntity(
                        recordId = rec.recordId,
                        operation = MemoryStagingOperation.IMPORT.name,
                        fromVersion = 0,
                        toVersion = rec.version,
                        stateSha25612 = rec.provenance.stateHash.take(12),
                        actorRole = actorRole,
                        status = MemoryAuditStatus.ROLLED_BACK.name,
                        errorCode = null,
                        timestamp = nowIso,
                    ),
                )
            }
            recordBundleSnapshotLocked(nowIso)
        }
        return MemoryResult.Success(newBundleVersion)
    }

    private suspend fun runFiveStageGateAndCommit(
        candidateWithoutDigest: MemoryRecord,
        stageId: String,
        operation: MemoryStagingOperation,
        fromVersion: Int,
        isNewRecord: Boolean,
        nowIso: String,
    ): MemoryResult<MemoryRecord> {
        val preJson = MemoryCanonicalizer.strictJson.encodeToString(
            MemoryRecord.serializer(),
            candidateWithoutDigest.copy(
                verification = candidateWithoutDigest.verification.copy(sha256 = "0".repeat(64)),
            ),
        )
        val candidateDigest = MemoryCanonicalizer.sha256Hex(preJson)
        val candidate = candidateWithoutDigest.copy(
            verification = candidateWithoutDigest.verification.copy(sha256 = candidateDigest),
        )
        val stagedJson = MemoryCanonicalizer.strictJson.encodeToString(MemoryRecord.serializer(), candidate)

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
        val expectedStagedSha = MemoryCanonicalizer.sha256Hex(stagedJson)
        val g4 = MemoryValidationGate.validateReadBackG4(
            stagedBytes = readBackBytes,
            expectedCandidateSha256 = expectedStagedSha,
            verification = candidate.verification.copy(sha256 = expectedStagedSha),
            recordId = candidate.recordId,
        )
        if (g4 is MemoryResult.Failure) {
            return quarantineAndReject(stageId, candidate, operation, fromVersion, g4.failure, nowIso)
        }

        db.withTransaction {
            val entity = recordToEntity(candidate)
            if (isNewRecord) {
                recordDao.insert(entity)
            } else {
                recordDao.update(entity)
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
    ): MemoryResult<MemoryRecord> {
        val fp = MemoryValidationGate.computeAttemptFingerprint(
            candidate.recordId,
            candidate.value,
            candidate.verification.status,
        )
        lastFailedFingerprintByRecord[candidate.recordId] = fp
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
}
