package dev.lattice.edge.agent

import dev.lattice.edge.engine.ChatEngine
import dev.lattice.edge.model.ChatMsg
import dev.lattice.edge.model.Role

/**
 * Renders a template by replacing `{{name}}` placeholders with values. Placeholders that are not
 * supplied cause the render to fail with the list of missing names. Source markers in the reply
 * use the form `[source <name> part <n>]`.
 */
object PromptTemplate {
    const val SOURCE_MARKER_FORM = "[source <name> part <n>]"

    fun render(template: String, values: Map<String, String>): Rendered {
        val missing = mutableListOf<String>()
        val out = StringBuilder()
        var i = 0
        while (i < template.length) {
            val open = template.indexOf("{{", i)
            if (open < 0) {
                out.append(template.substring(i))
                break
            }
            out.append(template.substring(i, open))
            val close = template.indexOf("}}", open + 2)
            if (close < 0) {
                out.append(template.substring(open))
                break
            }
            val name = template.substring(open + 2, close).trim()
            val value = values[name]
            if (value == null) {
                missing += name
                out.append("{{").append(name).append("}}")
            } else {
                out.append(value)
            }
            i = close + 2
        }
        return if (missing.isEmpty()) Rendered.Ok(out.toString()) else Rendered.Missing(missing)
    }
}

sealed interface Rendered {
    data class Ok(val text: String) : Rendered
    data class Missing(val names: List<String>) : Rendered
}
