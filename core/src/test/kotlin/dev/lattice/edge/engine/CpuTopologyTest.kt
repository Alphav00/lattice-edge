package dev.lattice.edge.engine

import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class CpuTopologyTest {
    @get:Rule val tmp = TemporaryFolder()

    @Test
    fun the_slowest_cluster_is_left_out() {
        // One prime, five mid and two small cores, like a Tensor G5.
        val t = CpuTopology(listOf(2_000_000L, 2_000_000L, 3_000_000L, 3_000_000L, 3_000_000L, 3_000_000L, 3_000_000L, 4_000_000L))
        assertEquals(6, t.decodeThreads(8))
    }

    @Test
    fun one_cluster_uses_every_core_within_the_cap() {
        assertEquals(4, CpuTopology(List(4) { 2_000_000L }).decodeThreads(4))
        assertEquals(8, CpuTopology(List(12) { 2_000_000L }).decodeThreads(12))
    }

    @Test
    fun at_least_two_threads() {
        val t = CpuTopology(listOf(1_000_000L, 1_000_000L, 1_000_000L, 2_000_000L))
        assertEquals(2, t.decodeThreads(4))
    }

    @Test
    fun an_unreadable_core_falls_back_to_the_core_count() {
        assertEquals(6, CpuTopology(listOf(1L, null, 3L, 3L, 3L, 3L)).decodeThreads(6))
        assertEquals(8, CpuTopology(emptyList()).decodeThreads(10))
    }

    @Test
    fun sysfs_is_read_in_core_order() {
        val root = tmp.newFolder("cpu")
        fun core(n: Int, khz: String?) {
            val d = File(root, "cpu$n").apply { mkdirs() }
            if (khz != null) File(d, "cpufreq").apply { mkdirs() }.resolve("cpuinfo_max_freq").writeText("$khz\n")
        }
        core(10, "3000000")
        core(0, "1800000")
        core(1, "1800000")
        core(2, "3000000")
        File(root, "cpufreq").mkdirs()
        File(root, "possible").writeText("0-10")
        val t = CpuTopology.fromSysfs(root)
        assertEquals(listOf(1_800_000L, 1_800_000L, 3_000_000L, 3_000_000L), t.maxFreqKhz)
        assertEquals(2, t.decodeThreads(4))
    }
}
