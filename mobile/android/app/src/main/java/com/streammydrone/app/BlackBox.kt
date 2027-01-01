package com.streammydrone.app

import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.widget.Toast
import androidx.core.content.FileProvider
import com.streammydrone.app.osmo.OsmoLog
import org.json.JSONObject
import java.io.File
import kotlin.concurrent.thread

/**
 * The relay's black box on disk, so a broadcast that stuttered can be sent to support
 * afterwards. It says, second by second, whether DJI Fly's stream paused, whether the phone's
 * upload kept up with each platform and why frames were skipped (see relay-core's
 * diagnostics.rs). No stream key or address is in it.
 *
 * The last [KEEP] receiver runs are kept: the newest is written every minute while the receiver
 * runs and once more when it stops; starting the receiver again moves the older ones down.
 */
internal object BlackBox {
    private const val DIRECTORY = "black-box"
    private const val KEEP = 3
    /** Written every this often while the receiver runs, so a killed app still leaves one. */
    const val SAVE_INTERVAL_MS = 60_000L

    fun directory(context: Context) = File(context.filesDir, DIRECTORY)

    private fun file(context: Context, index: Int) =
        File(directory(context), "stream-my-drone-black-box-$index.json")

    /** Call before the receiver starts: the run that ended becomes the second newest. */
    fun rotate(context: Context) {
        synchronized(this) {
            if (!file(context, 1).exists()) return
            for (index in KEEP - 1 downTo 1) {
                val from = file(context, index)
                if (from.exists()) from.renameTo(file(context, index + 1))
            }
        }
    }

    /**
     * Writes the current run; a run without a single row yet leaves the files as they are.
     * False when writing failed.
     */
    fun save(context: Context): Boolean {
        synchronized(this) {
            try {
                val relay = NativeRelay.nativeDiagnostics()
                if (!relay.contains("\"rows\":[{")) return true
                val directory = directory(context).apply { mkdirs() }
                val partial = File(directory, "writing.tmp")
                partial.writeText("{\"app\":${appInfo(context)},\"relay\":$relay}")
                if (partial.renameTo(file(context, 1))) return true
                partial.delete()
            } catch (error: Exception) {
                Log.w(LOG_TAG, "black box not saved", error)
            }
            return false
        }
    }

    /** Saves the current run and offers every kept one to the share sheet. */
    fun share(context: Context) {
        val appContext = context.applicationContext
        thread(name = "black-box-share") {
            save(appContext)
            OsmoLog.flush()
            val files = ((1..KEEP).map { file(appContext, it) } + OsmoLog.file(appContext)).filter { it.exists() }
            Handler(Looper.getMainLooper()).post {
                if (files.isEmpty()) {
                    Toast.makeText(context, R.string.report_empty, Toast.LENGTH_LONG).show()
                } else {
                    context.startActivity(shareIntent(context, files))
                }
            }
        }
    }

    private fun shareIntent(context: Context, files: List<File>): Intent {
        val authority = "${context.packageName}.blackbox"
        val uris = ArrayList<Uri>(files.map { FileProvider.getUriForFile(context, authority, it) })
        val send = Intent(Intent.ACTION_SEND_MULTIPLE).apply {
            // The camera's log is plain text, the relay's reports are JSON.
            type = if (files.all { it.extension == "json" }) "application/json" else "*/*"
            putParcelableArrayListExtra(Intent.EXTRA_STREAM, uris)
            putExtra(Intent.EXTRA_SUBJECT, "Stream My Drone broadcast report")
            // Lets the receiving app read every file, not only the first.
            clipData = ClipData.newRawUri(null, uris.first()).apply {
                uris.drop(1).forEach { addItem(ClipData.Item(it)) }
            }
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        return Intent.createChooser(send, context.getString(R.string.share_report)).apply {
            if (context !is android.app.Activity) addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
    }

    /** What the relay cannot know: the app, the phone, and which platform each output id is. */
    private fun appInfo(context: Context): String {
        val version = runCatching {
            context.packageManager.getPackageInfo(context.packageName, 0).versionName
        }.getOrNull().orEmpty()
        val platforms = JSONObject()
        runCatching {
            DestinationProfileStore(context).load().profiles.forEach { profile ->
                platforms.put(profile.id, profile.kind.storageValue)
            }
        }
        return JSONObject()
            .put("platform", "android")
            .put("appVersion", version)
            .put("device", "${Build.MANUFACTURER} ${Build.MODEL}")
            .put("osVersion", Build.VERSION.SDK_INT)
            .put("savedUnixMs", System.currentTimeMillis())
            .put("outputs", platforms)
            .toString()
    }
}
