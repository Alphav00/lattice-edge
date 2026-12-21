package com.lattice.edge.qa

import android.content.Context
import android.util.Log
import dev.lattice.edge.engine.GenerationOptions
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.Serializable
import java.io.File

/**
 * The user's sampling settings as they were before the sprint pinned its own.
 *
 * The engines read their options from the app's own settings store, so a fixed seed only reaches them
 * by writing that store. A run that dies - a JVM crash, a native kill, an interrupted `am instrument` -
 * never reaches the `finally` that puts the settings back, and the phone would keep the sprint's
 * temperature, token cap and seed. So the previous values are written to a marker file first, and the
 * next run reads that marker and restores them before it changes anything.
 */
@Serializable
data class QaSettingsRestoreMarker(
    /** The chat whose override was touched. */
    val sessionId: Long,
    /** The app-wide defaults, as [GenerationOptions.encode] writes them. */
    val genDefaults: String,
    /** The chat's own override, or null when the chat had none. */
    val chatOptions: String? = null,
    val writtenAtEpochMs: Long = 0,
)

/** Reads and writes the marker that undoes a sprint's sampling settings. */
object QaSettingsRestore {
    private const val FILE_NAME = "qa-settings-restore.json"
    private const val TAG = "LatticeQa"

    /** The marker lives in the app's private files, where only the app can reach it. */
    fun markerFile(context: Context): File = File(context.applicationContext.filesDir, FILE_NAME)

    /**
     * Saves the user's settings before the sprint changes them.
     *
     * False when the marker could not be written. The caller must not change the settings then: a
     * sprint that cannot put them back must not start.
     */
    fun write(context: Context, marker: QaSettingsRestoreMarker): Boolean =
        runCatching {
            QaArtifacts.writeAtomically(markerFile(context), QaJson.encode(marker))
            true
        }.getOrElse { error ->
            Log.w(TAG, "could not save the settings restore marker", error)
            false
        }

    /** The marker of a run that never got to put the settings back, or null when there is none. */
    fun read(context: Context): QaSettingsRestoreMarker? = runCatching {
        val file = markerFile(context)
        if (!file.isFile) null else QaJson.decode<QaSettingsRestoreMarker>(file.readText(Charsets.UTF_8))
    }.getOrNull()

    /** Removes the marker; true when there was one to remove. */
    fun clear(context: Context): Boolean =
        runCatching { markerFile(context).delete() }.getOrDefault(false)

    /**
     * Puts the settings back and drops the marker, but only once both writes succeeded. Returns true
     * when an earlier run's settings were put back, false when there was no marker.
     *
     * A failed write keeps the marker and throws [QaHarnessException]: the store still holds the dead
     * run's pinned values, so no sprint may start and pin them again on top.
     */
    suspend fun restore(
        context: Context,
        settings: dev.lattice.edge.data.SettingsRepository,
    ): Boolean {
        val marker = read(context) ?: return false
        try {
            settings.setGenDefaults(GenerationOptions.decode(marker.genDefaults))
            settings.setChatGenOptions(
                marker.sessionId,
                marker.chatOptions?.let { GenerationOptions.decode(it) },
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "could not restore the sampling settings; the marker is kept for the next run", e)
            throw QaHarnessException("the sampling settings of an earlier QA run could not be put back; fix that before a new sprint", e)
        }
        clear(context)
        return true
    }
}
