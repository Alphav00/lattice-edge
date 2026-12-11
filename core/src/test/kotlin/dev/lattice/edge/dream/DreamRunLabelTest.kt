package dev.lattice.edge.dream

import org.junit.Assert.assertEquals
import org.junit.Test

class DreamRunLabelTest {
    @Test fun a_refusal_shows_its_reason() {
        assertEquals(
            "refused: waiting for 10 quiet minutes after a chat",
            DreamRunLabel.describe(DreamOutcome.REFUSED, DreamRefusal.RECENT_CHAT.name, ended = true),
        )
        assertEquals("cancelled: cancelled by user", DreamRunLabel.describe(DreamOutcome.CANCELLED, "cancelled_by_user", ended = true))
        assertEquals("completed", DreamRunLabel.describe(DreamOutcome.COMPLETED, null, ended = true))
        assertEquals("running", DreamRunLabel.describe(DreamOutcome.FAILED, "running", ended = false))
    }
}
