package dev.lattice.edge.tools

/**
 * Caller-supplied execution context for [ToolRunner].
 * [preApproved] must only be set by trusted caller/config policy, never from raw model JSON arguments.
 */
data class ToolExecutionContext(
    val sessionId: String = "default",
    val preApproved: Boolean = false,
    val rpcTimeoutMs: Long? = null,
    /**
     * The caller's id for this call (Open WebUI sends the tool call id). It comes from the server, so
     * it never decides whether a call is approved: approvals are bound to the call's own content.
     */
    val idempotencyKey: String? = null,
    /**
     * True only when the model that asked for the tool runs on this phone (Gemma through
     * [ToolDispatch]). Default false, so a caller that does not say counts as a cloud route and
     * gets no private data (recall leaves out private scratch notes).
     */
    val onDevice: Boolean = false,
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

    /**
     * Runs a tool for an on-device model. [ToolDispatch] (the on-device engines' path) calls this;
     * the Open WebUI path calls [runWithContext] and never this. The default ignores the route.
     */
    suspend fun runOnDevice(name: String, argumentsJson: String): String = run(name, argumentsJson)
}
