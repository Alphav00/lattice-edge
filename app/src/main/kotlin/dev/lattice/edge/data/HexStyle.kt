package dev.lattice.edge.data

/** The app-wide glow behind strong controls, chosen in Hex Lab (null in [HexStyle] = the theme's own). */
enum class HexGlow(val label: String) { NONE("None"), SOFT("Soft"), EMBER("Ember"), NEON("Neon") }

/**
 * What Hex Lab saves for one theme (Chi 2026-12-17: "change Hex colours and physics like the tesseract
 * lab", plus the app-wide edge shape and glow). A null colour, corner or glow means "the theme's own",
 * so a fresh install and Reset both draw exactly what the theme drew before Hex Lab existed.
 *
 * Colours are ARGB. [corner] is a corner-style letter A-G (see ui.theme.CornerStyle). [drift] and
 * [pulse] run 0..1 with 0.5 as today's speed; [spin] is a multiplier on the tesseract's own clock.
 */
data class HexStyle(
    val core: Long? = null,
    val edges: Long? = null,
    val trail: Long? = null,
    val glow: Long? = null,
    val spin: Float = 1f,
    val trailLength: Int = DEFAULT_TRAIL,
    val drift: Float = 0.5f,
    val pulse: Float = 0.5f,
    val corner: Char? = null,
    val glowKind: HexGlow? = null,
) {
    val isDefault: Boolean get() = this == DEFAULT

    /** Multiplier on the flight clock: drift 0 = half speed, 0.5 = today, 1 = one and a half. */
    val driftPace: Double get() = 0.5 + drift.toDouble()

    /** Multiplier on the glow's breathing: pulse 0 = half speed, 0.5 = today, 1 = one and a half. */
    val pulsePace: Float get() = 0.5f + pulse

    /** One line, `key=value` pairs joined by commas; only what differs from the default is written. */
    fun encode(): String = buildList {
        core?.let { add("core=${argb(it)}") }
        edges?.let { add("edges=${argb(it)}") }
        trail?.let { add("trail=${argb(it)}") }
        glow?.let { add("glow=${argb(it)}") }
        if (spin != DEFAULT.spin) add("spin=$spin")
        if (trailLength != DEFAULT.trailLength) add("len=$trailLength")
        if (drift != DEFAULT.drift) add("drift=$drift")
        if (pulse != DEFAULT.pulse) add("pulse=$pulse")
        corner?.let { add("corner=$it") }
        glowKind?.let { add("glowkind=${it.name}") }
    }.joinToString(",")

    /** The same style with every value pulled back into its allowed range. */
    fun clamped(): HexStyle = copy(
        spin = spin.takeIf { it.isFinite() }?.coerceIn(SPIN_MIN, SPIN_MAX) ?: DEFAULT.spin,
        trailLength = trailLength.coerceIn(TRAIL_MIN, TRAIL_MAX),
        drift = drift.takeIf { it.isFinite() }?.coerceIn(0f, 1f) ?: DEFAULT.drift,
        pulse = pulse.takeIf { it.isFinite() }?.coerceIn(0f, 1f) ?: DEFAULT.pulse,
        corner = corner?.uppercaseChar()?.takeIf { it in CORNER_LETTERS },
    )

    companion object {
        const val DEFAULT_TRAIL = 48
        const val TRAIL_MIN = 8
        const val TRAIL_MAX = 96
        const val SPIN_MIN = 0.25f
        const val SPIN_MAX = 2f
        val CORNER_LETTERS = 'A'..'G'
        val DEFAULT = HexStyle()

        private fun argb(v: Long): String = (v and 0xFFFFFFFFL).toString(16).uppercase().padStart(8, '0')

        private fun parseArgb(s: String): Long? =
            s.takeIf { it.length in 6..8 }?.toLongOrNull(16)?.let { if (s.length == 6) it or 0xFF000000L else it }

        /** Reads [encode]'s line; unknown keys and bad values fall back to the default, never throw. */
        fun decode(raw: String?): HexStyle {
            if (raw.isNullOrBlank()) return DEFAULT
            var s = DEFAULT
            for (pair in raw.split(',')) {
                val eq = pair.indexOf('=')
                if (eq <= 0) continue
                val k = pair.substring(0, eq).trim()
                val v = pair.substring(eq + 1).trim()
                s = when (k) {
                    "core" -> s.copy(core = parseArgb(v))
                    "edges" -> s.copy(edges = parseArgb(v))
                    "trail" -> s.copy(trail = parseArgb(v))
                    "glow" -> s.copy(glow = parseArgb(v))
                    "spin" -> v.toFloatOrNull()?.let { s.copy(spin = it) } ?: s
                    "len" -> v.toIntOrNull()?.let { s.copy(trailLength = it) } ?: s
                    "drift" -> v.toFloatOrNull()?.let { s.copy(drift = it) } ?: s
                    "pulse" -> v.toFloatOrNull()?.let { s.copy(pulse = it) } ?: s
                    "corner" -> s.copy(corner = v.singleOrNull())
                    "glowkind" -> s.copy(glowKind = HexGlow.entries.firstOrNull { it.name == v })
                    else -> s
                }
            }
            return s.clamped()
        }

        /** One saved style per theme: `THEME:line` entries joined by `;`. Default styles are not written. */
        fun encodeMap(map: Map<ThemeMode, HexStyle>): String = map.entries
            .filter { !it.value.isDefault }
            .sortedBy { it.key.name }
            .joinToString(";") { "${it.key.canonical().name}:${it.value.encode()}" }

        fun decodeMap(raw: String?): Map<ThemeMode, HexStyle> {
            if (raw.isNullOrBlank()) return emptyMap()
            val out = LinkedHashMap<ThemeMode, HexStyle>()
            for (entry in raw.split(';')) {
                val colon = entry.indexOf(':')
                if (colon <= 0) continue
                val theme = ThemeMode.entries.firstOrNull { it.name == entry.substring(0, colon) }?.canonical() ?: continue
                val style = decode(entry.substring(colon + 1))
                if (!style.isDefault) out[theme] = style
            }
            return out
        }
    }
}
