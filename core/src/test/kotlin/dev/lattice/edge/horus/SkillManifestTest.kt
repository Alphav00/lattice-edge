package dev.lattice.edge.horus

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class SkillManifestTest {
    private val a = "alpha".encodeToByteArray()
    private val b = "beta".encodeToByteArray()

    private fun file(path: String, data: ByteArray) = SkillFile(path, data.size.toLong(), HorusTrust.sha256Hex(data))

    private fun manifest(vararg files: SkillFile): ByteArray = buildString {
        append("""{"base":"https://horus.pathofphi.com","generated":"2026-12-13","files":[""")
        files.forEachIndexed { i, f ->
            if (i > 0) append(',')
            append("""{"path":"${f.path}","bytes":${f.bytes},"sha256":"${f.sha256}"}""")
        }
        append("]}")
    }.encodeToByteArray()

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

    @Test fun rejectsAnEmptyListing() {
        assertThrows(IllegalArgumentException::class.java) {
            SkillManifest.parse("""{"files":[]}""".encodeToByteArray())
        }
    }
}
