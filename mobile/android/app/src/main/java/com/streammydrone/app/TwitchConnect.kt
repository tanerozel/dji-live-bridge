package com.streammydrone.app

import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URI
import java.net.URLEncoder
import kotlinx.coroutines.delay

/**
 * "Connect Twitch": Twitch's Device Code flow fetches the channel's stream key once.
 *
 * Twitch accepts only HTTPS redirect URLs, so the app cannot receive a login redirect. Instead it
 * opens Twitch's activate page (with the code filled in) and asks Twitch every few seconds whether
 * the user approved. Once the key is read the token is revoked: no Twitch login is kept, only the
 * key, encrypted like any other. The app is registered as a Public client, so it has no secret.
 */
internal const val TWITCH_CLIENT_ID = "os0aztvjxwsoczo8pg8siqzupjgbpr"
private const val TWITCH_SCOPE = "channel:read:stream_key"
private const val DEVICE_GRANT = "urn:ietf:params:oauth:grant-type:device_code"

internal val twitchConfigured: Boolean
    get() = TWITCH_CLIENT_ID.isNotBlank()

internal enum class TwitchFailure { DENIED, EXPIRED, STREAMING_BLOCKED, NETWORK, API }

internal class TwitchException(val failure: TwitchFailure) : Exception()

/** [userCode] is what the user types on twitch.tv/activate, on this phone or any other device. */
internal class TwitchDeviceCode(
    val deviceCode: String,
    val userCode: String,
    val verificationUri: String,
    val intervalSeconds: Int,
    val expiresInSeconds: Int,
)

/** Deliberately has no generated toString: the key stays out of logs. */
internal class TwitchStreamKey(val connection: TwitchConnection, val key: String)

/**
 * Public facts about the connected channel, kept with the profile to show the account and link to
 * the stream. The key itself is stored encrypted like any other; no Twitch login is kept.
 */
data class TwitchConnection(val login: String, val displayName: String) : KeyConnection {
    init {
        require(login.matches(TWITCH_LOGIN))
    }

    /** Where viewers watch; Twitch channels live at their login name. */
    val channelUrl: String get() = "https://www.twitch.tv/$login"

    internal fun toJson(): JSONObject = JSONObject().put("login", login).put("displayName", displayName)

    companion object {
        private val TWITCH_LOGIN = Regex("[a-z0-9_]{1,25}")

        internal fun fromJson(value: JSONObject): TwitchConnection =
            TwitchConnection(value.getString("login"), value.optString("displayName").ifBlank { value.getString("login") })
    }
}

/** A channel the app read the stream key from: Twitch or Kick. */
sealed interface KeyConnection

internal class TwitchResponse(val code: Int, val body: JSONObject)

/** Small injectable boundary, so the flow can be tested without a Twitch account. */
internal fun interface TwitchTransport {
    fun request(method: String, url: String, form: Map<String, String>, headers: Map<String, String>): TwitchResponse
}

internal class TwitchApi(private val transport: TwitchTransport, private val clientId: String = TWITCH_CLIENT_ID) {
    fun startDeviceFlow(): TwitchDeviceCode {
        val response = transport.request("POST", "https://id.twitch.tv/oauth2/device", mapOf("client_id" to clientId, "scopes" to TWITCH_SCOPE), emptyMap())
        if (response.code != 200) throw TwitchException(TwitchFailure.API)
        val body = response.body
        val uri = body.optString("verification_uri")
        if (!isTwitchPage(uri)) throw TwitchException(TwitchFailure.API)
        val deviceCode = body.optString("device_code").takeIf(String::isNotBlank) ?: throw TwitchException(TwitchFailure.API)
        return TwitchDeviceCode(deviceCode, body.optString("user_code"), uri, body.optInt("interval", 5), body.optInt("expires_in", 1800))
    }

    /** The access token, or null while the user has not answered yet ([slowDown] is called when Twitch asks to poll less). */
    fun pollToken(deviceCode: String, slowDown: () -> Unit = {}): String? {
        val response = transport.request(
            "POST", "https://id.twitch.tv/oauth2/token",
            mapOf("client_id" to clientId, "scopes" to TWITCH_SCOPE, "device_code" to deviceCode, "grant_type" to DEVICE_GRANT),
            emptyMap(),
        )
        if (response.code == 200) {
            return response.body.optString("access_token").takeIf(String::isNotBlank) ?: throw TwitchException(TwitchFailure.API)
        }
        return when (response.body.optString("message")) {
            "authorization_pending" -> null
            "slow_down" -> null.also { slowDown() }
            // Declined, expired or already used: this code will never be approved.
            else -> throw TwitchException(if (response.code in 400..499) TwitchFailure.DENIED else TwitchFailure.API)
        }
    }

    /** Checks whose token it is and that it may read the key, then reads the key. */
    fun streamKey(token: String): TwitchStreamKey {
        val validation = transport.request("GET", "https://id.twitch.tv/oauth2/validate", emptyMap(), mapOf("Authorization" to "OAuth $token"))
        if (validation.code != 200) throw TwitchException(TwitchFailure.DENIED)
        val user = validation.body
        val userId = user.optString("user_id")
        val scopes = user.optJSONArray("scopes")?.let { list -> List(list.length()) { list.optString(it) } }.orEmpty()
        if (userId.isBlank() || user.optString("client_id") != clientId || TWITCH_SCOPE !in scopes) throw TwitchException(TwitchFailure.DENIED)

        val response = transport.request(
            "GET", "https://api.twitch.tv/helix/streams/key?broadcaster_id=${URLEncoder.encode(userId, "UTF-8")}", emptyMap(),
            mapOf("Authorization" to "Bearer $token", "Client-Id" to clientId),
        )
        when (response.code) {
            200 -> Unit
            401 -> throw TwitchException(TwitchFailure.DENIED)
            // The account must finish Twitch's own steps (e.g. verify a phone or e-mail) before it may stream.
            403 -> throw TwitchException(TwitchFailure.STREAMING_BLOCKED)
            else -> throw TwitchException(TwitchFailure.API)
        }
        val key = response.body.optJSONArray("data")?.optJSONObject(0)?.optString("stream_key").orEmpty()
        if (key.isBlank()) throw TwitchException(TwitchFailure.API)
        val login = user.optString("login").lowercase()
        val connection = try {
            TwitchConnection(login, displayName(token, userId) ?: login)
        } catch (_: IllegalArgumentException) {
            throw TwitchException(TwitchFailure.API)
        }
        return TwitchStreamKey(connection, key)
    }

    /** The channel's name as written on Twitch ("DronePilot"); only for showing, so a failure is not one. */
    private fun displayName(token: String, userId: String): String? = try {
        val response = transport.request(
            "GET", "https://api.twitch.tv/helix/users?id=${URLEncoder.encode(userId, "UTF-8")}", emptyMap(),
            mapOf("Authorization" to "Bearer $token", "Client-Id" to clientId),
        )
        response.body.optJSONArray("data")?.optJSONObject(0)?.optString("display_name")
            ?.takeIf { response.code == 200 && it.isNotBlank() && it.length <= 50 }
    } catch (_: Exception) {
        null
    }

    fun revoke(token: String) {
        transport.request("POST", "https://id.twitch.tv/oauth2/revoke", mapOf("client_id" to clientId, "token" to token), emptyMap())
    }
}

/** Only Twitch's own HTTPS pages are opened. */
internal fun isTwitchPage(url: String): Boolean {
    val uri = try { URI(url) } catch (_: Exception) { return false }
    val host = uri.host?.lowercase() ?: return false
    return uri.scheme == "https" && (host == "twitch.tv" || host.endsWith(".twitch.tv"))
}

/**
 * The whole connection. [open] shows Twitch's activate page; then Twitch is asked every few
 * seconds until the user approves, declines or the code expires. Closing the page does not stop
 * it: the code may still be entered in a browser or on another device. Blocking calls; run off
 * the main thread, cancel the coroutine to give up.
 */
internal suspend fun connectTwitch(
    api: TwitchApi,
    open: suspend (TwitchDeviceCode) -> Unit,
    nowMillis: () -> Long = System::currentTimeMillis,
    sleep: suspend (Long) -> Unit = { delay(it) },
): TwitchStreamKey {
    val code = api.startDeviceFlow()
    open(code)
    val deadline = nowMillis() + code.expiresInSeconds.coerceIn(60, 1800) * 1000L
    var interval = code.intervalSeconds.coerceIn(1, 30)
    var token: String? = null
    while (token == null) {
        sleep(interval * 1000L)
        if (nowMillis() > deadline) throw TwitchException(TwitchFailure.EXPIRED)
        token = try {
            api.pollToken(code.deviceCode) { interval = (interval + 5).coerceAtMost(30) }
        } catch (failure: TwitchException) {
            // A dropped connection while the user is on Twitch's page is worth another try.
            if (failure.failure == TwitchFailure.NETWORK) null else throw failure
        }
    }
    try {
        return api.streamKey(token)
    } finally {
        // The key is all the app keeps; the token is useless afterwards.
        runCatching { api.revoke(token) }
    }
}

internal class HttpsTwitchTransport : TwitchTransport {
    override fun request(method: String, url: String, form: Map<String, String>, headers: Map<String, String>): TwitchResponse {
        val connection = URI(url).toURL().openConnection() as HttpURLConnection
        try {
            connection.requestMethod = method
            // Never follow a redirect with the token.
            connection.instanceFollowRedirects = false
            connection.useCaches = false
            connection.connectTimeout = 15_000
            connection.readTimeout = 15_000
            connection.setRequestProperty("Accept", "application/json")
            headers.forEach { (name, value) -> connection.setRequestProperty(name, value) }
            if (form.isNotEmpty()) {
                val encoded = form.entries.joinToString("&") { (key, value) ->
                    "${URLEncoder.encode(key, "UTF-8")}=${URLEncoder.encode(value, "UTF-8")}"
                }
                connection.doOutput = true
                connection.setRequestProperty("Content-Type", "application/x-www-form-urlencoded; charset=UTF-8")
                connection.outputStream.use { it.write(encoded.toByteArray(Charsets.UTF_8)) }
            }
            val code = connection.responseCode
            val raw = (if (code in 200..299) connection.inputStream else connection.errorStream)?.use { input ->
                val bytes = ByteArrayOutputStream()
                val buffer = ByteArray(8_192)
                while (true) {
                    val count = input.read(buffer)
                    if (count < 0) break
                    if (bytes.size() + count > 262_144) throw TwitchException(TwitchFailure.API)
                    bytes.write(buffer, 0, count)
                }
                bytes.toString("UTF-8")
            }.orEmpty()
            val body = if (raw.isBlank()) JSONObject() else try { JSONObject(raw) } catch (_: Exception) { JSONObject() }
            return TwitchResponse(code, body)
        } catch (_: IOException) {
            // Neither the URL, token, response body nor exception text reaches logs or the UI.
            throw TwitchException(TwitchFailure.NETWORK)
        } finally {
            connection.disconnect()
        }
    }
}

internal fun twitchError(error: Throwable): UiText {
    if (error is DestinationProfileException) return error.text
    return uiText(when ((error as? TwitchException)?.failure) {
        TwitchFailure.DENIED -> R.string.twitch_error_denied
        TwitchFailure.EXPIRED -> R.string.twitch_error_expired
        TwitchFailure.STREAMING_BLOCKED -> R.string.twitch_error_streaming
        TwitchFailure.NETWORK -> R.string.twitch_error_network
        else -> R.string.twitch_error_api
    })
}
