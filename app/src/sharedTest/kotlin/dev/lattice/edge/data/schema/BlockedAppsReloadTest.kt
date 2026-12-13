package dev.lattice.edge.data.schema

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.lattice.edge.ime.Sensitivity
import dev.lattice.edge.ime.SensitivityGate
import dev.lattice.edge.ime.data.ImeDao
import dev.lattice.edge.ime.data.ImeDatabase
import dev.lattice.edge.ime.data.NeverAiEntity
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * A block is a row in `never_ai_packages`. It must reach the gate, and removing it must permit the
 * app again. The database file is closed and reopened, so the test also proves the removal survives
 * a restart, not only the live in-memory object.
 */
@RunWith(AndroidJUnit4::class)
class BlockedAppsReloadTest {
    private val name = "blocked-apps-reload-test.db"
    private val context: Context get() = ApplicationProvider.getApplicationContext()
    private lateinit var db: ImeDatabase

    @Before
    fun setUp() {
        context.deleteDatabase(name)
        db = open()
    }

    @After
    fun tearDown() {
        if (::db.isInitialized) db.close()
        context.deleteDatabase(name)
    }

    @Test
    fun a_removed_block_permits_the_app_and_survives_a_reload(): Unit = runBlocking {
        val dao = db.dao()
        dao.addNeverAi(NeverAiEntity("com.example.bank"))
        dao.addNeverAi(NeverAiEntity("com.example.chat"))

        // What the Settings list shows and what the keyboard gate reads: the same rows.
        assertEquals(listOf("com.example.bank", "com.example.chat"), dao.neverAiFlow().first())
        assertEquals(Sensitivity.SENSITIVE, classify("com.example.bank", dao))
        assertEquals(Sensitivity.SENSITIVE, classify("com.example.chat", dao))

        dao.removeNeverAi("com.example.bank")

        assertEquals(listOf("com.example.chat"), dao.neverAiFlow().first())
        assertEquals(Sensitivity.NORMAL, classify("com.example.bank", dao))
        assertEquals(Sensitivity.SENSITIVE, classify("com.example.chat", dao))

        // Close and reopen the same file: the removal is on disk, not only in memory.
        db.close()
        db = open()
        assertEquals(listOf("com.example.chat"), db.dao().neverAi())
        assertEquals(Sensitivity.NORMAL, classify("com.example.bank", db.dao()))
        assertEquals(Sensitivity.SENSITIVE, classify("com.example.chat", db.dao()))

        // Removal is not a one-way tombstone: the user can block the same app again later.
        db.dao().addNeverAi(NeverAiEntity("com.example.bank"))
        assertEquals(
            setOf("com.example.bank", "com.example.chat"),
            db.dao().neverAiFlow().first().toSet(),
        )
        assertEquals(Sensitivity.SENSITIVE, classify("com.example.bank", db.dao()))

        // The re-applied block is on disk too, not only in the open database object.
        db.close()
        db = open()
        assertEquals(setOf("com.example.bank", "com.example.chat"), db.dao().neverAi().toSet())
        assertEquals(Sensitivity.SENSITIVE, classify("com.example.bank", db.dao()))
    }

    /** The same call the keyboard makes in `ImeController.classify`. */
    private suspend fun classify(hostPackage: String, dao: ImeDao): Sensitivity =
        SensitivityGate.classify(
            inputType = SensitivityGate.TYPE_CLASS_TEXT,
            imeOptions = 0,
            hasEditorInfo = true,
            hostPackage = hostPackage,
            neverAi = dao.neverAi().toSet(),
        )

    private fun open(): ImeDatabase =
        Room.databaseBuilder(context, ImeDatabase::class.java, name)
            .allowMainThreadQueries()
            .build()
}
