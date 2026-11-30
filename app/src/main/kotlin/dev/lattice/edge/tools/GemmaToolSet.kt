package dev.lattice.edge.tools

import com.google.ai.edge.litertlm.Tool
import com.google.ai.edge.litertlm.ToolParam
import com.google.ai.edge.litertlm.ToolSet
import kotlinx.coroutines.runBlocking

/**
 * The [LocalTools] set exposed to Gemma as native LiteRT-LM tools. LiteRT-LM turns the
 * camelCase method names into snake_case tool names (getTime -> get_time), matching
 * [LocalTools]. LiteRT-LM calls these synchronously on its own thread, so they block on the
 * shared [AndroidToolRunner] (which may wait for the user's confirm dialog).
 */
class GemmaToolSet(private val runner: AndroidToolRunner) : ToolSet {

    @Tool(description = "Get the current local date, time and time zone of the phone.")
    fun getTime(): String = run(LocalTools.GET_TIME)

    @Tool(description = "Get the phone battery level in percent and whether it is charging.")
    fun batteryStatus(): String = run(LocalTools.BATTERY_STATUS)

    @Tool(description = "Start a countdown timer in the phone's clock app. Needs user confirmation.")
    fun setTimer(
        @ToolParam(description = "Timer length in seconds (1-86400).") seconds: Int,
        @ToolParam(description = "Short label for the timer.") label: String,
    ): String = run(LocalTools.SET_TIMER, "seconds" to seconds.toString(), "label" to label)

    @Tool(description = "Open an http(s) URL in the phone's browser. Needs user confirmation.")
    fun openUrl(@ToolParam(description = "Absolute http or https URL.") url: String): String =
        run(LocalTools.OPEN_URL, "url" to url)

    @Tool(description = "Save a short note to the on-device memory. Needs user confirmation.")
    fun remember(@ToolParam(description = "The note to save.") note: String): String =
        run(LocalTools.REMEMBER, "note" to note)

    @Tool(description = "Search the on-device memory notes and return the best matches.")
    fun recall(@ToolParam(description = "Words to search for.") query: String): String =
        run(LocalTools.RECALL, "query" to query)

    private fun run(name: String, vararg args: Pair<String, String?>): String =
        runBlocking { runner.execute(name, args.toMap()) }
}
