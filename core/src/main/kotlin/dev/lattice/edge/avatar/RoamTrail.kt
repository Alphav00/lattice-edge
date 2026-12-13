package dev.lattice.edge.avatar

import kotlin.math.roundToInt

/** One remembered roam target, stored as a fraction of the live safe box. */
data class RoamPoint(val x: Float, val y: Float) {
    init {
        require(x.isFinite() && y.isFinite()) { "a roam point must be finite" }
        require(x in 0f..1f && y in 0f..1f) { "a roam point must be a fraction of the safe box" }
    }

    /** A copy with NaN or out-of-range values pulled back to the safe fraction range. */
    fun clamped(): RoamPoint = RoamPoint(
        if (x.isFinite()) x.coerceIn(0f, 1f) else 0f,
        if (y.isFinite()) y.coerceIn(0f, 1f) else 0f,
    )
}

/**
 * A bounded history of roam targets. Points are stored as fractions of the safe box, so a
 * rotation, an inset change or a cutout change can clamp them to the new box without a saved
 * pixel position becoming wrong.
 */
data class RoamTrail(val points: List<RoamPoint> = emptyList()) {
    init {
        require(points.size <= MAX_POINTS) { "a roam trail holds at most $MAX_POINTS points" }
    }

    /** Adds [point], drops the oldest when the cap is reached, and keeps the new point last. */
    fun plus(point: RoamPoint): RoamTrail =
        RoamTrail((points + point.clamped()).takeLast(MAX_POINTS))

    /** The last [count] points, oldest first. */
    fun recent(count: Int = 2): List<RoamPoint> = points.takeLast(count.coerceAtLeast(0))

    /** The trail in pixels, clamped to [bounds]. */
    fun toPixels(bounds: Roam.Bounds): List<Pair<Int, Int>> {
        val spanX = (bounds.maxX - bounds.minX).coerceAtLeast(0)
        val spanY = (bounds.maxY - bounds.minY).coerceAtLeast(0)
        return points.map { p ->
            val x = (bounds.minX + p.x * spanX).roundToInt().coerceIn(bounds.minX, bounds.maxX)
            val y = (bounds.minY + p.y * spanY).roundToInt().coerceIn(bounds.minY, bounds.maxY)
            x to y
        }
    }

    /** A compact, locale-independent, human-readable form for DataStore. */
    fun encode(): String = points.joinToString(";") { "${it.x},${it.y}" }

    companion object {
        const val MAX_POINTS = 8
        val EMPTY = RoamTrail()

        /** Reads a stored trail; malformed entries are skipped and the newest eight survive. */
        fun decode(raw: String?): RoamTrail {
            if (raw.isNullOrBlank()) return EMPTY
            val parsed = raw.split(';').mapNotNull { entry ->
                val parts = entry.split(',')
                if (parts.size != 2) return@mapNotNull null
                val x = parts[0].trim().toFloatOrNull() ?: return@mapNotNull null
                val y = parts[1].trim().toFloatOrNull() ?: return@mapNotNull null
                if (!x.isFinite() || !y.isFinite()) return@mapNotNull null
                RoamPoint(x.coerceIn(0f, 1f), y.coerceIn(0f, 1f))
            }
            return RoamTrail(parsed.takeLast(MAX_POINTS))
        }
    }
}
