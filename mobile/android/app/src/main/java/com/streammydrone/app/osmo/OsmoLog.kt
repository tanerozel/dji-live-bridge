package com.streammydrone.app.osmo

import android.content.Context
import android.util.Log
import com.streammydrone.app.BlackBox
import java.io.File
import java.time.Instant
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * What happened on the way to the camera's picture, for the broadcast report: a camera that never
 * connects leaves nothing in the relay's own report ([BlackBox]). Steps, times and the camera's
 * short answers only; never the network's name, its password, an address or what the app sent.
 */
internal object OsmoLog {
    private const val KEEP = 400
    private val writer = Executors.newSingleThreadExecutor()

    fun file(context: Context) = File(BlackBox.directory(context), "stream-my-drone-osmo.txt")

    fun add(context: Context, text: String) {
        val line = "${Instant.now()} $text"
        writer.execute {
            runCatching {
                val file = file(context)
                file.parentFile?.mkdirs()
                val lines = if (file.exists()) file.readLines().takeLast(KEEP - 1) else emptyList()
                file.writeText((lines + line).joinToString("\n", postfix = "\n"))
            }.onFailure { Log.w("OsmoLog", "Camera log not saved", it) }
        }
    }

    /** Waits for the lines still being written. Not on the main thread. */
    fun flush() {
        runCatching { writer.submit {}.get(2, TimeUnit.SECONDS) }
    }
}
