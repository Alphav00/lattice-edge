package dev.lattice.edge.tts

import dev.lattice.edge.router.StoredReply
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.launch
import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.EmptyCoroutineContext

/**
 * One chat turn read aloud while its reply streams (#126). Pure apart from the [SpeechPlayer]
 * stream it opens through [open], so the app's SpeechController and the JVM tests share it.
 *
 * - [follow] false: nothing is read while streaming; [end] hands the finished reply to [readAtEnd]
 *   (a queued turn, auto-speak off, or a call).
 * - Each finished sentence of [texts] is pushed as soon as it is complete. The first one opens the
 *   utterance, unless [inCall] or [stopped] says otherwise, in which case the turn stays quiet.
 * - Once [stopped] is true or a push is refused (Stop, barge-in, another read-aloud), the turn stays
 *   quiet for good, [end] included.
 * - Restart (an engine fell back and its reply starts over): the old utterance is cancelled and the
 *   new reply is read from its start, so its opening may be heard again in substance. Accepted: the
 *   new reply is a different text and nothing safe to skip can be told apart from it.
 * - [end] with an error reply drops anything still queued; [cancel] (the send threw) is silent.
 */
class TurnSpeech(
    scope: CoroutineScope,
    private val id: String,
    private val follow: Boolean,
    texts: Flow<String?>,
    private val stopped: () -> Boolean,
    private val inCall: () -> Boolean,
    private val open: (id: String) -> SpeechPlayer.SpeechStream,
    private val readAtEnd: (finalId: String, reply: StoredReply) -> Unit,
    context: CoroutineContext = EmptyCoroutineContext,
) {
    private val streamer = SentenceStreamer()
    private var handle: SpeechPlayer.SpeechStream? = null
    private var lastText = ""
    private var done = false

    // Lazy, and started only once assigned: a quit() from the collector always sees the job to cancel.
    private val job: Job? = if (!follow) null else scope.launch(context, start = CoroutineStart.LAZY) {
        texts.filterNotNull().distinctUntilChanged().collect { feed(it) }
    }

    init {
        job?.start()
    }

    @Synchronized private fun feed(text: String) {
        if (done) return
        lastText = text
        var u = streamer.update(text)
        if (u is SentenceStreamer.Update.Restart) {
            handle?.cancel()
            handle = null
            u = streamer.update(text)
        }
        if (u is SentenceStreamer.Update.Emit) say(u.sentences)
    }

    /** Pushes [sentences], opening the utterance on the first. Stays quiet for good once stopped. */
    private fun say(sentences: List<String>) {
        if (sentences.isEmpty() || done) return
        if (stopped()) { quit(); return }
        val h = handle ?: run {
            if (inCall()) { quit(); return }
            open(id).also { handle = it }
        }
        for (s in sentences) if (!h.push(s)) { quit(); return }
    }

    private fun quit() {
        done = true
        job?.cancel()
    }

    /**
     * The turn is over: speaks what is left and lets the utterance end, shown as [finalId] from now
     * on. Only the stored [reply] text is read: the streamed text is used only when it is the same
     * reply (equal after trimming trailing space), so a tail the repository dropped is never spoken.
     */
    fun end(reply: StoredReply, finalId: String = id) {
        job?.cancel()
        if (!follow) { readAtEnd(finalId, reply); return }
        synchronized(this) {
            if (done) return
            if (reply.isError) { handle?.cancel(); quit(); return }
            val final = if (lastText.trimEnd() == reply.text.trimEnd()) lastText else reply.text
            when (val u = streamer.update(final)) {
                is SentenceStreamer.Update.Restart -> { handle?.cancel(); handle = null }
                is SentenceStreamer.Update.Emit -> say(u.sentences)
                SentenceStreamer.Update.None -> Unit
            }
            say(streamer.finish(final))
            if (!done) {
                handle?.retag(finalId)
                handle?.close()
            }
            quit()
        }
    }

    /** The send failed or was cancelled: nothing more is spoken for this turn. */
    fun cancel() {
        job?.cancel()
        synchronized(this) {
            handle?.cancel()
            quit()
        }
    }
}
