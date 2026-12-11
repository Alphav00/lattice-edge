package dev.lattice.edge.data.schema

import androidx.room.Room
import androidx.room.testing.MigrationTestHelper
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.lattice.edge.ime.data.IME_MIGRATIONS
import dev.lattice.edge.ime.data.IME_MIGRATION_1_2
import dev.lattice.edge.ime.data.ImeDatabase
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * ImeDatabase schema and migrations (issue #131; the 1 -> 2 harness for issue #16). Runs on the
 * JVM with Robolectric in CI (`:app:testDebugUnitTest -ProomMigrationTests`) and on the Pixel as
 * an instrumented test. v1 is validated against the committed app/schemas JSON.
 *
 * Test database name: on the Pixel these tests run inside the app's own process, against the
 * app's own databases/ folder, and MigrationTestHelper deletes any file with the same name. The
 * name must never be the real `lattice_ime.db` (or `lattice-edge.db`), or a device run would wipe
 * the saved prompts and macros. The init block refuses such a name before any file is touched,
 * and nothing here calls ImeDatabase.get.
 */
@RunWith(AndroidJUnit4::class)
class ImeDatabaseMigrationTest {
    private val name = TEST_DB_NAME

    init {
        require(name !in REAL_DB_NAMES) { "Test database name $name is a real app database" }
    }

    @get:Rule
    val helper = MigrationTestHelper(InstrumentationRegistry.getInstrumentation(), ImeDatabase::class.java)

    private val targetContext get() = InstrumentationRegistry.getInstrumentation().targetContext

    @Test fun test_database_name_is_not_a_real_app_database() {
        assertFalse(name in REAL_DB_NAMES)
    }

    @Test fun v1_schema_creates_all_tables() {
        helper.createDatabase(name, 1).use { db ->
            val tables = mutableSetOf<String>()
            db.query("SELECT name FROM sqlite_master WHERE type = 'table'").use { c ->
                while (c.moveToNext()) tables += c.getString(0)
            }
            for (t in V1_TABLES) {
                assertTrue("table $t missing in v1", t in tables)
            }
            db.execSQL(
                "INSERT INTO saved_prompts (id, title, body, tags, allowCloud, pinned, pinnedOrder, useCount, createdAt, updatedAt, lastUsedAt, sourceHash) " +
                    "VALUES ('p1', 't', 'b', '', 0, 0, 0, 0, 1, 1, 0, 'h')",
            )
            db.query("SELECT COUNT(*) FROM saved_prompts").use { c -> c.moveToFirst(); assertEquals(1, c.getInt(0)) }
        }
    }

    /**
     * Creates v1 from the committed JSON, then opens it with Room itself. Room compares
     * room_master_table.identity_hash with the compiled entities, so this fails if the committed
     * schema does not match the code, or if IME_MIGRATIONS stops short of the compiled version.
     */
    @Test fun v1_opens_with_room() {
        helper.createDatabase(name, 1).close()
        openWithRoom()
    }

    @Test fun v1_to_v2_preserves_custom_macros_with_null_gridSlot() {
        helper.createDatabase(name, 1).use { db ->
            db.execSQL(
                "INSERT INTO custom_macros (id, name, fragment, gridOrder, createdAt, updatedAt, sourceHash) " +
                    "VALUES ('m1', 'Brief', 'Keep it brief.', 1, 100, 100, 'hash1')",
            )
            db.execSQL(
                "INSERT INTO saved_prompts (id, title, body, tags, allowCloud, pinned, pinnedOrder, useCount, createdAt, updatedAt, lastUsedAt, sourceHash) " +
                    "VALUES ('p1', 'Polish', 'Polish this: {{text}}', 'style', 1, 1, 2, 5, 200, 300, 400, 'phash')",
            )
        }
        helper.runMigrationsAndValidate(name, 2, true, IME_MIGRATION_1_2).use { db ->
            db.query("SELECT id, name, gridOrder, gridSlot, fragment, createdAt, sourceHash FROM custom_macros WHERE id = 'm1'").use { c ->
                assertTrue(c.moveToFirst())
                assertEquals("m1", c.getString(0))
                assertEquals("Brief", c.getString(1))
                assertEquals(1, c.getInt(2))
                assertTrue("existing v1 rows must default gridSlot to NULL", c.isNull(3))
                assertEquals("Keep it brief.", c.getString(4))
                assertEquals(100L, c.getLong(5))
                assertEquals("hash1", c.getString(6))
            }
            db.query("SELECT title, body, tags, pinned, pinnedOrder, useCount, createdAt, lastUsedAt, sourceHash FROM saved_prompts WHERE id = 'p1'").use { c ->
                assertTrue("saved prompt must survive the migration", c.moveToFirst())
                assertEquals("Polish", c.getString(0))
                assertEquals("Polish this: {{text}}", c.getString(1))
                assertEquals("style", c.getString(2))
                assertEquals(1, c.getInt(3))
                assertEquals(2, c.getInt(4))
                assertEquals(5, c.getInt(5))
                assertEquals(200L, c.getLong(6))
                assertEquals(400L, c.getLong(7))
                assertEquals("phash", c.getString(8))
            }
        }
    }

    /** Walks every registered migration from v1 to the latest version. */
    @Test fun all_migrations_reach_latest() {
        helper.createDatabase(name, 1).close()
        val db = helper.runMigrationsAndValidate(name, LATEST, true, *IME_MIGRATIONS)
        db.query("SELECT COUNT(*) FROM custom_macros").use { c -> c.moveToFirst(); assertEquals(0, c.getInt(0)) }
        db.close()
        openWithRoom()
    }

    private fun openWithRoom() {
        val room = Room.databaseBuilder(targetContext, ImeDatabase::class.java, name)
            .addMigrations(*IME_MIGRATIONS)
            .allowMainThreadQueries()
            .build()
        try {
            room.openHelper.writableDatabase.query("SELECT COUNT(*) FROM saved_prompts").use { c ->
                c.moveToFirst(); assertEquals(0, c.getInt(0))
            }
        } finally {
            room.close()
        }
    }

    private companion object {
        /** Never `lattice_ime.db` or `lattice-edge.db`: see the class KDoc. */
        const val TEST_DB_NAME = "ime-migration-test.db"
        val REAL_DB_NAMES = setOf("lattice-edge.db", "lattice_ime.db")
        val V1_TABLES = listOf("saved_prompts", "macro_presets", "cloud_rules", "never_ai_packages", "custom_macros")

        /** The newest version any registered migration reaches. */
        val LATEST: Int = IME_MIGRATIONS.maxOfOrNull { it.endVersion } ?: 1
    }
}
