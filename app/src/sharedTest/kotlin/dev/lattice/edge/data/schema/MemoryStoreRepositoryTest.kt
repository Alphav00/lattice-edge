package dev.lattice.edge.data.schema

import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.lattice.edge.data.ALL_MIGRATIONS
import dev.lattice.edge.data.AppDatabase
import dev.lattice.edge.data.memory.MemoryCheck
import dev.lattice.edge.data.memory.MemoryCheckState
import dev.lattice.edge.data.memory.InAppPurgeConfirmation
import dev.lattice.edge.data.memory.MemoryExpiry
import dev.lattice.edge.data.memory.MemoryRemovedState
import dev.lattice.edge.data.memory.MemoryStoreRepository
import dev.lattice.edge.memory.MemoryAuditStatus
import dev.lattice.edge.memory.MemoryCanonicalizer
import dev.lattice.edge.memory.MemoryCreateRequest
import dev.lattice.edge.memory.MemoryErrorCode
import dev.lattice.edge.memory.MemoryGateStatus
import dev.lattice.edge.memory.MemoryImportConflictPolicy
import dev.lattice.edge.memory.MemoryManualEditRequest
import dev.lattice.edge.memory.MemoryRecord
import dev.lattice.edge.memory.MemoryResult
import dev.lattice.edge.memory.MemorySourceType
import dev.lattice.edge.memory.MemoryStagingOperation
import dev.lattice.edge.memory.MemoryUpdateRequest
import dev.lattice.edge.memory.MemoryVerificationStatus
import dev.lattice.edge.tools.ConfirmationBroker
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.time.Duration
import java.time.Instant

/**
 * MemoryStoreRepository against a real Room database (issue #124, PR 140 review blockers 1 to 3).
 * Runs with the Room migration tests: Robolectric in CI (`-ProomMigrationTests`, package
 * dev.lattice.edge.data.schema) and as an instrumented test on the Pixel.
 *
 * Test database names: on the Pixel this runs inside the app's process and deletes its databases
 * before and after each test, so the names must never be `lattice-edge.db` or `lattice_ime.db`.
 * The init block refuses such a name before any file is touched; nothing here calls AppDatabase.build.
 */
@RunWith(AndroidJUnit4::class)
class MemoryStoreRepositoryTest {
    init {
        require(DB_NAME !in REAL_DB_NAMES) { "Test database name $DB_NAME is a real app database" }
        require(PEER_DB_NAME !in REAL_DB_NAMES) { "Test database name $PEER_DB_NAME is a real app database" }
    }

    private val targetContext get() = InstrumentationRegistry.getInstrumentation().targetContext

    private lateinit var db: AppDatabase
    private lateinit var peerDb: AppDatabase
    private lateinit var repo: MemoryStoreRepository
    private lateinit var peerRepo: MemoryStoreRepository

    /** Store without a confirmation UI: the broker answers NO_UI, so confirmed operations are refused. */
    private lateinit var unconfirmedRepo: MemoryStoreRepository

    private var now: Instant = T0

    /** Runs once, at the next clock read: simulates another writer committing between a caller's read and its commit. */
    private var beforeNextClockRead: (() -> Unit)? = null

    private val clock: () -> Instant = {
        val hook = beforeNextClockRead
        beforeNextClockRead = null
        hook?.invoke()
        now
    }

    @Before fun setUp() {
        targetContext.deleteDatabase(DB_NAME)
        targetContext.deleteDatabase(PEER_DB_NAME)
        db = openDb(DB_NAME)
        peerDb = openDb(PEER_DB_NAME)
        val confirmingBroker = ConfirmationBroker(allowNonInteractiveBypass = true)
        repo = MemoryStoreRepository(db, confirmingBroker, clock)
        peerRepo = MemoryStoreRepository(peerDb, confirmingBroker, clock)
        unconfirmedRepo = MemoryStoreRepository(db, ConfirmationBroker(), clock)
    }

    @After fun tearDown() {
        db.close()
        peerDb.close()
        targetContext.deleteDatabase(DB_NAME)
        targetContext.deleteDatabase(PEER_DB_NAME)
    }

    @Test fun test_database_names_are_not_real_app_databases() {
        assertFalse(DB_NAME in REAL_DB_NAMES)
        assertFalse(PEER_DB_NAME in REAL_DB_NAMES)
    }

    @Test fun create_writes_record_staging_audit_and_snapshot() = runBlocking<Unit> {
        val rec = repo.create(createRequest()).ok()
        assertEquals(1, rec.version)
        assertTrue(rec.active)
        assertEquals(JsonPrimitive("dark"), rec.value)
        assertTrue(rec.verification.sha256.matches(Regex("^[a-f0-9]{64}$")))
        assertEquals(rec, repo.get(rec.recordId).ok())
        assertEquals(listOf(rec.recordId), repo.list().map { it.recordId })

        val audit = db.memoryAuditLogDao().listAll().single()
        assertEquals(MemoryStagingOperation.CREATE.name, audit.operation)
        assertEquals(0, audit.fromVersion)
        assertEquals(1, audit.toVersion)
        assertEquals(MemoryAuditStatus.VERIFIED.name, audit.status)
        val stageId = rec.verification.artifactRef.substringAfterLast('/')
        assertEquals(MemoryGateStatus.PASSED.name, db.memoryStagingDao().getById(stageId)!!.gateStatus)
        assertEquals(1, db.memoryBundleVersionDao().listAll().size)
    }

    @Test fun update_bumps_version_and_appends_audit() = runBlocking<Unit> {
        val rec = repo.create(createRequest()).ok()
        val updated = repo.update(updateRequest(rec.recordId, 1, "light")).ok()
        assertEquals(2, updated.version)
        assertEquals(JsonPrimitive("light"), repo.get(rec.recordId).ok().value)
        assertNotEquals(rec.provenance.stateHash, updated.provenance.stateHash)
        val audit = db.memoryAuditLogDao().listAll().last()
        assertEquals(MemoryStagingOperation.UPDATE.name, audit.operation)
        assertEquals(1, audit.fromVersion)
        assertEquals(2, audit.toVersion)
    }

    @Test fun second_writer_with_the_same_version_gets_a_conflict() = runBlocking<Unit> {
        val rec = repo.create(createRequest()).ok()
        // Both writers read version 1; the first commits.
        repo.update(updateRequest(rec.recordId, 1, "light")).ok()
        val second = repo.update(updateRequest(rec.recordId, 1, "blue"))
        assertEquals(MemoryErrorCode.ERR_VERSION_CONFLICT, second.failureCode())

        val stored = repo.get(rec.recordId).ok()
        assertEquals(2, stored.version)
        assertEquals(JsonPrimitive("light"), stored.value)
        val updates = db.memoryAuditLogDao().listAll().filter {
            it.operation == MemoryStagingOperation.UPDATE.name && it.status == MemoryAuditStatus.VERIFIED.name
        }
        assertEquals(1, updates.size)
    }

    /** The version check is part of the commit: a writer that commits after the caller's read wins. */
    @Test fun version_check_is_enforced_inside_the_commit() = runBlocking<Unit> {
        val rec = repo.create(createRequest()).ok()
        beforeNextClockRead = { rawSql("UPDATE memory_records SET version = 2 WHERE record_id = ?", rec.recordId) }

        val lost = repo.update(updateRequest(rec.recordId, 1, "light"))
        assertEquals(MemoryErrorCode.ERR_VERSION_CONFLICT, lost.failureCode())
        val stored = repo.get(rec.recordId).ok()
        assertEquals(2, stored.version)
        assertEquals(JsonPrimitive("dark"), stored.value)
        val stageId = (lost as MemoryResult.Failure).failure.stageId!!
        val staged = db.memoryStagingDao().getById(stageId)!!
        assertEquals(MemoryGateStatus.QUARANTINED.name, staged.gateStatus)
        assertEquals(MemoryErrorCode.ERR_VERSION_CONFLICT.name, staged.errorCode)

        // Re-read and retry the same value: a lost race is not a G3 oscillation.
        val retried = repo.update(updateRequest(rec.recordId, 2, "light")).ok()
        assertEquals(3, retried.version)
    }

    @Test fun duplicate_active_key_is_rejected_and_a_tombstone_frees_it() = runBlocking<Unit> {
        val first = repo.create(createRequest()).ok()
        assertEquals(MemoryErrorCode.ERR_DUPLICATE_RECORD_KEY, repo.create(createRequest(value = "blue")).failureCode())
        assertEquals(1, repo.list().size)

        repo.softDelete(first.recordId, 1, "user").ok()
        val second = repo.create(createRequest(value = "blue")).ok()
        assertEquals(listOf(second.recordId), repo.list().map { it.recordId })
    }

    /** A key taken between the caller's check and its commit hits the trigger; that must come back as a result. */
    @Test fun constraint_error_at_commit_is_returned_as_a_failure() = runBlocking<Unit> {
        val rec = repo.create(createRequest(key = "font")).ok()
        beforeNextClockRead = {
            rawSql(
                "INSERT INTO memory_records (`record_id`, `namespace`, `key`, `value_json`, `active`, `provenance_json`, " +
                    "`verification_json`, `created_at`, `updated_at`) VALUES (?, 'user.prefs', 'layout', '1', 1, '{}', '{}', " +
                    "'2026-12-01T10:00:00Z', '2026-12-01T10:00:00Z')",
                "mem_otherwriter01",
            )
        }
        val moved = repo.manualEdit(manualEditRequest(rec.recordId, 1, key = "layout"))
        assertEquals(MemoryErrorCode.ERR_DUPLICATE_RECORD_KEY, moved.failureCode())
        val stored = repo.get(rec.recordId).ok()
        assertEquals("font", stored.key)
        assertEquals(1, stored.version)
    }

    @Test fun manual_edit_changes_value_and_guards_protected_fields() = runBlocking<Unit> {
        val rec = repo.create(createRequest()).ok()
        repo.create(createRequest(key = "font", value = "serif")).ok()

        val edited = JsonObject(toJsonObject(rec) + ("value" to JsonPrimitive("light")))
        val after = repo.manualEditFromJson(rec.recordId, 1, edited, actorRole = "user").ok()
        assertEquals(2, after.version)
        assertEquals(JsonPrimitive("light"), after.value)
        assertEquals(MemorySourceType.EXPLICIT_USER_INPUT, after.provenance.sourceType)

        val versionChanged = JsonObject(toJsonObject(after) + ("version" to JsonPrimitive(9)))
        assertEquals(
            MemoryErrorCode.ERR_PROTECTED_FIELD_MUTATION,
            repo.manualEditFromJson(rec.recordId, 2, versionChanged, actorRole = "user").failureCode(),
        )
        assertEquals(
            MemoryErrorCode.ERR_DUPLICATE_RECORD_KEY,
            repo.manualEdit(manualEditRequest(rec.recordId, 2, key = "font")).failureCode(),
        )
        assertEquals(
            MemoryErrorCode.ERR_VERSION_CONFLICT,
            repo.manualEdit(manualEditRequest(rec.recordId, 1, key = "layout")).failureCode(),
        )
        assertEquals(2, repo.get(rec.recordId).ok().version)
    }

    @Test fun soft_delete_leaves_a_tombstone() = runBlocking<Unit> {
        val rec = repo.create(createRequest()).ok()
        val tomb = repo.softDelete(rec.recordId, 1, "user").ok()
        assertFalse(tomb.active)
        assertEquals(2, tomb.version)

        assertEquals(MemoryErrorCode.ERR_RECORD_NOT_FOUND, repo.get(rec.recordId).failureCode())
        assertFalse(repo.get(rec.recordId, includeTombstones = true).ok().active)
        assertTrue(repo.list().isEmpty())
        assertEquals(1, repo.list(includeTombstones = true).size)
        assertEquals(MemoryErrorCode.ERR_RECORD_NOT_FOUND, repo.softDelete(rec.recordId, 2, "user").failureCode())
        assertEquals(MemoryErrorCode.ERR_RECORD_NOT_FOUND, repo.update(updateRequest(rec.recordId, 2, "light")).failureCode())
    }

    @Test fun ttl_expiry_hides_record() = runBlocking<Unit> {
        val rec = repo.create(createRequest(ttlSeconds = 60)).ok()
        assertEquals(1, repo.list().size)
        now = T0.plusSeconds(120)
        assertEquals(MemoryErrorCode.ERR_RECORD_NOT_FOUND, repo.get(rec.recordId).failureCode())
        assertTrue(repo.list().isEmpty())
        assertEquals(1, repo.list(includeTombstones = true).size)
    }

    @Test fun deep_value_is_rejected_without_crashing() = runBlocking<Unit> {
        var deep: JsonElement = JsonPrimitive("dark")
        repeat(10_000) { deep = JsonArray(listOf(deep)) }
        val res = repo.create(createRequest().copy(value = deep))
        assertEquals(MemoryErrorCode.ERR_SCHEMA_INVALID, res.failureCode())
        assertTrue(repo.list().isEmpty())
    }

    @Test fun hard_purge_compares_instants_and_validates_cutoff() = runBlocking<Unit> {
        val early = repo.create(createRequest()).ok()
        repo.softDelete(early.recordId, 1, "user").ok() // tombstone updated_at 2026-12-01T10:00:00Z
        now = T0.plus(Duration.ofDays(2))
        val late = repo.create(createRequest()).ok()
        repo.softDelete(late.recordId, 1, "user").ok() // tombstone updated_at 2026-12-03T10:00:00Z
        val live = repo.create(createRequest(key = "font")).ok()
        now = T0.plus(Duration.ofDays(3))

        assertEquals(MemoryErrorCode.ERR_SCHEMA_INVALID, repo.hardPurgeTombstones("9", "user").failureCode())
        assertEquals(MemoryErrorCode.ERR_SCHEMA_INVALID, repo.hardPurgeTombstones("2027-01-01T00:00:00Z", "user").failureCode())
        assertEquals(
            MemoryErrorCode.ERR_CONFIRMATION_REQUIRED,
            unconfirmedRepo.hardPurgeTombstones("2026-12-02T00:00:00Z", "user").failureCode(),
        )
        assertEquals(3, repo.list(includeTombstones = true).size)

        // As strings "10:00:00Z" sorts after "10:00:00.5Z"; as instants it is earlier, so it is purged.
        assertEquals(1, repo.hardPurgeTombstones("2026-12-01T10:00:00.5Z", "user").ok())
        assertEquals(MemoryErrorCode.ERR_RECORD_NOT_FOUND, repo.get(early.recordId, includeTombstones = true).failureCode())
        // An offset other than Z: 12:00:01+02:00 is 10:00:01Z, one second after the late tombstone.
        assertEquals(1, repo.hardPurgeTombstones("2026-12-03T12:00:01+02:00", "user").ok())
        assertEquals(listOf(live.recordId), repo.list(includeTombstones = true).map { it.recordId })
    }

    @Test fun import_into_empty_store_then_reject_on_conflict() = runBlocking<Unit> {
        val a = peerRepo.create(createRequest()).ok()
        peerRepo.create(createRequest(key = "font", value = "serif")).ok()
        val bundle = peerRepo.exportBundleJson()

        val report = repo.importBundle(bundle, MemoryImportConflictPolicy.REJECT_ON_CONFLICT).ok()
        assertEquals(2, report.importedCount)
        assertEquals(0, report.skippedCount)
        assertEquals(0, report.overwrittenCount)
        val imported = repo.get(a.recordId).ok()
        assertEquals(a.value, imported.value)
        assertEquals(a.provenance.stateHash, imported.provenance.stateHash)
        // The receipt is issued again by this store, not copied from the bundle.
        assertNotEquals(a.verification.artifactRef, imported.verification.artifactRef)
        assertEquals(2, importAudit(MemoryAuditStatus.VERIFIED).size)
        val snapshots = db.memoryBundleVersionDao().listAll().size

        val again = repo.importBundle(bundle, MemoryImportConflictPolicy.REJECT_ON_CONFLICT)
        assertEquals(MemoryErrorCode.ERR_IMPORT_CONFLICT, again.failureCode())
        assertEquals(1, db.memoryStagingDao().listQuarantined().size)
        assertEquals(1, importAudit(MemoryAuditStatus.REJECTED).size)
        assertEquals(2, repo.list().size)
        assertEquals(snapshots, db.memoryBundleVersionDao().listAll().size)
    }

    @Test fun import_skip_identical_skips_same_content_and_rejects_changed_content() = runBlocking<Unit> {
        val a = peerRepo.create(createRequest()).ok()
        peerRepo.create(createRequest(key = "font", value = "serif")).ok()
        val bundle = peerRepo.exportBundleJson()
        repo.importBundle(bundle).ok()

        val skipped = repo.importBundle(bundle, MemoryImportConflictPolicy.SKIP_IDENTICAL).ok()
        assertEquals(2, skipped.skippedCount)
        assertEquals(0, skipped.importedCount)

        peerRepo.update(updateRequest(a.recordId, 1, "light")).ok()
        val changed = repo.importBundle(peerRepo.exportBundleJson(), MemoryImportConflictPolicy.SKIP_IDENTICAL)
        assertEquals(MemoryErrorCode.ERR_IMPORT_CONFLICT, changed.failureCode())
        assertEquals(JsonPrimitive("dark"), repo.get(a.recordId).ok().value)
    }

    @Test fun import_overwrite_if_newer_updates_the_same_record_id() = runBlocking<Unit> {
        val x = peerRepo.create(createRequest()).ok()
        val v1Bundle = peerRepo.exportBundleJson()
        repo.importBundle(v1Bundle).ok()
        peerRepo.update(updateRequest(x.recordId, 1, "light")).ok()

        val report = repo.importBundle(peerRepo.exportBundleJson(), MemoryImportConflictPolicy.OVERWRITE_IF_NEWER_VERSION).ok()
        assertEquals(1, report.overwrittenCount)
        val stored = repo.get(x.recordId).ok()
        assertEquals(2, stored.version)
        assertEquals(JsonPrimitive("light"), stored.value)

        val older = repo.importBundle(v1Bundle, MemoryImportConflictPolicy.OVERWRITE_IF_NEWER_VERSION).ok()
        assertEquals(1, older.skippedCount)
        assertEquals(0, older.overwrittenCount)
        assertEquals(2, repo.get(x.recordId).ok().version)
    }

    /** Review blocker 1: a newer bundle record with a new record_id on an occupied (namespace, key). */
    @Test fun import_overwrite_if_newer_replaces_a_different_record_on_the_same_key() = runBlocking<Unit> {
        val x = peerRepo.create(createRequest()).ok()
        peerRepo.update(updateRequest(x.recordId, 1, "light")).ok() // x: theme, version 2
        val z = peerRepo.create(createRequest(key = "font", value = "serif")).ok() // z: font, version 1
        val y = repo.create(createRequest(value = "blue")).ok() // y: theme, version 1
        val w = repo.create(createRequest(key = "font", value = "mono")).ok() // w: font, version 1

        val report = repo.importBundle(peerRepo.exportBundleJson(), MemoryImportConflictPolicy.OVERWRITE_IF_NEWER_VERSION).ok()
        assertEquals(1, report.overwrittenCount)
        assertEquals(1, report.skippedCount)
        assertEquals(0, report.importedCount)

        val active = repo.list().associateBy { it.key }
        assertEquals(setOf("theme", "font"), active.keys)
        assertEquals(x.recordId, active.getValue("theme").recordId)
        assertEquals(2, active.getValue("theme").version)
        assertEquals(JsonPrimitive("light"), active.getValue("theme").value)
        assertEquals(w.recordId, active.getValue("font").recordId)
        assertEquals(MemoryErrorCode.ERR_RECORD_NOT_FOUND, repo.get(z.recordId, includeTombstones = true).failureCode())

        val replaced = repo.get(y.recordId, includeTombstones = true).ok()
        assertFalse(replaced.active)
        assertEquals(2, replaced.version)

        val audit = importAudit(MemoryAuditStatus.VERIFIED).map { Triple(it.recordId, it.fromVersion, it.toVersion) }
        assertEquals(listOf(Triple(y.recordId, 1, 2), Triple(x.recordId, 0, 2)), audit)
    }

    @Test fun import_rejects_state_hash_that_does_not_match_content() = runBlocking<Unit> {
        peerRepo.create(createRequest()).ok()
        val original = (MemoryCanonicalizer.parseAndVerifyBundle(peerRepo.exportBundleJson()) as MemoryResult.Success).value
        val altered = original.records.single().copy(value = JsonPrimitive("light"))
        val bundle = MemoryCanonicalizer.encodeBundle(
            MemoryCanonicalizer.buildExportBundle(listOf(altered), original.exportedAt, original.bundleId),
        )

        val res = repo.importBundle(bundle)
        assertEquals(MemoryErrorCode.ERR_BUNDLE_CHECKSUM_MISMATCH, res.failureCode())
        assertTrue(repo.list().isEmpty())
        assertEquals(1, db.memoryStagingDao().listQuarantined().size)
    }

    @Test fun import_rejects_bundle_record_that_is_not_verified() = runBlocking<Unit> {
        peerRepo.create(createRequest()).ok()
        val original = (MemoryCanonicalizer.parseAndVerifyBundle(peerRepo.exportBundleJson()) as MemoryResult.Success).value
        val rec = original.records.single()
        val unverified = rec.copy(verification = rec.verification.copy(status = MemoryVerificationStatus.UNVERIFIED))
        val bundle = MemoryCanonicalizer.encodeBundle(
            MemoryCanonicalizer.buildExportBundle(listOf(unverified), original.exportedAt, original.bundleId),
        )

        assertEquals(MemoryErrorCode.ERR_MISSING_VERIFICATION_EVIDENCE, repo.importBundle(bundle).failureCode())
        assertTrue(repo.list().isEmpty())
    }

    /** Serializer defaults would fill a missing `version` with 1 and the bundle checksum would still match. */
    @Test fun import_rejects_record_missing_a_required_field() = runBlocking<Unit> {
        peerRepo.create(createRequest()).ok()
        val root = MemoryCanonicalizer.strictJson.parseToJsonElement(peerRepo.exportBundleJson()).jsonObject
        val record = root.getValue("records").jsonArray.single().jsonObject
        val stripped = JsonObject(root + ("records" to JsonArray(listOf(JsonObject(record - "version")))))
        val bundle = MemoryCanonicalizer.strictJson.encodeToString(JsonElement.serializer(), stripped)

        val res = repo.importBundle(bundle)
        assertEquals(MemoryErrorCode.ERR_SCHEMA_INVALID, res.failureCode())
        assertTrue(repo.list().isEmpty())
    }

    @Test fun import_rejects_oversized_and_too_deep_bundles() = runBlocking<Unit> {
        val tooDeep = "[".repeat(100_000) + "]".repeat(100_000)
        val deepRes = repo.importBundle(tooDeep)
        assertEquals(MemoryErrorCode.ERR_SCHEMA_INVALID, deepRes.failureCode())
        assertTrue((deepRes as MemoryResult.Failure).failure.message.contains("depth"))

        val tooBig = " ".repeat(MemoryCanonicalizer.MAX_BUNDLE_BYTES + 1)
        val bigRes = repo.importBundle(tooBig)
        assertEquals(MemoryErrorCode.ERR_SCHEMA_INVALID, bigRes.failureCode())
        assertTrue((bigRes as MemoryResult.Failure).failure.message.contains("limit"))
    }

    @Test fun rollback_needs_confirmation_and_tombstones_newer_records() = runBlocking<Unit> {
        val a = repo.create(createRequest()).ok()
        val snapshot = db.memoryBundleVersionDao().latest()!!.bundleVersion
        val b = repo.create(createRequest(key = "font", value = "serif")).ok()
        repo.update(updateRequest(a.recordId, 1, "light")).ok()

        assertEquals(MemoryErrorCode.ERR_CONFIRMATION_REQUIRED, unconfirmedRepo.rollbackToBundleVersion(snapshot, "user").failureCode())
        assertEquals(2, repo.list().size)
        assertEquals(MemoryErrorCode.ERR_RECORD_NOT_FOUND, repo.rollbackToBundleVersion(9_999L, "user").failureCode())

        repo.rollbackToBundleVersion(snapshot, "user").ok()
        val restored = repo.list().single()
        assertEquals(a.recordId, restored.recordId)
        assertEquals(1, restored.version)
        assertEquals(JsonPrimitive("dark"), restored.value)
        val tomb = repo.get(b.recordId, includeTombstones = true).ok()
        assertFalse(tomb.active)
        assertEquals(2, tomb.version)

        val rollbackAudit = db.memoryAuditLogDao().listAll().filter { it.operation == MemoryStagingOperation.ROLLBACK.name }
        assertEquals(setOf(a.recordId, b.recordId), rollbackAudit.map { it.recordId }.toSet())
        assertTrue(rollbackAudit.all { it.status == MemoryAuditStatus.ROLLED_BACK.name })
    }

    @Test fun restore_reactivates_a_tombstone_through_the_gate() = runBlocking<Unit> {
        val rec = repo.create(createRequest()).ok()
        val tomb = repo.softDelete(rec.recordId, 1, "user").ok()
        assertEquals(MemoryErrorCode.ERR_VERSION_CONFLICT, repo.restore(rec.recordId, 1, "user").failureCode())

        val restored = repo.restore(rec.recordId, tomb.version, "user").ok()
        assertTrue(restored.active)
        assertEquals(3, restored.version)
        assertEquals(JsonPrimitive("dark"), restored.value)
        assertNotEquals(tomb.provenance.stateHash, restored.provenance.stateHash)
        assertEquals(restored, repo.get(rec.recordId).ok())

        val audit = db.memoryAuditLogDao().listAll().last()
        assertEquals(MemoryStagingOperation.RESTORE.name, audit.operation)
        assertEquals(2, audit.fromVersion)
        assertEquals(3, audit.toVersion)
        assertEquals(MemoryAuditStatus.VERIFIED.name, audit.status)
        val stageId = restored.verification.artifactRef.substringAfterLast('/')
        assertEquals(MemoryGateStatus.PASSED.name, db.memoryStagingDao().getById(stageId)!!.gateStatus)
    }

    @Test fun restore_refuses_a_live_record_and_a_taken_key() = runBlocking<Unit> {
        val rec = repo.create(createRequest()).ok()
        assertEquals(MemoryErrorCode.ERR_RECORD_NOT_FOUND, repo.restore(rec.recordId, 1, "user").failureCode())
        assertEquals(MemoryErrorCode.ERR_RECORD_NOT_FOUND, repo.restore("mem_doesnotexist", 1, "user").failureCode())

        repo.softDelete(rec.recordId, 1, "user").ok()
        val replacement = repo.create(createRequest(value = "blue")).ok()
        assertEquals(MemoryErrorCode.ERR_DUPLICATE_RECORD_KEY, repo.restore(rec.recordId, 2, "user").failureCode())
        assertFalse(repo.get(rec.recordId, includeTombstones = true).ok().active)
        assertEquals(listOf(replacement.recordId), repo.list().map { it.recordId })
    }

    @Test fun restore_gives_an_expired_record_a_fresh_time_to_live() = runBlocking<Unit> {
        val rec = repo.create(createRequest(ttlSeconds = 60)).ok()
        now = T0.plusSeconds(120)
        assertEquals(MemoryErrorCode.ERR_RECORD_NOT_FOUND, repo.get(rec.recordId).failureCode())
        assertTrue(repo.expiryOf(rec) is MemoryExpiry.Expired)

        val restored = repo.restore(rec.recordId, 1, "user").ok()
        assertEquals(2, restored.version)
        assertEquals(60, restored.ttlSeconds)
        assertEquals(restored, repo.get(rec.recordId).ok())
        assertEquals(MemoryExpiry.Expires(T0.plusSeconds(180)), repo.expiryOf(restored))
    }

    @Test fun history_lists_audit_rows_for_one_record_newest_first() = runBlocking<Unit> {
        val rec = repo.create(createRequest()).ok()
        repo.create(createRequest(key = "font")).ok()
        repo.update(updateRequest(rec.recordId, 1, "light")).ok()
        assertEquals(MemoryErrorCode.ERR_ZERO_PLACEHOLDER_VIOLATION, repo.update(updateRequest(rec.recordId, 2, "TODO")).failureCode())
        repo.softDelete(rec.recordId, 2, "user").ok()

        val history = repo.history(rec.recordId)
        assertEquals(
            listOf("DELETE", "UPDATE", "UPDATE", "CREATE"),
            history.map { it.operation },
        )
        assertEquals(
            listOf(MemoryAuditStatus.VERIFIED.name, MemoryAuditStatus.REJECTED.name, MemoryAuditStatus.VERIFIED.name, MemoryAuditStatus.VERIFIED.name),
            history.map { it.status },
        )
        assertEquals(MemoryErrorCode.ERR_ZERO_PLACEHOLDER_VIOLATION.name, history[1].errorCode)
        assertTrue(history.zipWithNext().all { (a, b) -> a.seq > b.seq })
        assertTrue(repo.history("mem_doesnotexist").isEmpty())
    }

    @Test fun preflight_runs_each_check_on_its_own_and_writes_nothing() = runBlocking<Unit> {
        val ok = repo.preflight("user.prefs", "theme", "\"dark\"")
        assertEquals(listOf(MemoryCheck.G1_SHAPE, MemoryCheck.G2_PLACEHOLDERS, MemoryCheck.G3_REPEAT), ok.map { it.check })
        assertTrue(ok.all { it.state == MemoryCheckState.PASSED })

        // Not JSON, and a placeholder marker in the raw text: G1 and G2 both report, G3 waits.
        val broken = repo.preflight("user.prefs", "theme", "TODO dark")
        assertEquals(
            listOf(MemoryCheckState.FAILED, MemoryCheckState.FAILED, MemoryCheckState.NOT_RUN),
            broken.map { it.state },
        )

        // Valid JSON in a bad namespace: only G1 fails.
        val badNamespace = repo.preflight("User Prefs", "theme", "{\"size\": 14}")
        assertEquals(
            listOf(MemoryCheckState.FAILED, MemoryCheckState.PASSED, MemoryCheckState.PASSED),
            badNamespace.map { it.state },
        )
        assertEquals(MemoryCheckState.FAILED, repo.preflight("user.prefs", "theme", "\"x\"", ttlSeconds = 5).first().state)
        assertEquals(MemoryCheckState.FAILED, repo.preflight("user.prefs", "theme", "  ").first().state)

        assertTrue(repo.list(includeTombstones = true).isEmpty())
        assertTrue(db.memoryAuditLogDao().listAll().isEmpty())
        assertTrue(db.memoryStagingDao().listQuarantined().isEmpty())
    }

    @Test fun preflight_g3_flags_a_repeat_of_the_last_failed_attempt() = runBlocking<Unit> {
        val rec = repo.create(createRequest()).ok()
        assertEquals(MemoryCheckState.PASSED, repo.preflight("user.prefs", "theme", "\"TODO\"", recordId = rec.recordId)[2].state)

        assertEquals(MemoryErrorCode.ERR_ZERO_PLACEHOLDER_VIOLATION, repo.update(updateRequest(rec.recordId, 1, "TODO")).failureCode())
        val repeat = repo.preflight("user.prefs", "theme", "\"TODO\"", recordId = rec.recordId)
        assertEquals(MemoryCheckState.FAILED, repeat[1].state)
        assertEquals(MemoryCheckState.FAILED, repeat[2].state)
        assertEquals(MemoryCheckState.PASSED, repo.preflight("user.prefs", "theme", "\"light\"", recordId = rec.recordId)[2].state)
    }

    @Test fun removed_list_shows_tombstones_and_expired_records() = runBlocking<Unit> {
        val deleted = repo.create(createRequest()).ok()
        repo.softDelete(deleted.recordId, 1, "user").ok()
        val expiring = repo.create(createRequest(key = "font", ttlSeconds = 60)).ok()
        val live = repo.create(createRequest(key = "layout")).ok()
        assertEquals(listOf(deleted.recordId), repo.listRemoved().map { it.record.recordId })
        assertEquals(MemoryExpiry.Never, repo.expiryOf(live))
        assertEquals(MemoryExpiry.Expires(T0.plusSeconds(60)), repo.expiryOf(expiring))

        now = T0.plusSeconds(120)
        val removed = repo.listRemoved()
        assertEquals(setOf(deleted.recordId, expiring.recordId), removed.map { it.record.recordId }.toSet())
        assertEquals(MemoryRemovedState.EXPIRED, removed.single { it.record.recordId == expiring.recordId }.state)
        assertEquals(MemoryRemovedState.DELETED, removed.single { it.record.recordId == deleted.recordId }.state)
        assertEquals(removed, repo.observeRemoved().first())
    }

    @Test fun purge_deletes_only_tombstones_and_expired_records() = runBlocking<Unit> {
        val deleted = repo.create(createRequest()).ok()
        repo.softDelete(deleted.recordId, 1, "user").ok()
        val expiring = repo.create(createRequest(key = "font", ttlSeconds = 60)).ok()
        val live = repo.create(createRequest(key = "layout")).ok()
        now = T0.plusSeconds(120)

        assertEquals(
            MemoryErrorCode.ERR_CONFIRMATION_REQUIRED,
            unconfirmedRepo.purge(listOf(deleted.recordId), "user").failureCode(),
        )
        assertEquals(3, repo.list(includeTombstones = true).size)

        val count = unconfirmedRepo.purge(
            listOf(deleted.recordId, expiring.recordId, live.recordId),
            "user",
            inAppConfirmation = InAppPurgeConfirmation(),
        ).ok()
        assertEquals(2, count)
        assertEquals(listOf(live.recordId), repo.list(includeTombstones = true).map { it.recordId })
        // The expired record was still active, so purge wrote a snapshot without it.
        val latest = db.memoryBundleVersionDao().latest()!!.snapshotJson
        assertFalse(expiring.recordId in latest)
        assertTrue(live.recordId in latest)
        val purgeAudit = db.memoryAuditLogDao().listAll().filter { it.operation == MemoryStagingOperation.PURGE.name }
        assertEquals(setOf(deleted.recordId, expiring.recordId), purgeAudit.map { it.recordId }.toSet())
        assertEquals(0, repo.purge(emptyList(), "user").ok())
    }

    private fun openDb(name: String): AppDatabase =
        Room.databaseBuilder(targetContext, AppDatabase::class.java, name)
            .addMigrations(*ALL_MIGRATIONS)
            .addCallback(AppDatabase.CALLBACK)
            .allowMainThreadQueries()
            .build()

    private fun rawSql(sql: String, vararg args: Any) {
        db.openHelper.writableDatabase.execSQL(sql, args)
    }

    private suspend fun importAudit(status: MemoryAuditStatus) =
        db.memoryAuditLogDao().listAll().filter { it.operation == MemoryStagingOperation.IMPORT.name && it.status == status.name }

    private fun toJsonObject(rec: MemoryRecord): JsonObject =
        MemoryCanonicalizer.strictJson.encodeToJsonElement(MemoryRecord.serializer(), rec) as JsonObject

    private fun createRequest(key: String = "theme", value: String = "dark", ttlSeconds: Int? = null) = MemoryCreateRequest(
        namespace = "user.prefs",
        key = key,
        value = JsonPrimitive(value),
        tags = listOf("ui"),
        ttlSeconds = ttlSeconds,
        sourceType = MemorySourceType.EXPLICIT_USER_INPUT,
        sourceRef = "settings_screen",
        actorRole = "user",
    )

    private fun updateRequest(recordId: String, expectedVersion: Int, value: String) = MemoryUpdateRequest(
        recordId = recordId,
        expectedVersion = expectedVersion,
        value = JsonPrimitive(value),
        tags = listOf("ui"),
        sourceType = MemorySourceType.EXPLICIT_USER_INPUT,
        sourceRef = "settings_screen",
        actorRole = "user",
    )

    private fun manualEditRequest(recordId: String, expectedVersion: Int, key: String) = MemoryManualEditRequest(
        recordId = recordId,
        expectedVersion = expectedVersion,
        namespace = "user.prefs",
        key = key,
        value = JsonPrimitive("serif"),
        tags = listOf("ui"),
        actorRole = "user",
    )

    private fun <T> MemoryResult<T>.ok(): T = when (this) {
        is MemoryResult.Success -> value
        is MemoryResult.Failure -> throw AssertionError("Expected success, got ${failure.code}: ${failure.message}")
    }

    private fun MemoryResult<*>.failureCode(): MemoryErrorCode = when (this) {
        is MemoryResult.Success -> throw AssertionError("Expected a failure, got $value")
        is MemoryResult.Failure -> failure.code
    }

    private companion object {
        /** Never `lattice-edge.db` or `lattice_ime.db`: see the class KDoc. */
        const val DB_NAME = "memory-repository-test.db"
        const val PEER_DB_NAME = "memory-repository-peer-test.db"
        val REAL_DB_NAMES = setOf("lattice-edge.db", "lattice_ime.db")

        val T0: Instant = Instant.parse("2026-12-01T10:00:00Z")
    }
}
