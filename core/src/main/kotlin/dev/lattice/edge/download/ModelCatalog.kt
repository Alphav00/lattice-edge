package dev.lattice.edge.download

import dev.lattice.edge.engine.LiteRtModels
import java.util.Locale

/**
 * The short list of ready-made chat models the Settings picker offers . Each one is a
 * LiteRT-LM file that Google's LiteRT community publishes on Hugging Face (Apache-2.0, not gated),
 * pinned to one commit so the URL, size and SHA-256 never drift.
 *
 * The idea and the metadata fields (min RAM, image / audio / thinking support) follow Google AI Edge
 * Gallery's model allowlist (github.com/google-ai-edge/gallery, Apache-2.0). Downloads are checked by
 * the existing allowlist (#128): [ModelCatalogTest] keeps `1_0_3.json` and this list identical.
 */
data class CatalogModel(
    val id: String,
    val title: String,
    val blurb: String,
    val repo: String,
    val file: String,
    val commit: String,
    val sizeBytes: Long,
    val sha256: String,
    val minRamGb: Int,
    val vision: Boolean,
    val audio: Boolean,
    val thinking: Boolean,
) {
    /** Direct, commit-pinned download link on Hugging Face. */
    val url: String get() = "https://huggingface.co/$repo/resolve/$commit/$file"

    /** Phone tools (decide, screen) only run on Gemma-named files (LiteRtModels.supportsTools). */
    val tools: Boolean get() = LiteRtModels.supportsTools(file)

    /** The allowlist row that pins this download. */
    fun toAllowlistEntry() = ModelAllowlistEntry(
        name = file,
        url = url,
        sha256 = sha256,
        size = sizeBytes,
        kind = ModelArtifactKind.LLM,
        minDeviceMemoryInGb = minRamGb,
        llmSupportImage = vision,
        llmSupportAudio = audio,
        llmSupportThinking = thinking,
        commitHash = commit,
    )
}

object ModelCatalog {
    val models: List<CatalogModel> = listOf(
        CatalogModel(
            id = "gemma-4-e2b",
            title = "Gemma 4 E2B",
            blurb = "The app's default. Small, reads images, thinks, uses phone tools.",
            repo = "litert-community/gemma-4-E2B-it-litert-lm",
            file = "gemma-4-E2B-it.litertlm",
            commit = "0cf3bf1bda4b23e529296ca85ea8ba97807e027c",
            sizeBytes = 2_588_147_712L,
            sha256 = "181938105e0eefd105961417e8da75903eacda102c4fce9ce90f50b97139a63c",
            minRamGb = 8, vision = true, audio = true, thinking = true,
        ),
        CatalogModel(
            id = "gemma-4-e4b",
            title = "Gemma 4 E4B",
            blurb = "Bigger Gemma: better answers, slower, needs a 12 GB phone.",
            repo = "litert-community/gemma-4-E4B-it-litert-lm",
            file = "gemma-4-E4B-it.litertlm",
            commit = "f254b5ba6e36f7d89cc7892e268e9877bc20f0a0",
            sizeBytes = 3_659_530_240L,
            sha256 = "0b2a8980ce155fd97673d8e820b4d29d9c7d99b8fa6806f425d969b145bd52e0",
            minRamGb = 12, vision = true, audio = true, thinking = true,
        ),
        CatalogModel(
            id = "qwen3-5-4b",
            title = "Qwen 3.5 4B",
            blurb = "A different family to compare. Text only, thinks, no phone tools.",
            repo = "litert-community/Qwen3.5-4B",
            file = "Qwen3.5-4B_mixed_int4_gpu_composite_v0200.litertlm",
            commit = "fbb2224ddec0ae5e4c834547c2e2fc326736477a",
            sizeBytes = 2_698_231_808L,
            sha256 = "50bdbc9196d24b427e8b36175bec357dcb5200986f331f5ecd77ded009c187ef",
            minRamGb = 8, vision = false, audio = false, thinking = true,
        ),
    )

    /** Free space kept back beyond the file itself: the download is written as .part, then renamed. */
    const val SPACE_MARGIN = 0.10

    /** Where a catalog model stands on this phone, given the file names in models/ and the active one. */
    enum class Stage { NOT_INSTALLED, INSTALLED, ACTIVE }

    fun stage(model: CatalogModel, installedNames: List<String>, activeName: String?): Stage = when {
        installedNames.none { it.equals(model.file, ignoreCase = true) } -> Stage.NOT_INSTALLED
        activeName.equals(model.file, ignoreCase = true) -> Stage.ACTIVE
        else -> Stage.INSTALLED
    }

    /** Null when [freeBytes] is enough to download [model]; otherwise a warning line (a resumed .part needs less, so it never blocks). */
    fun spaceProblem(model: CatalogModel, freeBytes: Long?): String? {
        if (freeBytes == null) return null
        val need = (model.sizeBytes * (1 + SPACE_MARGIN)).toLong()
        if (freeBytes >= need) return null
        return "Needs ${gb(need)} GB free, ${gb(freeBytes)} GB left."
    }

    /** "3.7 GB" style size for a row. */
    fun sizeLabel(model: CatalogModel): String = gb(model.sizeBytes) + " GB"

    private fun gb(bytes: Long): String = String.format(Locale.US, "%.1f", bytes / 1_000_000_000.0)
}
