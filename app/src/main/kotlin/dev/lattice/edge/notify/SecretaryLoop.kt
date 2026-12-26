package dev.lattice.edge.notify

import android.app.Notification
import android.app.PendingIntent
import android.app.RemoteInput
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.os.SystemClock
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import dev.lattice.edge.R
import dev.lattice.edge.context.AgentLaneState
import dev.lattice.edge.context.CoreGatePolicy
import dev.lattice.edge.context.JudgeAgentRollupScheduler
import dev.lattice.edge.context.JudgeDigest
import dev.lattice.edge.context.LocalLlmSession
import dev.lattice.edge.context.LocalRouter
import dev.lattice.edge.context.OperatingMode
import dev.lattice.edge.context.ReplyCooldownGate
import dev.lattice.edge.context.SecretaryDeliveryMode
import dev.lattice.edge.context.SecretaryReplyFormatter
import dev.lattice.edge.engine.ChatEngine
import dev.lattice.edge.engine.ContextBudget
import dev.lattice.edge.graph
import dev.lattice.edge.model.ChatEvent
import dev.lattice.edge.model.ChatMsg
import dev.lattice.edge.model.Role
import dev.lattice.edge.service.Notifications
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/**
 * [LocalLlmSession] over an on-device [ChatEngine] (Gemma): one SYSTEM instruction and one USER prompt,
 * fitted to the engine window, no tools, tokens joined. Errors come back as "".
 */
class EngineLlmSession(private val engine: ChatEngine, private val timeoutMs: Long = 45_000L) : LocalLlmSession {
    override suspend fun generate(system: String, user: String): String {
        if (!engine.available()) return ""
        val history = fitted(listOf(ChatMsg(Role.SYSTEM, system), ChatMsg(Role.USER, user)))
        val out = StringBuilder()
        withTimeoutOrNull(timeoutMs) {
            engine.stream(history, emptyList()).collect { ev -> if (ev is ChatEvent.Token) out.append(ev.text) }
        }
        return out.toString()
    }

    /** [history] fitted to [engine]'s window; unchanged when the engine has no window. Estimates on counter failure. */
    private suspend fun fitted(history: List<ChatMsg>): List<ChatMsg> {
        runCatching { engine.prepareContextWindow() }
        val window = engine.contextTokens ?: return history
        val w = ContextBudget.windowFor(window, engine.replyTokens)
        val counter: (String) -> Int? = { text -> runCatching { engine.countTokens(text) }.getOrNull() }
        return ContextBudget.fit(history, w, tokenCounter = counter).history
    }
}

/**
 * Secretary loop (Phase 2, hackathon). A new incoming message in a chat notification -> LocalRouter drafts a reply on
 * the phone -> by default a "HexCore draft" notification with a Send button (REQUIRE_USER_TAP). AUTONOMOUS_DISCLOSED
 * sends at once through the chat app's own inline reply, always prefixed "[Auto-reply] ". Never sends in the user's
 * name without either their tap or that disclosure.
 */
object SecretaryLoop {
    @JvmField @Volatile var mode: SecretaryDeliveryMode = SecretaryDeliveryMode.REQUIRE_USER_TAP

    const val ACTION_SEND = "dev.lattice.edge.SECRETARY_SEND"
    const val EXTRA_KEY = "thread_key"
    const val EXTRA_PKG = "pkg"
    const val EXTRA_TEXT = "text"
    const val JUDGE_DIGEST_NOTIFICATION_ID = 7000
    private const val TAG = "secretary"

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val cooldown = ReplyCooldownGate()
    private val rollupScheduler = JudgeAgentRollupScheduler()
    private val replyActions = HashMap<String, Notification.Action>()
    @Volatile private var router: LocalRouter? = null

    /** Records an agent/thread pulse into the critical-path rollup scheduler without invoking the LLM or sending. */
    fun recordAgentPulse(
        agentId: String,
        displayName: String,
        summary: String,
        nowMs: Long = System.currentTimeMillis(),
        reportedState: AgentLaneState = AgentLaneState.MOVING,
        needsJudgeAction: Boolean = reportedState == AgentLaneState.NEEDS_JUDGE,
        actionKey: String? = null,
        actionText: String? = null,
        actionPkg: String? = null,
    ): JudgeDigest = rollupScheduler.recordUpdate(
        agentId = agentId,
        displayName = displayName,
        summary = summary,
        nowMs = nowMs,
        reportedState = reportedState,
        needsJudgeAction = needsJudgeAction,
        actionKey = actionKey,
        actionText = actionText,
        actionPkg = actionPkg,
    )

    /** Returns the current rolled-up [JudgeDigest] ordered on the critical path. */
    fun currentDigest(nowMs: Long = System.currentTimeMillis()): JudgeDigest = rollupScheduler.snapshot(nowMs)

    /** Marks [agentId] handled and promotes the next critical-path decision, if any. */
    fun acknowledgeAgent(agentId: String, nowMs: Long = System.currentTimeMillis()): JudgeDigest =
        rollupScheduler.acknowledge(agentId, nowMs)

    /** Resolves the currently active judge decision and advances the single-focus queue. */
    fun acknowledgeActive(nowMs: Long = System.currentTimeMillis()): JudgeDigest =
        rollupScheduler.resolveActiveDecision(nowMs)

    @Synchronized fun rememberReplyAction(key: String, action: Notification.Action?) {
        if (action == null) return
        replyActions[key] = action
        while (replyActions.size > 64) replyActions.remove(replyActions.keys.first())
    }

    @Synchronized private fun replyAction(key: String): Notification.Action? = replyActions[key]

    /** Called by the listener after the store took a new non-self message in [key]. */
    fun onNewMessage(ctx: Context, pkg: String, key: String, title: String) {
        val m = mode
        if (m == SecretaryDeliveryMode.OFF) return
        if (!CoreGatePolicy.allows(pkg, ctx.packageName)) return
        if (replyAction(key) == null) return
        if (!cooldown.tryAcquire(key, SystemClock.elapsedRealtime())) return
        val app = ctx.applicationContext
        scope.launch {
            runCatching {
                val r = router ?: LocalRouter(EngineLlmSession(app.graph.gemma)).also { router = it }
                val env = Threads.store.snapshotEnvelope(pkg, key, mode = OperatingMode.SECRETARY)
                val d = r.route(env)
                val draft = d.autoReplyDraft.trim()
                android.util.Log.i(TAG, "pkg=$pkg action=${d.action} draft=${draft.length} chips=${d.replyChips.size}")
                if (draft.isEmpty()) { cooldown.release(key); return@launch }
                when (m) {
                    SecretaryDeliveryMode.AUTONOMOUS_DISCLOSED -> send(app, pkg, key, SecretaryReplyFormatter.formatForSend(draft, autonomous = true))
                    else -> postDraft(app, pkg, key, title, SecretaryReplyFormatter.formatForSend(draft, autonomous = false))
                }
            }.onFailure { android.util.Log.w(TAG, "failed: " + it.message); cooldown.release(key) }
        }
    }

    private fun postDraft(ctx: Context, pkg: String, key: String, title: String, text: String) {
        val digest = recordAgentPulse(
            agentId = key,
            displayName = title,
            summary = text,
            reportedState = AgentLaneState.NEEDS_JUDGE,
            needsJudgeAction = true,
            actionKey = key,
            actionText = text,
            actionPkg = pkg,
        )
        postJudgeDigest(ctx, digest)
    }

    /** Posts or updates the single Judge Digest notification surfacing at most 1 active 1-tap Send action. */
    private fun postJudgeDigest(ctx: Context, digest: JudgeDigest) {
        val active = digest.activeDecision ?: run {
            runCatching { NotificationManagerCompat.from(ctx).cancel(JUDGE_DIGEST_NOTIFICATION_ID) }
            return
        }
        Notifications.ensureChannels(ctx)
        val actionKey = active.actionKey ?: active.agentId
        val actionPkg = active.actionPkg.orEmpty()
        val actionText = active.actionText ?: active.summary
        val body = buildString {
            append(actionText)
            if (digest.waitingQueueSummary.isNotEmpty()) {
                append("\n\nQueued (")
                append(digest.waitingQueueCount)
                append("):\n")
                digest.waitingQueueSummary.forEach { append("• ").append(it).append('\n') }
            }
        }.trimEnd()
        val builder = NotificationCompat.Builder(ctx, Notifications.CH_ALERTS)
            .setSmallIcon(R.drawable.ic_stat_edge)
            .setContentTitle("HexCore Judge · ${active.displayName} (${digest.headline})")
            .setContentText(actionText)
            .setStyle(NotificationCompat.BigTextStyle().bigText(body))
            .setAutoCancel(true)
        if (actionPkg.isNotBlank() && replyAction(actionKey) != null) {
            val send = PendingIntent.getBroadcast(
                ctx, JUDGE_DIGEST_NOTIFICATION_ID,
                Intent(ctx, SecretaryReceiver::class.java).setAction(ACTION_SEND)
                    .putExtra(EXTRA_KEY, actionKey)
                    .putExtra(EXTRA_PKG, actionPkg)
                    .putExtra(EXTRA_TEXT, actionText)
                    .putExtra("nid", JUDGE_DIGEST_NOTIFICATION_ID),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            )
            builder.addAction(0, "Send", send)
        }
        runCatching { NotificationManagerCompat.from(ctx).notify(JUDGE_DIGEST_NOTIFICATION_ID, builder.build()) }
    }

    /** Sends [text] through the chat app's own inline reply action. False when there is none or it was cancelled. */
    fun send(ctx: Context, pkg: String, key: String, text: String): Boolean {
        val action = replyAction(key) ?: return false
        val input = action.remoteInputs?.firstOrNull { it.allowFreeFormInput } ?: return false
        val fill = Intent().addFlags(Intent.FLAG_RECEIVER_FOREGROUND)
        RemoteInput.addResultsToIntent(arrayOf(input), fill, Bundle().apply { putCharSequence(input.resultKey, text) })
        return try {
            action.actionIntent.send(ctx, 0, fill)
            scope.launch { Threads.store.recordOutboundReply(pkg, key, text, System.currentTimeMillis()) }
            android.util.Log.i(TAG, "sent pkg=$pkg chars=${text.length}")
            true
        } catch (e: PendingIntent.CanceledException) {
            android.util.Log.w(TAG, "reply intent cancelled")
            false
        }
    }

    /** The first reply action of [n] with a free-form RemoteInput, or null. */
    fun findFreeFormRemoteInput(n: Notification): Notification.Action? =
        n.actions?.firstOrNull { a -> a.remoteInputs?.any { it.allowFreeFormInput } == true }

    /** Refreshes the single Judge Digest notification after an action is acknowledged. */
    internal fun refreshJudgeDigest(ctx: Context, digest: JudgeDigest) = postJudgeDigest(ctx, digest)
}

/** The "Send" button on a HexCore Judge Digest notification: the user's tap is the approval. */
class SecretaryReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, intent: Intent) {
        if (intent.action != SecretaryLoop.ACTION_SEND) return
        val key = intent.getStringExtra(SecretaryLoop.EXTRA_KEY) ?: return
        val pkg = intent.getStringExtra(SecretaryLoop.EXTRA_PKG) ?: return
        val text = intent.getStringExtra(SecretaryLoop.EXTRA_TEXT) ?: return
        SecretaryLoop.send(ctx, pkg, key, text)
        val nextDigest = SecretaryLoop.acknowledgeAgent(key)
        if (nextDigest.activeDecision != null) {
            SecretaryLoop.refreshJudgeDigest(ctx, nextDigest)
        } else {
            val nid = intent.getIntExtra("nid", 0)
            if (nid != 0) runCatching { NotificationManagerCompat.from(ctx).cancel(nid) }
        }
    }
}