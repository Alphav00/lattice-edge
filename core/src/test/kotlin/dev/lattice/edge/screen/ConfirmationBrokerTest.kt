@file:OptIn(ExperimentalCoroutinesApi::class)

package dev.lattice.edge.screen

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class ConfirmationBrokerTest {

    private val samplePayload = ScreenContextPayload.bounded(
        packageName = "com.example.app",
        redactedText = "visible notes text",
        nodeCount = 4,
        capturedAtEpochMs = 1_700_000_000_000L,
    )

    @Test
    fun `fails closed when privateMode is enabled without invoking prompt`() = runTest {
        val broker = ConfirmationBroker(clockMs = { 999L }, idGenerator = { "rec-1" })
        var promptCalled = false
        val receipt = broker.authorize(
            payload = samplePayload,
            connector = McpConnectorTarget.CLOUDFLARE_PORTAL,
            destination = "https://lattice.pathofphi.com/mcp",
            privateMode = true,
            neverAiPackages = emptySet(),
        ) { _, _, _ ->
            promptCalled = true
            true
        }

        assertFalse(promptCalled)
        assertFalse(receipt.approved)
        assertEquals(AuditReceiptStatus.DENIED_PRIVATE_MODE, receipt.status)
        assertEquals(samplePayload.sha256_12, receipt.sha256_12)
    }

    @Test
    fun `fails closed when package is in neverAiPackages`() = runTest {
        val broker = ConfirmationBroker(clockMs = { 999L }, idGenerator = { "rec-2" })
        val receipt = broker.authorize(
            payload = samplePayload,
            connector = McpConnectorTarget.VERCEL_MCP,
            destination = "https://mcp.example.vercel.app",
            privateMode = false,
            neverAiPackages = setOf("com.example.app"),
        ) { _, _, _ -> true }

        assertFalse(receipt.approved)
        assertEquals(AuditReceiptStatus.DENIED_NEVER_AI, receipt.status)
    }

    @Test
    fun `emits confirmed AuditReceipt and metadata-only telemetry on user approval`() = runTest {
        val broker = ConfirmationBroker(clockMs = { 1234L }, idGenerator = { "rec-3" })
        val receipt = broker.authorize(
            payload = samplePayload,
            connector = McpConnectorTarget.CLOUDFLARE_PORTAL,
            destination = "https://lattice.pathofphi.com/mcp",
            privateMode = false,
            neverAiPackages = emptySet(),
        ) { _, _, _ -> true }

        assertTrue(receipt.approved)
        assertEquals(AuditReceiptStatus.CONFIRMED, receipt.status)
        assertEquals(samplePayload.sha256_12, receipt.sha256_12)

        val telemetry = broker.buildTelemetry(
            signalType = "Kept",
            macroOrSkillId = ";syn",
            engineId = "MCP_PORTAL",
            receipt = receipt,
        )
        assertEquals(receipt.sha256_12, telemetry.receiptSha256_12)
        assertEquals(";syn", telemetry.macroOrSkillId)
    }

    @Test
    fun `rethrows CancellationException from the prompt instead of recording a denial`() = runTest {
        val broker = ConfirmationBroker(clockMs = { 999L }, idGenerator = { "rec-4" })
        try {
            val receipt = broker.authorize(
                payload = samplePayload,
                connector = McpConnectorTarget.CLOUDFLARE_PORTAL,
                destination = "https://lattice.pathofphi.com/mcp",
                privateMode = false,
                neverAiPackages = emptySet(),
            ) { _, _, _ -> throw CancellationException("user dismissed prompt") }
            fail("expected CancellationException, got receipt with status ${receipt.status}")
        } catch (e: CancellationException) {
            assertEquals("user dismissed prompt", e.message)
        }
    }

    @Test
    fun `fails closed with DENIED_UNCONFIRMED when the prompt throws a non-cancellation error`() = runTest {
        val broker = ConfirmationBroker(clockMs = { 999L }, idGenerator = { "rec-5" })
        val receipt = broker.authorize(
            payload = samplePayload,
            connector = McpConnectorTarget.VERCEL_MCP,
            destination = "https://mcp.example.vercel.app",
            privateMode = false,
            neverAiPackages = emptySet(),
        ) { _, _, _ -> throw IllegalStateException("prompt UI unavailable") }

        assertFalse(receipt.approved)
        assertEquals(AuditReceiptStatus.DENIED_UNCONFIRMED, receipt.status)
    }

    @Test
    fun `cancelling the caller while the prompt is suspended produces no receipt`() = runTest {
        val broker = ConfirmationBroker(clockMs = { 999L }, idGenerator = { "rec-6" })
        var promptStarted = false
        var receipt: AuditReceipt? = null
        val job = launch {
            receipt = broker.authorize(
                payload = samplePayload,
                connector = McpConnectorTarget.CLOUDFLARE_PORTAL,
                destination = "https://lattice.pathofphi.com/mcp",
                privateMode = false,
                neverAiPackages = emptySet(),
            ) { _, _, _ ->
                promptStarted = true
                awaitCancellation()
            }
        }
        runCurrent()
        assertTrue(promptStarted)

        job.cancel()
        job.join()

        assertTrue(job.isCancelled)
        assertNull("a cancelled authorize must not yield a receipt", receipt)
    }
}
