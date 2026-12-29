package dev.lattice.edge.harness

import dev.lattice.edge.decision.DecisionModels
import dev.lattice.edge.engine.EngineCoordinator
import dev.lattice.edge.memory.MemoryProvenance
import dev.lattice.edge.memory.MemoryRecord
import dev.lattice.edge.memory.MemoryResult
import dev.lattice.edge.memory.MemorySourceType
import dev.lattice.edge.memory.MemoryValidationGate
import dev.lattice.edge.memory.MemoryVerificationReceipt
import dev.lattice.edge.memory.MemoryVerificationStatus
import dev.lattice.edge.power.ThermalPolicy
import kotlinx.serialization.json.JsonPrimitive
import java.io.File

enum class SelfCheckStatus {
    PASS,
    FAIL,
    REFUSED,
    SYNTHETIC_FALLBACK,
}

data class SelfCheckResult(
    val id: String,
    val title: String,
    val status: SelfCheckStatus,
    val modeLabel: String,
    val detail: String,
)

/**
 * In-app diagnostic checks wired into the Runner Self-Test tab (reachable without ADB).
 * Never masquerades a missing model or synthetic seam check as live device proof.
 */
object RunnerSelfChecks {
    fun checkEmbedderPresence(modelsDir: File): SelfCheckResult {
        val local = DecisionModels.installed(modelsDir)
        return if (local == null) {
            SelfCheckResult(
                id = "embedder_presence",
                title = "Embedder presence",
                status = SelfCheckStatus.REFUSED,
                modeLabel = "LOCAL FILE CHECK",
                detail = "embeddinggemma-2-740m.litertlm absent; honest refusal (nothing sent, no fake vector).",
            )
        } else {
            SelfCheckResult(
                id = "embedder_presence",
                title = "Embedder presence",
                status = SelfCheckStatus.REFUSED,
                modeLabel = "BLOCKED_ON_DEP_APPROVAL",
                detail = "File present (${local.name}), but pinned deps expose no raw FloatArray vector API.",
            )
        }
    }

    fun checkSecretaryPipeline(
        secretaryModeLabel: String,
        hasLiveModel: Boolean,
    ): SelfCheckResult = if (hasLiveModel) {
        SelfCheckResult(
            id = "secretary_pipeline",
            title = "Secretary pipeline",
            status = SelfCheckStatus.PASS,
            modeLabel = "LIVE MODEL",
            detail = "Mode=$secretaryModeLabel; live engine available.",
        )
    } else {
        SelfCheckResult(
            id = "secretary_pipeline",
            title = "Secretary pipeline",
            status = SelfCheckStatus.SYNTHETIC_FALLBACK,
            modeLabel = "SYNTHETIC SEAM",
            detail = "Mode=$secretaryModeLabel; no live model loaded — synthetic seam check only, not live proof.",
        )
    }

    fun checkPlaceholderStrip(): SelfCheckResult {
        val dirty = noteRecord("Follow up with [insert name] tomorrow.")
        val clean = noteRecord("Met with Maya at 3pm about the Pixel test build.")
        val dirtyRefused = MemoryValidationGate.validateZeroPlaceholderG2(dirty) !is MemoryResult.Success
        val cleanAccepted = MemoryValidationGate.validateZeroPlaceholderG2(clean) is MemoryResult.Success
        return if (dirtyRefused && cleanAccepted) {
            SelfCheckResult(
                id = "placeholder_strip",
                title = "Placeholder strip (G2 / ZP-06)",
                status = SelfCheckStatus.PASS,
                modeLabel = "REAL GATE CHECK",
                detail = "Bracketed template sample refused; clean sample accepted.",
            )
        } else {
            SelfCheckResult(
                id = "placeholder_strip",
                title = "Placeholder strip (G2 / ZP-06)",
                status = SelfCheckStatus.FAIL,
                modeLabel = "REAL GATE CHECK",
                detail = "dirtyRefused=$dirtyRefused cleanAccepted=$cleanAccepted",
            )
        }
    }

    fun checkIdleThermal(
        thermalPolicy: ThermalPolicy,
        powerSaveMode: Boolean,
        wakeLockHeld: Boolean,
        idleUnloadMs: Long = EngineCoordinator.IDLE_UNLOAD_MS,
    ): SelfCheckResult {
        val ok = !wakeLockHeld && idleUnloadMs == 10 * 60_000L
        return SelfCheckResult(
            id = "idle_thermal",
            title = "Idle thermal safety",
            status = if (ok) SelfCheckStatus.PASS else SelfCheckStatus.FAIL,
            modeLabel = "LIVE POLICY READ",
            detail = "tier=${thermalPolicy.tier.name} throttle=${thermalPolicy.throttleHeavyModels} " +
                "powerSave=$powerSaveMode wakeLockHeld=$wakeLockHeld idleUnloadMs=$idleUnloadMs",
        )
    }

    fun runAll(
        modelsDir: File,
        secretaryModeLabel: String,
        hasLiveModel: Boolean,
        thermalPolicy: ThermalPolicy,
        powerSaveMode: Boolean,
        wakeLockHeld: Boolean = false,
    ): List<SelfCheckResult> = listOf(
        checkEmbedderPresence(modelsDir),
        checkSecretaryPipeline(secretaryModeLabel, hasLiveModel),
        checkPlaceholderStrip(),
        checkIdleThermal(thermalPolicy, powerSaveMode, wakeLockHeld),
    )

    private fun noteRecord(noteText: String): MemoryRecord = MemoryRecord(
        recordId = "mem_selftest_001",
        namespace = "notes.personal",
        key = "selftest_note",
        value = JsonPrimitive(noteText),
        provenance = MemoryProvenance(
            sourceType = MemorySourceType.EXPLICIT_USER_INPUT,
            sourceRef = "user_input",
            actorRole = "user",
            stateHash = "a".repeat(64),
        ),
        verification = MemoryVerificationReceipt(
            status = MemoryVerificationStatus.UNVERIFIED,
            artifactRef = "selftest_draft",
            sha256 = "b".repeat(64),
            verifiedAt = "2026-12-28T20:00:00Z",
        ),
        createdAt = "2026-12-28T20:00:00Z",
        updatedAt = "2026-12-28T20:00:00Z",
    )
}
