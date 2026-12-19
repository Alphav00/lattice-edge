package dev.lattice.edge.ui

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

/** U17: the Hub collects [isRunning], so a streamed reply reaches it twice (start, end), not once per token. */
@OptIn(ExperimentalCoroutinesApi::class)
class ReplyRunningTest {
    @Test
    fun tokensDoNotReachTheCollector() = runTest {
        val stream = MutableStateFlow<String?>(null)
        val seen = mutableListOf<Boolean>()
        val job = launch(UnconfinedTestDispatcher(testScheduler)) { stream.isRunning().toList(seen) }
        for (n in 1..50) stream.value = "x".repeat(n)
        stream.value = null
        assertEquals(listOf(false, true, false), seen)
        job.cancel()
    }
}
