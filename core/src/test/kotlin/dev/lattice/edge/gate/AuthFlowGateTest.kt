package dev.lattice.edge.gate

import dev.lattice.edge.avatar.OverlayMacros
import dev.lattice.edge.engine.OwuiConfig
import dev.lattice.edge.horus.HorusSigning
import dev.lattice.edge.horus.HorusTrust
import dev.lattice.edge.horus.JdkEd25519
import dev.lattice.edge.horus.Sighting
import dev.lattice.edge.horus.SkillEntry
import dev.lattice.edge.horus.SkillUpdates
import dev.lattice.edge.ime.ImportValidator
import dev.lattice.edge.ime.Macro
import dev.lattice.edge.net.CfAccess
import dev.lattice.edge.net.McpDispatchResult
import dev.lattice.edge.net.McpPortalClient
import dev.lattice.edge.screen.AuditReceipt
import dev.lattice.edge.screen.AuditReceiptStatus
import dev.lattice.edge.screen.McpConnectorTarget
import dev.lattice.edge.screen.ScreenContextPayload
import dev.lattice.edge.tools.ToolCallApprovals
import kotlinx.coroutines.test.runTest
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

        val owui = { secret: String -> OwuiConfig("https://owui.example.org", "cf-id.access", secret, "sk-1", "m").complete }
        assertFalse(owui("CHANGE" + "ME"))
        assertFalse(owui(""))
        assertTrue(owui("9f86d081884c7d659a2feaa0c55ad015a3bf4f1b2b0b822cd15d6c15b0f00a08"))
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
        // A note is the user's own words: placeholders in it are allowed.
        HorusSigning.signNote("Note with " + "TO" + "DO and an ellipsis" + "...", "edge-pixel10", signer, 1_765_000_000)

        val sha = "a".repeat(64)
        val badEntry = SkillEntry(
            name = "valid-skill",
            version = "1.0.0-" + "TB" + "D",
            manifestUrl = "${HorusTrust.ORIGIN}/v1/manifests/$sha",
            bundleUrl = "${HorusTrust.ORIGIN}/v1/artifacts/$sha.zip",
        )
        assertFalse(SkillUpdates.isAcceptable(badEntry))
    }

    @Test fun user_text_is_never_gated() {
        val ellipsis = "Rewrite this so it sounds calmer" + "..."
        val todo = "TO" + "DO list for Friday"
        val template = "Summarise {" + "{selection}" + "} in two lines"
        val bracket = "Price is [" + "TB" + "D], ask Sam"
        val lorem = "Use lorem" + " ipsum as filler for the mockup"
        val corpus = listOf(ellipsis, todo, template, bracket, lorem)

        for (text in corpus) {
            // Tool confirmation summaries quote user content.
            ToolCallApprovals.callKey("s-1", "send_message", mapOf("to" to "Sam"), text)
            // Overlay free text and macro chips: only a blank ask stops.
            assertTrue(text, OverlayMacros.validateFreeText(text) is GateResult.Pass<*>)
            assertTrue(text, OverlayMacros.expand(Macro.AUDIT, text) is GateResult.Pass<*>)
            // Library import, which is also how a backup is restored.
            val esc = text.replace("\"", "\\\"")
            val file = """{"version":1,"prompts":[{"title":"$esc","body":"$esc"}],"macros":[{"name":"$esc","fragment":"$esc"}]}"""
            val res = ImportValidator.validate(file.encodeToByteArray())
            assertTrue("$text -> $res", res is ImportValidator.Result.Ok)
        }
    }

    @Test fun signed_macro_bundle_is_gated_on_load() {
        val goldenDir = listOf(File("fixtures/golden"), File("../fixtures/golden")).first { it.isDirectory }
        val keysJson = kotlinx.serialization.json.Json.parseToJsonElement(
            File(goldenDir, "rfc8032_test_keys.json").readText()
        ) as kotlinx.serialization.json.JsonObject
        val keyMap = mapOf(
            "k1" to Base64.getUrlDecoder().decode((keysJson["k1"] as kotlinx.serialization.json.JsonPrimitive).content),
            "k2" to Base64.getUrlDecoder().decode((keysJson["k2"] as kotlinx.serialization.json.JsonPrimitive).content),
        )
        val k1Raw = File(goldenDir, "rfc8032_valid_k1.json").readText()
        assertTrue(MacroBundleLoader.loadAndVerify(k1Raw, keyMap) is GateResult.Pass)

        // One changed byte in a signed field breaks the signature.
        val tampered = k1Raw.replaceFirst("\"label\": \"", "\"label\": \"X")
        assertTrue(tampered != k1Raw)
        assertTrue(MacroBundleLoader.loadAndVerify(tampered, keyMap) is GateResult.HardStop)

        // A key that is not pinned is refused.
        assertTrue(MacroBundleLoader.loadAndVerify(k1Raw, mapOf("k2" to keyMap.getValue("k2"))) is GateResult.HardStop)
    }
}
