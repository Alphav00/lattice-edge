package dev.lattice.edge.witness

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class WitnessChainTest {
    private val salt = "abc123"
    private fun ev(i: Int, outcome: String = "done") =
        WitnessEvent(1_000L + i, "com.android.settings", "tap", i, "user-typed", outcome, "none", WitnessChain.target(salt, "button", "Wi-Fi"))

    private fun chain(n: Int): List<String> {
        var prev = WitnessChain.genesis(salt)
        return (1..n).map { i ->
            val e = ev(i)
            val h = WitnessChain.hashOf(prev, i.toLong(), e)
            prev = h
            WitnessChain.encode(i.toLong(), e, h)
        }
    }

    @Test fun anIntactChainVerifies() {
        val v = WitnessChain.verify(salt, chain(25))
        assertTrue(v.ok); assertEquals(25, v.checked); assertEquals(64, v.head!!.length)
    }

    @Test fun anEmptyChainVerifies() {
        assertTrue(WitnessChain.verify(salt, emptyList()).ok)
    }

    @Test fun oneChangedByteFailsAtThatLine() {
        val lines = chain(10).toMutableList()
        lines[4] = lines[4].replace("done", "dune")
        val v = WitnessChain.verify(salt, lines)
        assertFalse(v.ok); assertEquals(5, v.brokenAt)
    }

    @Test fun aDeletedLineAReorderAndAnotherInstallsSaltAllFail() {
        val lines = chain(6)
        assertFalse(WitnessChain.verify(salt, lines.filterIndexed { i, _ -> i != 2 }).ok)
        assertFalse(WitnessChain.verify(salt, listOf(lines[1], lines[0]) + lines.drop(2)).ok)
        assertFalse(WitnessChain.verify("other", lines).ok)
    }

    @Test fun truncatingTheTailStillVerifiesSoCheckpointsMatter() {
        // A chain alone cannot see a cut-off tail; signed checkpoints (head hash at a known count) do.
        assertTrue(WitnessChain.verify(salt, chain(10).take(7)).ok)
    }

    @Test fun targetsHideTheLabelButAgreeWithinOneInstall() {
        val a = WitnessChain.target(salt, "button", "Wi-Fi")
        assertEquals(a, WitnessChain.target(salt, "button", "Wi-Fi"))
        assertNotEquals(a, WitnessChain.target("other", "button", "Wi-Fi"))
        assertTrue(!a.contains("Wi-Fi"))
    }

    @Test fun separatorsInAFieldCannotForgeAnotherField() {
        val e = ev(1).copy(reason = "x\tdone\tforged\n")
        val line = WitnessChain.encode(1, e, WitnessChain.hashOf(WitnessChain.genesis(salt), 1, e))
        assertEquals(10, line.split('\t').size)
        assertTrue(WitnessChain.verify(salt, listOf(line)).ok)
    }

    @Test fun garbageDoesNotParse() {
        assertNull(WitnessChain.decode("not a line"))
        assertFalse(WitnessChain.verify(salt, listOf("junk")).ok)
    }
}
