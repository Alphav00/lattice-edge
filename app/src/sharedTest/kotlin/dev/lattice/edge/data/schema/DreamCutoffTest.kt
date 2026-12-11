package dev.lattice.edge.data.schema

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.lattice.edge.data.SettingsRepository
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/** The dream cutoff watermark is written once and never moves. Writes SettingsRepository: off device only. */
@RunWith(AndroidJUnit4::class)
class DreamCutoffTest {
    private lateinit var settings: SettingsRepository

    @Before fun setUp() = runBlocking<Unit> {
        assumeOffDevice()
        settings = SettingsRepository(InstrumentationRegistry.getInstrumentation().targetContext)
        settings.clearDreamCutoffForTest()
    }

    @Test fun first_start_stores_the_max_id_and_later_starts_keep_it() = runBlocking<Unit> {
        assertNull(settings.dreamCutoffMessageId())
        assertEquals(41L, settings.ensureDreamCutoff { 41L })
        assertEquals(41L, settings.dreamCutoffMessageId())
        // More messages later: the watermark stays where the upgrade put it.
        assertEquals(41L, settings.ensureDreamCutoff { 500L })
        assertEquals(41L, settings.dreamCutoffMessageId())
    }

    @Test fun an_empty_database_stores_zero() = runBlocking<Unit> {
        assertEquals(0L, settings.ensureDreamCutoff { 0L })
        assertEquals(0L, settings.dreamCutoffMessageId())
    }
}
