package dev.lattice.edge.download

import android.content.Context
import android.content.pm.ServiceInfo
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.ForegroundInfo
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import dev.lattice.edge.AppGraph
import dev.lattice.edge.decision.DecisionModels
import dev.lattice.edge.engine.GemmaEngine
import dev.lattice.edge.engine.LiteRtModels
import dev.lattice.edge.graph
import dev.lattice.edge.service.Notifications
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.util.concurrent.TimeUnit

/**
 * Downloads a .litertlm model (Gemma 4 E2B is ~2.58 GB) into app-specific storage as
 * models/<name from the URL>, with resume (HTTP Range) and progress, then makes it the active
 * LiteRT-LM model. Runs as a dataSync foreground worker so it survives the screen turning off.
 *
 * The decision model (EmbeddingGemma 2, [DecisionModels.FILE_NAME]) is the one exception: it goes to
 * models/decision/, is checked against its published size and SHA-256, and never becomes the chat model.
 */
class ModelDownloadWorker(ctx: Context, params: WorkerParameters) : CoroutineWorker(ctx, params) {

    override suspend fun getForegroundInfo(): ForegroundInfo = info("Starting...", null)

    private fun info(text: String, pct: Int?) = ForegroundInfo(
        Notifications.ID_DOWNLOAD,
        Notifications.download(applicationContext, text, pct),
        ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC,
    )

    override suspend fun doWork(): Result {
        val url = inputData.getString(KEY_URL).orEmpty()
        if (!url.startsWith("https://")) return Result.failure(workDataOf(KEY_ERROR to "Model URL must start with https://"))
        Notifications.ensureChannels(applicationContext)
        setForeground(info("Starting...", null))
        return withContext(Dispatchers.IO) {
            try {
                download(url)
            } catch (e: java.io.IOException) {
                // A dropped connection, DNS failure or timeout: try again a few times, then name the cause
                // instead of "Download failed: unknown" (#266 item 6).
                if (runAttemptCount < MAX_NETWORK_RETRIES) Result.retry()
                else Result.failure(workDataOf(KEY_ERROR to networkError(e)))
            }
        }
    }

    private suspend fun download(url: String): Result {
        val graph = applicationContext.graph
        val gemma = graph.gemma
        // The file name comes from the URL (#113), so several .litertlm models can sit side by side.
        val name = LiteRtModels.nameFromUrl(url)
            ?: return Result.failure(workDataOf(KEY_ERROR to "URL must end with a .litertlm file name"))
        val decision = DecisionModels.isDecisionBundle(name)
        val target = if (decision) File(DecisionModels.dir(graph.modelsDir), DecisionModels.FILE_NAME) else File(graph.modelsDir, name)
        target.parentFile?.mkdirs()
        // Named after the URL's file, so two EmbeddingGemma builds never resume into one part file (#266 item 4).
        val part = File(target.parentFile, "$name.part")
        val have = if (part.isFile) part.length() else 0L

        val client = OkHttpClient.Builder()
            .connectTimeout(20, TimeUnit.SECONDS)
            .readTimeout(60, TimeUnit.SECONDS)
            .build()
        var computedSha256: String? = null
        var pinned = false
        val req = Request.Builder().url(url).apply { if (have > 0) header("Range", "bytes=$have-") }.build()

        client.newCall(req).execute().use { r ->
            if (!r.isSuccessful) {
                return if (r.code in 500..599) Result.retry()
                else Result.failure(workDataOf(KEY_ERROR to "HTTP ${r.code}" + if (r.code == 401 || r.code == 403) " (gated model? download in a browser and use Import)" else ""))
            }
            val append = r.code == 206
            val start = if (append) have else 0L
            val len = r.body.contentLength()
            val total = if (len > 0) start + len else -1L
            var done = start
            var lastReport = 0L
            val hasher = StreamingArtifactHasher()
            if (append && start > 0L) {
                FileInputStream(part).use { priorIn -> hasher.seed(priorIn) }
            }
            FileOutputStream(part, append).use { out ->
                val input = r.body.byteStream()
                val buf = ByteArray(1 shl 16)
                while (true) {
                    if (isStopped) return Result.retry()
                    val n = input.read(buf)
                    if (n < 0) break
                    out.write(buf, 0, n)
                    hasher.update(buf, 0, n)
                    done += n
                    val now = System.currentTimeMillis()
                    if (now - lastReport > 750) {
                        lastReport = now
                        val pct = if (total > 0) (done * 100 / total).toInt() else null
                        setProgress(workDataOf(KEY_DONE to done, KEY_TOTAL to total))
                        val ofTotal = if (total > 0) " of ${total / 1_000_000} MB" else ""
                        setForeground(info("${done / 1_000_000} MB$ofTotal", pct))
                    }
                }
            }
            if (total > 0 && done != total) return Result.retry()
            val sha256Hex = hasher.sha256Hex()
            computedSha256 = sha256Hex
            val decisionResult = ModelVerificationDecision.forDownload(
                load = loadAllowlist(),
                url = url,
                name = name,
                actualSize = part.length(),
                actualSha256 = sha256Hex,
                headerSample = hasher.headerSample,
            )
            when (decisionResult) {
                is ModelVerificationDecision.Decision.Reject -> {
                    part.delete()
                    return Result.failure(workDataOf(KEY_ERROR to decisionResult.userMessage))
                }
                is ModelVerificationDecision.Decision.AcceptPinned -> pinned = true
                is ModelVerificationDecision.Decision.AcceptUnpinned -> pinned = false
            }
        }
        if (decision) return finishDecisionModel(graph, part, target)
        if (DecisionModels.isDecisionBundle(null, part.length())) {
            part.delete()
            return Result.failure(workDataOf(KEY_ERROR to "That file is the EmbeddingGemma bundle for the Decision card, not a chat model"))
        }
        GemmaEngine.validateModelFile(part)?.let { err ->
            part.delete()
            return Result.failure(workDataOf(KEY_ERROR to err))
        }
        // A recommended-model download keeps the working model (#288 review); a first model, a typed URL
        // and a re-download of the active file still become the active one.
        val activate = inputData.getBoolean(KEY_ACTIVATE, true) || !graph.activeLitertlmFile().isFile
        val replacesActive = graph.activeLitertlmFile().absolutePath == target.absolutePath
        if (activate || replacesActive) gemma.release()
        if (target.exists() && !target.delete()) return Result.failure(workDataOf(KEY_ERROR to "Could not replace old model"))
        if (!part.renameTo(target)) return Result.failure(workDataOf(KEY_ERROR to "Could not move model into place"))
        if (activate) graph.settings.setLitertlmModelPath(target.absolutePath)
        // A download interrupted before #113 left models/gemma.litertlm.part; a download under
        // another name never resumes it, so drop it. The legacy gemma.litertlm itself is kept.
        if (name != LiteRtModels.LEGACY_NAME) {
            runCatching { File(graph.modelsDir, LiteRtModels.LEGACY_NAME + ".part").delete() }
        }
        return Result.success(workDataOf(KEY_DONE to target.length(), KEY_TOTAL to target.length(), KEY_SHA256 to computedSha256, KEY_PINNED to pinned))
    }

    /** Checks the downloaded decision model against its published size and SHA-256, then puts it in place. */
    private suspend fun finishDecisionModel(graph: AppGraph, part: File, target: File): Result {
        DecisionModels.validate(part)?.let { err ->
            part.delete()
            return Result.failure(workDataOf(KEY_ERROR to err))
        }
        setForeground(info("Checking the file", null))
        DecisionModels.checksumProblem(part)?.let { err ->
            part.delete()
            return Result.failure(workDataOf(KEY_ERROR to err))
        }
        if (target.exists() && !target.delete()) return Result.failure(workDataOf(KEY_ERROR to "Could not replace old model"))
        if (!part.renameTo(target)) return Result.failure(workDataOf(KEY_ERROR to "Could not move model into place"))
        graph.decisions.modelChanged()
        return Result.success(workDataOf(KEY_DONE to target.length(), KEY_TOTAL to target.length()))
    }

    companion object {
        /** Network failures retried before the download fails with its cause. */
        const val MAX_NETWORK_RETRIES = 3

        /** The status text for a download that failed on the network: the exception's own words, never "unknown". */
        internal fun networkError(e: java.io.IOException): String {
            val why = e.message?.takeIf { it.isNotBlank() } ?: e.javaClass.simpleName
            return "Network error ($why). Check the connection and try again."
        }

        const val UNIQUE = "gemma-model-download"
        /** The decision model downloads under its own work name, so it never shares progress with the chat model. */
        const val UNIQUE_DECISION = "decision-model-download"
        const val KEY_URL = "url"
        const val KEY_DONE = "done"
        const val KEY_TOTAL = "total"
        const val KEY_ERROR = "error"
        /** False for a recommended-model download: the file is added but the working model stays active. */
        const val KEY_ACTIVATE = "activate"
        const val KEY_SHA256 = "sha256"

        /** True only when a pinned allowlist entry matched size and SHA-256. */
        const val KEY_PINNED = "pinned"

        /** Downloads the decision model from its published URL. */
        fun enqueueDecision(ctx: Context) = enqueue(ctx, DecisionModels.URL)

        fun enqueue(ctx: Context, url: String, activate: Boolean = true) {
            val unique = if (DecisionModels.isDecisionBundle(LiteRtModels.nameFromUrl(url))) UNIQUE_DECISION else UNIQUE
            val req = OneTimeWorkRequestBuilder<ModelDownloadWorker>()
                .setInputData(workDataOf(KEY_URL to url, KEY_ACTIVATE to activate))
                .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
                .build()
            WorkManager.getInstance(ctx).enqueueUniqueWork(unique, ExistingWorkPolicy.KEEP, req)
        }

        fun cancel(ctx: Context) {
            WorkManager.getInstance(ctx).cancelUniqueWork(UNIQUE)
        }

        fun cancelDecision(ctx: Context) {
            WorkManager.getInstance(ctx).cancelUniqueWork(UNIQUE_DECISION)
        }
    }

    private fun loadAllowlist(): AllowlistLoad = AllowlistLoad.from {
        applicationContext.assets.open(ModelAllowlistAsset.PATH).bufferedReader().use { it.readText() }
    }
}
