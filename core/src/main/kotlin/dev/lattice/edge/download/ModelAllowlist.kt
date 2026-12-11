package dev.lattice.edge.download

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/** Model artifact category covered by pinned integrity verification (#128). */
@Serializable
enum class ModelArtifactKind {
    @SerialName("llm")
    LLM,

    @SerialName("gguf")
    GGUF,

    @SerialName("tts")
    TTS,
}

/** Optional model generation defaults reserved for downstream runtime/budget work (#128 / #142 / #143). */
@Serializable
data class ModelDefaultConfig(
    val topK: Int? = null,
    val topP: Double? = null,
    val temperature: Double? = null,
    val maxTokens: Int? = null,
    val accelerators: List<String> = emptyList(),
)

/**
 * Checked-in allowlist entry for a known model bundle (#128).
 *
 * Carries pinned identity (`name`, `url`, `sha256`, `size`, `kind`) plus optional capability,
 * memory, and default-config metadata reserved from the Box/Gallery allowlist review.
 */
@Serializable
data class ModelAllowlistEntry(
    val name: String,
    val url: String,
    val sha256: String,
    val size: Long,
    val kind: ModelArtifactKind,
    val minDeviceMemoryInGb: Int? = null,
    val estimatedPeakMemoryInBytes: Long? = null,
    val llmSupportImage: Boolean? = null,
    val llmSupportAudio: Boolean? = null,
    val llmSupportThinking: Boolean? = null,
    val commitHash: String? = null,
    val defaultConfig: ModelDefaultConfig? = null,
)

/** Versioned allowlist document (e.g. `model_allowlists/1_0_12.json`, #128). */
@Serializable
data class ModelAllowlist(
    val schemaVersion: Int = 1,
    val appVersion: String = "",
    val models: List<ModelAllowlistEntry> = emptyList(),
) {
    fun findByUrl(url: String): ModelAllowlistEntry? =
        models.firstOrNull { it.url.equals(url, ignoreCase = false) }

    fun findByName(name: String): ModelAllowlistEntry? =
        models.firstOrNull { it.name.equals(name, ignoreCase = false) }

    fun findBySha256(sha256: String): ModelAllowlistEntry? {
        val norm = ModelArtifactVerifier.normalizeSha256(sha256) ?: return null
        return models.firstOrNull { ModelArtifactVerifier.normalizeSha256(it.sha256) == norm }
    }

    companion object {
        private val JSON_CODEC = Json {
            ignoreUnknownKeys = true
            isLenient = false
        }

        fun parse(jsonText: String): ModelAllowlist =
            JSON_CODEC.decodeFromString(serializer(), jsonText)

        fun encode(allowlist: ModelAllowlist): String =
            JSON_CODEC.encodeToString(serializer(), allowlist)
    }
}

/** Location of the checked-in allowlist asset read by the worker and importer. */
object ModelAllowlistAsset {
    const val PATH = "model_allowlists/1_0_3.json"
}
