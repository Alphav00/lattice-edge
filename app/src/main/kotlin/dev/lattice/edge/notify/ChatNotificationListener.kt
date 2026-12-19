package dev.lattice.edge.notify

import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import androidx.core.app.NotificationCompat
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
        val style = NotificationCompat.MessagingStyle.extractMessagingStyleFromNotification(n)
        if (style != null) {
            val me = style.user.name?.toString()?.takeIf { it.isNotBlank() } ?: "You"
            val title = style.conversationTitle?.toString()
            val lines = style.messages.mapNotNull { m ->
                val text = m.text?.toString()?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
                ChatLine(sender = m.person?.name?.toString() ?: me, text = text, at = m.timestamp)
            }
            ChatHistory.add(sbn.packageName, title, lines)
            val thread = title ?: lines.lastOrNull { it.sender != me }?.sender ?: return
            val msgs = style.messages.mapNotNull { m ->
                val text = m.text?.toString()?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
                val self = m.person == null
                ThreadMessage(if (self) "SELF" else m.person?.name?.toString() ?: thread, text, m.timestamp, self)
            }
            Threads.feed(sbn.packageName, thread, msgs)
            return
        }
        // Plain message notifications (no MessagingStyle): title = sender, text = message.
        if (n.category != android.app.Notification.CATEGORY_MESSAGE) return
        val ex = n.extras ?: return
        val sender = ex.getCharSequence(android.app.Notification.EXTRA_TITLE)?.toString() ?: return
        val text = ex.getCharSequence(android.app.Notification.EXTRA_TEXT)?.toString()?.takeIf { it.isNotBlank() } ?: return
        ChatHistory.add(sbn.packageName, sender, listOf(ChatLine(sender, text, sbn.postTime)))
        Threads.feed(sbn.packageName, sender, listOf(ThreadMessage(sender, text, sbn.postTime, false)))
    }
}

/** Phase 2: the shared per-conversation store ([ThreadContextStore]) the listener feeds and the keyboard reads. */
object Threads {
    val store = ThreadContextStore()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    fun feed(pkg: String, thread: String, msgs: List<ThreadMessage>) {
        if (msgs.isEmpty()) return
        scope.launch { store.upsertMessages(pkg, thread, msgs) }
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
