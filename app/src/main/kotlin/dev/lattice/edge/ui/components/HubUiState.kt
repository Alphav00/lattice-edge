package dev.lattice.edge.ui.components

/*
 * The rules of the Hub UI kit, without Compose.
 *
 * Nothing in this file touches Compose or Android, so every rule can be exercised by a plain JVM
 * unit test (see HubUiStateTest). The composables read these helpers instead of re-deriving the
 * rules, which keeps the keyboard behaviour of the tabs in one place.
 */

/** Which way a tab strip moves when the keyboard asks it to. */
enum class HubTabDirection { NEXT, PREVIOUS, FIRST, LAST }

/** How many sections of an accordion group may be open at the same time. */
enum class HubAccordionMode { SINGLE, MULTIPLE }

/** The rules of a tab strip. */
object HubTabSelection {

    /**
     * Keeps [index] inside a strip of [count] tabs. An empty strip has no selection: it answers 0,
     * which is a position and not a tab, so a caller must never index into an empty list with it.
     */
    fun normalize(index: Int, count: Int): Int = when {
        count <= 0 -> 0
        index < 0 -> 0
        index >= count -> count - 1
        else -> index
    }

    /**
     * The tab a key press lands on. The arrow keys walk along the strip and wrap around its ends,
     * Home and End jump to the first and the last tab, and an empty strip has no selection at all.
     * A [current] that is outside the strip is pulled back inside it first, so a stale selection can
     * never push the walk out of bounds.
     */
    fun indexAfter(direction: HubTabDirection, current: Int, count: Int): Int {
        if (count <= 0) return 0
        val from = normalize(current, count)
        return when (direction) {
            HubTabDirection.NEXT -> if (from == count - 1) 0 else from + 1
            HubTabDirection.PREVIOUS -> if (from == 0) count - 1 else from - 1
            HubTabDirection.FIRST -> 0
            HubTabDirection.LAST -> count - 1
        }
    }

    /** The spoken position of a tab, for example "2 of 4". Empty for an empty strip. */
    fun position(index: Int, count: Int): String =
        if (count <= 0) "" else "${normalize(index, count) + 1} of $count"
}

/** Which sections of an accordion group are open. */
data class HubAccordionState(
    val expandedKeys: Set<String> = emptySet(),
    val mode: HubAccordionMode = HubAccordionMode.SINGLE,
) {
    /** True when the section with [key] is open. */
    fun isExpanded(key: String): Boolean = key in expandedKeys

    /** Opens [key]. In [HubAccordionMode.SINGLE] the other sections close. */
    fun expand(key: String): HubAccordionState = when (mode) {
        HubAccordionMode.SINGLE -> copy(expandedKeys = setOf(key))
        HubAccordionMode.MULTIPLE -> copy(expandedKeys = expandedKeys + key)
    }

    /** Closes [key] and leaves the other sections as they are. */
    fun collapse(key: String): HubAccordionState = copy(expandedKeys = expandedKeys - key)

    /** Opens [key] when it is closed and closes it when it is open. */
    fun toggle(key: String): HubAccordionState = if (isExpanded(key)) collapse(key) else expand(key)

    /** What a screen reader says about a section header: "Expanded" or "Collapsed". */
    fun stateDescription(key: String): String = if (isExpanded(key)) "Expanded" else "Collapsed"
}

/** The state of one controlled expandable section. */
data class HubExpandableState(val expanded: Boolean = false) {
    /** The state with the other value. */
    fun toggled(): HubExpandableState = copy(expanded = !expanded)
}
