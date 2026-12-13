package dev.lattice.edge.defense

import dev.lattice.edge.debug.DebugEvent
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/**
 * The only text the Status row may show for a strike: a fixed label from [Threat] and a time.
 *
 * It never shows the Debug line itself, a host package, a message or any other text. A line that
 * is not exactly a known threat word reads as [NONE], so a malformed or hostile line cannot leak.
 */
object StrikeRow {
    const val NONE = "None yet"

    fun text(
        detail: String?,
        atMillis: Long?,
        locale: Locale = Locale.getDefault(),
        zone: TimeZone = TimeZone.getDefault(),
    ): String {
        val word = detail?.let(StrikeLog::word) ?: return NONE
        val label = Threat.entries.firstOrNull { it.word == word }?.label ?: return NONE
        if (atMillis == null) return NONE
        val format = SimpleDateFormat("MMM d, HH:mm", locale)
        format.timeZone = zone
        return label + " · " + format.format(Date(atMillis))
    }

    /**
     * The row's view of one recorded event. It reads only [DebugEvent.detail] and
     * [DebugEvent.atMillis]; the event's other fields are never shown. A non-`defense` event reads
     * as [NONE], so a route or a crash cannot take the row.
     */
    fun text(
        event: DebugEvent?,
        locale: Locale = Locale.getDefault(),
        zone: TimeZone = TimeZone.getDefault(),
    ): String {
        if (event == null || event.kind != "defense") return NONE
        return text(event.detail, event.atMillis, locale, zone)
    }
}
