package dev.lattice.edge.tools

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.BatteryManager
import android.provider.AlarmClock
import dev.lattice.edge.data.NoteDao
import dev.lattice.edge.data.NoteEntity
import dev.lattice.edge.gate.ZeroPlaceholderGate
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter

/** Executes [LocalTools] on the phone. Side-effect tools go through [ConfirmationBroker] first. */
class AndroidToolRunner(
    private val ctx: Context,
    private val notes: NoteDao,
    private val broker: ConfirmationBroker,
    private val sessionIdProvider: () -> String = { "default" },
    private val preApprovedTools: Set<String> = emptySet(),
    private val defaultRpcTimeoutMs: Long = 60_000L,
) : ToolRunner {

    override suspend fun run(name: String, argumentsJson: String): String =
        runWithContext(
            name = name,
            argumentsJson = argumentsJson,
            context = ToolExecutionContext(sessionId = sessionIdProvider()),
        )

    override suspend fun runWithContext(
        name: String,
        argumentsJson: String,
        context: ToolExecutionContext,
    ): String {
        val obj = runCatching { Json.parseToJsonElement(argumentsJson.ifBlank { "{}" }) as? JsonObject }.getOrNull()
        val args = obj?.mapValues { (_, v) ->
            when (v) {
                is JsonNull -> null
                is JsonPrimitive -> v.content
                else -> v.toString()
            }
        } ?: emptyMap()
        return execute(name, args, context)
    }

    suspend fun execute(
        name: String,
        args: Map<String, String?>,
        context: ToolExecutionContext = ToolExecutionContext(sessionId = sessionIdProvider()),
    ): String {
        val spec = LocalTools.spec(name) ?: return "Unknown tool: $name"
        if (spec.sideEffect) {
            // Never trust raw model JSON args for bypass; only trusted caller/config policy may pre-approve.
            val preApproved = context.preApproved || name in preApprovedTools
            val outcome = broker.confirmWithOutcome(
                tool = name,
                summary = summary(name, args),
                sessionId = context.sessionId,
                preApproved = preApproved,
                rpcWaitMs = context.rpcTimeoutMs ?: defaultRpcTimeoutMs,
                dedupeKey = context.idempotencyKey,
            )
            if (!outcome.allowed) {
                return when (outcome.status) {
                    ConfirmationStatus.PENDING_QUEUED ->
                        "PENDING_APPROVAL: tool=$name requestId=${outcome.requestId} status=QUEUED receipt=${outcome.receipt.receiptId}; awaiting user confirmation"
                    ConfirmationStatus.DENIED, ConfirmationStatus.NO_UI ->
                        "The user did not approve $name (or the app was not open to ask). It was NOT done. Tell the user."
                    else ->
                        "The user did not approve $name. It was NOT done. Tell the user."
                }
            }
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
        val trimmed = note.trim().take(2_000)
        if (trimmed.isBlank()) return@withContext "Nothing to remember"
        ZeroPlaceholderGate.scanText(trimmed, "memory.note")?.let { failure ->
            return@withContext "REFUSED (${failure.gateId}/${failure.code}): ${failure.message}"
        }
        if (notes.latest(5).any { it.text == trimmed }) {
            return@withContext "Already remembered"
        }
        notes.insert(NoteEntity(text = trimmed))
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
