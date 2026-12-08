package dev.lattice.edge.tts

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream

class WavTest {
    companion object {
        private fun le16(v: Int) = byteArrayOf((v and 0xFF).toByte(), ((v shr 8) and 0xFF).toByte())
        private fun le32(v: Long) = byteArrayOf(
            (v and 0xFF).toByte(), ((v shr 8) and 0xFF).toByte(),
            ((v shr 16) and 0xFF).toByte(), ((v shr 24) and 0xFF).toByte(),
        )

        fun chunk(id: String, body: ByteArray, declaredSize: Long = body.size.toLong()): ByteArray {
            val out = ByteArrayOutputStream()
            out.write(id.toByteArray(Charsets.US_ASCII)); out.write(le32(declaredSize)); out.write(body)
            if (body.size % 2 == 1) out.write(0)
            return out.toByteArray()
        }

        fun fmt(sampleRate: Int = 24_000, channels: Int = 1, bits: Int = 16, format: Int = 1): ByteArray {
            val out = ByteArrayOutputStream()
            val block = channels * bits / 8
            out.write(le16(format)); out.write(le16(channels)); out.write(le32(sampleRate.toLong()))
            out.write(le32((sampleRate * block).toLong())); out.write(le16(block)); out.write(le16(bits))
            return chunk("fmt ", out.toByteArray())
        }

        fun riff(vararg chunks: ByteArray): ByteArray {
            val payload = ByteArrayOutputStream()
            payload.write("WAVE".toByteArray(Charsets.US_ASCII))
            chunks.forEach { payload.write(it) }
            val p = payload.toByteArray()
            return "RIFF".toByteArray(Charsets.US_ASCII) + le32(p.size.toLong()) + p
        }

        val SAMPLES = byteArrayOf(1, 0, 2, 0, 3, 0, 4, 0)

        fun simpleWav(sampleRate: Int = 24_000, channels: Int = 1) =
            riff(fmt(sampleRate, channels), chunk("data", SAMPLES))
    }

    @Test fun parses_plain_pcm16() {
        val a = Wav.parse(simpleWav())
        assertEquals(24_000, a.sampleRate)
        assertEquals(1, a.channels)
        assertEquals(16, a.bitsPerSample)
        assertArrayEquals(SAMPLES, a.pcm)
    }

    @Test fun skips_unknown_chunks_including_odd_sized_ones() {
        val bytes = riff(
            chunk("LIST", byteArrayOf(1, 2, 3)), // odd: one pad byte follows
            fmt(sampleRate = 44_100, channels = 2),
            chunk("fact", byteArrayOf(9, 9, 9, 9)),
            chunk("data", SAMPLES),
            chunk("id3 ", byteArrayOf(7)),
        )
        val a = Wav.parse(bytes)
        assertEquals(44_100, a.sampleRate)
        assertEquals(2, a.channels)
        assertArrayEquals(SAMPLES, a.pcm)
    }

    @Test fun streamed_wav_with_unknown_data_size_reads_to_end() {
        val bytes = riff(fmt(), chunk("data", SAMPLES, declaredSize = 0xFFFFFFFFL))
        assertArrayEquals(SAMPLES, Wav.parse(bytes).pcm)
        val zero = riff(fmt(), chunk("data", SAMPLES, declaredSize = 0))
        assertArrayEquals(SAMPLES, Wav.parse(zero).pcm)
    }

    @Test fun trailing_partial_frame_is_dropped() {
        val bytes = riff(fmt(channels = 2), chunk("data", byteArrayOf(1, 0, 2, 0, 3)))
        assertEquals(4, Wav.parse(bytes).pcm.size)
    }

    @Test fun rejects_non_wav_and_malformed() {
        assertNull(Wav.parseOrNull("""{"error":"nope"}""".toByteArray()))
        assertNull(Wav.parseOrNull(ByteArray(0)))
        assertNull(Wav.parseOrNull("RIFF\u0000\u0000\u0000\u0000AVI ".toByteArray(Charsets.ISO_8859_1)))
        // data before fmt
        assertNull(Wav.parseOrNull(riff(chunk("data", SAMPLES), fmt())))
        // no data chunk
        assertNull(Wav.parseOrNull(riff(fmt())))
        // 8-bit and float are not supported
        assertNull(Wav.parseOrNull(riff(fmt(bits = 8), chunk("data", SAMPLES))))
        assertNull(Wav.parseOrNull(riff(fmt(format = 3, bits = 32), chunk("data", SAMPLES))))
        // truncated fmt chunk
        assertNull(Wav.parseOrNull(riff(chunk("fmt ", byteArrayOf(1, 0, 1, 0)), chunk("data", SAMPLES))))
    }

    @Test fun duration_is_computed_from_format() {
        val a = PcmAudio(ByteArray(48_000), sampleRate = 24_000, channels = 1)
        assertEquals(1_000L, a.durationMs)
        assertTrue(a.toString().contains("bytes=48000"))
    }
}
