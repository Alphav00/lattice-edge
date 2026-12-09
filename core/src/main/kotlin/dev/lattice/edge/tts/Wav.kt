package dev.lattice.edge.tts

/** 16-bit little-endian PCM samples and the format needed to play them. */
class PcmAudio(
    val pcm: ByteArray,
    val sampleRate: Int,
    val channels: Int,
    val bitsPerSample: Int = 16,
) {
    /** Duration of [pcm] in milliseconds. */
    val durationMs: Long
        get() = if (sampleRate <= 0 || channels <= 0) 0L else
            pcm.size.toLong() * 1000 / (sampleRate.toLong() * channels * (bitsPerSample / 8))

    override fun toString(): String =
        "PcmAudio(bytes=${pcm.size}, sampleRate=$sampleRate, channels=$channels, bits=$bitsPerSample)"
}

class WavFormatException(message: String) : Exception(message)

/**
 * Minimal RIFF/WAVE reader for what TTS servers send: PCM 16-bit (format 1, or
 * WAVE_FORMAT_EXTENSIBLE with a PCM sub-format). Unknown chunks (LIST, fact, …) are skipped.
 * A data chunk whose size is 0 or past the end (streamed WAV) is read to the end of the body.
 */
object Wav {
    private const val FORMAT_PCM = 1
    private const val FORMAT_EXTENSIBLE = 0xFFFE

    fun parseOrNull(bytes: ByteArray): PcmAudio? =
        try { parse(bytes) } catch (e: WavFormatException) { null }

    @Throws(WavFormatException::class)
    fun parse(bytes: ByteArray): PcmAudio {
        if (bytes.size < 12) throw WavFormatException("too short for a RIFF header")
        if (ascii(bytes, 0) != "RIFF" || ascii(bytes, 8) != "WAVE") throw WavFormatException("not RIFF/WAVE")

        var pos = 12
        var sampleRate = 0
        var channels = 0
        var bits = 0
        var haveFmt = false
        while (pos + 8 <= bytes.size) {
            val id = ascii(bytes, pos)
            val size = u32(bytes, pos + 4)
            val body = pos + 8
            when (id) {
                "fmt " -> {
                    if (size < 16 || body + 16 > bytes.size) throw WavFormatException("fmt chunk too short")
                    var format = u16(bytes, body)
                    channels = u16(bytes, body + 2)
                    sampleRate = u32(bytes, body + 4).toInt()
                    bits = u16(bytes, body + 14)
                    if (format == FORMAT_EXTENSIBLE) {
                        // cbSize(2) validBits(2) channelMask(4) then the sub-format GUID, whose first 2 bytes are the format.
                        if (size < 40 || body + 26 > bytes.size) throw WavFormatException("extensible fmt chunk too short")
                        format = u16(bytes, body + 24)
                    }
                    if (format != FORMAT_PCM) throw WavFormatException("unsupported WAV format $format")
                    if (bits != 16) throw WavFormatException("unsupported bits per sample $bits")
                    if (channels !in 1..8) throw WavFormatException("bad channel count $channels")
                    if (sampleRate !in 1..384_000) throw WavFormatException("bad sample rate $sampleRate")
                    haveFmt = true
                }
                "data" -> {
                    if (!haveFmt) throw WavFormatException("data chunk before fmt chunk")
                    val available = (bytes.size - body).toLong()
                    val len = if (size == 0L || size > available) available else size
                    val frame = channels * (bits / 8)
                    val whole = (len - len % frame).toInt()
                    return PcmAudio(bytes.copyOfRange(body, body + whole), sampleRate, channels, bits)
                }
            }
            // Chunks are word-aligned: an odd size is followed by one pad byte.
            val next = body.toLong() + size + (size and 1L)
            if (next > bytes.size) break
            pos = next.toInt()
        }
        throw WavFormatException(if (haveFmt) "no data chunk" else "no fmt chunk")
    }

    private fun ascii(b: ByteArray, at: Int): String =
        if (at + 4 > b.size) "" else String(b, at, 4, Charsets.US_ASCII)

    private fun u16(b: ByteArray, at: Int): Int =
        (b[at].toInt() and 0xFF) or ((b[at + 1].toInt() and 0xFF) shl 8)

    private fun u32(b: ByteArray, at: Int): Long =
        (b[at].toLong() and 0xFF) or
            ((b[at + 1].toLong() and 0xFF) shl 8) or
            ((b[at + 2].toLong() and 0xFF) shl 16) or
            ((b[at + 3].toLong() and 0xFF) shl 24)
}
