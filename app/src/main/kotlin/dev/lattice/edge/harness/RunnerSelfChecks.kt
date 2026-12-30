package dev.lattice.edge.harness

import dev.lattice.edge.agent.Bm25Index
import dev.lattice.edge.agent.Chunk
import dev.lattice.edge.agent.Hit
import dev.lattice.edge.context.SecretaryDeliveryMode
import dev.lattice.edge.decision.DecisionModels
import dev.lattice.edge.engine.EngineCoordinator
import dev.lattice.edge.memory.MemoryProvenance
import dev.lattice.edge.memory.MemoryRecord
import dev.lattice.edge.memory.MemoryResult
import dev.lattice.edge.memory.MemorySourceType
import dev.lattice.edge.memory.MemoryValidationGate
import dev.lattice.edge.memory.MemoryVerificationReceipt
import dev.lattice.edge.memory.MemoryVerificationStatus
import dev.lattice.edge.notify.SecretaryLoop
import dev.lattice.edge.power.ThermalPolicy
import dev.lattice.edge.power.ThermalTier
import kotlinx.serialization.json.JsonPrimitive
import java.io.File
import java.time.Instant
import java.util.Locale

enum class SelfCheckStatus {
    PASS,
    FAIL,
    REFUSED,
    UNTESTED,
    SYNTHETIC_FALLBACK,
}

data class SelfCheckSpec(
    val id: String,
    val title: String,
    val failureCondition: String,
)

data class SelfCheckDeviceSnapshot(
    val headSha: String = RunnerSelfChecks.HEAD_SHA_NOT_AVAILABLE,
    val timestamp: String = Instant.now().toString(),
    val batteryLevelPct: Int? = null,
    val isCharging: Boolean? = null,
    val thermalStatus: String = "UNKNOWN",
    val powerSaveMode: Boolean? = null,
)

data class CoverageRegistryEntry(
    val behavior: String,
    val jvmTest: String,
    val inAppTest: String,
    val failureCondition: String,
    val status: String,
)

data class SelfCheckResult(
    val id: String,
    val title: String,
    val status: SelfCheckStatus,
    val modeLabel: String,
    val detail: String,
    val failureCondition: String = "",
    val timestamp: String = Instant.now().toString(),
    val headSha: String = RunnerSelfChecks.HEAD_SHA_NOT_AVAILABLE,
    val batteryLevelPct: Int? = null,
    val isCharging: Boolean? = null,
    val thermalStatus: String = "UNKNOWN",
    val powerSaveMode: Boolean? = null,
) {
    fun toReceiptText(): String = buildString {
        appendLine("id=$id")
        appendLine("title=$title")
        appendLine("status=${status.name}")
        appendLine("mode=$modeLabel")
        appendLine("timestamp=$timestamp")
        appendLine("head_sha=$headSha")
        appendLine("battery=${batteryLevelPct?.let { "$it%" } ?: "unknown"}")
        appendLine("charging=${isCharging?.toString() ?: "unknown"}")
        appendLine("thermal=$thermalStatus")
        appendLine("battery_saver=${powerSaveMode?.toString() ?: "unknown"}")
        appendLine("failure_condition=$failureCondition")
        append("detail=$detail")
    }
}

/**
 * In-app diagnostic checks wired into the Runner Self-Test tab (reachable without ADB).
 * Never masquerades a missing model or synthetic seam check as live device proof.
 */
object RunnerSelfChecks {
    const val HEAD_SHA_NOT_AVAILABLE = "NOT_AVAILABLE"
    const val WAKE_LOCK_UNOBSERVED = "UNOBSERVED"

    val EMBEDDER_SPEC = SelfCheckSpec(
        id = "embedder_presence",
        title = "1. Embedder presence + BM25 lexical retrieval",
        failureCondition = "FAIL if BM25 lexical retrieval throws, returns 0 hits, misses thermal_gate.txt, or scores <= 0. Missing embedding bundle remains explicitly labeled BM25 fallback (never fake neural vectors).",
    )

    val SECRETARY_SPEC = SelfCheckSpec(
        id = "secretary_pipeline",
        title = "2. Secretary pipeline",
        failureCondition = "FAIL/UNTESTED unless mode is REQUIRE_USER_TAP with a live model, real incoming notification, and visible draft verified on device. Synthetic seams never count as PASS.",
    )

    val PLACEHOLDER_SPEC = SelfCheckSpec(
        id = "placeholder_strip",
        title = "3. Placeholder strip (G2 / ZP-06)",
        failureCondition = "FAIL if a bracketed template placeholder sample passes MemoryValidationGate.validateZeroPlaceholderG2, or if a clean note sample is rejected.",
    )

    val THERMAL_SPEC = SelfCheckSpec(
        id = "idle_thermal",
        title = "4. Idle thermal & Battery Saver gate",
        failureCondition = "FAIL if SecretaryLoop.evaluateBackgroundInferenceGate blocks cool+normal+idle, allows hot (SEVERE), allows Battery Saver, allows overlapping in-flight drafts, or if wake lock is held (true) or idleUnloadMs != 600000. Null wake-lock state reports UNOBSERVED (never claimed as false).",
    )

    val specs: List<SelfCheckSpec> = listOf(
        EMBEDDER_SPEC,
        SECRETARY_SPEC,
        PLACEHOLDER_SPEC,
        THERMAL_SPEC,
    )

    val coverageRegistry: List<CoverageRegistryEntry> = listOf(
        CoverageRegistryEntry(
            behavior = "Embedder presence + BM25 lexical retrieval",
            jvmTest = "EmbedderPresenceRegressionTest, RetrievalTest, RunnerSelfChecksTest, SelfTestScreenTest",
            inAppTest = "Tests -> 1. Embedder presence + BM25 lexical retrieval (component check)",
            failureCondition = EMBEDDER_SPEC.failureCondition,
            status = "BM25_VERIFIED / PIXEL_EMBEDDER_UNTESTED",
        ),
        CoverageRegistryEntry(
            behavior = "Secretary pipeline (REQUIRE_USER_TAP live notification)",
            jvmTest = "SecretaryPipelineRegressionTest, RunnerSelfChecksTest, SelfTestScreenTest",
            inAppTest = "Tests -> 2. Secretary pipeline (fail-closed UNTESTED; requires live model + notification)",
            failureCondition = SECRETARY_SPEC.failureCondition,
            status = "UNTESTED (requires live notification + visible draft)",
        ),
        CoverageRegistryEntry(
            behavior = "Placeholder strip (G2 / ZP-06)",
            jvmTest = "PlaceholderStripRegressionTest, RunnerSelfChecksTest, SelfTestScreenTest",
            inAppTest = "Tests -> 3. Placeholder strip (component gate check; saved-note UI flow UNTESTED)",
            failureCondition = PLACEHOLDER_SPEC.failureCondition,
            status = "REAL_GATE_ACTIVE / COMPONENT_ONLY / SAVED_NOTE_UI_UNTESTED",
        ),
        CoverageRegistryEntry(
            behavior = "Idle thermal, Battery Saver, wake-lock & concurrency gate",
            jvmTest = "ThermalSafetyRegressionTest, RunnerSelfChecksTest, SelfTestScreenTest",
            inAppTest = "Tests -> 4. Idle thermal & Battery Saver gate (reads AutonomousBenchmarkService.wakeLockHeld)",
            failureCondition = THERMAL_SPEC.failureCondition,
            status = "REAL_GATE_ACTIVE / WAKELOCK_TRACKED_NULL_UNTIL_SERVICE / PIXEL_THERMAL_UNTESTED",
        ),
        CoverageRegistryEntry(
            behavior = "Model step partial-output preservation + stage-named timeout",
            jvmTest = "AgentLoopTimeoutTest",
            inAppTest = "N/A (requires timed model stall seam)",
            failureCondition = "FAIL if AgentEvent.Failed clears partial reply, omits stalled stage name, or omits token estimate.",
            status = "JVM_ONLY / IN_APP_UNTESTED",
        ),
        CoverageRegistryEntry(
            behavior = "Notification listener registration lifecycle",
            jvmTest = "ListenerRegistrationRegressionTest",
            inAppTest = "N/A (OS permission flow)",
            failureCondition = "FAIL if manifest lacks ChatNotificationListener or POST_NOTIFICATIONS.",
            status = "JVM_ONLY / PIXEL_OS_UNTESTED",
        ),
        CoverageRegistryEntry(
            behavior = "Skin / orange-pill restyle",
            jvmTest = "Held",
            inAppTest = "Held",
            failureCondition = "Out of scope until audit items pass CI.",
            status = "HELD",
        ),
    )

    fun formatCoverageRegistry(): String = buildString {
        appendLine("PR #512 Test Coverage Registry")
        coverageRegistry.forEachIndexed { index, entry ->
            appendLine("${index + 1}. ${entry.behavior}")
            appendLine("   status: ${entry.status}")
            appendLine("   jvm: ${entry.jvmTest}")
            appendLine("   in_app: ${entry.inAppTest}")
            appendLine("   fail_if: ${entry.failureCondition}")
        }
    }.trimEnd()

    fun formatAllReceipts(
        results: Map<String, SelfCheckResult>,
        snapshot: SelfCheckDeviceSnapshot,
    ): String = buildString {
        appendLine("PR #512 Self-Test Receipt Bundle")
        appendLine("timestamp=${snapshot.timestamp}")
        appendLine("head_sha=${snapshot.headSha}")
        appendLine("battery=${snapshot.batteryLevelPct?.let { "$it%" } ?: "unknown"}")
        appendLine("charging=${snapshot.isCharging?.toString() ?: "unknown"}")
        appendLine("thermal=${snapshot.thermalStatus}")
        appendLine("battery_saver=${snapshot.powerSaveMode?.toString() ?: "unknown"}")
        appendLine()
        specs.forEach { spec ->
            val res = results[spec.id]
            if (res != null) {
                appendLine(res.toReceiptText())
            } else {
                appendLine("id=${spec.id}")
                appendLine("title=${spec.title}")
                appendLine("status=NOT_RUN")
                appendLine("failure_condition=${spec.failureCondition}")
            }
            appendLine()
        }
        append(formatCoverageRegistry())
    }

    private fun defaultBm25FixtureSearch(query: String): List<Hit> {
        val index = Bm25Index()
        index.add(
            Chunk(
                id = "fixture#0",
                name = "thermal_gate.txt",
                index = 0,
                text = "Pixel thermal gate pauses heavy models and falls back to BM25 lexical retrieval.",
            ),
        )
        index.add(
            Chunk(
                id = "fixture#1",
                name = "groceries.txt",
                index = 0,
                text = "Buy apples oats coffee beans and sparkling water for weekend breakfast.",
            ),
        )
        return index.search(query, k = 1)
    }

    fun checkEmbedderPresence(
        modelsDir: File,
        snapshot: SelfCheckDeviceSnapshot = SelfCheckDeviceSnapshot(),
        bm25Search: (String) -> List<Hit> = ::defaultBm25FixtureSearch,
    ): SelfCheckResult {
        val local = DecisionModels.installed(modelsDir)
        val query = "thermal gate BM25"
        val hits = runCatching { bm25Search(query) }.getOrElse { err ->
            return SelfCheckResult(
                id = EMBEDDER_SPEC.id,
                title = EMBEDDER_SPEC.title,
                status = SelfCheckStatus.FAIL,
                modeLabel = "BM25 RETRIEVAL FAILED",
                detail = "BM25 fixture search threw ${err::class.simpleName}: ${err.message}",
                failureCondition = EMBEDDER_SPEC.failureCondition,
                timestamp = snapshot.timestamp,
                headSha = snapshot.headSha,
                batteryLevelPct = snapshot.batteryLevelPct,
                isCharging = snapshot.isCharging,
                thermalStatus = snapshot.thermalStatus,
                powerSaveMode = snapshot.powerSaveMode,
            )
        }
        val top = hits.firstOrNull()
        val retrievalOk = top != null && top.chunk.name == "thermal_gate.txt" && top.score > 0f
        if (!retrievalOk) {
            return SelfCheckResult(
                id = EMBEDDER_SPEC.id,
                title = EMBEDDER_SPEC.title,
                status = SelfCheckStatus.FAIL,
                modeLabel = "BM25 RETRIEVAL FAILED",
                detail = "query='$query' expected thermal_gate.txt score>0; got hits=${hits.size} top=${top?.chunk?.name} score=${top?.score}",
                failureCondition = EMBEDDER_SPEC.failureCondition,
                timestamp = snapshot.timestamp,
                headSha = snapshot.headSha,
                batteryLevelPct = snapshot.batteryLevelPct,
                isCharging = snapshot.isCharging,
                thermalStatus = snapshot.thermalStatus,
                powerSaveMode = snapshot.powerSaveMode,
            )
        }
        val scoreText = String.format(Locale.US, "%.3f", top!!.score)
        val fileNote = if (local == null) {
            "embeddinggemma-2-740m.litertlm absent"
        } else {
            "file present (${local.name}), no raw FloatArray API in pinned deps"
        }
        val mode = if (local == null) "BM25 FALLBACK (FILE ABSENT)" else "BM25 FALLBACK (LEXICAL HIT)"
        return SelfCheckResult(
            id = EMBEDDER_SPEC.id,
            title = EMBEDDER_SPEC.title,
            status = SelfCheckStatus.SYNTHETIC_FALLBACK,
            modeLabel = mode,
            detail = "$fileNote; BM25 fixture hit=${top.chunk.name} score=$scoreText for query='$query' (no fake vector).",
            failureCondition = EMBEDDER_SPEC.failureCondition,
            timestamp = snapshot.timestamp,
            headSha = snapshot.headSha,
            batteryLevelPct = snapshot.batteryLevelPct,
            isCharging = snapshot.isCharging,
            thermalStatus = snapshot.thermalStatus,
            powerSaveMode = snapshot.powerSaveMode,
        )
    }

    fun checkSecretaryPipeline(
        secretaryModeLabel: String,
        hasLiveModel: Boolean,
        liveNotificationProofVerified: Boolean = false,
        snapshot: SelfCheckDeviceSnapshot = SelfCheckDeviceSnapshot(),
    ): SelfCheckResult = if (
        liveNotificationProofVerified &&
        hasLiveModel &&
        secretaryModeLabel == SecretaryDeliveryMode.REQUIRE_USER_TAP.name
    ) {
        SelfCheckResult(
            id = SECRETARY_SPEC.id,
            title = SECRETARY_SPEC.title,
            status = SelfCheckStatus.PASS,
            modeLabel = "LIVE PIXEL PROOF",
            detail = "Mode=$secretaryModeLabel; live model + real notification + visible draft verified.",
            failureCondition = SECRETARY_SPEC.failureCondition,
            timestamp = snapshot.timestamp,
            headSha = snapshot.headSha,
            batteryLevelPct = snapshot.batteryLevelPct,
            isCharging = snapshot.isCharging,
            thermalStatus = snapshot.thermalStatus,
            powerSaveMode = snapshot.powerSaveMode,
        )
    } else {
        SelfCheckResult(
            id = SECRETARY_SPEC.id,
            title = SECRETARY_SPEC.title,
            status = SelfCheckStatus.UNTESTED,
            modeLabel = "UNTESTED (NO LIVE PROOF)",
            detail = "Mode=$secretaryModeLabel; hasLiveModel=$hasLiveModel; liveNotificationProofVerified=$liveNotificationProofVerified — synthetic seam does not count as PASS.",
            failureCondition = SECRETARY_SPEC.failureCondition,
            timestamp = snapshot.timestamp,
            headSha = snapshot.headSha,
            batteryLevelPct = snapshot.batteryLevelPct,
            isCharging = snapshot.isCharging,
            thermalStatus = snapshot.thermalStatus,
            powerSaveMode = snapshot.powerSaveMode,
        )
    }

    fun checkPlaceholderStrip(
        snapshot: SelfCheckDeviceSnapshot = SelfCheckDeviceSnapshot(),
    ): SelfCheckResult {
        val dirty = noteRecord("Follow up with " + "[" + "insert name" + "]" + " tomorrow.")
        val clean = noteRecord("Met with Maya at 3pm about the Pixel test build.")
        val dirtyRefused = MemoryValidationGate.validateZeroPlaceholderG2(dirty) !is MemoryResult.Success
        val cleanAccepted = MemoryValidationGate.validateZeroPlaceholderG2(clean) is MemoryResult.Success
        return if (dirtyRefused && cleanAccepted) {
            SelfCheckResult(
                id = PLACEHOLDER_SPEC.id,
                title = PLACEHOLDER_SPEC.title,
                status = SelfCheckStatus.PASS,
                modeLabel = "REAL GATE CHECK",
                detail = "Bracketed template sample refused; clean sample accepted.",
                failureCondition = PLACEHOLDER_SPEC.failureCondition,
                timestamp = snapshot.timestamp,
                headSha = snapshot.headSha,
                batteryLevelPct = snapshot.batteryLevelPct,
                isCharging = snapshot.isCharging,
                thermalStatus = snapshot.thermalStatus,
                powerSaveMode = snapshot.powerSaveMode,
            )
        } else {
            SelfCheckResult(
                id = PLACEHOLDER_SPEC.id,
                title = PLACEHOLDER_SPEC.title,
                status = SelfCheckStatus.FAIL,
                modeLabel = "REAL GATE CHECK",
                detail = "dirtyRefused=$dirtyRefused cleanAccepted=$cleanAccepted",
                failureCondition = PLACEHOLDER_SPEC.failureCondition,
                timestamp = snapshot.timestamp,
                headSha = snapshot.headSha,
                batteryLevelPct = snapshot.batteryLevelPct,
                isCharging = snapshot.isCharging,
                thermalStatus = snapshot.thermalStatus,
                powerSaveMode = snapshot.powerSaveMode,
            )
        }
    }

    fun checkIdleThermal(
        thermalPolicy: ThermalPolicy,
        powerSaveMode: Boolean,
        wakeLockHeld: Boolean?,
        idleUnloadMs: Long = EngineCoordinator.IDLE_UNLOAD_MS,
        snapshot: SelfCheckDeviceSnapshot = SelfCheckDeviceSnapshot(
            thermalStatus = thermalPolicy.tier.name,
            powerSaveMode = powerSaveMode,
        ),
        gate: (SecretaryDeliveryMode, ThermalPolicy, Boolean, Boolean) -> Pair<Boolean, String> = { m, p, ps, inf ->
            SecretaryLoop.evaluateBackgroundInferenceGate(
                deliveryMode = m,
                thermalPolicy = p,
                powerSaveMode = ps,
                inFlight = inf,
            )
        },
    ): SelfCheckResult {
        val cool = ThermalPolicy.forTier(ThermalTier.NONE)
        val hot = ThermalPolicy.forTier(ThermalTier.SEVERE)
        val (allowCool, allowCoolMsg) = gate(SecretaryDeliveryMode.REQUIRE_USER_TAP, cool, false, false)
        val (allowHot, allowHotMsg) = gate(SecretaryDeliveryMode.REQUIRE_USER_TAP, hot, false, false)
        val (allowSaver, allowSaverMsg) = gate(SecretaryDeliveryMode.REQUIRE_USER_TAP, cool, true, false)
        val (allowInFlight, allowInFlightMsg) = gate(SecretaryDeliveryMode.REQUIRE_USER_TAP, cool, false, true)
        val (liveAllowed, liveMsg) = gate(SecretaryLoop.mode, thermalPolicy, powerSaveMode, SecretaryLoop.isDraftInFlight())

        val matrixOk = allowCool && !allowHot && !allowSaver && !allowInFlight
        val wakeLockText = when (wakeLockHeld) {
            true -> "true"
            false -> "false"
            null -> WAKE_LOCK_UNOBSERVED
        }
        val ok = matrixOk && wakeLockHeld != true && idleUnloadMs == 10 * 60_000L
        val modeLabel = if (wakeLockHeld == null) {
            "PRODUCTION GATE CHECK (WAKELOCK $WAKE_LOCK_UNOBSERVED)"
        } else {
            "PRODUCTION GATE CHECK"
        }
        return SelfCheckResult(
            id = THERMAL_SPEC.id,
            title = THERMAL_SPEC.title,
            status = if (ok) SelfCheckStatus.PASS else SelfCheckStatus.FAIL,
            modeLabel = modeLabel,
            detail = "coolAllowed=$allowCool ($allowCoolMsg); hotBlocked=${!allowHot} ($allowHotMsg); " +
                "saverBlocked=${!allowSaver} ($allowSaverMsg); inFlightBlocked=${!allowInFlight} ($allowInFlightMsg); " +
                "liveDecision=${if (liveAllowed) "ALLOWED" else "BLOCKED"} ($liveMsg); " +
                "tier=${thermalPolicy.tier.name} powerSave=$powerSaveMode wakeLockHeld=$wakeLockText idleUnloadMs=$idleUnloadMs",
            failureCondition = THERMAL_SPEC.failureCondition,
            timestamp = snapshot.timestamp,
            headSha = snapshot.headSha,
            batteryLevelPct = snapshot.batteryLevelPct,
            isCharging = snapshot.isCharging,
            thermalStatus = snapshot.thermalStatus,
            powerSaveMode = snapshot.powerSaveMode,
        )
    }

    fun runAll(
        modelsDir: File,
        secretaryModeLabel: String,
        hasLiveModel: Boolean,
        thermalPolicy: ThermalPolicy,
        powerSaveMode: Boolean,
        wakeLockHeld: Boolean? = null,
        liveNotificationProofVerified: Boolean = false,
        snapshot: SelfCheckDeviceSnapshot = SelfCheckDeviceSnapshot(
            thermalStatus = thermalPolicy.tier.name,
            powerSaveMode = powerSaveMode,
        ),
    ): List<SelfCheckResult> = listOf(
        checkEmbedderPresence(modelsDir, snapshot = snapshot),
        checkSecretaryPipeline(
            secretaryModeLabel,
            hasLiveModel,
            liveNotificationProofVerified = liveNotificationProofVerified,
            snapshot = snapshot,
        ),
        checkPlaceholderStrip(snapshot = snapshot),
        checkIdleThermal(thermalPolicy, powerSaveMode, wakeLockHeld, snapshot = snapshot),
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
