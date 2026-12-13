package dev.lattice.edge.horus

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okio.Buffer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.security.KeyFactory
import java.security.KeyPairGenerator
import java.security.Signature
import java.security.spec.X509EncodedKeySpec
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class SkillStoreTest {
    @get:Rule val tmp = TemporaryFolder()

    private lateinit var server: MockWebServer
    private lateinit var store: SkillStore
    private val signer = TestSigner()
    private var nowMs = 1_000_000L
    private var txtRecord: String? = null

    @Before fun setUp() {
        server = MockWebServer()
        server.start()
        val client = HorusClient(
            origin(),
            clock = { nowMs },
            txt = { listOf(txtRecord ?: error("no TXT record for this test")) },
            txtName = "_horus.test",
        )
        store = SkillStore(tmp.newFolder("skills"), client, TestVerifier, listOf(signer.publicKeyB64u))
    }

    @After fun tearDown() { server.close() }

    private fun origin() = server.url("/").toString().trimEnd('/')

    private fun chart(
        seq: Int = 7,
        exp: Long = 2_000L,
        light: String = "GpFl3W",
        range: String = "node",
    ): ByteArray = (
        """{"v":"h3","character":{"light":"$light","period_s":120,"range":"$range","use":"landfall"},""" +
            """"gate":{"seq":$seq,"exp":$exp}}"""
        ).encodeToByteArray()

    private fun enqueueBeacon(chart: ByteArray) {
        val body = chart.decodeToString()
        repeat(2) { server.enqueue(MockResponse.Builder().body(body).build()) }
        server.enqueue(MockResponse.Builder().body(HorusTrust.b64u(signer.sign(chart)) + "\n").build())
        txtRecord = txtRecord(chart)
    }

    private fun txtRecord(chart: ByteArray): String {
        val root = Json.parseToJsonElement(chart.decodeToString()).jsonObject
        val gate = root["gate"]!!.jsonObject
        val character = root["character"]!!.jsonObject
        val h = HorusTrust.b64u(HorusTrust.sha256(chart).copyOf(16))
        val body = "v=h3; seq=${gate["seq"]!!.jsonPrimitive.int}; exp=${gate["exp"]!!.jsonPrimitive.long}; " +
            "light=${character["light"]!!.jsonPrimitive.content}; period=120s; " +
            "range=${character["range"]!!.jsonPrimitive.content}; h=$h"
        return body + "; sig=" + HorusTrust.b64u(signer.sign(body.encodeToByteArray()))
    }

    private data class Fixture(
        val index: ByteArray,
        val entry: SkillEntry,
        val manifest: ByteArray,
        val bundle: ByteArray,
    )

    private fun fixture(name: String = "test-skill"): Fixture {
        val data = "# Test skill\n".encodeToByteArray()
        val bundle = zip("SKILL.md" to data)
        val bSha = HorusTrust.sha256Hex(bundle)
        val manifest = (
            """{"base":"${origin()}","zip":{"sha256":"$bSha"},"files":[{"path":"SKILL.md","bytes":${data.size},""" +
                """"sha256":"${HorusTrust.sha256Hex(data)}"}]}"""
            ).encodeToByteArray()
        val mSha = HorusTrust.sha256Hex(manifest)
        val index = (
            """{"kind":"horus-skills-index","signed":true,"skills":[{"name":"$name","version":"1",""" +
                """"manifest":"${origin()}/v1/manifests/$mSha","bundle":"${origin()}/v1/artifacts/$bSha.zip"}]}"""
            ).encodeToByteArray()
        return Fixture(
            index = index,
            entry = SkillEntry(name, "1", "${origin()}/v1/manifests/$mSha", "${origin()}/v1/artifacts/$bSha.zip"),
            manifest = manifest,
            bundle = bundle,
        )
    }

    private fun enqueueIndex(f: Fixture, signature: ByteArray = signer.sign(f.index), code: Int = 200) {
        server.enqueue(MockResponse.Builder().body(f.index.decodeToString()).build())
        server.enqueue(
            MockResponse.Builder()
                .code(code)
                .body(if (code == 200) HorusTrust.b64u(signature) + "\n" else "")
                .build(),
        )
    }

    private fun enqueueInstall(f: Fixture) {
        server.enqueue(MockResponse.Builder().body(f.manifest.decodeToString()).build())
        server.enqueue(MockResponse.Builder().body(Buffer().write(f.bundle)).build())
    }

    private fun paths(): List<String> =
        (1..server.requestCount).map { server.takeRequest().target }

    @Test fun installsWhenBeaconFreshRangeAllowsAndIndexIsSigned() {
        val f = fixture()
        enqueueBeacon(chart())
        enqueueIndex(f)
        enqueueInstall(f)

        val sha12 = store.apply(f.entry)
        val bSha = HorusTrust.sha256Hex(f.bundle)

        assertEquals(12, sha12.length)
        assertEquals(listOf(InstalledSkill("test-skill", "1", bSha)), store.installed())
        val installedBundle = store.bundleFile("test-skill")
        assertTrue(installedBundle.isFile)
        assertEquals("$bSha.zip", installedBundle.name)
        assertEquals(7, server.requestCount)
        val p = paths()
        assertTrue(p.any { it.startsWith("/v1/manifests/") })
        assertTrue(p.any { it.startsWith("/v1/artifacts/") })
    }

    @Test fun refusesAnExpiredGateWithADistinctReason() {
        enqueueBeacon(chart(exp = 900))
        val f = fixture()

        val e = assertThrows(SkillInstallRefused::class.java) { store.apply(f.entry) }

        assertEquals(SkillRefusal.GATE_EXPIRED, e.reason)
        assertTrue(e.message!!.contains("expired"))
        assertTrue(store.installed().isEmpty())
        assertEquals(3, server.requestCount)
        assertTrue(paths().none { it.startsWith("/v1/") || it == "/skills.json" })
    }

    @Test fun refusesDangerLightWithADistinctReason() {
        enqueueBeacon(chart(light = "FR"))
        val f = fixture()

        val e = assertThrows(SkillInstallRefused::class.java) { store.apply(f.entry) }

        assertEquals(SkillRefusal.DANGER_LIGHT, e.reason)
        assertTrue(e.message!!.contains("FR"))
        assertTrue(store.installed().isEmpty())
        assertTrue(paths().none { it.startsWith("/v1/") || it == "/skills.json" })
    }

    @Test fun refusesRangeThatDoesNotPermitInstallWithADistinctReason() {
        enqueueBeacon(chart(range = "read"))
        val f = fixture()

        val e = assertThrows(SkillInstallRefused::class.java) { store.apply(f.entry) }

        assertEquals(SkillRefusal.RANGE_NOT_PERMITTED, e.reason)
        assertTrue(e.message!!.contains("'read'"))
        assertTrue(store.installed().isEmpty())
        assertTrue(paths().none { it.startsWith("/v1/") || it == "/skills.json" })
    }

    @Test fun rejectsAnUnsignedIndexBeforePlanReadsIt() {
        val f = fixture()
        enqueueIndex(f, code = 404)

        val e = assertThrows(SkillIndexRejected::class.java) { store.plan() }

        assertTrue(e.message!!.contains("missing"))
        assertEquals(listOf("/skills.json", "/skills.json.sig"), paths())
    }

    @Test fun rejectsATamperedIndexBeforePlanReadsIt() {
        val f = fixture()
        val signature = signer.sign(f.index)
        server.enqueue(MockResponse.Builder().body(f.index.decodeToString() + " ").build())
        server.enqueue(MockResponse.Builder().body(HorusTrust.b64u(signature) + "\n").build())

        val e = assertThrows(SkillIndexRejected::class.java) { store.plan() }

        assertTrue(e.message!!.contains("does not verify"))
    }

    @Test fun rejectsAnIndexSignedByTheWrongKey() {
        val f = fixture()
        enqueueIndex(f, signature = TestSigner().sign(f.index))

        assertThrows(SkillIndexRejected::class.java) { store.plan() }
    }

    @Test fun refusesAnUnsignedIndexBeforeAnyManifestFetch() {
        val f = fixture()
        enqueueBeacon(chart())
        enqueueIndex(f, code = 404)

        val e = assertThrows(SkillInstallRefused::class.java) { store.apply(f.entry) }

        assertEquals(SkillRefusal.INDEX_SIGNATURE, e.reason)
        assertTrue(e.message!!.contains("signature"))
        assertEquals(5, server.requestCount)
        assertTrue(paths().none { it.startsWith("/v1/") })
    }

    @Test fun refusesAnEntryThatIsNotInTheSignedIndex() {
        val f = fixture()
        enqueueBeacon(chart())
        enqueueIndex(f)
        val other = SkillEntry("other-skill", "1", f.entry.manifestUrl, f.entry.bundleUrl)

        val e = assertThrows(SkillInstallRefused::class.java) { store.apply(other) }

        assertEquals(SkillRefusal.NOT_IN_SIGNED_INDEX, e.reason)
        assertTrue(store.installed().isEmpty())
        assertTrue(paths().none { it.startsWith("/v1/") })
    }

    @Test fun plansOnlyFromASignedIndex() {
        val f = fixture()
        enqueueIndex(f)

        val plan = store.plan()

        assertEquals(1, plan.size)
        assertEquals(SkillAction.INSTALL, plan[0].action)
    }
}

private fun zip(vararg entries: Pair<String, ByteArray>): ByteArray {
    val out = ByteArrayOutputStream()
    ZipOutputStream(out).use { z ->
        for ((name, data) in entries) {
            z.putNextEntry(ZipEntry(name))
            z.write(data)
            z.closeEntry()
        }
    }
    return out.toByteArray()
}

private class TestSigner {
    private val kp = KeyPairGenerator.getInstance("Ed25519").generateKeyPair()
    val publicKeyB64u: String = HorusTrust.b64u(kp.public.encoded.takeLast(32).toByteArray())

    fun sign(message: ByteArray): ByteArray =
        Signature.getInstance("Ed25519").run {
            initSign(kp.private)
            update(message)
            sign()
        }
}

private object TestVerifier : Ed25519Verifier {
    private val X509_PREFIX = byteArrayOf(0x30, 0x2a, 0x30, 0x05, 0x06, 0x03, 0x2b, 0x65, 0x70, 0x03, 0x21, 0x00)

    override fun verify(publicKey: ByteArray, signature: ByteArray, message: ByteArray): Boolean =
        runCatching {
            val key = KeyFactory.getInstance("Ed25519")
                .generatePublic(X509EncodedKeySpec(X509_PREFIX + publicKey))
            Signature.getInstance("Ed25519").run {
                initVerify(key)
                update(message)
                verify(signature)
            }
        }.getOrDefault(false)
}
