package dev.lattice.edge.board

import dev.lattice.edge.runner.contract.BoardGraphValidator
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class BoardDslPipelineTest {
    private fun loadFixture(name: String): String {
        val candidates = listOf(
            File("tools/board-dsl/fixtures/$name"),
            File("../tools/board-dsl/fixtures/$name"),
            File("../../tools/board-dsl/fixtures/$name"),
        )
        val file = candidates.firstOrNull { it.isFile }
            ?: error("Fixture not found: $name (checked ${candidates.map { it.path }})")
        return file.readText(Charsets.UTF_8)
    }

    @Test fun happy_fixture_passes_c_validation_with_full_sha256() {
        val res = BoardGraphValidator.validateDsl(loadFixture("happy.graph"))
        assertTrue("Expected valid happy.graph, got ${res.issues}", res.valid)
        assertEquals(0, res.issues.size)
        assertEquals(64, res.sha256.length)
        assertTrue(res.sha256.all { it in '0'..'9' || it in 'a'..'f' })
        assertEquals(13, res.maxDepth)
        assertEquals(1, res.graph.governanceLoops.size)
    }

    @Test fun neg_control_fixture_rejects_all_violations() {
        val res = BoardGraphValidator.validateDsl(loadFixture("neg-control.graph"))
        assertFalse(res.valid)
        val codes = res.issues.map { it.code }.toSet()
        assertTrue("Missing UNDEFINED_LOOP_ENDPOINT in $codes", "UNDEFINED_LOOP_ENDPOINT" in codes)
        assertTrue("Missing DISJOINT_FILES_VIOLATION in $codes", "DISJOINT_FILES_VIOLATION" in codes)
        assertTrue("Missing MISSING_GREEN_GATE in $codes", "MISSING_GREEN_GATE" in codes)
        assertTrue("Missing CYCLE_DETECTED in $codes", "CYCLE_DETECTED" in codes)
        assertTrue("Missing ORPHAN_NODE in $codes", "ORPHAN_NODE" in codes)
    }

    @Test fun retry_exhaust_fixture_rejects_max_depth_over_32() {
        val res = BoardGraphValidator.validateDsl(loadFixture("retry-exhaust.graph"))
        assertFalse(res.valid)
        assertTrue(res.maxDepth > BoardDslValidator.MAX_DEPTH_CEILING)
        assertTrue(res.issues.any { it.code == "MAX_DEPTH_EXCEEDED" })
    }

    @Test fun invalid_render_fixture_flags_valid_only_guard_for_error_banner() {
        val res = BoardGraphValidator.validateDsl(loadFixture("invalid-render.graph"))
        assertFalse(res.valid)
        val codes = res.issues.map { it.code }.toSet()
        assertTrue("Missing MISSING_VALID_ONLY_GUARD in $codes", "MISSING_VALID_ONLY_GUARD" in codes)
        assertTrue("Missing ORPHAN_NODE in $codes", "ORPHAN_NODE" in codes)
    }
}
