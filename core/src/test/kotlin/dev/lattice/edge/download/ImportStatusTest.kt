package dev.lattice.edge.download

import org.junit.Assert.assertEquals
import org.junit.Test

class ImportStatusTest {
    @Test fun legacy_lines_keep_their_old_cards() {
        assertEquals(ImportCard.GGUF, ImportStatus.legacyCard("GGUF import failed: x"))
        assertEquals(ImportCard.DECISION, ImportStatus.legacyCard("Imported the decision model, 484 MB."))
        assertEquals(ImportCard.LITERTLM, ImportStatus.legacyCard("Imported 2600 MB"))
        // The progress line of a decision import has no card words: an owner is needed for it (#266 item 3).
        assertEquals(ImportCard.LITERTLM, ImportStatus.legacyCard("Imported 300 MB…"))
    }
}
