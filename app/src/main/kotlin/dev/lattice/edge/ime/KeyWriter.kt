package dev.lattice.edge.ime

import android.view.KeyEvent
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection

/** Single key events from QWERTY only (spec 4.4). Not reachable from ai/diff/library/views packages. */
class KeyWriter(
    private val ic: () -> InputConnection?,
    /** Seam for JVM tests (KeyEvent can't be built off-device). */
    private val sendKey: (InputConnection, Int, Int) -> Unit = { c, action, code -> c.sendKeyEvent(KeyEvent(action, code)) },
) {
    fun char(c: String) { ic()?.commitText(c.take(1), 1) }
    /** Always a plain DEL key event; never reads field text (spec 4.1). */
    fun backspace() {
        val conn = ic() ?: return
        sendKey(conn, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DEL)
        sendKey(conn, KeyEvent.ACTION_UP, KeyEvent.KEYCODE_DEL)
    }
    fun enter(info: EditorInfo?) {
        val conn = ic() ?: return
        val action = (info?.imeOptions ?: 0) and EditorInfo.IME_MASK_ACTION
        val noEnter = (info?.imeOptions ?: 0) and EditorInfo.IME_FLAG_NO_ENTER_ACTION != 0
        if (action != EditorInfo.IME_ACTION_NONE && action != EditorInfo.IME_ACTION_UNSPECIFIED && !noEnter) conn.performEditorAction(action)
        else conn.commitText("\n", 1)
    }
}
