package dev.lattice.edge.tools

import com.google.ai.edge.litertlm.OpenApiTool
import com.google.ai.edge.litertlm.ToolProvider
import com.google.ai.edge.litertlm.tool
import dev.lattice.edge.model.ToolSpec
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.jsonObject

/**
 * Thin LiteRT-LM adapter for the shared [ToolBinding]: one native OpenAPI tool per bound
 * [ToolSpec], so Gemma sees only the tools requested for this call. The schema is the same
 * function schema Open WebUI gets ([toOpenAiTool]). LiteRT-LM calls [OpenApiTool.execute]
 * synchronously on its own thread, so it blocks on [ToolDispatch], which runs the tool through the
 * shared [ToolRunner] (and may wait for the user's confirm dialog).
 */
object GemmaToolSet {
    fun providers(binding: ToolBinding, dispatch: ToolDispatch): List<ToolProvider> =
        binding.bound.map { tool(SpecTool(it, dispatch)) }

    internal class SpecTool(private val spec: ToolSpec, private val dispatch: ToolDispatch) : OpenApiTool {
        private val description = spec.toOpenAiTool().getValue("function").jsonObject.toString()

        override fun getToolDescriptionJsonString(): String = description

        override fun execute(paramsJsonString: String): String =
            runBlocking { dispatch.call(spec.name, paramsJsonString) }
    }
}
