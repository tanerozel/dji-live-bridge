package com.streammydrone.app

import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.StatFs
import android.provider.MediaStore
import android.util.Log
import androidx.annotation.RequiresApi
import org.json.JSONObject
import java.io.File
import java.io.FileNotFoundException
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean

/** What became of a recording. */
internal enum class RecordingEnd { NOTHING, SAVED, STORAGE_FULL, FAILED }

/** The relay's report on a recording (see relay-core's recording.rs). */
internal data class RecordingStatus(
    val state: String,
    val needsFile: Boolean,
    val recordedMs: Long,
    val files: List<RecordedFile>,
) {
    data class RecordedFile(val id: Long, val durationMs: Long, val failed: Boolean)

    /** It ended by itself, not because the broadcast did. */
    val cutShort: Boolean
        get() = state == "storage_full" || state == "failed"

    companion object {
        fun fromJson(text: String): RecordingStatus {
            val json = JSONObject(text)
            val files = json.getJSONArray("files")
            return RecordingStatus(
                state = json.getString("state"),
                needsFile = json.getBoolean("needsFile"),
                recordedMs = json.getLong("recordedMs"),
                files = (0 until files.length()).map(files::getJSONObject).map {
                    RecordedFile(it.getString("name").toLong(), it.getLong("durationMs"), it.getBoolean("failed"))
                },
            )
        }
    }
}

/**
 * Saves the broadcast in the phone's gallery. The relay writes the files; this class provides them
 * as videos other apps cannot see yet, and shows them in the gallery once they are complete. Each
 * has an index file in the app's own folder until then, from which a recording the system cut
 * short is completed at the next start.
 */
internal class BroadcastRecorder(private val context: Context) {
    private val running = AtomicBoolean(false)
    private val folder = File(context.filesDir, "recordings")

    /** The recording's start and the number of files it has had, which name its files. */
    private var name = ""
    private var files = 0

    fun start() {
        if (!SUPPORTED) return
        if (NativeRelay.nativeRecordStart().isNotEmpty()) return
        synchronized(this) {
            name = "Stream My Drone " + SimpleDateFormat("yyyy-MM-dd HH.mm.ss", Locale.US).format(Date())
            files = 0
        }
        running.set(true)
        poll()
    }

    /** Provides the next file when one is needed; the state, or null when nothing is recorded. */
    @Synchronized
    fun poll(): RecordingStatus? {
        if (!SUPPORTED || !running.get()) return null
        return runCatching {
            RecordingStatus.fromJson(NativeRelay.nativeRecordStatus()).also { if (it.needsFile) addFile() }
        }.onFailure { Log.w(LOG_TAG, "The recording has no file", it) }.getOrNull()
    }

    /** Ends the recording and shows it in the gallery, unless it is shorter than [minimumMs]. */
    fun finish(minimumMs: Long = 0): RecordingEnd {
        if (!SUPPORTED || !running.getAndSet(false)) return RecordingEnd.NOTHING
        NativeRelay.nativeRecordStop()
        val status = runCatching { RecordingStatus.fromJson(NativeRelay.nativeRecordStatus()) }.getOrNull()
            ?: return RecordingEnd.FAILED
        val tooShort = status.recordedMs < minimumMs
        val saved = status.files.count { file ->
            when {
                // Its index file stays: the next start tries again.
                file.failed -> false
                file.durationMs == 0L || tooShort -> false.also { discard(file.id) }
                else -> publish(file.id)
            }
        }
        return when {
            status.state == "storage_full" -> RecordingEnd.STORAGE_FULL
            status.state == "failed" || status.files.any { it.failed } -> RecordingEnd.FAILED
            saved > 0 -> RecordingEnd.SAVED
            else -> RecordingEnd.NOTHING
        }
    }

    /** The recordings a start of the app left unfinished. Asked before a new one starts. */
    fun leftovers(): List<Long> =
        if (SUPPORTED) folder.listFiles().orEmpty().mapNotNull { it.name.removeSuffix(INDEX).toLongOrNull() } else emptyList()

    /** Completes [ids]; true when a video came of it. */
    fun recover(ids: List<Long>): Boolean = ids.count { id ->
        if (!SUPPORTED || !index(id).exists()) return@count false
        runCatching {
            val length = NativeRelay.nativeRecordRecover(open(id), index(id).absolutePath)
            when {
                length > 0 -> publish(id)
                length == 0L -> false.also { discard(id) }
                else -> false
            }
        }.getOrElse { error ->
            // The video itself is gone (Android removes unfinished ones after a week).
            if (error is FileNotFoundException) index(id).delete()
            Log.w(LOG_TAG, "A recording could not be completed", error)
            false
        }
    } > 0

    @RequiresApi(Build.VERSION_CODES.Q)
    private fun addFile() {
        folder.mkdirs()
        // Never one name twice: Android answers that with the first file's entry, not a new one.
        files += 1
        val fileName = if (files == 1) "$name.mp4" else "$name-$files.mp4"
        val values = ContentValues().apply {
            put(MediaStore.Video.Media.DISPLAY_NAME, fileName)
            put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
            put(MediaStore.Video.Media.RELATIVE_PATH, Environment.DIRECTORY_MOVIES + "/Stream My Drone")
            put(MediaStore.Video.Media.IS_PENDING, 1)
        }
        val uri = checkNotNull(context.contentResolver.insert(collection(), values)) { "no gallery entry" }
        val id = ContentUris.parseId(uri)
        val added = runCatching { NativeRelay.nativeRecordAddFile(id.toString(), open(id), index(id).absolutePath) }
            .onFailure { Log.w(LOG_TAG, "The recording's file did not open", it) }
            .getOrDefault(false)
        if (!added) discard(id)
    }

    @RequiresApi(Build.VERSION_CODES.Q)
    private fun publish(id: Long): Boolean {
        val values = ContentValues().apply { put(MediaStore.Video.Media.IS_PENDING, 0) }
        val shown = runCatching { context.contentResolver.update(uri(id), values, null, null) > 0 }
            .onFailure { Log.w(LOG_TAG, "The recording is not in the gallery yet", it) }
            .getOrDefault(false)
        if (shown) index(id).delete()
        return shown
    }

    @RequiresApi(Build.VERSION_CODES.Q)
    private fun discard(id: Long) {
        runCatching { context.contentResolver.delete(uri(id), null, null) }
        index(id).delete()
    }

    /** A descriptor the relay takes over. */
    @RequiresApi(Build.VERSION_CODES.Q)
    private fun open(id: Long): Int =
        (context.contentResolver.openFileDescriptor(uri(id), "rw") ?: throw FileNotFoundException()).detachFd()

    private fun index(id: Long) = File(folder, "$id$INDEX")

    @RequiresApi(Build.VERSION_CODES.Q)
    private fun uri(id: Long): Uri = ContentUris.withAppendedId(collection(), id)

    @RequiresApi(Build.VERSION_CODES.Q)
    private fun collection(): Uri = MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)

    companion object {
        /** Older versions would need a permission to all of the phone's files. */
        @androidx.annotation.ChecksSdkIntAtLeast(api = Build.VERSION_CODES.Q)
        val SUPPORTED = Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q

        /** Under this the recording may end early (the relay ends it at 500 MB). */
        private const val LOW_SPACE_BYTES = 2_000_000_000L

        fun lowSpace(context: Context): Boolean =
            runCatching { StatFs(context.filesDir.path).availableBytes < LOW_SPACE_BYTES }.getOrDefault(false)

        private const val INDEX = ".idx"
        private const val LOG_TAG = "BroadcastRecorder"
    }
}
