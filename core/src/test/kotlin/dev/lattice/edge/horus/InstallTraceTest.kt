package dev.lattice.edge.horus

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class InstallTraceTest {
    @get:Rule val tmp = TemporaryFolder()

    private val manifestSha = "a".repeat(64)
    private val bundleSha = "b".repeat(64)
    private val startedAt = 1_765_643_412_345L

    private fun open() = InstallTrace.open(
        root = tmp.root,
        skill = "master-blok-generator",
        version = "0.2",
        manifestSha256 = manifestSha,
        bundleSha256 = bundleSha,
        now = startedAt,
    )

    private fun read(file: File) = Json.parseToJsonElement(file.readText()).jsonObject

    @Test fun aHaltedAttemptLeavesEvidence() {
        val trace = open()
        assertTrue(trace.file.isFile)

        // The gate has opened the record. It starts the bundle write and then the process halts:
        // no close, no ledger commit, no cleanup.
        val dir = File(tmp.root, "master-blok-generator").apply { mkdirs() }
        File(dir, "$bundleSha.zip.part").writeBytes(byteArrayOf(1, 2, 3))

        val record = read(trace.file)
        assertEquals("InstallTrace/v1", record["format"]!!.jsonPrimitive.content)
        assertEquals("open", record["state"]!!.jsonPrimitive.content)
        assertEquals("master-blok-generator", record["skill"]!!.jsonPrimitive.content)
        assertEquals("0.2", record["version"]!!.jsonPrimitive.content)
        assertEquals(manifestSha, record["manifest_sha256"]!!.jsonPrimitive.content)
        assertEquals(bundleSha, record["bundle_sha256"]!!.jsonPrimitive.content)
        assertEquals(startedAt, record["started_at"]!!.jsonPrimitive.content.toLong())
        assertNull(record["verdict"])
        assertNull(record["finished_at"])
    }

    @Test fun closeWritesThePassVerdict() {
        val trace = open()
        trace.close(InstallVerdict.PASS)

        val record = read(trace.file)
        assertEquals("closed", record["state"]!!.jsonPrimitive.content)
        assertEquals("pass", record["verdict"]!!.jsonPrimitive.content)
        assertTrue(record["finished_at"]!!.jsonPrimitive.content.toLong() >= startedAt)
        assertNull(record["stage"])
        assertNull(record["detail"])
    }

    @Test fun closeWritesTheFailVerdictAndTheStage() {
        val trace = open()
        trace.close(InstallVerdict.FAIL, stage = "write", detail = "disk full")

        val record = read(trace.file)
        assertEquals("closed", record["state"]!!.jsonPrimitive.content)
        assertEquals("fail", record["verdict"]!!.jsonPrimitive.content)
        assertEquals("write", record["stage"]!!.jsonPrimitive.content)
        assertEquals("disk full", record["detail"]!!.jsonPrimitive.content)
    }

    @Test fun twoAttemptsAtTheSameMillisecondGetSeparateRecords() {
        val first = open()
        val second = open()

        assertTrue(first.file != second.file)
        assertTrue(first.file.isFile)
        assertTrue(second.file.isFile)
    }
}
