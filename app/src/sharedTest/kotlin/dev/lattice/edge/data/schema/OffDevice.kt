package dev.lattice.edge.data.schema

import android.os.Build
import org.junit.Assume.assumeTrue

/**
 * True under Robolectric (CI and local unit tests), false on a real phone. sharedTest also compiles
 * into androidTest, which docs/E2E_PIXEL.md stage 6 runs inside the installed app's own process.
 * Either sign is enough: Robolectric's build fingerprint, or a JVM that is not Android's runtime
 * (ART reports java.vm.name "Dalvik"), so CI can never skip these tests by mistake.
 */
val runningUnderRobolectric: Boolean
    get() = Build.FINGERPRINT == "robolectric" || System.getProperty("java.vm.name") != "Dalvik"

/**
 * Skips the calling test on a real phone. For tests that write the app's real settings DataStore
 * (SettingsRepository has one fixed file per app): on the Pixel they would change Chi's own
 * settings, such as the current chat, "memories in chat" or the emoji lexicon's seed flag. CI still
 * runs them under Robolectric. Call it first in @Before, and guard @After against a skipped setup.
 */
fun assumeOffDevice() {
    assumeTrue("writes the app's real settings; runs under Robolectric only", runningUnderRobolectric)
}
