package dev.lattice.edge.tools

/**
 * Executes an on-device tool by name. Implementations MUST ask the user to confirm any
 * tool whose [dev.lattice.edge.model.ToolSpec.sideEffect] is true, and return a refusal
 * string (not throw) when the user declines or no UI is available to ask.
 */
fun interface ToolRunner {
    suspend fun run(name: String, argumentsJson: String): String
}
