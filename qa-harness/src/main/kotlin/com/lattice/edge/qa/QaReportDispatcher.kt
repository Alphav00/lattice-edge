package com.lattice.edge.qa

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.concurrent.TimeUnit

/** Where evidence goes and how it is written: a temp file in the same folder, synced, then moved. */
object QaArtifacts {
    const val DIRECTORY = "qa_evidence"

    /** The app's own external files folder, so `adb pull` can reach it; internal storage as a fallback. */
    fun directory(context: Context): File {
        val dir = context.getExternalFilesDir(DIRECTORY) ?: File(context.filesDir, DIRECTORY)
        if (!dir.isDirectory && !dir.mkdirs()) throw IOException("cannot create the evidence directory")
        return dir
    }

    /** A reader sees either the old file or the new one, never a half-written one. */
    fun writeAtomically(target: File, content: String) {
        val dir = target.parentFile ?: throw IOException("the artifact has no parent directory")
        if (!dir.isDirectory && !dir.mkdirs()) throw IOException("cannot create the evidence directory")
        val temp = File.createTempFile(target.name, ".tmp", dir)
        try {
            FileOutputStream(temp).use { out ->
                out.write(content.toByteArray(Charsets.UTF_8))
                out.flush()
                out.fd.sync()
            }
            try {
                Files.move(temp.toPath(), target.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
            } catch (e: AtomicMoveNotSupportedException) {
                Files.move(temp.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING)
            }
        } finally {
            if (temp.exists()) temp.delete()
        }
    }
}

/** What a dispatch did. The verdict never depends on it: a webhook that is down cannot pass a run. */
data class DispatchReceipt(
    val artifactPath: String?,
    val latestPath: String?,
    val alertPath: String?,
    val webhookConfigured: Boolean,
    /** The HTTP status code as text, "error: <class>" when the call failed, null when nothing was sent. */
    val webhookStatus: String?,
)

/**
 * The two sinks of a sprint: an atomic JSON artifact on the device, and the same payload POSTed to a
 * webhook when one is configured. A critical gate breach also gets its own high-priority alert,
 * written and sent before the run is allowed to end.
 */
class QaReportDispatcher(
    private val context: Context,
    private val webhookUrl: String?,
    private val authToken: String? = null,
    private val timeoutMs: Long = 10_000,
) {
    val webhookConfigured: Boolean get() = !webhookUrl.isNullOrBlank()

    private val client: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(timeoutMs, TimeUnit.MILLISECONDS)
            .readTimeout(timeoutMs, TimeUnit.MILLISECONDS)
            .writeTimeout(timeoutMs, TimeUnit.MILLISECONDS)
            .build()
    }

    suspend fun dispatch(report: QaSprintReport): DispatchReceipt = withContext(Dispatchers.IO) {
        val json = QaJson.encode(report)
        val dir = QaArtifacts.directory(context)
        val artifact = File(dir, "qa-sprint-${report.sprintId}.json")
        val latest = File(dir, "qa-sprint-latest.json")
        QaArtifacts.writeAtomically(artifact, json)
        QaArtifacts.writeAtomically(latest, json)
        DispatchReceipt(
            artifactPath = artifact.absolutePath,
            latestPath = latest.absolutePath,
            alertPath = null,
            webhookConfigured = webhookConfigured,
            webhookStatus = post(json),
        )
    }

    suspend fun alert(sprintId: String, breaches: List<GateEvaluation>, device: DeviceFacts): DispatchReceipt =
        withContext(Dispatchers.IO) {
            val payload = QaJson.encode(
                QaAlert(
                    sprintId = sprintId,
                    atEpochMs = System.currentTimeMillis(),
                    breaches = breaches,
                    device = device,
                ),
            )
            val dir = QaArtifacts.directory(context)
            val file = File(dir, "qa-alert-$sprintId.json")
            QaArtifacts.writeAtomically(file, payload)
            DispatchReceipt(
                artifactPath = null,
                latestPath = null,
                alertPath = file.absolutePath,
                webhookConfigured = webhookConfigured,
                webhookStatus = post(payload),
            )
        }

    /** Never throws: the evidence on disk is the record, the webhook is a copy. */
    private fun post(payload: String): String? {
        val url = webhookUrl?.takeIf { it.isNotBlank() } ?: return null
        return try {
            val request = Request.Builder()
                .url(url)
                .post(payload.toRequestBody(JSON))
                .apply { authToken?.takeIf { it.isNotBlank() }?.let { header("Authorization", "Bearer $it") } }
                .build()
            client.newCall(request).execute().use { response -> response.code.toString() }
        } catch (e: Exception) {
            "error: ${e.javaClass.simpleName}"
        }
    }

    private companion object {
        val JSON = "application/json; charset=utf-8".toMediaType()
    }
}
