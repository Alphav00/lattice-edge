package dev.lattice.edge.engine

import kotlinx.coroutines.CancellationException

/**
 * The AICore feature states, mirrored from ML Kit so `:core` needs no ML Kit. [NanoCheck] maps them (#265).
 */
enum class NanoFeature { AVAILABLE, DOWNLOADING, DOWNLOADABLE, UNAVAILABLE }

/**
 * What the AICore check concluded about Gemini Nano (#265).
 *
 * A check that throws is not the same answer as AICore saying the phone cannot run Nano: the first is
 * often temporary and carries its reason, the second is permanent. They must not read the same in
 * Settings, or a passing AICore hiccup looks like a phone that will never run Nano.
 */
sealed interface NanoStatus {
    /** The first check has not finished yet. */
    data object Checking : NanoStatus
    data object Available : NanoStatus
    data object Downloading : NanoStatus
    data object Downloadable : NanoStatus

    /** AICore itself says this phone cannot run Gemini Nano. Permanent. */
    data object Unsupported : NanoStatus

    /** The check threw. [reason] is the exception's type and a short message. May pass on the next check. */
    data class CheckFailed(val reason: String) : NanoStatus

    companion object {
        /** Longest reason kept: enough to tell "AICore busy" from "service unavailable", short enough for one line. */
        const val MAX_REASON = 80

        /** Exception type and message on one line, cut to [MAX_REASON]. Never device data. */
        fun reasonOf(error: Throwable): String {
            val type = error.javaClass.simpleName.ifEmpty { error.javaClass.name }
            val message = error.message.orEmpty().replace('\n', ' ').replace('\r', ' ').replace('\t', ' ').trim()
            val text = if (message.isEmpty()) type else "$type: $message"
            return text.take(MAX_REASON)
        }
    }
}

/**
 * Maps one AICore status probe (#265). A throw becomes [NanoStatus.CheckFailed] with its reason;
 * cancellation is rethrown, so a screen that goes away does not keep a dead probe alive.
 *
 * [check] is the ML Kit call itself, so a test passes a fake one.
 */
object NanoCheck {
    fun of(feature: NanoFeature): NanoStatus = when (feature) {
        NanoFeature.AVAILABLE -> NanoStatus.Available
        NanoFeature.DOWNLOADING -> NanoStatus.Downloading
        NanoFeature.DOWNLOADABLE -> NanoStatus.Downloadable
        NanoFeature.UNAVAILABLE -> NanoStatus.Unsupported
    }

    suspend fun probe(check: suspend () -> NanoFeature): NanoStatus = try {
        of(check())
    } catch (e: CancellationException) {
        throw e
    } catch (e: Throwable) {
        NanoStatus.CheckFailed(NanoStatus.reasonOf(e))
    }
}

/** The one place the Nano words live, so Settings and the Debug log cannot drift apart (#265). */
object NanoStatusText {
    const val CHECKING = "Checking"

    /** The line under "Status" in Settings. "Not supported on this phone" is only AICore's own answer. */
    fun line(status: NanoStatus): String = when (status) {
        NanoStatus.Checking -> CHECKING
        NanoStatus.Available -> "Ready"
        NanoStatus.Downloading -> "Downloading through AICore"
        NanoStatus.Downloadable -> "Ready to download"
        NanoStatus.Unsupported -> "Not supported on this phone"
        is NanoStatus.CheckFailed -> "Check failed: ${status.reason}"
    }

    /** True when asking again can change the answer: a failed check, or a download still running. */
    fun retryable(status: NanoStatus): Boolean =
        status is NanoStatus.CheckFailed || status == NanoStatus.Downloading
}
