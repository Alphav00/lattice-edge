package dev.lattice.edge.data

import androidx.room.testing.MigrationTestHelper
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.lattice.edge.data.memory.MIGRATION_3_4
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Instrumented (needs a device/emulator): v1 -> v2 keeps every message and its content.
 * v1 had exportSchema=false, so the v1 tables are created from the v1 entity DDL (commit 9cb83a4);
 * v2 is validated against the exported schemas/dev.lattice.edge.data.AppDatabase/2.json.
 * v3 -> v4 adds memory_records, memory_staging_buffer, memory_audit_log, and memory_bundle_versions.
 */
@RunWith(AndroidJUnit4::class)
class MigrationTest {
    private val name = "migration-test.db"

    @get:Rule
    val helper = MigrationTestHelper(InstrumentationRegistry.getInstrumentation(), AppDatabase::class.java)

    private fun createV1() {
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext
        ctx.deleteDatabase(name)
        val cfg = SupportSQLiteOpenHelper.Configuration.builder(ctx).name(name)
            .callback(object : SupportSQLiteOpenHelper.Callback(1) {
                override fun onCreate(db: androidx.sqlite.db.SupportSQLiteDatabase) {
                    db.execSQL("CREATE TABLE IF NOT EXISTS `messages` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `role` TEXT NOT NULL, `content` TEXT NOT NULL, `engine` TEXT, `fallbackFrom` TEXT, `routeReason` TEXT, `isError` INTEGER NOT NULL, `createdAt` INTEGER NOT NULL)")
                    db.execSQL("CREATE TABLE IF NOT EXISTS `notes` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `text` TEXT NOT NULL, `createdAt` INTEGER NOT NULL)")
                }
                override fun onUpgrade(db: androidx.sqlite.db.SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) {}
            }).build()
        FrameworkSQLiteOpenHelperFactory().create(cfg).writableDatabase.use { db ->
            db.execSQL("INSERT INTO messages (role, content, isError, createdAt) VALUES ('USER', 'hello', 0, 1)")
            db.execSQL("INSERT INTO messages (role, content, engine, isError, createdAt) VALUES ('ASSISTANT', 'hi there', 'NANO', 0, 2)")
            db.execSQL("INSERT INTO notes (text, createdAt) VALUES ('n1', 3)")
        }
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

    @Test fun v3_to_v4_creates_memory_tables() {
        createV1()
        val db = helper.runMigrationsAndValidate(name, 4, true, MIGRATION_1_2, MIGRATION_2_3, MIGRATION_3_4)
        db.query("SELECT name FROM sqlite_master WHERE type='table' AND name IN ('memory_records','memory_staging_buffer','memory_audit_log','memory_bundle_versions')").use { c ->
            assertEquals(4, c.count)
        }
    }
}
