package dev.lattice.edge.data

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import dev.lattice.edge.avatar.RoamPoint
import dev.lattice.edge.avatar.RoamTrail
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class SettingsRepositoryTest {
    private lateinit var ctx: Context
    private lateinit var repo: SettingsRepository

    @Before fun setUp() {
        ctx = ApplicationProvider.getApplicationContext()
        repo = SettingsRepository(ctx)
        runBlocking { repo.setAvatarRoam(false); repo.clearAvatarRoamTrail() }
    }

    @After fun tearDown() {
        runBlocking {
            repo.setAvatarRoam(false)
            repo.clearAvatarRoamTrail()
        }
    }

    @Test fun roam_trail_survives_a_new_repository_instance() = runBlocking {
        val raw = RoamTrail(listOf(RoamPoint(0.2f, 0.3f), RoamPoint(0.8f, 0.7f))).encode()
        repo.setAvatarRoam(true)
        repo.setAvatarRoamTrail(raw)
        val reopened = SettingsRepository(ctx)
        val settings = reopened.flow.first()
        assertTrue(settings.avatarRoam)
        assertEquals(raw, settings.avatarRoamTrail)
    }

    @Test fun turning_roam_off_clears_the_trail() = runBlocking {
        repo.setAvatarRoam(true)
        repo.setAvatarRoamTrail("0.2,0.3;0.8,0.7")
        repo.setAvatarRoam(false)
        assertEquals("", repo.snapshot().avatarRoamTrail)
    }

    @Test fun forgetting_clears_the_trail_without_turning_roam_off() = runBlocking {
        repo.setAvatarRoam(true)
        repo.setAvatarRoamTrail("0.2,0.3;0.8,0.7")
        repo.clearAvatarRoamTrail()
        assertEquals("", repo.snapshot().avatarRoamTrail)
        assertTrue(repo.snapshot().avatarRoam)
    }
}
