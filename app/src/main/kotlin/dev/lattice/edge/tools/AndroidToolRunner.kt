package dev.lattice.edge.tools

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.BatteryManager
import android.provider.AlarmClock
import dev.lattice.edge.data.NoteDao
import dev.lattice.edge.data.NoteEntity
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter

/** Executes [LocalTools] on the phone. Side-effect tools go through [ConfirmationBroker] first. */
class AndroidToolRunner(
    private val ctx: Context,
    private val notes: NoteDao,
    private val broker: ConfirmationBroker,
) : ToolRunner {

    override suspend fun run(name: String, argumentsJson: String): String {
        val obj = runCatching { Json.parseToJsonElement(argumentsJson.ifBlank { "{}" }) as? JsonObject }.getOrNull()
        val args = obj?.mapValues { (_, v) -> (v as? JsonPrimitive)?.content ?: v.toString() } ?: emptyMap()
        return execute(name, args)
    }

    suspend fun execute(name: String, args: Map<String, String?>): String {
        val spec = LocalTools.spec(name) ?: return "Unknown tool: $name"
        if (spec.sideEffect && !broker.confirm(name, summary(name, args))) {
            return "The user did not approve $name (or the app was not open to ask). It was NOT done. Tell the user."
        }
        return try {
            when (name) {
                LocalTools.GET_TIME -> ZonedDateTime.now().format(DateTimeFormatter.ofPattern("EEEE yyyy-MM-dd HH:mm:ss zzzz"))
                LocalTools.BATTERY_STATUS -> battery()
                LocalTools.SET_TIMER -> setTimer(args["seconds"]?.toDoubleOrNull()?.toInt(), args["label"])
                LocalTools.OPEN_URL -> openUrl(args["url"].orEmpty())
                LocalTools.REMEMBER -> remember(args["note"].orEmpty())
                LocalTools.RECALL -> recall(args["query"].orEmpty())
                else -> "Unknown tool: $name"
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            "Tool $name failed: ${e.message ?: e.javaClass.simpleName}"
        }
    }

    private fun summary(name: String, a: Map<String, String?>): String = when (name) {
        LocalTools.SET_TIMER -> "Start a ${a["seconds"]}-second timer" + (a["label"]?.takeIf { it.isNotBlank() }?.let { " \"$it\"" } ?: "")
        LocalTools.OPEN_URL -> "Open ${a["url"]}"
        LocalTools.REMEMBER -> "Save note: ${a["note"]}"
        else -> "$name $a"
    }

    private fun battery(): String {
        val bm = ctx.getSystemService(BatteryManager::class.java)
        val pct = bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)
        return "Battery $pct%, " + if (bm.isCharging) "charging" else "not charging"
    }

    private fun setTimer(seconds: Int?, label: String?): String {
        if (seconds == null || seconds !in 1..86_400) return "seconds must be between 1 and 86400"
        val i = Intent(AlarmClock.ACTION_SET_TIMER)
            .putExtra(AlarmClock.EXTRA_LENGTH, seconds)
            .putExtra(AlarmClock.EXTRA_SKIP_UI, true)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        if (!label.isNullOrBlank()) i.putExtra(AlarmClock.EXTRA_MESSAGE, label)
        return try { ctx.startActivity(i); "Timer set for $seconds seconds" } catch (e: ActivityNotFoundException) { "No clock app handles timers" }
    }

    private fun openUrl(url: String): String {
        val uri = Uri.parse(url)
        if (uri.scheme != "https" && uri.scheme != "http") return "Only http(s) URLs can be opened"
        ctx.startActivity(Intent(Intent.ACTION_VIEW, uri).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        return "Opened $url"
    }

    private suspend fun remember(note: String): String = withContext(Dispatchers.IO) {
        if (note.isBlank()) return@withContext "Nothing to remember"
        notes.insert(NoteEntity(text = note.trim().take(2_000)))
        "Saved"
    }

    private suspend fun recall(query: String): String = withContext(Dispatchers.IO) {
        val q = query.trim()
        var hits = if (q.isEmpty()) notes.latest(5) else notes.search(q, 5)
        if (hits.isEmpty() && q.contains(' ')) {
            hits = q.split(Regex("\\s+")).filter { it.length > 2 }.flatMap { notes.search(it, 3) }.distinctBy { it.id }.take(5)
        }
        if (hits.isEmpty()) "No matching notes" else hits.joinToString("\n") { "- ${it.text}" }
    }
}
