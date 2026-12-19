package dev.lattice.edge.runner

import java.math.BigDecimal
import java.math.RoundingMode

/** Spec v1.3.1 units (T06, T28): money is integer micro-USD on the engine side; floats only at the edges. */
object Money {
    /** USD as written in a graph or returned by a seat -> micro-USD, half-even. Null if not finite, negative or too large. */
    fun micro(usd: Double): Long? {
        if (!usd.isFinite() || usd < 0.0) return null
        return runCatching { BigDecimal.valueOf(usd).movePointRight(6).setScale(0, RoundingMode.HALF_EVEN).longValueExact() }.getOrNull()
    }

    fun usd(micro: Long): Double = BigDecimal.valueOf(micro).movePointLeft(6).toDouble()

    /** Saturating add for spend counters: B never wraps (T05 / T35). */
    fun satAdd(a: Long, b: Long): Long {
        require(a >= 0 && b >= 0) { "satAdd is for non-negative counters." } // W1-n
        return if (b > 0 && a > Long.MAX_VALUE - b) Long.MAX_VALUE else a + b
    }
}

/**
 * Log v2 (T36, T37): every record's note ends with a meta part naming its event and the clock,
 * "body ¦ev=NAME clk=MS". The meta is inside the hashed note, so it is covered by the chain (I3).
 */
object LogMeta {
    const val SEP = " \u00a6ev="
    const val V2 = "log=v2"

    /** Note text may never carry the trailer marker: any "¦" becomes "|" before the trailer is appended. */
    fun escape(body: String): String = body.replace('\u00a6', '|')
    fun body(note: String): String = note.substringBeforeLast(SEP)
    fun event(note: String): String? = note.substringAfterLast(SEP, "").substringBefore(" ").ifEmpty { null }
    fun clk(note: String): Long? = note.substringAfterLast(SEP, "").substringAfter(" clk=", "").substringBefore(" ").toLongOrNull()
}
