package com.streammydrone.app

import android.content.Context
import android.graphics.BitmapFactory
import android.os.Handler
import android.os.Looper
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.core.content.edit
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.HttpURLConnection
import java.net.URI
import java.net.URL

/** The Instagram account the app's web page is signed in to, as the platform editor shows it. */
internal data class InstagramAccount(val username: String, val fullName: String = "", val picture: ImageBitmap? = null)

/** What instagram-api.js reported about the signed-in account, with its picture's address. */
internal class ReportedInstagramAccount(val account: InstagramAccount, val pictureUrl: String?)

private val INSTAGRAM_USERNAME = Regex("^[A-Za-z0-9._]{1,30}$")

internal fun parseInstagramAccount(json: JSONObject?): ReportedInstagramAccount? {
    json ?: return null
    val username = json.optString("username").takeIf { INSTAGRAM_USERNAME.matches(it) } ?: return null
    val fullName = json.optString("fullName").trim().take(64)
    val picture = json.optString("picture").takeIf(::instagramPictureAllowed)
    return ReportedInstagramAccount(InstagramAccount(username, fullName), picture)
}

/** Only a profile picture on Instagram's own image hosts is downloaded. */
internal fun instagramPictureAllowed(url: String?): Boolean = try {
    val uri = URI(url ?: "")
    val host = uri.host?.lowercase().orEmpty()
    uri.scheme == "https" && uri.rawUserInfo == null && uri.port in listOf(-1, 443) &&
        (host.endsWith(".fbcdn.net") || host.endsWith(".cdninstagram.com"))
} catch (_: Exception) { false }

/**
 * Keeps the signed-in account's name and a copy of its picture on this phone, in the app's own
 * storage, so the editor can show who goes live. Signing out of Instagram deletes both.
 */
internal class InstagramAccountStore(context: Context) {
    private val app = context.applicationContext
    private val preferences = app.getSharedPreferences(FILE_NAME, Context.MODE_PRIVATE)
    private val pictureFile = File(File(app.filesDir, "instagram"), "account-picture")
    private val main = Handler(Looper.getMainLooper())
    private var generation = 0

    fun load(): InstagramAccount? {
        val username = preferences.getString(KEY_USERNAME, null)?.takeIf { INSTAGRAM_USERNAME.matches(it) } ?: return null
        return InstagramAccount(username, preferences.getString(KEY_FULL_NAME, null).orEmpty(), readPicture())
    }

    /** Saves [reported] now; its picture follows in the background through [onPicture]. */
    fun save(reported: ReportedInstagramAccount, onPicture: (InstagramAccount) -> Unit): InstagramAccount {
        val ticket = ++generation
        val previous = preferences.getString(KEY_USERNAME, null)
        preferences.edit {
            putString(KEY_USERNAME, reported.account.username)
            putString(KEY_FULL_NAME, reported.account.fullName)
        }
        // Another account's picture must never sit next to this name.
        val kept = if (previous == reported.account.username) readPicture() else { pictureFile.delete(); null }
        val account = reported.account.copy(picture = kept)
        val url = reported.pictureUrl ?: return account
        Thread {
            val picture = download(url)
            main.post {
                if (ticket != generation || picture == null) return@post
                pictureFile.parentFile?.mkdirs()
                val temporary = File(pictureFile.parentFile, "account-picture.tmp")
                if (runCatching { temporary.writeBytes(picture) }.isSuccess && temporary.renameTo(pictureFile)) {
                    readPicture()?.let { onPicture(account.copy(picture = it)) }
                } else temporary.delete()
            }
        }.apply { name = "InstagramPicture"; isDaemon = true }.start()
        return account
    }

    fun clear() {
        generation++
        preferences.edit { clear() }
        pictureFile.delete()
    }

    private fun readPicture(): ImageBitmap? =
        if (!pictureFile.isFile || pictureFile.length() > MAX_PICTURE_BYTES) null
        else runCatching { BitmapFactory.decodeFile(pictureFile.path)?.asImageBitmap() }.getOrNull()

    /** The picture's bytes when they are a decodable image of a sensible size, else null. */
    private fun download(url: String): ByteArray? = try {
        val connection = URL(url).openConnection() as HttpURLConnection
        try {
            connection.instanceFollowRedirects = false
            connection.connectTimeout = 10_000
            connection.readTimeout = 10_000
            if (connection.responseCode != 200 || connection.contentLengthLong > MAX_PICTURE_BYTES) null
            else connection.inputStream.use { input ->
                val out = ByteArrayOutputStream()
                val buffer = ByteArray(8_192)
                while (true) {
                    val read = input.read(buffer)
                    if (read < 0) break
                    out.write(buffer, 0, read)
                    if (out.size() > MAX_PICTURE_BYTES) return@use null
                }
                out.toByteArray().takeIf { bytes ->
                    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
                    bounds.outWidth in 1..2_048 && bounds.outHeight in 1..2_048
                }
            }
        } finally {
            connection.disconnect()
        }
    } catch (_: Exception) { null }

    private companion object {
        const val FILE_NAME = "instagram_account"
        const val KEY_USERNAME = "username"
        const val KEY_FULL_NAME = "full_name"
        const val MAX_PICTURE_BYTES = 1_048_576L
    }
}
