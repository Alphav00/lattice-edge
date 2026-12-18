package dev.lattice.edge.tts

/** Plays decoded PCM. The app's implementation is an AudioTrack with USAGE_ASSISTANT attributes. */
interface PcmSink {
    /**
     * Starts a new chunk: clears an earlier [stop], so a stop is only ever forgotten here and never
     * in the middle of a chunk's pieces.
     */
    fun begin() {}

    /**
     * Plays [audio]. With [last] true it returns once the audio has been heard and the output is
     * released. With [last] false the output stays open so the next piece follows with no gap, and
     * this may return while the end of [audio] is still in the output buffer; the caller then ends
     * with a [last] piece, [finish] or [stop]. Cancelling the caller stops it and releases the output.
     */
    suspend fun play(audio: PcmAudio, last: Boolean = true)

    /** Lets audio already written play out, then releases the output. Does nothing when none is open. */
    suspend fun finish() {}

    /** Stops any audio now and releases an idle output; safe from any thread. */
    fun stop()
}
