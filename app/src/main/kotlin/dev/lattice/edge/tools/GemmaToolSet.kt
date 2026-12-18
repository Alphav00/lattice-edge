package dev.lattice.edge.tools

import com.google.ai.edge.litertlm.OpenApiTool
import com.google.ai.edge.litertlm.ToolProvider
import com.google.ai.edge.litertlm.tool
import dev.lattice.edge.model.ToolSpec

/**
 * Thin LiteRT-LM adapter for the shared [ToolBinding]: one native OpenAPI tool per bound
 * [ToolSpec], so Gemma sees only the tools requested for this call. The schema is the same
 * function schema Open WebUI gets ([toOpenApiFunctionJson]). LiteRT-LM calls [OpenApiTool.execute]
 * synchronously on its own thread, so it blocks on [ToolDispatch.callBlocking], which runs the tool through the
 * shared [ToolRunner] (and may wait for the user's confirm dialog). The library gives no async form; the wait is
 * bounded by a timeout and ends at once when the reply is stopped (hardening H3).
 */
object GemmaToolSet {
    fun providers(binding: ToolBinding, dispatch: ToolDispatch): List<ToolProvider> =
        binding.bound.map { tool(SpecTool(it, dispatch)) }

    private class SpecTool(private val spec: ToolSpec, private val dispatch: ToolDispatch) : OpenApiTool {
        private val description = spec.toOpenApiFunctionJson()

        override fun getToolDescriptionJsonString(): String = description

        override fun execute(paramsJsonString: String): String =
            dispatch.callBlocking(spec.name, paramsJsonString)
    }
}
