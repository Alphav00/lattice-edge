package dev.lattice.edge.notify

import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import androidx.core.app.NotificationCompat
import dev.lattice.edge.context.SelfSender
import dev.lattice.edge.context.ThreadContextStore
import dev.lattice.edge.context.ThreadMessage
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * Chat context for the keyboard (Chi 2026-12-19, v7). The public version of what Android System Intelligence does
 * for Gboard: message notifications carry the last messages of a conversation (MessagingStyle). They are kept in
 * memory only, per app, and the keyboard reads them for the app it is typing in. Nothing is written to disk or sent.
 * Turned on by the user in Settings > Notification access (or adb: cmd notification allow_listener).
 */
class ChatNotificationListener : NotificationListenerService() {
    override fun onListenerConnected() {
        ChatHistory.listening = true
        runCatching { activeNotifications?.forEach { take(it) } }
    }

    override fun onListenerDisconnected() {
        ChatHistory.listening = false
    }

    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        sbn?.let { runCatching { take(it) } }
    }

    private fun take(sbn: StatusBarNotification) {
        if (sbn.packageName == packageName) return
        val n = sbn.notification ?: return
        if (n.flags and android.app.Notification.FLAG_GROUP_SUMMARY != 0) return
        // sbn.key is the canonical thread id (one notification per conversation in chat apps); the title is for display.
        val key = sbn.key ?: return
        SecretaryLoop.rememberReplyAction(key, SecretaryLoop.findFreeFormRemoteInput(n))
        val style = NotificationCompat.MessagingStyle.extractMessagingStyleFromNotification(n)
        if (style != null) {
            val me = style.user.name?.toString()?.takeIf { it.isNotBlank() } ?: "You"
            val userKey = style.user.key
            fun self(m: NotificationCompat.MessagingStyle.Message) =
                SelfSender.isSelf(m.person != null, m.person?.key, m.person?.name?.toString(), userKey, style.user.name?.toString())
            val title = style.conversationTitle?.toString()
            val lines = style.messages.mapNotNull { m ->
                val text = m.text?.toString()?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
                ChatLine(sender = if (self(m)) me else m.person?.name?.toString() ?: me, text = text, at = m.timestamp)
            }
            ChatHistory.add(sbn.packageName, title, lines)
            val display = title ?: lines.lastOrNull { it.sender != me }?.sender ?: "chat"
            val msgs = style.messages.mapNotNull { m ->
                val text = m.text?.toString()?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
                val isSelf = self(m)
                ThreadMessage(if (isSelf) "SELF" else m.person?.name?.toString() ?: display, text, m.timestamp, isSelf)
            }
            Threads.feed(this, sbn.packageName, key, display, msgs)
            return
        }
        // Plain message notifications (no MessagingStyle): title = sender, text = message.
        if (n.category != android.app.Notification.CATEGORY_MESSAGE) return
        val ex = n.extras ?: return
        val sender = ex.getCharSequence(android.app.Notification.EXTRA_TITLE)?.toString() ?: return
        val text = ex.getCharSequence(android.app.Notification.EXTRA_TEXT)?.toString()?.takeIf { it.isNotBlank() } ?: return
        ChatHistory.add(sbn.packageName, sender, listOf(ChatLine(sender, text, sbn.postTime)))
        Threads.feed(this, sbn.packageName, key, sender, listOf(ThreadMessage(sender, text, sbn.postTime, false)))
    }
}

/** Phase 2: the shared per-conversation store ([ThreadContextStore]) the listener feeds and the keyboard reads. */
object Threads {
    val store = ThreadContextStore()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    /** Feeds [msgs] into thread [key]; a new incoming message wakes the Secretary loop. */
    fun feed(ctx: android.content.Context, pkg: String, key: String, title: String, msgs: List<ThreadMessage>) {
        if (msgs.isEmpty()) return
        val app = ctx.applicationContext
        scope.launch {
            if (store.upsertMessages(pkg, key, msgs)) {
                val latestInbound = msgs.lastOrNull { !it.isSelf }
                if (latestInbound != null) {
                    // Use local wall clock for scheduler staleness/movement so external notification skew cannot distort stalls.
                    SecretaryLoop.recordAgentPulse(
                        agentId = key,
                        displayName = title,
                        summary = latestInbound.text,
                        nowMs = System.currentTimeMillis(),
                        needsJudgeAction = false,
                        progressToken = "${latestInbound.timestampMs}:${latestInbound.text.hashCode()}",
                    )
                }
                SecretaryLoop.onNewMessage(app, pkg, key, title)
            }
        }
    }
}

data class ChatLine(val sender: String, val text: String, val at: Long)

/** The last messages per app, from notifications, in memory only. */
object ChatHistory {
    const val MAX_PER_APP = 40

    @Volatile var listening: Boolean = false

    private class Thread(var title: String?, val lines: ArrayDeque<ChatLine>)
    private val byApp = HashMap<String, Thread>()

    @Synchronized
    fun add(pkg: String, title: String?, lines: List<ChatLine>) {
        if (lines.isEmpty()) return
        val t = byApp.getOrPut(pkg) { Thread(title, ArrayDeque()) }
        if (!title.isNullOrBlank()) t.title = title
        for (l in lines.sortedBy { it.at }) {
            if (t.lines.any { it.sender == l.sender && it.text == l.text && it.at == l.at }) continue
            t.lines.addLast(l)
            while (t.lines.size > MAX_PER_APP) t.lines.removeFirst()
        }
    }

    /** Oldest first. Empty when nothing came from [pkg]. */
    @Synchronized
    fun recent(pkg: String): Pair<String?, List<ChatLine>> {
        val t = byApp[pkg] ?: return null to emptyList()
        return t.title to t.lines.sortedBy { it.at }
    }

    @Synchronized
    fun clear() = byApp.clear()
}
