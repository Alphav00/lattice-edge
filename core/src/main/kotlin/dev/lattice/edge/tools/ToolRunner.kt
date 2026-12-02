package dev.lattice.edge.tools

/**
 * Caller-supplied execution context for [ToolRunner].
 * [preApproved] must only be set by trusted caller/config policy, never from raw model JSON arguments.
 */
data class ToolExecutionContext(
    val sessionId: String = "default",
    val preApproved: Boolean = false,
    val rpcTimeoutMs: Long? = null,
    val idempotencyKey: String? = null,
)

/**
 * Executes an on-device tool by name. Implementations MUST ask the user to confirm any
 * tool whose [dev.lattice.edge.model.ToolSpec.sideEffect] is true (unless explicitly pre-approved),
 * and return a refusal or queued-status string (not throw) when declined, queued, or unavailable.
 */
fun interface ToolRunner {
    suspend fun run(name: String, argumentsJson: String): String

    suspend fun runWithContext(
        name: String,
        argumentsJson: String,
        context: ToolExecutionContext,
    ): String = run(name, argumentsJson)
}
