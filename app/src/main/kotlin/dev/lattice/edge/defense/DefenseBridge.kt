package dev.lattice.edge.defense

import dev.lattice.edge.ime.ImeController

/**
 * The one place an AppFunction can reach the running keyboard. The IME puts its controller here
 * while the keyboard exists and takes it away when it goes. No field text and no secret is held
 * here, only the controller that already owns them.
 *
 * Call [stopRun] and [closeCloud] on the main thread: they change Compose state.
 */
object DefenseBridge {
    @Volatile private var controller: ImeController? = null

    fun attach(c: ImeController) { controller = c }

    fun detach(c: ImeController) { if (controller === c) controller = null }

    /** True while the keyboard shows a run. */
    fun isRunning(): Boolean = controller?.state?.streaming == true

    /** Stops the run on screen. Does nothing when the keyboard is not open. */
    fun stopRun() {
        controller?.stopRunByDefense()
    }

    /** Nothing leaves the phone any more, so there is no cloud to close. True when the keyboard is open. */
    fun closeCloud(): Boolean = controller != null
}
