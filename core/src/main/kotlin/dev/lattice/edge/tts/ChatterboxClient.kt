package dev.lattice.edge.tts

import dev.lattice.edge.net.CfAccess
import dev.lattice.edge.router.NetworkMonitor
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import java.io.IOException
import java.io.InterruptedIOException
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong

/**
 * Everything needed to reach a self-hosted Chatterbox TTS server (OpenAI-style
 * `POST /v1/audio/speech`) through Cloudflare Access. Never log instances.
 */
class ChatterboxConfig(
    val baseUrl: String,
    val speechPath: String = DEFAULT_SPEECH_PATH,
    val healthPath: String = DEFAULT_HEALTH_PATH,
    /** Tried in order; a 404/405 moves on to the next (devnen first, then travisvn). */
    val voicesPaths: List<String> = DEFAULT_VOICES_PATHS,
    /** Shared with Open WebUI (decision D2). Headers are sent only when both are set. */
    val cfClientId: String = "",
    val cfClientSecret: String = "",
    /** `CHATTERBOX_API_KEY`; `Authorization: Bearer` is sent only when set. */
    val apiKey: String = "",
    /** When true no request is built at all (fail closed). */
    val privateMode: Boolean = false,
    /** OpenAI `model` field; omitted when null (decision D1 keeps the body to input + voice). */
    val model: String? = null,
) {
    /**
     * A valid https URL only: the service token and key must never go out in clear text, and a
     * malformed URL (stray space, bad port) would make OkHttp throw when the request is built.
     */
    val configured: Boolean
        get() = baseUrl.toHttpUrlOrNull()?.isHttps == true

    /** Redacted on purpose so secrets never reach logs or crash reports. */
    override fun toString(): String =
        "ChatterboxConfig(baseUrl=$baseUrl, speechPath=$speechPath, healthPath=$healthPath, " +
            "privateMode=$privateMode, secrets=<redacted>)"

    companion object {
        const val DEFAULT_BASE_URL = "https://voice.pathofphi.com"
        const val DEFAULT_SPEECH_PATH = "/v1/audio/speech"
        const val DEFAULT_HEALTH_PATH = "/health"
        val DEFAULT_VOICES_PATHS = listOf("/v1/audio/voices", "/v1/voices")
    }
}

/** Result of [ChatterboxClient.synthesize]. */
sealed interface SynthesisResult

/** Result of [ChatterboxClient.voices]. */
sealed interface VoicesResult

/** Result of [ChatterboxClient.health]. */
sealed interface HealthResult

/** Decoded speech. [pcm] is 16-bit little-endian PCM. */
class ChatterboxAudio(val audio: PcmAudio) : SynthesisResult {
    val pcm: ByteArray get() = audio.pcm
    val sampleRate: Int get() = audio.sampleRate
    val channels: Int get() = audio.channels
    override fun toString(): String = "ChatterboxAudio($audio)"
}

data class ChatterboxVoices(val names: List<String>) : VoicesResult

data object ChatterboxOnline : HealthResult

/** Every way a Chatterbox call can fail; shared by all three results so callers map them once. */
sealed interface ChatterboxFailure : SynthesisResult, VoicesResult, HealthResult {
    /** Private mode is on: nothing was sent. */
    data object BlockedPrivate : ChatterboxFailure
    /** No valid https base URL, or a saved token or key that cannot be sent as a header. */
    data object NotConfigured : ChatterboxFailure
    /** No network, the host is unreachable, or Cloudflare reports the origin down (502-504, 520-530). */
    data object Offline : ChatterboxFailure
    /** Cloudflare Access did not accept the service token (302 or an HTML page). */
    data object AccessRejected : ChatterboxFailure
    /** 401 or 403 from the server: API key (or token) rejected. */
    data class Unauthorized(val code: Int) : ChatterboxFailure
    data class HttpError(val code: Int) : ChatterboxFailure
    data object Timeout : ChatterboxFailure
    /** 2xx, but the body was not 16-bit PCM WAV. */
    data class BadAudio(val reason: String) : ChatterboxFailure
    /** 2xx, but the voices list had a shape this client does not know. */
    data class BadResponse(val reason: String) : ChatterboxFailure
}

/**
 * OkHttp client for a self-hosted Chatterbox server behind Cloudflare Access (#114).
 * Mirrors OwuiEngine: Access headers via [CfAccess], no redirects, cached health with a TTL,
 * and the HTTP call is cancelled as soon as the calling coroutine is.
 *
 * Fail-closed order for every call: private mode, then configuration, then [network]; only
 * then is a request built. Neither the text nor any secret is ever logged or put in a result.
 */
class ChatterboxClient(
    private val configProvider: suspend () -> ChatterboxConfig?,
    private val network: NetworkMonitor = NetworkMonitor { true },
    private val client: OkHttpClient = defaultClient(),
    private val healthTtlMs: Long = 30_000,
    /**
     * Whole-call limit for the health probe, below the 8 s no-audio fallback, so a hung server's
     * probe ends as [ChatterboxFailure.Timeout] and is cached like any other result.
     */
    private val healthTimeoutMs: Long = HEALTH_TIMEOUT_MS,
    /** Milliseconds on a monotonic clock, like ChatterboxSpeech; a negative age counts as expired. */
    private val clock: () -> Long = { System.nanoTime() / 1_000_000 },
    /** Largest speech body read into memory; a bigger one is [ChatterboxFailure.BadAudio]. */
    private val maxAudioBytes: Long = MAX_AUDIO_BYTES,
    /** Largest voices body read into memory; a bigger one is [ChatterboxFailure.BadResponse]. */
    private val maxJsonBytes: Long = MAX_JSON_BYTES,
) {
    private val json = Json { ignoreUnknownKeys = true }

    private val healthClient: OkHttpClient by lazy {
        client.newBuilder().callTimeout(healthTimeoutMs, TimeUnit.MILLISECONDS).build()
    }

    private val healthLock = Any()
    /** Bumped by [invalidateHealth]; a probe started before the bump does not store its result. */
    private val healthGeneration = AtomicLong()
    @Volatile private var healthAt: Long = 0
    @Volatile private var healthCached: HealthResult = ChatterboxFailure.Offline

    /** Speaks [text] with [voiceName] (blank: the server's default voice). */
    suspend fun synthesize(text: String, voiceName: String): SynthesisResult {
        val cfg = when (val g = gate()) {
            is Gate.Fail -> return g.failure
            is Gate.Ok -> g.cfg
        }
        val body = buildJsonObject {
            cfg.model?.takeIf { it.isNotBlank() }?.let { put("model", it) }
            put("input", text)
            if (voiceName.isNotBlank()) put("voice", voiceName)
            put("response_format", "wav")
        }.toString()
        val req = request(cfg, cfg.speechPath)
            .header("Accept", "audio/wav")
            .post(body.toRequestBody(JSON_TYPE))
        return execute<SynthesisResult>(req) { r ->
            val bytes = readCapped(r, maxAudioBytes)
                ?: return@execute ChatterboxFailure.BadAudio("too large")
            try {
                val audio = Wav.parse(bytes)
                if (audio.pcm.isEmpty()) ChatterboxFailure.BadAudio("empty audio") else ChatterboxAudio(audio)
            } catch (e: WavFormatException) {
                ChatterboxFailure.BadAudio(e.message ?: "not WAV")
            }
        }
    }

    /** Voice names from the server's voices endpoint; the UI falls back to free text on failure. */
    suspend fun voices(): VoicesResult {
        val cfg = when (val g = gate()) {
            is Gate.Fail -> return g.failure
            is Gate.Ok -> g.cfg
        }
        var last: VoicesResult = ChatterboxFailure.HttpError(404)
        for (path in cfg.voicesPaths) {
            last = execute<VoicesResult>(request(cfg, path).header("Accept", "application/json").get()) { r ->
                val bytes = readCapped(r, maxJsonBytes)
                    ?: return@execute ChatterboxFailure.BadResponse("voices: too large")
                parseVoices(bytes.toString(Charsets.UTF_8))
            }
            val f = last
            if (f is ChatterboxFailure.HttpError && (f.code == 404 || f.code == 405)) continue
            return last
        }
        return last
    }

    /** Health probe (`GET healthPath`), cached for [healthTtlMs] like OwuiEngine.available(). */
    suspend fun health(): HealthResult {
        val cfg = when (val g = gate()) {
            is Gate.Fail -> return g.failure
            is Gate.Ok -> g.cfg
        }
        val now = clock()
        if (healthAt != 0L && now - healthAt in 0 until healthTtlMs) return healthCached
        val generation = healthGeneration.get()
        val result = execute<HealthResult>(request(cfg, cfg.healthPath).get(), healthClient) { ChatterboxOnline }
        // A probe that hit healthTimeoutMs is a Timeout result and is cached, so the next reply falls
        // back at once. A cancelled probe throws above, so it never poisons the cache. A probe that raced
        // invalidateHealth() (settings changed mid-flight) answers its caller but is not cached.
        synchronized(healthLock) {
            if (healthGeneration.get() == generation) {
                healthCached = result
                healthAt = now
            }
        }
        return result
    }

    /**
     * The cached [health] result while it is fresh, without suspending or sending anything; null when
     * there is none (never probed, expired, or dropped by [invalidateHealth]). It does not apply the
     * private-mode or network gate: callers check those themselves.
     */
    fun cachedHealth(): HealthResult? = synchronized(healthLock) {
        val at = healthAt
        if (at != 0L && clock() - at in 0 until healthTtlMs) healthCached else null
    }

    /** Forget the cached health result (e.g. after settings change), including one still in flight. */
    fun invalidateHealth() {
        synchronized(healthLock) {
            healthGeneration.incrementAndGet()
            healthAt = 0
        }
    }

    private sealed interface Gate {
        class Ok(val cfg: ChatterboxConfig) : Gate
        class Fail(val failure: ChatterboxFailure) : Gate
    }

    /** Checks that must pass before any request is built. Private mode comes first. */
    private suspend fun gate(): Gate {
        val cfg = configProvider() ?: return Gate.Fail(ChatterboxFailure.NotConfigured)
        if (cfg.privateMode) return Gate.Fail(ChatterboxFailure.BlockedPrivate)
        if (!cfg.configured || !headersSendable(cfg)) return Gate.Fail(ChatterboxFailure.NotConfigured)
        if (!network.isOnline()) return Gate.Fail(ChatterboxFailure.Offline)
        return Gate.Ok(cfg)
    }

    /** The name/value pairs [request] sends, built in one place so [headersSendable] checks exactly those. */
    private fun headers(cfg: ChatterboxConfig): List<Pair<String, String>> = buildList {
        if (cfg.cfClientId.isNotBlank() && cfg.cfClientSecret.isNotBlank()) {
            add(CfAccess.HEADER_CF_ID to cfg.cfClientId)
            add(CfAccess.HEADER_CF_SECRET to cfg.cfClientSecret)
        }
        if (cfg.apiKey.isNotBlank()) add("Authorization" to "Bearer ${cfg.apiKey}")
    }

    /**
     * False when a header [request] would add holds a character OkHttp refuses (anything but tab
     * and printable ASCII, e.g. a pasted zero-width space): header() would throw before [execute].
     */
    private fun headersSendable(cfg: ChatterboxConfig): Boolean =
        headers(cfg).all { (_, v) -> v.all { it == '\t' || it in ' '..'~' } }

    private fun request(cfg: ChatterboxConfig, path: String): Request.Builder {
        val p = if (path.startsWith("/")) path else "/$path"
        val b = Request.Builder().url(cfg.baseUrl.trimEnd('/') + p)
        for ((name, value) in headers(cfg)) b.header(name, value)
        return b
    }

    /**
     * Runs the call on IO, maps status codes and I/O failures to [ChatterboxFailure], and calls
     * [onSuccess] for a 2xx non-HTML reply. Coroutine cancellation cancels the HTTP call and is
     * rethrown, never reported as a failure.
     *
     * [R] is always one of [SynthesisResult], [VoicesResult] or [HealthResult], each a supertype
     * of [ChatterboxFailure], so a failure is returned as [R] directly.
     */
    @Suppress("UNCHECKED_CAST")
    private suspend fun <R> execute(
        builder: Request.Builder,
        http: OkHttpClient = client,
        onSuccess: (Response) -> R,
    ): R = withContext(Dispatchers.IO) {
        val call = http.newCall(builder.build())
        // Same watcher as OwuiEngine: a blocked read would otherwise hold a cancel until the
        // read timeout. On normal completion it is cancelled below; cancel() on a finished call
        // does nothing.
        val watcher = CoroutineScope(currentCoroutineContext()).launch(start = CoroutineStart.UNDISPATCHED) {
            try { awaitCancellation() } finally { call.cancel() }
        }
        try {
            call.execute().use { r ->
                val failure = classify(r)
                if (failure != null) failure as R else onSuccess(r)
            }
        } catch (e: IOException) {
            // A call the watcher cancelled fails with an IOException: rethrow it as the
            // cancellation it is.
            currentCoroutineContext().ensureActive()
            (if (e is InterruptedIOException) ChatterboxFailure.Timeout else ChatterboxFailure.Offline) as R
        } finally {
            watcher.cancel()
        }
    }

    /**
     * Status mapping. Order matters: a Cloudflare origin-down page is HTML too, so 5xx is read
     * before the Access check; a 403 HTML page is Access, not the API key. HTML is read as Access
     * only on 2xx/401/403, so an HTML 404/405 stays an [ChatterboxFailure.HttpError] and voices()
     * can still fall back to its next path.
     */
    private fun classify(r: Response): ChatterboxFailure? = when {
        r.isRedirect -> ChatterboxFailure.AccessRejected
        isOriginDown(r.code) -> ChatterboxFailure.Offline
        r.code >= 500 -> ChatterboxFailure.HttpError(r.code)
        // CfAccess now checks the status too; kept here so Chatterbox's ordering stays explicit.
        (r.isSuccessful || r.code == 401 || r.code == 403) && CfAccess.isAccessRejection(r) ->
            ChatterboxFailure.AccessRejected
        r.code == 401 || r.code == 403 -> ChatterboxFailure.Unauthorized(r.code)
        !r.isSuccessful -> ChatterboxFailure.HttpError(r.code)
        else -> null
    }

    /**
     * Accepts `["a","b"]`, `{"voices":[...]}` or `{"data":[...]}`, where each entry is a string
     * or an object with `name`, `voice_id` or `id`.
     */
    private fun parseVoices(body: String): VoicesResult {
        val root = try { json.parseToJsonElement(body) } catch (e: Exception) {
            return ChatterboxFailure.BadResponse("voices: not JSON")
        }
        val arr: JsonArray = when (root) {
            is JsonArray -> root
            is JsonObject -> (root["voices"] ?: root["data"]) as? JsonArray
                ?: return ChatterboxFailure.BadResponse("voices: no list")
            else -> return ChatterboxFailure.BadResponse("voices: no list")
        }
        val names = arr.mapNotNull { voiceName(it) }.filter { it.isNotBlank() }.distinct()
        if (names.isEmpty() && arr.isNotEmpty()) return ChatterboxFailure.BadResponse("voices: no names")
        return ChatterboxVoices(names)
    }

    /**
     * Reads at most [cap] bytes of the body; null when it is bigger. A declared Content-Length over
     * the cap is refused before reading; otherwise at most cap + 1 bytes are buffered.
     */
    private fun readCapped(r: Response, cap: Long): ByteArray? {
        val body = r.body
        if (body.contentLength() > cap) return null
        val source = body.source()
        source.request(cap + 1)
        if (source.buffer.size > cap) return null
        return source.buffer.readByteArray()
    }

    private fun voiceName(el: JsonElement): String? = when (el) {
        is JsonPrimitive -> el.takeIf { it.isString }?.content
        is JsonObject -> listOf("name", "voice_id", "id").firstNotNullOfOrNull { k ->
            (el[k] as? JsonPrimitive)?.takeIf { it.isString }?.content
        }
        else -> null
    }

    companion object {
        private val JSON_TYPE = "application/json".toMediaType()

        const val MAX_AUDIO_BYTES: Long = 32L * 1024 * 1024
        const val MAX_JSON_BYTES: Long = 1L * 1024 * 1024

        /** Health probe limit; must stay below [ChatterboxSynthesizer.NO_AUDIO_TIMEOUT_MS]. */
        const val HEALTH_TIMEOUT_MS: Long = 5_000

        /** 10 s connect, 60 s read, redirects not followed (see [CfAccess.noRedirectClientBuilder]). */
        fun defaultClient(): OkHttpClient = CfAccess.noRedirectClientBuilder(
            connectTimeoutMs = 10_000,
            readTimeoutMs = 60_000,
        ).build()

        /** Status codes Cloudflare uses when the origin behind it is down or unreachable. */
        internal fun isOriginDown(code: Int): Boolean = code in 502..504 || code in 520..530
    }
}
