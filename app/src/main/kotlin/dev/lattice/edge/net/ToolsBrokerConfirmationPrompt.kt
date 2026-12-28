package dev.lattice.edge.net

import dev.lattice.edge.screen.McpConnectorTarget
import dev.lattice.edge.screen.UserConfirmationPrompt
import dev.lattice.edge.tools.ConfirmationBroker
import dev.lattice.edge.tools.ConfirmationStatus

/**
 * `:app` adapter bridging [UserConfirmationPrompt] to [ConfirmationBroker.confirmWithOutcome].
 * Fails closed on [ConfirmationStatus.NO_UI], [ConfirmationStatus.DENIED], and
 * [ConfirmationStatus.PENDING_QUEUED], and displays only the `sha256_12` digest.
 */
class ToolsBrokerConfirmationPrompt(
    private val broker: ConfirmationBroker,
    private val sessionIdProvider: () -> String = { "default" },
    private val toolName: String = DEFAULT_TOOL_NAME,
    private val rpcWaitMs: Long = DEFAULT_RPC_WAIT_MS,
) : UserConfirmationPrompt {
    override suspend fun requestApproval(
        payloadSha256_12: String,
        connector: McpConnectorTarget,
        destination: String,
    ): Boolean {
        val digest = payloadSha256_12.trim().lowercase()
        if (!SHA256_12_HEX.matches(digest)) return false

        val outcome = broker.confirmWithOutcome(
            tool = toolName,
            summary = "sha256_12=$digest",
            sessionId = sessionIdProvider().ifBlank { "default" },
            preApproved = false,
            rpcWaitMs = rpcWaitMs,
            arguments = mapOf(
                "sha256_12" to digest,
                "connector" to connector.name,
                "destination" to destination,
            ),
            heading = "Allow outbound chat?",
            targetLabel = "${connector.name} -> $destination",
            argumentsText = "sha256_12: $digest",
        )
        return outcome.allowed &&
            outcome.status != ConfirmationStatus.NO_UI &&
            outcome.status != ConfirmationStatus.DENIED &&
            outcome.status != ConfirmationStatus.PENDING_QUEUED
    }

    companion object {
        const val DEFAULT_TOOL_NAME = "outbound_chat_completion"
        const val DEFAULT_RPC_WAIT_MS = 60_000L
        private val SHA256_12_HEX = Regex("^[0-9a-f]{12}$")
    }
}
