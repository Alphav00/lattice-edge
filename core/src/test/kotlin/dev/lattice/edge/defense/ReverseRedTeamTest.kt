package dev.lattice.edge.defense

import dev.lattice.edge.gate.GateResult
import dev.lattice.edge.gate.MacroBundleValidator
import dev.lattice.edge.ime.ImportValidator
import dev.lattice.edge.ime.ImeAction
import dev.lattice.edge.ime.ImeRouterPolicy
import dev.lattice.edge.ime.Sensitivity
import dev.lattice.edge.ime.SensitivityGate
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Reverse red team engineering, executable (docs/REVERSE_RED_TEAM.md).
 *
 * Each test plays one attack on the app, shows the control refuses it, and shows the strike-back
 * that the app applies after the attack is seen. An attack is closed only when both halves pass.
 */
class ReverseRedTeamTest {

    @Test fun every_threat_has_a_strike_and_a_log_word() {
        for (threat in Threat.entries) {
            val plan = StrikeBack.plan(threat)
            assertTrue("${threat.name} has no strike", plan.isNotEmpty())
            assertEquals("${threat.name} must end with its note", Strike.Note(threat.word), plan.last())
            assertTrue("${threat.name} needs a log word", threat.word.isNotBlank())
            assertTrue(
                "${threat.name} word must be one lowercase log word",
                threat.word.all { it.isLowerCase() || it == '-' },
            )
        }
    }

    @Test fun a_password_field_is_refused_and_the_run_is_stopped() {
        val gate = SensitivityGate.classify(
            inputType = SensitivityGate.TYPE_CLASS_TEXT or SensitivityGate.TYPE_TEXT_VARIATION_PASSWORD,
            imeOptions = 0,
        )
        assertEquals(Sensitivity.SENSITIVE, gate)

        val plan = StrikeBack.plan(Threat.SENSITIVE_FIELD_READ, running = true, cloudOpen = true)

        assertTrue(Strike.StopRun in plan)
        assertTrue(Strike.ForgetRun in plan)
        // The field was never read: the user's cloud setting is not touched.
        assertFalse(Strike.CloseCloud in plan)
    }

    @Test fun a_private_run_cannot_open_the_cloud_and_the_cloud_is_closed() {
        val allowed = ImeRouterPolicy.cloudAllowed(
            rules = emptyList(),
            pkg = "com.example.app",
            action = ImeAction.MacroRun,
            allowEverywhere = true,
            privateMode = true,
        )
        assertFalse(allowed)

        val plan = StrikeBack.plan(
            Threat.CLOUD_LEAK,
            host = "com.example.app",
            running = true,
            cloudOpen = true,
        )

        assertTrue(Strike.StopRun in plan)
        assertTrue(Strike.CloseCloud in plan)
        assertTrue(Strike.BlockHost("com.example.app") in plan)
        assertTrue(Strike.ForgetRun in plan)
    }

    @Test fun a_blocked_host_is_refused_from_the_next_field() = runTest {
        val blocked = mutableListOf<String>()
        val center = DefenseCenter(blockHost = { blocked += it })
        val plan = center.strike(
            Threat.CLOUD_LEAK,
            host = "com.example.leak",
            running = true,
            cloudOpen = true,
        )

        assertTrue(Strike.BlockHost("com.example.leak") in plan)
        assertEquals(listOf("com.example.leak"), blocked)
        assertEquals(
            Sensitivity.SENSITIVE,
            SensitivityGate.classify(
                inputType = SensitivityGate.TYPE_CLASS_TEXT,
                imeOptions = 0,
                hostPackage = "com.example.leak",
                neverAi = blocked.toSet(),
            ),
        )
    }

    @Test fun a_file_that_carries_policy_is_rejected_and_quarantined() = runTest {
        val res = ImportValidator.validate("""{"cloud_rules":[]}""".toByteArray())
        assertTrue(res is ImportValidator.Result.Rejected)

        val quarantined = mutableListOf<String>()
        val center = DefenseCenter(blockHost = {}, quarantine = { quarantined += it })
        val plan = center.strike(Threat.POLICY_TAMPER, artifact = "sha256:abc", running = false)

        assertEquals(
            listOf(Strike.Quarantine("sha256:abc"), Strike.Note("policy-tamper")),
            plan,
        )
        assertEquals(listOf("sha256:abc"), quarantined)
    }

    @Test fun an_unsigned_macro_bundle_is_a_hard_stop_and_is_quarantined() {
        val res = MacroBundleValidator.validateAndVerify("""{"bundle_version":"1.0.0"}""", emptyMap())
        assertTrue(res is GateResult.HardStop)

        val plan = StrikeBack.plan(Threat.MACRO_TAMPER, artifact = "bundle-7")

        assertEquals(
            listOf(Strike.Quarantine("bundle-7"), Strike.Note("macro-tamper")),
            plan,
        )
    }

    @Test fun one_failed_strike_does_not_stop_the_others() = runTest {
        var cloudClosed = false
        val logs = mutableListOf<String>()
        val center = DefenseCenter(
            blockHost = { throw IllegalStateException("db locked") },
            closeCloud = { cloudClosed = true },
            log = { logs += it },
        )

        val plan = center.strike(
            Threat.SECRET_EXFIL,
            host = "com.example.app",
            running = false,
            cloudOpen = true,
        )

        assertTrue(cloudClosed)
        assertTrue(Strike.StopRun !in plan) // no run was active
        assertTrue("failed:block-host" in logs)
        assertTrue("secret-exfil" in logs)
    }

    @Test fun a_plan_without_a_host_still_stops_the_run_and_the_cloud() {
        val plan = StrikeBack.plan(Threat.CLOUD_LEAK, host = null, running = true, cloudOpen = true)

        assertTrue(Strike.StopRun in plan)
        assertTrue(Strike.CloseCloud in plan)
        assertTrue(plan.none { it is Strike.BlockHost })
    }
}
