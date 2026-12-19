package dev.lattice.edge.ui.components

import java.text.DateFormat
import java.util.Date

/*
 * The one way the app shows a time to a person (UI-82, MiniMax r2 MM2-25): the phone's own locale
 * and 12/24-hour habit, so Chat, Memory, Hub, Status and Settings never disagree. Debug log rows
 * keep their own HH:mm:ss (auditTimeFormat): they need seconds and are read by developers.
 */

/** Date and time, such as "Dec 18, 2026, 7:05 PM" or "18 Dec 2026, 19:05", by the phone's locale. */
fun shownDateTime(millis: Long): String =
    DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(Date(millis))

/** Time of day only, such as "7:05 PM" or "19:05", by the phone's locale. */
fun shownTime(millis: Long): String =
    DateFormat.getTimeInstance(DateFormat.SHORT).format(Date(millis))
