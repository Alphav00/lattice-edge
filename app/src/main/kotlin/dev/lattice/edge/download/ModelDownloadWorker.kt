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
import java.security.MessageDigest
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
        return withContext(Dispatchers.IO) { download(url) }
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
        val part = File(target.parentFile, target.name + ".part")
        val have = if (part.isFile) part.length() else 0L

        val client = OkHttpClient.Builder()
            .connectTimeout(20, TimeUnit.SECONDS)
            .readTimeout(60, TimeUnit.SECONDS)
            .build()
        var computedSha256: String? = null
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
            val digest = MessageDigest.getInstance("SHA-256")
            var headerSample = ByteArray(0)
            if (append && start > 0L) {
                FileInputStream(part).use { priorIn ->
                    val priorBuf = ByteArray(1 shl 16)
                    while (true) {
                        val pn = priorIn.read(priorBuf)
                        if (pn < 0) break
                        if (pn > 0) {
                            digest.update(priorBuf, 0, pn)
                            if (headerSample.size < 256) {
                                val take = minOf(pn, 256 - headerSample.size)
                                headerSample += priorBuf.copyOfRange(0, take)
                            }
                        }
                    }
                }
            }
            FileOutputStream(part, append).use { out ->
                val input = r.body.byteStream()
                val buf = ByteArray(1 shl 16)
                while (true) {
                    if (isStopped) return Result.retry()
                    val n = input.read(buf)
                    if (n < 0) break
                    out.write(buf, 0, n)
                    digest.update(buf, 0, n)
                    if (headerSample.size < 256) {
                        val take = minOf(n, 256 - headerSample.size)
                        headerSample += buf.copyOfRange(0, take)
                    }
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
            val sha256Hex = ModelArtifactVerifier.toHex(digest.digest())
            computedSha256 = sha256Hex
            val actualSize = part.length()
            if (ModelArtifactVerifier.looksLikeHtml(headerSample)) {
                part.delete()
                return Result.failure(workDataOf(KEY_ERROR to ModelArtifactVerifier.MISMATCH_MESSAGE))
            }
            val allowlist = loadAllowlist()
            val entry = allowlist.findByUrl(url) ?: allowlist.findByName(name)
            if (entry != null) {
                when (val outcome = ModelArtifactVerifier.verifyAllowlisted(entry, actualSize, sha256Hex, headerSample)) {
                    is ModelArtifactVerifier.VerifyOutcome.Failed -> {
                        part.delete()
                        return Result.failure(workDataOf(KEY_ERROR to outcome.userMessage))
                    }
                    is ModelArtifactVerifier.VerifyOutcome.Verified,
                    is ModelArtifactVerifier.VerifyOutcome.Unverified -> Unit
                }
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
        gemma.release()
        if (target.exists() && !target.delete()) return Result.failure(workDataOf(KEY_ERROR to "Could not replace old model"))
        if (!part.renameTo(target)) return Result.failure(workDataOf(KEY_ERROR to "Could not move model into place"))
        graph.settings.setLitertlmModelPath(target.absolutePath)
        // A download interrupted before #113 left models/gemma.litertlm.part; a download under
        // another name never resumes it, so drop it. The legacy gemma.litertlm itself is kept.
        if (name != LiteRtModels.LEGACY_NAME) {
            runCatching { File(graph.modelsDir, LiteRtModels.LEGACY_NAME + ".part").delete() }
        }
        return Result.success(workDataOf(KEY_DONE to target.length(), KEY_TOTAL to target.length(), "sha256" to computedSha256))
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
        const val UNIQUE = "gemma-model-download"
        /** The decision model downloads under its own work name, so it never shares progress with the chat model. */
        const val UNIQUE_DECISION = "decision-model-download"
        const val KEY_URL = "url"
        const val KEY_DONE = "done"
        const val KEY_TOTAL = "total"
        const val KEY_ERROR = "error"

        /** Downloads the decision model from its published URL. */
        fun enqueueDecision(ctx: Context) = enqueue(ctx, DecisionModels.URL)

        fun enqueue(ctx: Context, url: String) {
            val unique = if (DecisionModels.isDecisionBundle(LiteRtModels.nameFromUrl(url))) UNIQUE_DECISION else UNIQUE
            val req = OneTimeWorkRequestBuilder<ModelDownloadWorker>()
                .setInputData(workDataOf(KEY_URL to url))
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

    private fun loadAllowlist(): ModelAllowlist = runCatching {
        val raw = applicationContext.assets.open("model_allowlists/1_0_3.json").bufferedReader().use { it.readText() }
        ModelAllowlist.parse(raw)
    }.getOrElse { ModelAllowlist() }
}
