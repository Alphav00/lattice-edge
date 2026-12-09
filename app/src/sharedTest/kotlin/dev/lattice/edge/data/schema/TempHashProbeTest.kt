package dev.lattice.edge.data.schema

import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.lattice.edge.data.AppDatabase
import org.junit.Test
import org.junit.runner.RunWith

/** Temporary: prints the identity hash Room computes for the current entities. Removed in the next commit. */
@RunWith(AndroidJUnit4::class)
class TempHashProbeTest {
    @Test fun print_identity_hash() {
        assumeOffDevice()
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext
        val room = Room.inMemoryDatabaseBuilder(ctx, AppDatabase::class.java).allowMainThreadQueries().build()
        try {
            room.openHelper.writableDatabase.query("SELECT identity_hash FROM room_master_table").use { c ->
                c.moveToFirst()
                println("PROBE_IDENTITY_HASH=" + c.getString(0))
            }
        } finally {
            room.close()
        }
    }
}
