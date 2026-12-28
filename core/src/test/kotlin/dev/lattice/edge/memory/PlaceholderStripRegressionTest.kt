package dev.lattice.edge.memory

import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Regression test pack (Test 4 - Placeholder strip).
 *
 * Expected state on landing:
 * - bracketed_template_instructions_are_refused_never_stored_verbatim: FAILS against a54e9fd3
 *   because ZeroPlaceholderGate ZP-06 only matches [TBD], [Insert ...], and [XX]%
 *   (case-sensitive), letting general bracketed template instructions like [insert name],
 *   [Your Name], [add details here], [recipient], and [date] pass through verbatim.
 */
class PlaceholderStripRegressionTest {
    private fun noteRecord(noteText: String): MemoryRecord = MemoryRecord(
        recordId = "mem_regression_001",
        namespace = "notes.personal",
        key = "draft_note",
        value = JsonPrimitive(noteText),
        provenance = MemoryProvenance(
            sourceType = MemorySourceType.EXPLICIT_USER_INPUT,
            sourceRef = "user_input",
            actorRole = "user",
            stateHash = "a".repeat(64),
        ),
        verification = MemoryVerificationReceipt(
            status = MemoryVerificationStatus.UNVERIFIED,
            artifactRef = "note_draft",
            sha256 = "b".repeat(64),
            verifiedAt = "2026-12-28T15:00:00Z",
        ),
        createdAt = "2026-12-28T15:00:00Z",
        updatedAt = "2026-12-28T15:00:00Z",
    )

    @Test
    fun bracketed_template_instructions_are_refused_never_stored_verbatim() {
        val samples = listOf(
            "Follow up with [insert name] tomorrow.",
            "Signed, [Your Name]",
            "Meeting notes: [add details here]",
            "Send reminder to [recipient] on [date].",
        )
        val acceptedVerbatim = samples.filter { text ->
            MemoryValidationGate.validateZeroPlaceholderG2(noteRecord(text)) is MemoryResult.Success
        }
        assertTrue(
            "Expected all notes containing bracketed template instructions to be refused (never stored verbatim), " +
                "but these were accepted: " + acceptedVerbatim,
            acceptedVerbatim.isEmpty(),
        )
    }

    @Test
    fun clean_note_without_bracketed_placeholders_is_accepted() {
        val result = MemoryValidationGate.validateZeroPlaceholderG2(
            noteRecord("Met with Maya at 3pm about the Pixel test build."),
        )
        assertTrue(
            "Expected clean note without bracketed placeholders to pass G2 validation",
            result is MemoryResult.Success,
        )
    }
}
