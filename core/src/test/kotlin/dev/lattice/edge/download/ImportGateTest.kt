package dev.lattice.edge.download

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.test.runTest
import org.junit.Test
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue

class ImportGateTest {
    @Test
    fun a_second_import_is_refused_while_the_first_runs() = runTest {
        val gate = ImportGate()
        val started = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val first = async { gate.runIfIdle { started.complete(Unit); release.await() } }
        started.await()
        assertTrue(gate.busy)
        var secondRan = false
        assertFalse(gate.runIfIdle { secondRan = true })
        assertFalse(secondRan)
        release.complete(Unit)
        assertTrue(first.await())
        assertFalse(gate.busy)
    }

    @Test
    fun the_gate_opens_again_after_a_failed_import() = runTest {
        val gate = ImportGate()
        runCatching { gate.runIfIdle { error("copy failed") } }
        assertFalse(gate.busy)
        var ran = 0
        assertTrue(gate.runIfIdle { ran++ })
        assertEquals(1, ran)
    }
}
