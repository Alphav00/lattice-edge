package dev.lattice.edge.gate

import dev.lattice.edge.avatar.OverlayMacros
import dev.lattice.edge.horus.HorusSigning
import dev.lattice.edge.horus.HorusTrust
import dev.lattice.edge.horus.JdkEd25519
import dev.lattice.edge.horus.Sighting
import dev.lattice.edge.horus.SkillEntry
import dev.lattice.edge.horus.SkillUpdates
import dev.lattice.edge.ime.ImportValidator
import dev.lattice.edge.net.CfAccess
import dev.lattice.edge.net.McpDispatchResult
import dev.lattice.edge.net.McpPortalClient
import dev.lattice.edge.screen.AuditReceipt
import dev.lattice.edge.screen.AuditReceiptStatus
import dev.lattice.edge.screen.McpConnectorTarget
import dev.lattice.edge.screen.ScreenContextPayload
import dev.lattice.edge.tools.ToolCallApprovals
import kotlinx.coroutines.test.runTest
import okhttp3.Request
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.Base64

class AuthFlowGateTest {

    @Test fun cf_access_rejects_placeholder_credentials() {
        val blank = CfAccess.validateCredentials("", "real-secret")
        assertTrue(blank is GateResult.HardStop)
        assertEquals("ZP-04", (blank as GateResult.HardStop).failure.gateId)

        val dummy = CfAccess.validateCredentials("cf-id", "DUMMY_SECRET")
        assertTrue(dummy is GateResult.HardStop)
        assertEquals("ZP-05", (dummy as GateResult.HardStop).failure.gateId)

        val tbd = CfAccess.validateCredentials("cf-id", "[" + "TB" + "D]")
        assertTrue(tbd is GateResult.HardStop)
        assertEquals("ZP-06", (tbd as GateResult.HardStop).failure.gateId)

        assertThrows(IllegalArgumentException::class.java) {
            CfAccess.applyHeaders(Request.Builder().url("https://lattice.pathofphi.com/mcp"), "cf-id", "CHANGEME")
        }
    }

    @Test fun mcp_portal_client_rejects_placeholder_credentials_without_consuming_receipt() = runTest {
        val payload = ScreenContextPayload.bounded(
            packageName = "com.example.docs",
            redactedText = "clean screen snippet",
            nodeCount = 1,
            capturedAtEpochMs = 1_700_000_000_500L,
        )
        val receipt = AuditReceipt(
            receiptId = "rec-auth-1",
            sha256_12 = payload.sha256_12,
            destination = "https://lattice.pathofphi.com/mcp",
            connector = McpConnectorTarget.CLOUDFLARE_PORTAL,
            approved = true,
            timestampMs = 1_700_000_000_600L,
            status = AuditReceiptStatus.CONFIRMED,
        )
        val client = McpPortalClient()
        val res = client.dispatchScreenContext(
            endpointUrl = "https://lattice.pathofphi.com/mcp",
            payload = payload,
            receipt = receipt,
            cfAccessClientId = "cf-id",
            cfAccessClientSecret = "DUMMY_SECRET",
        )
        assertTrue(res is McpDispatchResult.NotVerified)
        assertTrue((res as McpDispatchResult.NotVerified).reason.contains("ZP-05"))

        val badEndpoint = client.dispatchScreenContext(
            endpointUrl = "https://lattice.pathofphi.com/{{ENV}}",
            payload = payload,
            receipt = receipt.copy(destination = "https://lattice.pathofphi.com/{{ENV}}"),
            cfAccessClientId = "cf-id",
            cfAccessClientSecret = "real-secret",
        )
        assertTrue(badEndpoint is McpDispatchResult.NotVerified)
        assertTrue((badEndpoint as McpDispatchResult.NotVerified).reason.contains("ZP-03"))
    }

    @Test fun horus_signing_and_skill_updates_enforce_zp_gate() {
        val signer = JdkEd25519.TestSigner()
        assertThrows(IllegalArgumentException::class.java) {
            HorusSigning.signSighting(Sighting(true, 1, 10, "CHANGEME"), "edge-pixel10", signer, 1_765_000_000)
        }
        assertThrows(IllegalArgumentException::class.java) {
            HorusSigning.signNote("Note with " + "TO" + "DO", "edge-pixel10", signer, 1_765_000_000)
        }

        val sha = "a".repeat(64)
        val badEntry = SkillEntry(
            name = "valid-skill",
            version = "1.0.0-" + "TB" + "D",
            manifestUrl = "${HorusTrust.ORIGIN}/v1/manifests/$sha",
            bundleUrl = "${HorusTrust.ORIGIN}/v1/artifacts/$sha.zip",
        )
        assertFalse(SkillUpdates.isAcceptable(badEntry))
    }

    @Test fun tool_call_approvals_enforce_zp_gate() {
        assertThrows(IllegalArgumentException::class.java) {
            ToolCallApprovals.callKey("s-1", "TO" + "DO", mapOf("a" to "1"), "Run tool")
        }
        val approvals = ToolCallApprovals(ttlMs = 1_000L)
        assertThrows(IllegalArgumentException::class.java) {
            approvals.grant("[" + "TB" + "D]", "s-1", nowMs = 0L)
        }
    }

    @Test fun import_validator_and_overlay_macros_enforce_zp_and_macro_bundle_gate() {
        val badImport = """{"version":1,"prompts":[{"title":"Clean","body":"Draft with [Insert name]"}],"macros":[]}"""
        val importRes = ImportValidator.validate(badImport.encodeToByteArray())
        assertTrue(importRes is ImportValidator.Result.Rejected)
        assertTrue((importRes as ImportValidator.Result.Rejected).reason.contains("ZP-06"))

        val goldenDir = listOf(File("fixtures/golden"), File("../fixtures/golden")).first { it.isDirectory }
        val keysJson = kotlinx.serialization.json.Json.parseToJsonElement(
            File(goldenDir, "rfc8032_test_keys.json").readText()
        ) as kotlinx.serialization.json.JsonObject
        val keyMap = mapOf(
            "k1" to Base64.getUrlDecoder().decode((keysJson["k1"] as kotlinx.serialization.json.JsonPrimitive).content),
            "k2" to Base64.getUrlDecoder().decode((keysJson["k2"] as kotlinx.serialization.json.JsonPrimitive).content),
        )
        val k1Raw = File(goldenDir, "rfc8032_valid_k1.json").readText()
        val loaded = OverlayMacros.loadBundle(k1Raw, keyMap)
        assertTrue(loaded is GateResult.Pass)
        val slot0 = (loaded as GateResult.Pass).value.macros.first()
        val expanded = OverlayMacros.expandSlot(slot0, "Analyze this architecture")
        assertTrue(expanded is GateResult.Pass)
        val blocked = OverlayMacros.expandSlot(slot0, "Analyze " + "TO" + "DO")
        assertTrue(blocked is GateResult.HardStop)
        assertEquals("ZP-01", (blocked as GateResult.HardStop).failure.gateId)
    }
}
