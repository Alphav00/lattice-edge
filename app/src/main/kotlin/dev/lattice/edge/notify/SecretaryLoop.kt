package dev.lattice.edge.notify

import android.Manifest
import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.RemoteInput
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import java.util.concurrent.atomic.AtomicBoolean
import android.os.SystemClock
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import dev.lattice.edge.R
import dev.lattice.edge.context.AgentLaneState
import dev.lattice.edge.context.BoundedReplyCache
import dev.lattice.edge.context.CoreGatePolicy
import dev.lattice.edge.context.GateDecision
import dev.lattice.edge.context.JudgeActionCoordinator
import dev.lattice.edge.context.JudgeAgentMode
import dev.lattice.edge.context.JudgeAgentRollupScheduler
import dev.lattice.edge.context.JudgeDigest
import dev.lattice.edge.context.JudgeSeverity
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
import kotlinx.coroutines.CancellationException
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
    @JvmField @Volatile var mode: SecretaryDeliveryMode = SecretaryDeliveryMode.OFF
    @JvmField @Volatile var judgeWindowOpen: Boolean = true
    @JvmField @Volatile var lastPolicyDiagnostic: String? = null
    /** Structured receipt for a draft posted via real on-device Judge Digest notification (null until observed). */
    data class LiveNotificationDraftReceipt(
        val atMs: Long,
        val pkg: String,
        val buildSha: String,
        val postedOk: Boolean,
    )

    /** Maximum age (15 minutes) for a live notification draft receipt to remain valid proof. */
    const val LIVE_NOTIFICATION_PROOF_MAX_AGE_MS: Long = 15L * 60L * 1000L

    /** Full receipt binding notify/draft success state, timestamp, and build SHA. */
    @Volatile var lastLiveNotificationReceipt: LiveNotificationDraftReceipt? = null
        private set
    /** Timestamp (epoch ms) of the last successful draft posted via real on-device Judge Digest notification (derived atomically from [lastLiveNotificationReceipt]). */
    val lastLiveNotificationDraftAtMs: Long?
        get() = lastLiveNotificationReceipt?.takeIf { it.postedOk }?.atMs
    /** Package name of the last successful draft posted via real on-device Judge Digest notification (derived atomically from [lastLiveNotificationReceipt]). */
    val lastLiveNotificationDraftPkg: String?
        get() = lastLiveNotificationReceipt?.takeIf { it.postedOk }?.pkg

    /**
     * Fails closed unless a real notification draft succeeded ([LiveNotificationDraftReceipt.postedOk]),
     * falls within [maxAgeMs] of [nowMs] (no future or stale timestamps), and matches [currentBuildSha]
     * (never blank or `NOT_AVAILABLE`).
     */
    fun isLiveNotificationProofValid(
        currentBuildSha: String,
        nowMs: Long = System.currentTimeMillis(),
        maxAgeMs: Long = LIVE_NOTIFICATION_PROOF_MAX_AGE_MS,
    ): Boolean {
        val r = lastLiveNotificationReceipt ?: return false
        if (!r.postedOk) return false
        if (r.atMs <= 0L || r.atMs > nowMs) return false
        if ((nowMs - r.atMs) > maxAgeMs) return false
        if (currentBuildSha.isBlank() || currentBuildSha == "NOT_AVAILABLE") return false
        return r.buildSha == currentBuildSha
    }

    const val ACTION_SEND = "dev.lattice.edge.SECRETARY_SEND"
    const val ACTION_DEFER = "dev.lattice.edge.SECRETARY_DEFER"
    const val ACTION_SKIP = "dev.lattice.edge.SECRETARY_SKIP"
    const val ACTION_DISMISS = "dev.lattice.edge.SECRETARY_DISMISS"
    const val ACTION_CYCLE_MODE = "dev.lattice.edge.SECRETARY_CYCLE_MODE"
    const val EXTRA_KEY = "thread_key"
    const val EXTRA_PKG = "pkg"
    const val EXTRA_TEXT = "text"
    const val JUDGE_DIGEST_NOTIFICATION_ID = 7000
    private const val TAG = "secretary"

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val cooldown = ReplyCooldownGate()
    internal val rollupScheduler = JudgeAgentRollupScheduler()
    private val replyActions = BoundedReplyCache<Notification.Action>(maxEntries = 64) {
        rollupScheduler.snapshot(System.currentTimeMillis(), judgeWindowOpen).activeDecision?.actionKey
    }
    @Volatile private var router: LocalRouter? = null
    private val draftInFlight = AtomicBoolean(false)
    @Volatile internal var sessionProvider: ((Context?) -> LocalLlmSession)? = null
    @Volatile internal var suggestionPoster: ((key: String, title: String, draftText: String) -> Unit)? = null
    @Volatile internal var notifyPoster: ((ctx: Context, id: Int, notification: Notification) -> Unit)? = null
    @Volatile internal var thermalBlockReasonProvider: (() -> String?)? = null
    @Volatile internal var powerSaveProvider: (() -> Boolean)? = null

    internal fun isDraftInFlight(): Boolean = draftInFlight.get()

    internal fun tryAcquireDraftSlotForTest(): Boolean = draftInFlight.compareAndSet(false, true)

    internal fun releaseDraftSlotForTest() {
        draftInFlight.set(false)
    }

    internal fun setLastLiveNotificationReceiptForTest(receipt: LiveNotificationDraftReceipt?) {
        lastLiveNotificationReceipt = receipt
    }

    internal fun resetTestHooks() {
        router = null
        sessionProvider = null
        suggestionPoster = null
        notifyPoster = null
        thermalBlockReasonProvider = null
        powerSaveProvider = null
        draftInFlight.set(false)
        mode = SecretaryDeliveryMode.OFF
        judgeWindowOpen = true
        lastLiveNotificationReceipt = null
    }

    /** Pure production gate evaluated by [canRunBackgroundInference] and self-tests without mutating global state. */
    internal fun evaluateBackgroundInferenceGate(
        deliveryMode: SecretaryDeliveryMode,
        thermalPolicy: dev.lattice.edge.power.ThermalPolicy?,
        thermalBlockReasonOverride: String? = null,
        powerSaveMode: Boolean,
        inFlight: Boolean,
    ): Pair<Boolean, String> {
        if (deliveryMode == SecretaryDeliveryMode.OFF) return false to "Secretary mode is OFF"
        val thermalReason = thermalBlockReasonOverride
            ?: thermalPolicy?.let { p ->
                p.inferenceBlockReason() ?: if (p.throttleHeavyModels) "Device hot: background Secretary paused." else null
            }
        if (thermalReason != null) return false to thermalReason
        if (powerSaveMode) return false to "Battery Saver is active: background Secretary paused."
        if (inFlight) return false to "Another Secretary draft is already in flight."
        return true to "allowed"
    }

    /** Checks mode, thermal policy, Battery Saver, and single-slot concurrency before background LLM work. */
    internal fun canRunBackgroundInference(ctx: Context?): Pair<Boolean, String> =
        evaluateBackgroundInferenceGate(
            deliveryMode = mode,
            thermalPolicy = ctx?.applicationContext?.graph?.thermalMonitor?.policy?.value,
            thermalBlockReasonOverride = thermalBlockReasonProvider?.invoke(),
            powerSaveMode = powerSaveProvider?.invoke()
                ?: (ctx?.getSystemService(Context.POWER_SERVICE) as? PowerManager)?.isPowerSaveMode
                ?: false,
            inFlight = draftInFlight.get(),
        )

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
        severity: JudgeSeverity = if (needsJudgeAction) JudgeSeverity.P2_REVIEW else JudgeSeverity.P3_INFO,
        downstreamBlockedCount: Int = 0,
        progressToken: String? = null,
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
        severity = severity,
        downstreamBlockedCount = downstreamBlockedCount,
        progressToken = progressToken,
        judgeWindowOpen = judgeWindowOpen,
    )

    /** Returns the active 3-tier oversight mode (`SECRETARY`, `ADVOCATE`, or `AUTOPOETIC`). */
    fun currentAgentMode(): JudgeAgentMode = rollupScheduler.currentMode()

    /** Sets the active 3-tier oversight mode. */
    fun setAgentMode(newMode: JudgeAgentMode): JudgeAgentMode = rollupScheduler.setMode(newMode)

    /** Cycles `SECRETARY -> ADVOCATE -> AUTOPOETIC -> SECRETARY`. */
    fun cycleAgentMode(): JudgeAgentMode = rollupScheduler.cycleMode()

    /** Returns the current rolled-up [JudgeDigest] ordered on the critical path. */
    fun currentDigest(nowMs: Long = System.currentTimeMillis()): JudgeDigest =
        rollupScheduler.snapshot(nowMs, judgeWindowOpen)

    /** Marks [agentId] handled and promotes the next critical-path decision, if any. */
    fun acknowledgeAgent(agentId: String, nowMs: Long = System.currentTimeMillis()): JudgeDigest =
        rollupScheduler.acknowledge(agentId, nowMs, judgeWindowOpen)

    /** Resolves the currently active judge decision and advances the single-focus queue. */
    fun acknowledgeActive(nowMs: Long = System.currentTimeMillis()): JudgeDigest =
        rollupScheduler.resolveActiveDecision(nowMs, judgeWindowOpen)

    fun rememberReplyAction(key: String, action: Notification.Action?) {
        if (action == null) return
        replyActions.put(key, action)
    }

    private fun replyAction(key: String): Notification.Action? = replyActions.get(key)

    /** Called by the listener after the store took a new non-self message in [key]. */
    fun onNewMessage(ctx: Context, pkg: String, key: String, title: String) {
        val m = mode
        val (allowedByThermal, thermalMsg) = canRunBackgroundInference(ctx)
        if (!allowedByThermal) {
            lastPolicyDiagnostic = "Skipped $pkg: $thermalMsg"
            android.util.Log.i(TAG, lastPolicyDiagnostic!!)
            return
        }
        val decision = CoreGatePolicy.evaluate(pkg, ctx.packageName)
        if (!decision.allowed) {
            lastPolicyDiagnostic = "Skipped $pkg: ${decision.reason}"
            android.util.Log.i(TAG, lastPolicyDiagnostic!!)
            return
        }
        if (replyAction(key) == null) {
            lastPolicyDiagnostic = "Skipped $pkg: notification has no inline reply action"
            android.util.Log.i(TAG, lastPolicyDiagnostic!!)
            return
        }
        if (!cooldown.tryAcquire(key, SystemClock.elapsedRealtime())) return
        if (!draftInFlight.compareAndSet(false, true)) {
            cooldown.release(key)
            lastPolicyDiagnostic = "Skipped $pkg: Another Secretary draft is already in flight."
            android.util.Log.i(TAG, lastPolicyDiagnostic!!)
            return
        }
        val app = ctx.applicationContext
        scope.launch {
            try {
                try {
                    draftAndPost(pkg = pkg, key = key, title = title, ctx = app, deliveryMode = m)
                } catch (e: CancellationException) {
                    cooldown.release(key)
                    throw e
                } catch (e: Throwable) {
                    android.util.Log.w(TAG, "failed: " + e.message)
                    cooldown.release(key)
                }
            } finally {
                draftInFlight.set(false)
            }
        }
    }

    /**
     * Core secretary routing + draft suggestion step. Accepts nullable [ctx] and uses injectable
     * [sessionProvider] / [suggestionPoster] seams so JVM tests can exercise the pipeline without a device.
     */
    internal suspend fun draftAndPost(
        pkg: String,
        key: String,
        title: String,
        ctx: Context? = null,
        deliveryMode: SecretaryDeliveryMode = mode,
        nowMs: Long = System.currentTimeMillis(),
    ): JudgeDigest? {
        val r = router ?: run {
            val session = sessionProvider?.invoke(ctx)
                ?: EngineLlmSession(requireNotNull(ctx) { "Context required when sessionProvider is not set" }.graph.gemma)
            LocalRouter(session).also { router = it }
        }
        val env = Threads.store.snapshotEnvelope(pkg, key, mode = OperatingMode.SECRETARY)
        val d = r.route(env)
        val draft = d.autoReplyDraft.trim()
        if (ctx != null) {
            android.util.Log.i(TAG, "pkg=$pkg action=${d.action} draft=${draft.length} chips=${d.replyChips.size}")
        }
        if (draft.isEmpty()) {
            cooldown.release(key)
            return null
        }
        val severity = if (d.action.contains("URGENT", ignoreCase = true)) {
            JudgeSeverity.P0_BLOCKER
        } else {
            JudgeSeverity.P2_REVIEW
        }
        val token = "${d.action}:${draft.hashCode()}"
        return when (deliveryMode) {
            SecretaryDeliveryMode.AUTONOMOUS_DISCLOSED -> {
                if (ctx != null) send(ctx, pkg, key, SecretaryReplyFormatter.formatForSend(draft, autonomous = true))
                null
            }
            else -> {
                val formatted = SecretaryReplyFormatter.formatForSend(draft, autonomous = false)
                val digest = recordAgentPulse(
                    agentId = key,
                    displayName = title,
                    summary = formatted,
                    nowMs = nowMs,
                    reportedState = AgentLaneState.NEEDS_JUDGE,
                    needsJudgeAction = true,
                    actionKey = key,
                    actionText = formatted,
                    actionPkg = pkg,
                    severity = severity,
                    downstreamBlockedCount = 0,
                    progressToken = token,
                )
                suggestionPoster?.invoke(key, title, formatted)
                if (ctx != null) {
                    val posted = postJudgeDigest(ctx, digest)
                    if (sessionProvider == null && notifyPoster == null) {
                        lastLiveNotificationReceipt = LiveNotificationDraftReceipt(
                            atMs = nowMs,
                            pkg = pkg,
                            buildSha = dev.lattice.edge.BuildConfig.GIT_SHA,
                            postedOk = posted,
                        )
                    }
                }
                digest
            }
        }
    }

    private fun postDraft(
        ctx: Context,
        pkg: String,
        key: String,
        title: String,
        text: String,
        severity: JudgeSeverity = JudgeSeverity.P2_REVIEW,
        downstreamBlockedCount: Int = 0,
        progressToken: String? = null,
    ) {
        val digest = recordAgentPulse(
            agentId = key,
            displayName = title,
            summary = text,
            nowMs = System.currentTimeMillis(),
            reportedState = AgentLaneState.NEEDS_JUDGE,
            needsJudgeAction = true,
            actionKey = key,
            actionText = text,
            actionPkg = pkg,
            severity = severity,
            downstreamBlockedCount = downstreamBlockedCount,
            progressToken = progressToken,
        )
        postJudgeDigest(ctx, digest)
    }

    /** Posts or updates the single Judge Digest notification surfacing at most 1 active 1-tap Send action plus Defer/Skip/Dismiss. */
    internal fun postJudgeDigest(ctx: Context, digest: JudgeDigest, failureNotice: String? = null): Boolean {
        val active = digest.activeDecision ?: run {
            runCatching { NotificationManagerCompat.from(ctx).cancel(JUDGE_DIGEST_NOTIFICATION_ID) }
            return false
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(ctx, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            return false
        }
        val manager = NotificationManagerCompat.from(ctx)
        if (!manager.areNotificationsEnabled()) {
            return false
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val nm = ctx.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return false
            if (nm.getNotificationChannel(Notifications.CH_ALERTS) == null) {
                Notifications.ensureChannels(ctx)
            }
            val channel = nm.getNotificationChannel(Notifications.CH_ALERTS) ?: return false
            if (channel.importance == NotificationManager.IMPORTANCE_NONE) {
                return false
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                val groupId = channel.group
                if (groupId != null) {
                    val group = nm.getNotificationChannelGroup(groupId)
                    if (group?.isBlocked == true) {
                        return false
                    }
                }
            }
        }
        val actionKey = active.actionKey ?: active.agentId
        val actionPkg = active.actionPkg.orEmpty()
        val actionText = active.actionText ?: active.summary
        val body = buildString {
            if (!failureNotice.isNullOrBlank()) {
                append(failureNotice).append("\n\n")
            }
            append(actionText)
            active.recommendation?.let { rec ->
                append("\n\nRecommended: ").append(rec.action)
                append("\nWhy: ").append(rec.rationale)
                append("\nTrade-off: ").append(rec.tradeOff)
            }
            if (digest.waitingQueueSummary.isNotEmpty()) {
                append("\n\nWaiting (")
                append(digest.waitingQueueCount)
                append("):\n")
                digest.waitingQueueSummary.forEach { append("• ").append(it).append('\n') }
            }
        }.trimEnd()
        val dismissIntent = PendingIntent.getBroadcast(
            ctx, JUDGE_DIGEST_NOTIFICATION_ID + 3,
            Intent(ctx, SecretaryReceiver::class.java).setAction(ACTION_DISMISS)
                .putExtra(EXTRA_KEY, actionKey)
                .putExtra("nid", JUDGE_DIGEST_NOTIFICATION_ID),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val builder = NotificationCompat.Builder(ctx, Notifications.CH_ALERTS)
            .setSmallIcon(R.drawable.ic_stat_edge)
            .setContentTitle("HexCore [${digest.mode.label}] · ${active.displayName} (${digest.headline})")
            .setContentText(failureNotice ?: actionText)
            .setStyle(NotificationCompat.BigTextStyle().bigText(body))
            .setAutoCancel(true)
            .setDeleteIntent(dismissIntent)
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
        val defer = PendingIntent.getBroadcast(
            ctx, JUDGE_DIGEST_NOTIFICATION_ID + 1,
            Intent(ctx, SecretaryReceiver::class.java).setAction(ACTION_DEFER)
                .putExtra(EXTRA_KEY, actionKey)
                .putExtra("nid", JUDGE_DIGEST_NOTIFICATION_ID),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val cycleMode = PendingIntent.getBroadcast(
            ctx, JUDGE_DIGEST_NOTIFICATION_ID + 4,
            Intent(ctx, SecretaryReceiver::class.java).setAction(ACTION_CYCLE_MODE)
                .putExtra(EXTRA_KEY, actionKey)
                .putExtra("nid", JUDGE_DIGEST_NOTIFICATION_ID),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        builder.addAction(0, "Defer 2h", defer)
        builder.addAction(0, "Mode: ${digest.mode.label}", cycleMode)
        return try {
            val notification = builder.build()
            if (digest.activeDecision == null) {
                runCatching { manager.cancel(JUDGE_DIGEST_NOTIFICATION_ID) }
                return false
            }
            val customPoster = notifyPoster
            if (customPoster != null) {
                customPoster(ctx, JUDGE_DIGEST_NOTIFICATION_ID, notification)
            } else {
                manager.notify(JUDGE_DIGEST_NOTIFICATION_ID, notification)
            }
            true
        } catch (e: CancellationException) {
            throw e
        } catch (_: SecurityException) {
            false
        } catch (_: Throwable) {
            false
        }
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

    /** Refreshes the single Judge Digest notification after an action or failure notice. */
    internal fun refreshJudgeDigest(ctx: Context, digest: JudgeDigest, failureNotice: String? = null) =
        postJudgeDigest(ctx, digest, failureNotice)
}

/** Handles Send / Defer / Skip / Swipe-Dismiss actions on the HexCore Judge Digest notification. */
class SecretaryReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, intent: Intent) {
        val nowMs = System.currentTimeMillis()
        if (intent.action == SecretaryLoop.ACTION_CYCLE_MODE) {
            SecretaryLoop.cycleAgentMode()
            val digest = SecretaryLoop.currentDigest(nowMs)
            if (digest.activeDecision != null) {
                SecretaryLoop.refreshJudgeDigest(ctx, digest)
            }
            return
        }
        val key = intent.getStringExtra(SecretaryLoop.EXTRA_KEY) ?: return
        val outcome = when (intent.action) {
            SecretaryLoop.ACTION_SEND -> {
                val pkg = intent.getStringExtra(SecretaryLoop.EXTRA_PKG) ?: return
                val text = intent.getStringExtra(SecretaryLoop.EXTRA_TEXT) ?: return
                val sent = SecretaryLoop.send(ctx, pkg, key, text)
                JudgeActionCoordinator.onSendAttempt(SecretaryLoop.rollupScheduler, key, sent, nowMs, SecretaryLoop.judgeWindowOpen)
            }
            SecretaryLoop.ACTION_DEFER -> JudgeActionCoordinator.onDefer(SecretaryLoop.rollupScheduler, key, nowMs, judgeWindowOpen = SecretaryLoop.judgeWindowOpen)
            SecretaryLoop.ACTION_SKIP -> JudgeActionCoordinator.onSkip(SecretaryLoop.rollupScheduler, key, nowMs, SecretaryLoop.judgeWindowOpen)
            SecretaryLoop.ACTION_DISMISS -> JudgeActionCoordinator.onSwipeDismiss(SecretaryLoop.rollupScheduler, key, nowMs, SecretaryLoop.judgeWindowOpen)
            else -> return
        }
        if (intent.action == SecretaryLoop.ACTION_DISMISS) return
        if (outcome.digest.activeDecision != null || outcome.failureNotice != null) {
            SecretaryLoop.refreshJudgeDigest(ctx, outcome.digest, outcome.failureNotice)
        } else {
            val nid = intent.getIntExtra("nid", 0)
            if (nid != 0) runCatching { NotificationManagerCompat.from(ctx).cancel(nid) }
        }
    }
}
