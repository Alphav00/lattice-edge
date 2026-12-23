package dev.lattice.edge.ui.theme

import dev.lattice.edge.power.ThermalPolicy
import dev.lattice.edge.power.ThermalTier
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.AbstractExecutorService
import java.util.concurrent.Executor
import java.util.concurrent.TimeUnit

class ThermalMonitorTest {

    private class FakeThermalSource(
        var status: Int = 0,
        private val failRegister: Boolean = false,
        private val failRemove: Boolean = false,
        private val failCurrentStatus: Boolean = false,
    ) : ThermalStatusSource {
        var listener: ((Int) -> Unit)? = null
        var addCalls = 0
        var removeCalls = 0

        override fun currentStatus(): Int {
            if (failCurrentStatus) throw SecurityException("denied")
            return status
        }

        override fun addListener(executor: Executor, listener: (Int) -> Unit) {
            addCalls++
            if (failRegister) throw IllegalStateException("thermal service unavailable")
            this.listener = listener
        }

        override fun removeListener(listener: (Int) -> Unit) {
            removeCalls++
            if (failRemove) throw IllegalStateException("remove refused")
            if (this.listener === listener) this.listener = null
        }

        fun emit(newStatus: Int) {
            status = newStatus
            listener?.invoke(newStatus)
        }
    }

    private class RecordingExecutorService : AbstractExecutorService() {
        var shutdownCalled = false
        override fun shutdown() {
            shutdownCalled = true
        }
        override fun shutdownNow(): MutableList<Runnable> {
            shutdownCalled = true
            return mutableListOf()
        }
        override fun isShutdown(): Boolean = shutdownCalled
        override fun isTerminated(): Boolean = shutdownCalled
        override fun awaitTermination(timeout: Long, unit: TimeUnit): Boolean = shutdownCalled
        override fun execute(command: Runnable) {
            command.run()
        }
    }

    @Test
    fun startReadsInitialStatusAndUpdatesOnCallbacks() {
        val source = FakeThermalSource(status = 1)
        val exec = RecordingExecutorService()
        val monitor = ThermalMonitor(source) { exec }

        monitor.start()
        assertEquals(ThermalTier.LIGHT, monitor.tier.value)
        assertEquals(ThermalPolicy.forTier(ThermalTier.LIGHT), monitor.policy.value)

        source.emit(2)
        assertEquals(ThermalTier.MODERATE, monitor.tier.value)
        assertEquals(ThermalPolicy.MODERATE_AMBIENT_HZ, monitor.policy.value.ambientTargetHz)

        source.emit(3)
        assertEquals(ThermalTier.SEVERE, monitor.tier.value)
        assertTrue(monitor.policy.value.throttleHeavyModels)

        source.emit(4)
        assertEquals(ThermalTier.CRITICAL, monitor.tier.value)
        assertTrue(monitor.policy.value.haltLocalInference)

        monitor.stop()
        assertEquals(1, source.removeCalls)
        assertTrue(exec.shutdownCalled)
    }

    @Test
    fun nullSourceFallsBackToNoneSafely() {
        val monitor = ThermalMonitor(source = null)
        monitor.start()
        assertEquals(ThermalTier.NONE, monitor.tier.value)
        assertEquals(ThermalPolicy.NORMAL, monitor.policy.value)
        monitor.stop()
        monitor.stop()
    }

    @Test
    fun failedRegistrationFallsBackToNoneAndShutsDownExecutor() {
        val source = FakeThermalSource(status = 3, failRegister = true)
        val exec = RecordingExecutorService()
        val monitor = ThermalMonitor(source) { exec }

        monitor.start()
        assertEquals(ThermalTier.NONE, monitor.tier.value)
        assertEquals(ThermalPolicy.NORMAL, monitor.policy.value)
        assertTrue(exec.shutdownCalled)
        assertFalse(monitor.policy.value.haltLocalInference)
    }

    @Test
    fun stopIsIdempotentAndIgnoresLateCallbacksAndRemoveFailure() {
        val source = FakeThermalSource(status = 0, failRemove = true)
        val exec = RecordingExecutorService()
        val monitor = ThermalMonitor(source) { exec }

        monitor.start()
        val captured = source.listener
        monitor.stop()
        monitor.stop()

        assertEquals(1, source.removeCalls)
        assertTrue(exec.shutdownCalled)

        captured?.invoke(5)
        assertEquals(ThermalTier.NONE, monitor.tier.value)
        assertEquals(ThermalPolicy.NORMAL, monitor.policy.value)
    }

    @Test
    fun startIsIdempotentWhileActive() {
        val source = FakeThermalSource(status = 0)
        val exec = RecordingExecutorService()
        val monitor = ThermalMonitor(source) { exec }

        monitor.start()
        monitor.start()
        assertEquals(1, source.addCalls)

        monitor.stop()
        assertEquals(1, source.removeCalls)
    }
}
