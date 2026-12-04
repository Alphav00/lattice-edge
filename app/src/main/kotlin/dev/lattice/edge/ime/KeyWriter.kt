package dev.lattice.edge.ime

import android.view.inputmethod.InputConnection

/**
 * Legacy key-connection handle retained for package isolation (spec 4.4).
 * QWERTY typing methods (char, backspace, enter) were removed in the 12-key macro grid pivot.
 * Not reachable from ai/diff/library/views packages.
 */
class KeyWriter(
    private val ic: () -> InputConnection?,
) {
    /** Returns true when an active editor InputConnection is attached, without reading field text. */
    fun hasConnection(): Boolean = ic() != null
}
