package dev.lattice.edge.screen

/** One thing on the screen HexCore could tap, as the accessibility tree gives it (Hex Pilot spike). No Android types. */
data class PilotNode(
    val label: String,
    val bounds: FieldBounds,
    val clickable: Boolean = true,
    val enabled: Boolean = true,
    val password: Boolean = false,
    val sensitive: Boolean = false,
)

/** Why the pilot did not tap. [words] is what the person reads. */
enum class PilotRefusal(val words: String) {
    EMPTY_QUERY("Say or type what to tap."),
    APP_NOT_ALLOWED("The pilot test only works in Settings, Clock and Messages."),
    NO_MATCH("Nothing on this screen has that name."),
    AMBIGUOUS("More than one thing has that name. Be more specific."),
    SENSITIVE("That is a password or private field. HexCore never taps it."),
    CONSEQUENTIAL("That could send, buy, delete or post something. HexCore does not tap it in this test."),
    DISABLED("That is greyed out."),
    OFF_SCREEN("That is not fully on the screen."),
}

sealed interface PilotChoice {
    /** Tap at ([x], [y]), the centre of [node]. */
    data class Target(val node: PilotNode, val x: Int, val y: Int) : PilotChoice

    data class Refused(val reason: PilotRefusal) : PilotChoice
}

/**
 * Hex Pilot spike: which node a spoken or typed name means, and whether HexCore may tap it. Pure and JVM-tested.
 * The safety rules live here so no screen can talk its way past them: nothing that sends, buys, deletes or posts,
 * no password or private field, nothing outside the three test apps, nothing off screen, and no guess when two
 * different things answer to the same name.
 */
object PilotRules {
    /** The apps the spike may touch: Settings, Clock and Messages (a draft only: Send is a consequential word). */
    val SPIKE_APPS: Set<String> = setOf(
        "com.android.settings",
        "com.google.android.deskclock",
        "com.google.android.apps.messaging",
    )

    /** Whole words that mark a step with a consequence. A node whose label holds one is never tapped. */
    val CONSEQUENTIAL_WORDS: Set<String> = setOf(
        "send", "pay", "buy", "purchase", "order", "checkout", "delete", "remove", "erase", "reset", "wipe", "uninstall",
        "forget", "post", "publish", "submit", "confirm", "transfer", "call", "dial", "sms", "mms", "share", "subscribe", "factory",
    )

    fun normalize(s: String): String =
        s.lowercase().replace(Regex("[^\\p{L}\\p{N}]+"), " ").trim()

    /** 3 = same words, 2 = starts with the query at a word edge, 1 = contains it, 0 = no match. */
    internal fun score(query: String, label: String): Int {
        val q = normalize(query)
        val l = normalize(label)
        if (q.isEmpty() || l.isEmpty()) return 0
        return when {
            l == q -> 3
            l.startsWith("$q ") -> 2
            " $l ".contains(" $q ") -> 1
            else -> 0
        }
    }

    fun consequential(label: String): Boolean =
        normalize(label).split(' ').any { it in CONSEQUENTIAL_WORDS }

    /** Two nodes are one target when the centre of either lies inside the other (a row and its own text). */
    private fun sameTarget(a: FieldBounds, b: FieldBounds): Boolean {
        fun inside(x: Int, y: Int, r: FieldBounds) = x in r.left..r.right && y in r.top..r.bottom
        return inside(a.centerX, a.centerY, b) || inside(b.centerX, b.centerY, a)
    }

    /**
     * The node [query] means in app [host], for a display of [width] x [height] pixels, or why not.
     * The query is checked first, so "send" is refused even when nothing on the screen carries that word.
     */
    fun choose(query: String, host: String?, nodes: List<PilotNode>, width: Int, height: Int): PilotChoice {
        if (normalize(query).isEmpty()) return PilotChoice.Refused(PilotRefusal.EMPTY_QUERY)
        if (host == null || host !in SPIKE_APPS) return PilotChoice.Refused(PilotRefusal.APP_NOT_ALLOWED)
        if (consequential(query)) return PilotChoice.Refused(PilotRefusal.CONSEQUENTIAL)
        val scored = nodes.map { it to score(query, it.label) }.filter { it.second > 0 }
        if (scored.isEmpty()) return PilotChoice.Refused(PilotRefusal.NO_MATCH)
        val best = scored.maxOf { it.second }
        val top = scored.filter { it.second == best }.map { it.first }
        // One answer, or several nodes that are the same place on the screen (the smallest is the most exact).
        val distinct = ArrayList<PilotNode>()
        for (n in top.sortedBy { (it.bounds.right - it.bounds.left).toLong() * (it.bounds.bottom - it.bounds.top) }) {
            if (distinct.none { sameTarget(it.bounds, n.bounds) }) distinct += n
        }
        if (distinct.size > 1) return PilotChoice.Refused(PilotRefusal.AMBIGUOUS)
        val node = distinct.single()
        if (node.password || node.sensitive) return PilotChoice.Refused(PilotRefusal.SENSITIVE)
        if (consequential(node.label)) return PilotChoice.Refused(PilotRefusal.CONSEQUENTIAL)
        if (!node.enabled) return PilotChoice.Refused(PilotRefusal.DISABLED)
        val b = node.bounds
        if (b.right <= b.left || b.bottom <= b.top || b.left < 0 || b.top < 0 || b.right > width || b.bottom > height) {
            return PilotChoice.Refused(PilotRefusal.OFF_SCREEN)
        }
        return PilotChoice.Target(node, b.centerX, b.centerY)
    }

    /** True when [now] is the same place as [before] within [tolerancePx]: the screen did not move under the pilot. */
    fun stillThere(before: PilotChoice.Target, now: PilotChoice.Target, tolerancePx: Int = 24): Boolean =
        kotlin.math.abs(before.x - now.x) <= tolerancePx && kotlin.math.abs(before.y - now.y) <= tolerancePx
}
