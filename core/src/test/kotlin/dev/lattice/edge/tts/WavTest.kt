package dev.lattice.edge.tts

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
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

        /** WAVE_FORMAT_EXTENSIBLE fmt chunk whose sub-format GUID starts with [subFormat]. */
        fun fmtExtensible(subFormat: Int, sampleRate: Int = 24_000, channels: Int = 1, bits: Int = 16): ByteArray {
            val out = ByteArrayOutputStream()
            val block = channels * bits / 8
            out.write(le16(0xFFFE)); out.write(le16(channels)); out.write(le32(sampleRate.toLong()))
            out.write(le32((sampleRate.toLong() * block))); out.write(le16(block)); out.write(le16(bits))
            out.write(le16(22)) // cbSize
            out.write(le16(bits)) // valid bits
            out.write(le32(0x4)) // channel mask: front centre
            // KSDATAFORMAT_SUBTYPE_*: {0000xxxx-0000-0010-8000-00aa00389b71}
            out.write(le16(subFormat))
            out.write(byteArrayOf(0, 0, 0, 0, 0x10, 0, 0x80.toByte(), 0, 0, 0xAA.toByte(), 0, 0x38, 0x9B.toByte(), 0x71))
            return chunk("fmt ", out.toByteArray())
        }

        /** Plain PCM fmt chunk with a raw 32-bit sample-rate field. */
        fun fmtRawRate(rate: Long): ByteArray {
            val out = ByteArrayOutputStream()
            out.write(le16(1)); out.write(le16(1)); out.write(le32(rate))
            out.write(le32(rate * 2)); out.write(le16(2)); out.write(le16(16))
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

    @Test fun extensible_with_pcm_sub_format_is_accepted() {
        val a = Wav.parse(riff(fmtExtensible(subFormat = 1, sampleRate = 48_000), chunk("data", SAMPLES)))
        assertEquals(48_000, a.sampleRate)
        assertEquals(1, a.channels)
        assertArrayEquals(SAMPLES, a.pcm)
    }

    @Test fun extensible_with_float_sub_format_is_rejected() {
        val e = assertThrows(WavFormatException::class.java) {
            Wav.parse(riff(fmtExtensible(subFormat = 3, bits = 32), chunk("data", SAMPLES)))
        }
        assertTrue(e.message, e.message!!.contains("format 3"))
        // Extensible with 16-bit samples but a float GUID is still not PCM.
        assertNull(Wav.parseOrNull(riff(fmtExtensible(subFormat = 3), chunk("data", SAMPLES))))
    }

    @Test fun unknown_chunk_claiming_4gib_before_data_fails_cleanly() {
        val bytes = riff(fmt(), chunk("junk", byteArrayOf(1, 2, 3, 4), declaredSize = 0xFFFFFFFFL), chunk("data", SAMPLES))
        val e = assertThrows(WavFormatException::class.java) { Wav.parse(bytes) }
        assertEquals("no data chunk", e.message)
    }

    @Test fun fmt_with_valid_declared_size_but_truncated_bytes_is_rejected() {
        // Declares 16 bytes, only 6 present (end of body).
        val shortPlain = riff(chunk("fmt ", byteArrayOf(1, 0, 1, 0, 0x40, 0x1F), declaredSize = 16))
        val e = assertThrows(WavFormatException::class.java) { Wav.parse(shortPlain) }
        assertEquals("fmt chunk too short", e.message)
        // Extensible declaring 40 bytes but cut off before the sub-format GUID.
        val full = fmtExtensible(subFormat = 1)
        val cut = full.copyOfRange(0, 8 + 20)
        val e2 = assertThrows(WavFormatException::class.java) { Wav.parse(riff(cut)) }
        assertEquals("extensible fmt chunk too short", e2.message)
    }

    @Test fun zero_and_huge_sample_rates_are_rejected() {
        assertNull(Wav.parseOrNull(riff(fmtRawRate(0), chunk("data", SAMPLES))))
        // > 2^31 reads as a negative Int.
        assertNull(Wav.parseOrNull(riff(fmtRawRate(0x80000001L), chunk("data", SAMPLES))))
        assertNull(Wav.parseOrNull(riff(fmtRawRate(0xFFFFFFFFL), chunk("data", SAMPLES))))
        // Positive but implausible.
        assertNull(Wav.parseOrNull(riff(fmtRawRate(1_000_000), chunk("data", SAMPLES))))
    }

    @Test fun duration_is_computed_from_format() {
        val a = PcmAudio(ByteArray(48_000), sampleRate = 24_000, channels = 1)
        assertEquals(1_000L, a.durationMs)
        assertTrue(a.toString().contains("bytes=48000"))
    }
}
