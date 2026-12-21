package dev.lattice.edge.assist

/**
 * Hold-power setup check (Chi 2026-12-19: holding power did nothing, with Lattice Edge as the digital
 * assistant and the gesture set). One row per thing that must be true for the panel to open, in the order
 * Android needs them. A value the app cannot read (Android hides some settings from apps) is [State.UNKNOWN]
 * with the place to check it by hand, never guessed.
 */
object AssistSetup {
    enum class State { OK, PROBLEM, UNKNOWN }

    data class Row(val label: String, val state: State, val detail: String)

    /** AOSP PhoneWindowManager values of Settings.Global "power_button_long_press". */
    const val LONG_PRESS_VOICE_ASSIST = 4
    const val LONG_PRESS_ASSISTANT = 5

    const val NO_ATTEMPT = "No hold-power attempt has reached HexCore since the app was installed or updated."

    fun rows(
        roleHeld: Boolean?,
        serviceRunning: Boolean,
        powerLongPress: Int?,
        useScreenText: Boolean?,
        screenSwitch: Boolean,
        lastAttempt: String?,
    ): List<Row> = listOf(
        when (roleHeld) {
            true -> Row("Digital assistant app", State.OK, "Lattice Edge")
            false -> Row("Digital assistant app", State.PROBLEM, "Another app is the assistant. Tap Make default.")
            null -> Row("Digital assistant app", State.UNKNOWN, "Could not ask Android. Check Settings > Apps > Default apps.")
        },
        if (serviceRunning) Row("Assistant service", State.OK, "Android started HexCore's assistant service.")
        else Row(
            "Assistant service",
            if (roleHeld == true) State.PROBLEM else State.UNKNOWN,
            "Android has not started HexCore's assistant service in this run. Pick another assistant, then Lattice Edge again, or restart the phone.",
        ),
        when (powerLongPress) {
            LONG_PRESS_ASSISTANT, LONG_PRESS_VOICE_ASSIST -> Row("Hold power button", State.OK, "Opens the digital assistant.")
            null -> Row("Hold power button", State.UNKNOWN, "Android does not let apps read this. Check Settings > System > Gestures > Press and hold power button.")
            else -> Row("Hold power button", State.PROBLEM, "Opens something else. Set it to Digital assistant in Settings > System > Gestures.")
        },
        when (useScreenText) {
            true -> Row("Use screen and app data", State.OK, "On")
            false -> Row("Use screen and app data", State.PROBLEM, "Off. Turn it on under Digital assistant app settings.")
            null -> Row("Use screen and app data", State.UNKNOWN, "Android does not let apps read this. Check it under Digital assistant app settings.")
        },
        if (screenSwitch) Row("Screen reading in Lattice Edge", State.OK, "On")
        else Row("Screen reading in Lattice Edge", State.PROBLEM, "Off. The panel opens but reads nothing until this is on."),
        if (lastAttempt.isNullOrBlank()) Row("Last hold-power attempt", State.UNKNOWN, NO_ATTEMPT)
        else Row("Last hold-power attempt", if (lastAttempt.contains(PANEL_OPENED)) State.OK else State.PROBLEM, lastAttempt),
    )

    /** The step word the panel writes when it is really on screen. */
    const val PANEL_OPENED = "panel on screen"

    /** One attempt's steps as one line: the first step's time, then each step in order. */
    fun attemptLine(startedAt: String, steps: List<String>): String =
        if (steps.isEmpty()) "" else "$startedAt " + steps.joinToString(" > ")
}
