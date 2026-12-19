package dev.lattice.edge.screen

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PilotRulesTest {
    private val settings = "com.android.settings"
    private fun node(label: String, l: Int, t: Int, r: Int, b: Int, enabled: Boolean = true, password: Boolean = false, sensitive: Boolean = false) =
        PilotNode(label, FieldBounds(l, t, r, b), enabled = enabled, password = password, sensitive = sensitive)
    private fun choose(q: String, vararg n: PilotNode, host: String? = settings) = PilotRules.choose(q, host, n.toList(), 1080, 2400)

    @Test fun exactNameWinsAndTapsTheCentre() {
        val c = choose("wi-fi", node("Network & internet", 0, 100, 1080, 300), node("Wi-Fi", 0, 400, 1080, 600)) as PilotChoice.Target
        assertEquals(540, c.x); assertEquals(500, c.y)
    }

    @Test fun exactBeatsPartial() {
        val c = choose("display", node("Display", 0, 100, 1080, 300), node("Display and touch settings", 0, 400, 1080, 600)) as PilotChoice.Target
        assertEquals(200, c.y)
    }

    @Test fun twoDifferentThingsWithOneNameIsAmbiguous() {
        val c = choose("sound", node("Sound", 0, 100, 1080, 300), node("Sound", 0, 800, 1080, 1000))
        assertEquals(PilotChoice.Refused(PilotRefusal.AMBIGUOUS), c)
    }

    @Test fun aRowAndItsOwnTextAreOneTarget() {
        val c = choose("battery", node("Battery", 0, 100, 1080, 300), node("Battery", 100, 150, 400, 250))
        assertTrue(c is PilotChoice.Target)
    }

    @Test fun noMatchAndEmptyQuery() {
        assertEquals(PilotChoice.Refused(PilotRefusal.NO_MATCH), choose("bluetooth", node("Wi-Fi", 0, 0, 100, 100)))
        assertEquals(PilotChoice.Refused(PilotRefusal.EMPTY_QUERY), choose("  ", node("Wi-Fi", 0, 0, 100, 100)))
    }

    @Test fun onlyTheThreeTestApps() {
        assertEquals(PilotChoice.Refused(PilotRefusal.APP_NOT_ALLOWED), choose("wi-fi", node("Wi-Fi", 0, 0, 100, 100), host = "com.bank.app"))
        assertEquals(PilotChoice.Refused(PilotRefusal.APP_NOT_ALLOWED), choose("wi-fi", node("Wi-Fi", 0, 0, 100, 100), host = null))
        assertTrue(choose("alarm", node("Alarm", 0, 0, 100, 100), host = "com.google.android.deskclock") is PilotChoice.Target)
    }

    @Test fun nothingThatSendsBuysDeletesOrPosts() {
        for (word in listOf("Send", "send message", "Delete", "Pay now", "Buy", "Post", "Submit", "Call", "Share")) {
            assertEquals(word, PilotChoice.Refused(PilotRefusal.CONSEQUENTIAL), choose(word, node(word, 0, 0, 100, 100), host = "com.google.android.apps.messaging"))
        }
    }

    @Test fun aLabelWithAConsequentialWordIsRefusedEvenForAnInnocentQuery() {
        val c = choose("message", node("Send message", 0, 0, 100, 100), host = "com.google.android.apps.messaging")
        assertEquals(PilotChoice.Refused(PilotRefusal.CONSEQUENTIAL), c)
    }

    @Test fun wholeWordsOnlySoAscendingIsNotSend() {
        assertTrue(PilotRules.consequential("Send"))
        assertTrue(!PilotRules.consequential("Sender settings extended"))
    }

    @Test fun passwordSensitiveDisabledAndOffScreen() {
        assertEquals(PilotChoice.Refused(PilotRefusal.SENSITIVE), choose("pin", node("PIN", 0, 0, 100, 100, password = true)))
        assertEquals(PilotChoice.Refused(PilotRefusal.SENSITIVE), choose("pin", node("PIN", 0, 0, 100, 100, sensitive = true)))
        assertEquals(PilotChoice.Refused(PilotRefusal.DISABLED), choose("alarm", node("Alarm", 0, 0, 100, 100, enabled = false)))
        assertEquals(PilotChoice.Refused(PilotRefusal.OFF_SCREEN), choose("alarm", node("Alarm", 0, 2300, 1080, 2500)))
        assertEquals(PilotChoice.Refused(PilotRefusal.OFF_SCREEN), choose("alarm", node("Alarm", 5, 5, 5, 5)))
    }

    @Test fun stillThereWithinTolerance() {
        val a = PilotChoice.Target(node("x", 0, 0, 10, 10), 100, 100)
        assertTrue(PilotRules.stillThere(a, a.copy(x = 110, y = 90)))
        assertTrue(!PilotRules.stillThere(a, a.copy(y = 400)))
    }
}
