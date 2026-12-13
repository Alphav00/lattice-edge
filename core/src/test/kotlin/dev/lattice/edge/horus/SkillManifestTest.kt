package dev.lattice.edge.horus

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class SkillManifestTest {
    private val a = "alpha".encodeToByteArray()
    private val b = "beta".encodeToByteArray()

    private fun file(path: String, data: ByteArray) = SkillFile(path, data.size.toLong(), HorusTrust.sha256Hex(data))

    private fun manifest(vararg files: SkillFile): ByteArray = manifestJson(files.toList())

    private fun manifestWithZip(zipSha: String, vararg files: SkillFile): ByteArray =
        manifestJson(files.toList(), zipSha)

    private fun manifestJson(files: List<SkillFile>, zipSha: String? = null): ByteArray {
        val sb = StringBuilder()
        sb.append("""{"base":"https://horus.pathofphi.com","generated":"2026-12-13",""")
        if (zipSha != null) sb.append(""""zip":{"bytes":1,"file":"x.zip","sha256":"$zipSha"},""")
        sb.append(""""files":[""")
        files.forEachIndexed { i, f ->
            if (i > 0) sb.append(',')
            sb.append("""{"path":"${f.path}","bytes":${f.bytes},"sha256":"${f.sha256}"}""")
        }
        sb.append("]}")
        return sb.toString().encodeToByteArray()
    }

    private fun zip(vararg entries: Pair<String, ByteArray>): ByteArray {
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { z ->
            for ((name, data) in entries) {
                z.putNextEntry(ZipEntry(name))
                if (!name.endsWith("/")) z.write(data)
                z.closeEntry()
            }
        }
        return out.toByteArray()
    }

    private fun verify(bundle: ByteArray, manifest: ByteArray) =
        SkillManifestVerifier.verify(bundle, SkillManifest.parse(manifest))

    @Test fun parsesTheLiveShapeAndAcceptsItsBundle() {
        val m = SkillManifest.parse(manifest(file("pkg/a.txt", a), file("pkg/sub/b.txt", b)))
        assertEquals(2, m.files.size)
        verify(
            zip("pkg/" to ByteArray(0), "pkg/a.txt" to a, "pkg/sub/" to ByteArray(0), "pkg/sub/b.txt" to b),
            manifest(file("pkg/a.txt", a), file("pkg/sub/b.txt", b)),
        )
    }

    @Test fun parsesAndBindsTheBundleHash() {
        val z = "1".repeat(64)
        val m = SkillManifest.parse(manifestWithZip(z, file("pkg/a.txt", a)))
        assertEquals(z, m.zipSha)
        m.requireBundle(z)
        val wrong = assertThrows(IllegalArgumentException::class.java) { m.requireBundle("2".repeat(64)) }
        assertEquals("manifest zip sha does not match the bundle URL", wrong.message)

        val unbound = SkillManifest.parse(manifest(file("pkg/a.txt", a)))
        assertNull(unbound.zipSha)
        val missing = assertThrows(IllegalArgumentException::class.java) { unbound.requireBundle(z) }
        assertEquals("manifest does not name its zip bundle", missing.message)
    }

    @Test fun rejectsAMissingFile() {
        val m = manifest(file("pkg/a.txt", a), file("pkg/b.txt", b))
        val e = assertThrows(IllegalArgumentException::class.java) { verify(zip("pkg/a.txt" to a), m) }
        assertEquals("bundle is missing: pkg/b.txt", e.message)
    }

    @Test fun rejectsAFileTheManifestDoesNotName() {
        val m = manifest(file("pkg/a.txt", a))
        val e = assertThrows(IllegalArgumentException::class.java) {
            verify(zip("pkg/a.txt" to a, "pkg/extra.txt" to b), m)
        }
        assertEquals("file not in the manifest: pkg/extra.txt", e.message)
    }

    @Test fun rejectsAWrongByteCount() {
        val m = manifest(file("pkg/a.txt", a))
        val e = assertThrows(IllegalArgumentException::class.java) { verify(zip("pkg/a.txt" to b), m) }
        assertEquals("size mismatch for pkg/a.txt", e.message)
    }

    @Test fun rejectsAWrongSha() {
        val lies = SkillFile("pkg/a.txt", a.size.toLong(), HorusTrust.sha256Hex(b))
        val m = manifest(lies)
        val e = assertThrows(IllegalArgumentException::class.java) { verify(zip("pkg/a.txt" to a), m) }
        assertEquals("sha256 mismatch for pkg/a.txt", e.message)
    }

    @Test fun rejectsAnUnsafeListedPath() {
        assertThrows(IllegalArgumentException::class.java) { SkillManifest.parse(manifest(file("../a.txt", a))) }
        assertThrows(IllegalArgumentException::class.java) { SkillManifest.parse(manifest(file("/a.txt", a))) }
    }

    @Test fun rejectsADuplicateListedPath() {
        val e = assertThrows(IllegalArgumentException::class.java) {
            SkillManifest.parse(manifest(file("pkg/a.txt", a), file("pkg/a.txt", a)))
        }
        assertEquals("duplicate path in the manifest: pkg/a.txt", e.message)
    }

    @Test fun rejectsAnUnsafeEntryInTheBundle() {
        val m = manifest(file("pkg/a.txt", a))
        val e = assertThrows(IllegalArgumentException::class.java) { verify(zip("../a.txt" to a), m) }
        assertEquals("unsafe path in the bundle: ../a.txt", e.message)
    }

    @Test fun rejectsADuplicateEntryInTheBundle() {
        val raw = RawZip().apply {
            add("pkg/a.txt", a)
            add("pkg/a.txt", a)
        }
        val e = assertThrows(IllegalArgumentException::class.java) {
            verify(raw.bytes(), manifest(file("pkg/a.txt", a)))
        }
        assertEquals("duplicate file in the bundle: pkg/a.txt", e.message)
    }

    @Test fun rejectsAnUnsafeDirectoryEntry() {
        val raw = RawZip().apply {
            add("../dir/", ByteArray(0))
            add("pkg/a.txt", a)
        }
        val e = assertThrows(IllegalArgumentException::class.java) {
            verify(raw.bytes(), manifest(file("pkg/a.txt", a)))
        }
        assertEquals("unsafe directory in the bundle: ../dir/", e.message)
    }

    @Test fun rejectsASymlinkEntry() {
        val raw = RawZip().apply {
            add("pkg/a.txt", a, externalAttrs = 0xA1FF0000.toInt())
        }
        val e = assertThrows(IllegalArgumentException::class.java) {
            verify(raw.bytes(), manifest(file("pkg/a.txt", a)))
        }
        assertEquals("symlink in the bundle: pkg/a.txt", e.message)
    }

    @Test fun rejectsTooManyEntries() {
        val raw = RawZip()
        repeat(SkillManifestVerifier.MAX_ENTRIES + 1) { raw.add("f$it", ByteArray(0)) }
        val e = assertThrows(IllegalArgumentException::class.java) {
            verify(raw.bytes(), manifest(file("pkg/a.txt", a)))
        }
        assertEquals("bundle has too many entries", e.message)
    }

    @Test fun rejectsTooManyListedFiles() {
        val files = (1..SkillManifest.MAX_FILES + 1).joinToString(",") {
            """{"path":"p$it","bytes":0,"sha256":"${"0".repeat(64)}"}"""
        }
        val e = assertThrows(IllegalArgumentException::class.java) {
            SkillManifest.parse("""{"files":[$files]}""".encodeToByteArray())
        }
        assertTrue(e.message!!.contains("1..${SkillManifest.MAX_FILES}"))
    }

    @Test fun rejectsAFileThatIsTooLarge() {
        val big = SkillFile("pkg/big", SkillManifest.MAX_FILE_BYTES + 1, "0".repeat(64))
        val e = assertThrows(IllegalArgumentException::class.java) { SkillManifest.parse(manifest(big)) }
        assertTrue(e.message!!.contains("bad byte count"))
    }

    @Test fun rejectsATotalOverTheCap() {
        val files = (0 until 9).map {
            SkillFile("pkg/f$it", SkillManifest.MAX_FILE_BYTES, "0".repeat(64))
        }
        val e = assertThrows(IllegalArgumentException::class.java) {
            SkillManifest.parse(manifest(*files.toTypedArray()))
        }
        assertTrue(e.message!!.contains("more than ${SkillManifest.MAX_TOTAL_BYTES} bytes"))
    }

    @Test fun rejectsAQuotedByteCount() {
        val json = """{"files":[{"path":"pkg/a.txt","bytes":"3","sha256":"${HorusTrust.sha256Hex(a)}"}]}"""
        val e = assertThrows(IllegalArgumentException::class.java) {
            SkillManifest.parse(json.encodeToByteArray())
        }
        assertEquals("manifest file has no byte count: pkg/a.txt", e.message)
    }

    @Test fun rejectsAnEmptyListing() {
        assertThrows(IllegalArgumentException::class.java) {
            SkillManifest.parse("""{"files":[]}""".encodeToByteArray())
        }
    }

    /** A stored zip writer that can set Unix external attributes, which ZipOutputStream cannot. */
    private class RawZip {
        private val local = ByteArrayOutputStream()
        private val central = ByteArrayOutputStream()
        private var count = 0

        fun add(name: String, data: ByteArray = ByteArray(0), externalAttrs: Int = 0) {
            val nameBytes = name.encodeToByteArray()
            val crc = CRC32().apply { update(data) }.value.toInt()
            val offset = local.size()

            local.u32(0x04034b50)
            local.u16(20)
            local.u16(0)
            local.u16(0)
            local.u16(0)
            local.u16(0)
            local.u32(crc)
            local.u32(data.size)
            local.u32(data.size)
            local.u16(nameBytes.size)
            local.u16(0)
            local.write(nameBytes)
            local.write(data)

            central.u32(0x02014b50)
            central.u16(0x031E) // made by Unix, version 3.0
            central.u16(20)
            central.u16(0)
            central.u16(0)
            central.u16(0)
            central.u16(0)
            central.u32(crc)
            central.u32(data.size)
            central.u32(data.size)
            central.u16(nameBytes.size)
            central.u16(0)
            central.u16(0)
            central.u16(0)
            central.u16(0)
            central.u32(externalAttrs)
            central.u32(offset)
            central.write(nameBytes)
            count++
        }

        fun bytes(): ByteArray {
            val cd = central.toByteArray()
            val offset = local.size()
            local.write(cd)
            local.u32(0x06054b50)
            local.u16(0)
            local.u16(0)
            local.u16(count)
            local.u16(count)
            local.u32(cd.size)
            local.u32(offset)
            local.u16(0)
            return local.toByteArray()
        }
    }
}

private fun ByteArrayOutputStream.u16(v: Int) {
    write(v and 0xFF)
    write((v ushr 8) and 0xFF)
}

private fun ByteArrayOutputStream.u32(v: Int) {
    u16(v and 0xFFFF)
    u16((v ushr 16) and 0xFFFF)
}
