package dev.lattice.edge.data.schema

import android.database.SQLException
import androidx.room.Room
import androidx.room.testing.MigrationTestHelper
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.lattice.edge.data.ALL_MIGRATIONS
import dev.lattice.edge.data.AppDatabase
import dev.lattice.edge.data.MIGRATION_1_2
import dev.lattice.edge.data.MIGRATION_2_3
import dev.lattice.edge.data.MIGRATION_4_5
import dev.lattice.edge.data.MIGRATION_5_6
import dev.lattice.edge.data.MIGRATION_6_7
import dev.lattice.edge.data.memory.MIGRATION_3_4
import dev.lattice.edge.data.memory.TRIGGER_MEMORY_DELETE_COPIES
import dev.lattice.edge.data.memory.TRIGGER_MEMORY_NS_KEY_ACTIVE_INSERT
import dev.lattice.edge.data.memory.TRIGGER_MEMORY_NS_KEY_ACTIVE_UPDATE
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * AppDatabase migrations (issue #131). Runs on the JVM with Robolectric in CI
 * (`:app:testDebugUnitTest -ProomMigrationTests`) and on the Pixel as an instrumented test.
 *
 * v1 had exportSchema=false and was never exported, so v1 is built from the v1 entity DDL of
 * commit 9cb83a4. v2 and later are validated against the committed app/schemas JSON files.
 *
 * Test database name: on the Pixel these tests run inside the app's own process, against the
 * app's own databases/ folder, and MigrationTestHelper deletes any file with the same name. The
 * name must never be the real `lattice-edge.db` (or `lattice_ime.db`), or a device run would
 * wipe the chat history. The init block refuses such a name before any file is touched, and
 * nothing here calls AppDatabase.build. The fresh-create test opens its own test-only database
 * through Room.databaseBuilder with AppDatabase.CALLBACK and deletes it afterwards.
 */
@RunWith(AndroidJUnit4::class)
class AppDatabaseMigrationTest {
    private val name = TEST_DB_NAME

    init {
        require(name !in REAL_DB_NAMES) { "Test database name $name is a real app database" }
        require(FRESH_DB_NAME !in REAL_DB_NAMES) { "Test database name $FRESH_DB_NAME is a real app database" }
    }

    @get:Rule
    val helper = MigrationTestHelper(InstrumentationRegistry.getInstrumentation(), AppDatabase::class.java)

    private val targetContext get() = InstrumentationRegistry.getInstrumentation().targetContext

    @Test fun test_database_name_is_not_a_real_app_database() {
        assertFalse(name in REAL_DB_NAMES)
        assertFalse(FRESH_DB_NAME in REAL_DB_NAMES)
    }

    @Test fun v1_to_v2_preserves_messages() {
        createV1()
        val db = helper.runMigrationsAndValidate(name, 2, true, MIGRATION_1_2)
        db.query("SELECT role, content, engine, sessionId FROM messages ORDER BY id").use { c ->
            assertEquals(2, c.count)
            c.moveToFirst(); assertEquals("USER", c.getString(0)); assertEquals("hello", c.getString(1)); assertEquals(1, c.getInt(3))
            c.moveToNext(); assertEquals("hi there", c.getString(1)); assertEquals("NANO", c.getString(2))
        }
        db.query("SELECT COUNT(*) FROM notes").use { c -> c.moveToFirst(); assertEquals(1, c.getInt(0)) }
        db.query("SELECT title FROM sessions WHERE id = 1").use { c -> c.moveToFirst(); assertEquals("First chat", c.getString(0)) }
    }

    @Test fun v2_to_v3_keeps_rows_and_adds_nullable_columns() {
        helper.createDatabase(name, 2).use { db ->
            db.execSQL("INSERT INTO sessions (id, title, createdAt, updatedAt) VALUES (1, 'First chat', 1, 1)")
            db.execSQL("INSERT INTO messages (role, content, engine, isError, createdAt, sessionId) VALUES ('USER', 'hello', 'NANO', 0, 2, 1)")
        }
        val db = helper.runMigrationsAndValidate(name, 3, true, MIGRATION_2_3)
        db.query("SELECT role, content, engine, sessionId, reasoning, toolCallsJson FROM messages").use { c ->
            assertEquals(1, c.count)
            c.moveToFirst()
            assertEquals("USER", c.getString(0)); assertEquals("hello", c.getString(1)); assertEquals("NANO", c.getString(2))
            assertEquals(1, c.getInt(3))
            assertNull(c.getString(4)); assertNull(c.getString(5))
        }
        db.query("SELECT title FROM sessions WHERE id = 1").use { c -> c.moveToFirst(); assertEquals("First chat", c.getString(0)) }
    }

    /** v3 is what the Pixel has today: v3 -> v4 keeps chat rows and adds the memory tables and triggers. */
    @Test fun v3_to_v4_creates_memory_tables() {
        helper.createDatabase(name, 3).use { db ->
            db.execSQL("INSERT INTO sessions (id, title, createdAt, updatedAt) VALUES (1, 'First chat', 1, 1)")
            db.execSQL("INSERT INTO messages (role, content, engine, isError, createdAt, sessionId, reasoning) VALUES ('USER', 'hello', 'NANO', 0, 2, 1, 'r1')")
        }
        val db = helper.runMigrationsAndValidate(name, 4, true, MIGRATION_3_4)
        db.query(
            "SELECT name FROM sqlite_master WHERE type = 'table' AND name IN " +
                "('memory_records', 'memory_staging_buffer', 'memory_audit_log', 'memory_bundle_versions')",
        ).use { c -> assertEquals(4, c.count) }
        db.query("SELECT role, content, engine, sessionId, reasoning FROM messages").use { c ->
            assertEquals(1, c.count)
            c.moveToFirst()
            assertEquals("USER", c.getString(0)); assertEquals("hello", c.getString(1)); assertEquals("NANO", c.getString(2))
            assertEquals(1, c.getInt(3)); assertEquals("r1", c.getString(4))
        }
        db.query("SELECT title FROM sessions WHERE id = 1").use { c -> c.moveToFirst(); assertEquals("First chat", c.getString(0)) }
        assertEquals(MEMORY_TRIGGERS, memoryTriggerNames(db))
        assertActiveKeyIsUnique(db)
    }

    /** v4 -> v5 keeps chat and memory rows and adds message_reactions, whose rows go with their message. */
    @Test fun v4_to_v5_adds_message_reactions_with_cascade() {
        helper.createDatabase(name, 4).use { db ->
            db.execSQL("INSERT INTO sessions (id, title, createdAt, updatedAt) VALUES (1, 'First chat', 1, 1)")
            db.execSQL("INSERT INTO messages (id, role, content, engine, isError, createdAt, sessionId) VALUES (7, 'ASSISTANT', 'hi', 'NANO', 0, 2, 1)")
            insertMemoryRow(db, "mem_keepme01", active = 1)
        }
        val db = helper.runMigrationsAndValidate(name, 5, true, MIGRATION_4_5)
        db.query("SELECT content FROM messages WHERE id = 7").use { c -> c.moveToFirst(); assertEquals("hi", c.getString(0)) }
        db.query("SELECT COUNT(*) FROM memory_records").use { c -> c.moveToFirst(); assertEquals(1, c.getInt(0)) }

        db.execSQL("PRAGMA foreign_keys = ON")
        db.execSQL("INSERT INTO message_reactions (messageId, emoji, createdAt) VALUES (7, 'x', 3)")
        // One row per (message, emoji).
        assertThrows(SQLException::class.java) {
            db.execSQL("INSERT INTO message_reactions (messageId, emoji, createdAt) VALUES (7, 'x', 4)")
        }
        // A reaction needs its message.
        assertThrows(SQLException::class.java) {
            db.execSQL("INSERT INTO message_reactions (messageId, emoji, createdAt) VALUES (99, 'y', 4)")
        }
        db.execSQL("DELETE FROM messages WHERE id = 7")
        db.query("SELECT COUNT(*) FROM message_reactions").use { c -> c.moveToFirst(); assertEquals(0, c.getInt(0)) }
    }

    /**
     * v5 -> v6 adds the scratch pad columns to notes. A note from before keeps its text and time and
     * becomes a tool note that is not private, never edited, not deleted and has no reply or merge link.
     */
    @Test fun v5_to_v6_keeps_notes_as_tool_notes_that_are_not_private() {
        helper.createDatabase(name, 5).use { db ->
            db.execSQL("INSERT INTO notes (id, text, createdAt) VALUES (3, 'buy milk', 42)")
            db.execSQL("INSERT INTO sessions (id, title, createdAt, updatedAt) VALUES (1, 'First chat', 1, 1)")
            db.execSQL("INSERT INTO messages (id, role, content, engine, isError, createdAt, sessionId) VALUES (7, 'ASSISTANT', 'hi', 'NANO', 0, 2, 1)")
        }
        val db = helper.runMigrationsAndValidate(name, 6, true, MIGRATION_5_6)
        db.query("SELECT text, createdAt, source, private, sourceMessageId, derivedFrom, updatedAt, deletedAt FROM notes WHERE id = 3").use { c ->
            assertEquals(1, c.count)
            c.moveToFirst()
            assertEquals("buy milk", c.getString(0))
            assertEquals(42L, c.getLong(1))
            assertEquals("tool", c.getString(2))
            assertEquals(0, c.getInt(3))
            for (i in 4..7) assertTrue("column $i is null", c.isNull(i))
        }
        db.query("SELECT content FROM messages WHERE id = 7").use { c -> c.moveToFirst(); assertEquals("hi", c.getString(0)) }
        // A pin keeps its message id even after the chat is cleared: no foreign key.
        db.execSQL("INSERT INTO notes (text, createdAt, source, private, sourceMessageId) VALUES ('pinned', 50, 'pin', 1, 7)")
        db.execSQL("DELETE FROM messages WHERE id = 7")
        db.query("SELECT sourceMessageId, private FROM notes WHERE source = 'pin'").use { c ->
            c.moveToFirst(); assertEquals(7L, c.getLong(0)); assertEquals(1, c.getInt(1))
        }
    }

    /**
     * v6 -> v7 (dreaming, phase 3) keeps every chat row and adds the Private-mode flag and the no-dream flag
     * (both 0 for old rows), plus empty proposals and run tables with their indices.
     */
    @Test fun v6_to_v7_adds_dream_tables_and_flags_with_old_rows_not_private() {
        helper.createDatabase(name, 6).use { db ->
            db.execSQL("INSERT INTO sessions (id, title, createdAt, updatedAt) VALUES (1, 'First chat', 1, 1)")
            db.execSQL("INSERT INTO messages (id, role, content, engine, isError, createdAt, sessionId) VALUES (7, 'ASSISTANT', 'hi', 'NANO', 0, 2, 1)")
            db.execSQL("INSERT INTO notes (id, text, createdAt) VALUES (3, 'buy milk', 42)")
        }
        val db = helper.runMigrationsAndValidate(name, 7, true, MIGRATION_6_7)
        db.query("SELECT content, engine, private FROM messages WHERE id = 7").use { c ->
            assertEquals(1, c.count)
            c.moveToFirst(); assertEquals("hi", c.getString(0)); assertEquals("NANO", c.getString(1)); assertEquals(0, c.getInt(2))
        }
        db.query("SELECT title, noDream FROM sessions WHERE id = 1").use { c ->
            c.moveToFirst(); assertEquals("First chat", c.getString(0)); assertEquals(0, c.getInt(1))
        }
        db.query("SELECT text FROM notes WHERE id = 3").use { c -> c.moveToFirst(); assertEquals("buy milk", c.getString(0)) }
        for (table in listOf("memory_proposals", "dream_runs")) {
            db.query("SELECT COUNT(*) FROM $table").use { c -> c.moveToFirst(); assertEquals(0, c.getInt(0)) }
        }
        db.execSQL(
            "INSERT INTO memory_proposals (runId, kind, targetKey, payloadJson, evidenceJson, identityHash, status, createdAt) " +
                "VALUES (1, 'NOTE_DROP', '3', '{}', '{}', 'NOTE_DROP|3|x', 'PENDING', 5)",
        )
        db.execSQL(
            "INSERT INTO dream_runs (startedAt, triggerKind, engine, constraintsMet, promptTextSent, rawOutputMasked, inputCounts, " +
                "proposalsMade, discardedJson, outcome) VALUES (5, 'MANUAL', 'GEMMA', 1, 'p', 'o', '{}', 1, '{}', 'COMPLETED')",
        )
        db.query("SELECT status, decidedAt FROM memory_proposals").use { c ->
            c.moveToFirst(); assertEquals("PENDING", c.getString(0)); assertTrue(c.isNull(1))
        }
        db.query("SELECT outcome, endedAt FROM dream_runs").use { c ->
            c.moveToFirst(); assertEquals("COMPLETED", c.getString(0)); assertTrue(c.isNull(1))
        }
        db.query(
            "SELECT name FROM sqlite_master WHERE type = 'index' AND name IN " +
                "('index_memory_proposals_identityHash', 'index_memory_proposals_kind_targetKey')",
        ).use { c -> assertEquals(2, c.count) }
    }

    /**
     * A fresh install never runs MIGRATION_3_4: Room creates the tables from the entities. The
     * triggers must then come from AppDatabase.CALLBACK, so this opens a test-only database through
     * Room with that callback (MigrationTestHelper.createDatabase runs no callback).
     */
    @Test fun fresh_create_has_memory_triggers() {
        targetContext.deleteDatabase(FRESH_DB_NAME)
        val room = Room.databaseBuilder(targetContext, AppDatabase::class.java, FRESH_DB_NAME)
            .addMigrations(*ALL_MIGRATIONS)
            .addCallback(AppDatabase.CALLBACK)
            .allowMainThreadQueries()
            .build()
        try {
            val db = room.openHelper.writableDatabase
            assertEquals(MEMORY_TRIGGERS, memoryTriggerNames(db))
            assertActiveKeyIsUnique(db)
        } finally {
            room.close()
            targetContext.deleteDatabase(FRESH_DB_NAME)
        }
    }

    /** Walks every registered migration from v1 to the latest version; a new migration is covered here. */
    @Test fun all_migrations_reach_latest() {
        createV1()
        val db = helper.runMigrationsAndValidate(name, LATEST, true, *ALL_MIGRATIONS)
        db.query("SELECT COUNT(*) FROM messages").use { c -> c.moveToFirst(); assertEquals(2, c.getInt(0)) }
        db.query("SELECT COUNT(*) FROM notes").use { c -> c.moveToFirst(); assertEquals(1, c.getInt(0)) }
    }

    /**
     * Creates the latest version from the committed JSON, then opens it with Room itself. Room
     * compares room_master_table.identity_hash with the compiled entities, so this fails if the
     * committed schema does not match the code, or if ALL_MIGRATIONS stops short of the version.
     */
    @Test fun latest_schema_opens_with_room() {
        helper.createDatabase(name, LATEST).close()
        val room = Room.databaseBuilder(targetContext, AppDatabase::class.java, name)
            .addMigrations(*ALL_MIGRATIONS)
            .allowMainThreadQueries()
            .build()
        try {
            room.openHelper.writableDatabase.query("SELECT COUNT(*) FROM sessions").use { c ->
                c.moveToFirst(); assertEquals(0, c.getInt(0))
            }
        } finally {
            room.close()
        }
    }

    private fun memoryTriggerNames(db: SupportSQLiteDatabase): Set<String> =
        db.query("SELECT name FROM sqlite_master WHERE type = 'trigger' AND tbl_name = 'memory_records'").use { c ->
            val names = mutableSetOf<String>()
            while (c.moveToNext()) names.add(c.getString(0))
            names
        }

    /** At most one active row per (namespace, key); inactive duplicates are allowed. */
    private fun assertActiveKeyIsUnique(db: SupportSQLiteDatabase) {
        insertMemoryRow(db, "mem_a", active = 1)
        assertThrows(SQLException::class.java) { insertMemoryRow(db, "mem_b", active = 1) }
        insertMemoryRow(db, "mem_c", active = 0)
        assertThrows(SQLException::class.java) {
            db.execSQL("UPDATE memory_records SET active = 1 WHERE record_id = 'mem_c'")
        }
        db.query("SELECT record_id FROM memory_records WHERE active = 1").use { c ->
            assertEquals(1, c.count); c.moveToFirst(); assertEquals("mem_a", c.getString(0))
        }
        db.query("SELECT COUNT(*) FROM memory_records").use { c -> c.moveToFirst(); assertEquals(2, c.getInt(0)) }
    }

    private fun insertMemoryRow(db: SupportSQLiteDatabase, recordId: String, active: Int) {
        db.execSQL(
            "INSERT INTO memory_records (`record_id`, `namespace`, `key`, `value_json`, `active`, `provenance_json`, " +
                "`verification_json`, `created_at`, `updated_at`) VALUES (?, 'user', 'pref.theme', '1', ?, '{}', '{}', " +
                "'2026-01-01T00:00:00Z', '2026-01-01T00:00:00Z')",
            arrayOf<Any>(recordId, active),
        )
    }

    private fun createV1() {
        targetContext.deleteDatabase(name)
        val cfg = SupportSQLiteOpenHelper.Configuration.builder(targetContext).name(name)
            .callback(object : SupportSQLiteOpenHelper.Callback(1) {
                override fun onCreate(db: SupportSQLiteDatabase) {
                    db.execSQL("CREATE TABLE IF NOT EXISTS `messages` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `role` TEXT NOT NULL, `content` TEXT NOT NULL, `engine` TEXT, `fallbackFrom` TEXT, `routeReason` TEXT, `isError` INTEGER NOT NULL, `createdAt` INTEGER NOT NULL)")
                    db.execSQL("CREATE TABLE IF NOT EXISTS `notes` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `text` TEXT NOT NULL, `createdAt` INTEGER NOT NULL)")
                }
                override fun onUpgrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) {}
            }).build()
        FrameworkSQLiteOpenHelperFactory().create(cfg).use { openHelper ->
            val db = openHelper.writableDatabase
            db.execSQL("INSERT INTO messages (role, content, isError, createdAt) VALUES ('USER', 'hello', 0, 1)")
            db.execSQL("INSERT INTO messages (role, content, engine, isError, createdAt) VALUES ('ASSISTANT', 'hi there', 'NANO', 0, 2)")
            db.execSQL("INSERT INTO notes (text, createdAt) VALUES ('n1', 3)")
        }
    }

    private companion object {
        /** Never `lattice-edge.db` or `lattice_ime.db`: see the class KDoc. */
        const val TEST_DB_NAME = "migration-test.db"

        /** Test-only database for the fresh-create test; deleted after it. */
        const val FRESH_DB_NAME = "memory-fresh-create-test.db"
        val REAL_DB_NAMES = setOf("lattice-edge.db", "lattice_ime.db")

        /** The newest version any registered migration reaches. */
        val LATEST: Int = ALL_MIGRATIONS.maxOf { it.endVersion }

        val MEMORY_TRIGGERS = setOf(
            TRIGGER_MEMORY_NS_KEY_ACTIVE_INSERT,
            TRIGGER_MEMORY_NS_KEY_ACTIVE_UPDATE,
            TRIGGER_MEMORY_DELETE_COPIES,
        )
    }
}
