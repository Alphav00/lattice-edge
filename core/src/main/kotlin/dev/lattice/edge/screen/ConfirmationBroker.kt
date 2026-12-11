package dev.lattice.edge.screen

import kotlinx.coroutines.CancellationException
import kotlinx.serialization.Serializable
import java.util.UUID

@Serializable
enum class McpConnectorTarget {
    CLOUDFLARE_PORTAL,
    VERCEL_MCP,
}

@Serializable
enum class AuditReceiptStatus {
    CONFIRMED,
    DENIED_PRIVATE_MODE,
    DENIED_NEVER_AI,
    DENIED_UNCONFIRMED,
    NOT_VERIFIED,
}

/**
 * Deterministic `sha256_12` audit receipt emitted by [ConfirmationBroker] before any outbound
 * screen-context share.
 */
@Serializable
data class AuditReceipt(
    val receiptId: String,
    val sha256_12: String,
    val destination: String,
    val connector: McpConnectorTarget,
    val approved: Boolean,
    val timestampMs: Long,
    val status: AuditReceiptStatus,
)

/**
 * Privacy-invariant `S6_MONITOR` / `S8_FEEDBACK_LOOP` telemetry event.
 * Never stores raw screen-context text, package names, or prompt text.
 */
@Serializable
data class ScreenContextTelemetry(
    val signalType: String,
    val macroOrSkillId: String,
    val engineId: String,
    val timestampMs: Long,
    val receiptSha256_12: String,
)

fun interface UserConfirmationPrompt {
    suspend fun requestApproval(
        payloadSha256_12: String,
        connector: McpConnectorTarget,
        destination: String,
    ): Boolean
}

/**
 * Fail-closed authorization broker (`CHI-85` / `SYNAPSE`) gating outbound screen-context shares
 * to `@Cloudflare Mcp Portal` and `@Mcp Typescript Server On Vercel`.
 */
class ConfirmationBroker(
    private val clockMs: () -> Long = { System.currentTimeMillis() },
    private val idGenerator: () -> String = { UUID.randomUUID().toString() },
) {
    suspend fun authorize(
        payload: ScreenContextPayload,
        connector: McpConnectorTarget,
        destination: String,
        privateMode: Boolean,
        neverAiPackages: Set<String>,
        prompt: UserConfirmationPrompt,
    ): AuditReceipt {
        val now = clockMs()
        val id = idGenerator()

        if (privateMode) {
            return AuditReceipt(
                receiptId = id,
                sha256_12 = payload.sha256_12,
                destination = destination,
                connector = connector,
                approved = false,
                timestampMs = now,
                status = AuditReceiptStatus.DENIED_PRIVATE_MODE,
            )
        }

        if (payload.packageName in neverAiPackages) {
            return AuditReceipt(
                receiptId = id,
                sha256_12 = payload.sha256_12,
                destination = destination,
                connector = connector,
                approved = false,
                timestampMs = now,
                status = AuditReceiptStatus.DENIED_NEVER_AI,
            )
        }

        // A cancel must propagate to the caller, not become a denial: runCatching would
        // swallow CancellationException and record a user cancel as DENIED_UNCONFIRMED.
        // Any other prompt failure still fails closed.
        // Errors (not Exceptions) now propagate on purpose, not as a denial: no receipt, fails closed.
        val approved = try {
            prompt.requestApproval(payload.sha256_12, connector, destination)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            false
        }

        return AuditReceipt(
            receiptId = id,
            sha256_12 = payload.sha256_12,
            destination = destination,
            connector = connector,
            approved = approved,
            timestampMs = now,
            status = if (approved) AuditReceiptStatus.CONFIRMED else AuditReceiptStatus.DENIED_UNCONFIRMED,
        )
    }

    fun buildTelemetry(
        signalType: String,
        macroOrSkillId: String,
        engineId: String,
        receipt: AuditReceipt,
    ): ScreenContextTelemetry = ScreenContextTelemetry(
        signalType = signalType,
        macroOrSkillId = macroOrSkillId,
        engineId = engineId,
        timestampMs = clockMs(),
        receiptSha256_12 = receipt.sha256_12,
    )
}
