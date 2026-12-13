package dev.lattice.edge.data.schema

import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.lattice.edge.data.AppDatabase
import dev.lattice.edge.data.memory.InAppPurgeConfirmation
import dev.lattice.edge.data.memory.MemoryStoreRepository
import dev.lattice.edge.memory.MemoryCreateRequest
import dev.lattice.edge.memory.MemoryResult
import dev.lattice.edge.memory.MemorySourceType
import dev.lattice.edge.tools.ConfirmationBroker
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonPrimitive
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.time.Duration
import java.time.Instant

/**
 * A purge deletes the record for good, so no other table may keep a full copy of its value.
 *
 * `memory_staging_buffer` holds the full candidate JSON of every write, and `memory_bundle_versions`
 * holds a snapshot of the whole active store on every commit. Both are removed by the
 * `trg_memory_delete_copies` trigger on `memory_records` (see `createMemoryTriggers`).
 *
 * In memory, so it never touches the app's own database on the Pixel. Lives in data.schema so CI
 * runs it with the Robolectric tests (`-ProomMigrationTests`).
 */
@RunWith(AndroidJUnit4::class)
class MemoryPurgeCopiesTest {
    private val targetContext get() = InstrumentationRegistry.getInstrumentation().targetContext

    private lateinit var db: AppDatabase
    private lateinit var repo: MemoryStoreRepository
    private var now: Instant = T0

    @Before fun setUp() {
        db = Room.inMemoryDatabaseBuilder(targetContext, AppDatabase::class.java)
            .addCallback(AppDatabase.CALLBACK)
            .allowMainThreadQueries()
            .build()
        repo = MemoryStoreRepository(
            db,
            ConfirmationBroker(allowNonInteractiveBypass = true),
            clock = { now },
        )
    }

    @After fun tearDown() {
        db.close()
    }

    @Test fun purge_deletes_staging_and_bundle_copies() = runBlocking<Unit> {
        val gone = repo.create(createRequest("purge-me")).ok()
        repo.softDelete(gone.recordId, 1, "user").ok()
        val live = repo.create(createRequest("keep-me", key = "layout")).ok()

        // The create and the delete left two full copies in staging; the create snapshot holds it too.
        assertEquals(2, countSql("SELECT COUNT(*) FROM memory_staging_buffer WHERE target_record_id = ?", gone.recordId))
        assertEquals(1, snapshotCopies("purge-me"))

        assertEquals(1, repo.purge(listOf(gone.recordId), "user", inAppConfirmation = InAppPurgeConfirmation()).ok())

        assertEquals(0, countSql("SELECT COUNT(*) FROM memory_staging_buffer WHERE target_record_id = ?", gone.recordId))
        assertEquals(0, snapshotCopies("purge-me"))
        // The live record and its staged copy are untouched.
        assertEquals(1, countSql("SELECT COUNT(*) FROM memory_staging_buffer WHERE target_record_id = ?", live.recordId))
        assertEquals(live.recordId, repo.get(live.recordId).ok().recordId)
    }

    /**
     * An expired record is still active, so purge writes a fresh snapshot after the trigger removed the
     * old ones. That new snapshot must not bring the purged value back.
     */
    @Test fun purge_of_an_expired_active_record_writes_a_snapshot_without_the_value() = runBlocking<Unit> {
        // The schema floor is 60 s, so expire it one second after that.
        val rec = repo.create(createRequest("expired-me", ttlSeconds = 60)).ok()
        now = T0.plus(Duration.ofSeconds(61))

        assertEquals(1, repo.purge(listOf(rec.recordId), "user", inAppConfirmation = InAppPurgeConfirmation()).ok())

        assertEquals(0, countSql("SELECT COUNT(*) FROM memory_staging_buffer WHERE target_record_id = ?", rec.recordId))
        assertEquals(0, snapshotCopies("expired-me"))
        // A fresh bundle was written for the remaining store, not none at all.
        assertTrue(countSql("SELECT COUNT(*) FROM memory_bundle_versions") >= 1)
    }

    @Test fun hard_purge_deletes_staging_and_bundle_copies() = runBlocking<Unit> {
        val rec = repo.create(createRequest("hard-purge-me")).ok()
        repo.softDelete(rec.recordId, 1, "user").ok()
        now = T0.plus(Duration.ofDays(1))

        assertEquals(1, repo.hardPurgeTombstones("2026-12-02T00:00:00Z", "user").ok())

        assertEquals(0, countSql("SELECT COUNT(*) FROM memory_staging_buffer WHERE target_record_id = ?", rec.recordId))
        assertEquals(0, snapshotCopies("hard-purge-me"))
    }

    private fun countSql(sql: String, vararg args: Any): Int =
        db.openHelper.readableDatabase.query(sql, args).use { c ->
            c.moveToFirst()
            c.getInt(0)
        }

    private fun snapshotCopies(value: String): Int =
        countSql("SELECT COUNT(*) FROM memory_bundle_versions WHERE snapshot_json LIKE ?", "%$value%")

    private fun createRequest(value: String, key: String = "theme", ttlSeconds: Int? = null) = MemoryCreateRequest(
        namespace = "user.prefs",
        key = key,
        value = JsonPrimitive(value),
        tags = listOf("ui"),
        ttlSeconds = ttlSeconds,
        sourceType = MemorySourceType.EXPLICIT_USER_INPUT,
        sourceRef = "settings_screen",
        actorRole = "user",
    )

    private fun <T> MemoryResult<T>.ok(): T = when (this) {
        is MemoryResult.Success -> value
        is MemoryResult.Failure -> throw AssertionError("Expected success, got ${failure.code}: ${failure.message}")
    }

    private companion object {
        val T0: Instant = Instant.parse("2026-12-01T10:00:00Z")
    }
}
