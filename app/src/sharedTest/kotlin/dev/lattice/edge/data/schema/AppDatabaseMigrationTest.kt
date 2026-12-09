package dev.lattice.edge.data.schema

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
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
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
 * nothing here calls AppDatabase.build.
 */
@RunWith(AndroidJUnit4::class)
class AppDatabaseMigrationTest {
    private val name = TEST_DB_NAME

    init {
        require(name !in REAL_DB_NAMES) { "Test database name $name is a real app database" }
    }

    @get:Rule
    val helper = MigrationTestHelper(InstrumentationRegistry.getInstrumentation(), AppDatabase::class.java)

    private val targetContext get() = InstrumentationRegistry.getInstrumentation().targetContext

    @Test fun test_database_name_is_not_a_real_app_database() {
        assertFalse(name in REAL_DB_NAMES)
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
        val REAL_DB_NAMES = setOf("lattice-edge.db", "lattice_ime.db")

        /** The newest version any registered migration reaches. */
        val LATEST: Int = ALL_MIGRATIONS.maxOf { it.endVersion }
    }
}
