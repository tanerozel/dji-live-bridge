package com.streammydrone.app

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.os.Bundle
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URI
import java.net.URLEncoder
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import org.json.JSONObject

/**
 * "Connect Kick": Kick's OAuth login (authorization code with PKCE) fetches the channel's stream
 * key once. Kick's token endpoint always asks for the client secret, and the app has no server,
 * so the secret ships inside the app (agreed 2026-12-22): someone who digs it out can only show
 * Kick's own consent page under this app's name. Once the key is read the token is revoked: no
 * Kick login is kept, only the key, encrypted like any other.
 *
 * The client ID and secret come from the Gradle properties kickClientId and kickClientSecret
 * (~/.gradle/gradle.properties) or KICK_CLIENT_ID / KICK_CLIENT_SECRET; never from the repo.
 */
/**
 * Kick only accepts https redirects, so it sends the login back to a page on the app's website
 * (site/kick-callback.html), which hands the code and state on to [KICK_APP_CALLBACK].
 */
internal const val KICK_REDIRECT_URI = "https://streammydrone.com/kick-callback.html"
internal const val KICK_APP_CALLBACK = "streammydrone://kick"
private const val KICK_SCOPES = "user:read channel:read streamkey:read"

internal val kickConfigured: Boolean
    get() = BuildConfig.KICK_CLIENT_ID.isNotBlank() && BuildConfig.KICK_CLIENT_SECRET.isNotBlank()

internal enum class KickFailure { DENIED, SETUP, NETWORK, API }

internal class KickException(val failure: KickFailure) : Exception()

/**
 * Public facts about the connected channel, kept with the profile to show the account, link to
 * the stream and read its chat. The key itself is stored encrypted like any other.
 */
data class KickConnection(val slug: String, val username: String) : KeyConnection {
    init {
        require(slug.matches(KICK_SLUG))
    }

    /** Where viewers watch; Kick channels live at their slug. */
    val channelUrl: String get() = "https://kick.com/$slug"

    internal fun toJson(): JSONObject = JSONObject().put("slug", slug).put("username", username)

    companion object {
        internal val KICK_SLUG = Regex("[a-z0-9_-]{1,64}")

        internal fun fromJson(value: JSONObject): KickConnection =
            KickConnection(value.getString("slug"), value.optString("username").ifBlank { value.getString("slug") })
    }
}

/** Deliberately has no generated toString: the key stays out of logs. */
internal class KickStreamKey(val connection: KickConnection, val serverUrl: String, val key: String)

/** One login attempt: the state that must come back and the PKCE verifier that proves it is ours. */
internal class KickLogin(val state: String, val verifier: String) {
    fun authorizeUrl(clientId: String): String {
        val challenge = Base64.getUrlEncoder().withoutPadding()
            .encodeToString(MessageDigest.getInstance("SHA-256").digest(verifier.toByteArray(Charsets.US_ASCII)))
        return "https://id.kick.com/oauth/authorize?" + formEncode(
            mapOf(
                "response_type" to "code",
                "client_id" to clientId,
                "redirect_uri" to KICK_REDIRECT_URI,
                "scope" to KICK_SCOPES,
                "code_challenge" to challenge,
                "code_challenge_method" to "S256",
                "state" to state,
            ),
        )
    }

    /** The code from Kick's redirect, after checking it answers this login. */
    fun code(callbackUrl: String): String {
        val uri = try { URI(callbackUrl) } catch (_: Exception) { throw KickException(KickFailure.API) }
        if ("${uri.scheme}://${uri.host}" != KICK_APP_CALLBACK) throw KickException(KickFailure.API)
        val query = parseQuery(uri.rawQuery.orEmpty())
        if (query["state"] != state) throw KickException(KickFailure.API)
        if (query["error"] != null) throw KickException(KickFailure.DENIED)
        return query["code"]?.takeIf(String::isNotBlank) ?: throw KickException(KickFailure.API)
    }

    companion object {
        fun create(random: SecureRandom = SecureRandom()): KickLogin {
            fun token(bytes: Int) = ByteArray(bytes).also(random::nextBytes)
                .let { Base64.getUrlEncoder().withoutPadding().encodeToString(it) }
            return KickLogin(state = token(24), verifier = token(48))
        }
    }
}

internal fun formEncode(values: Map<String, String>): String = values.entries.joinToString("&") { (key, value) ->
    "${URLEncoder.encode(key, "UTF-8")}=${URLEncoder.encode(value, "UTF-8").replace("+", "%20")}"
}

private fun parseQuery(raw: String): Map<String, String> = raw.split('&').filter(String::isNotEmpty).associate { part ->
    val key = part.substringBefore('=')
    val value = part.substringAfter('=', "")
    java.net.URLDecoder.decode(key, "UTF-8") to java.net.URLDecoder.decode(value, "UTF-8")
}

internal class KickResponse(val code: Int, val body: String) {
    fun json(): JSONObject = try { JSONObject(body) } catch (_: Exception) { throw KickException(KickFailure.API) }
}

/** Small injectable boundary, so the flow can be tested without a Kick account. */
internal fun interface KickTransport {
    fun request(method: String, url: String, body: String?, contentType: String?, headers: Map<String, String>): KickResponse
}

internal class KickApi(
    private val transport: KickTransport,
    private val clientId: String = BuildConfig.KICK_CLIENT_ID,
    private val clientSecret: String = BuildConfig.KICK_CLIENT_SECRET,
) {
    fun token(code: String, verifier: String): String {
        val response = transport.request(
            "POST", "https://id.kick.com/oauth/token",
            formEncode(
                mapOf(
                    "grant_type" to "authorization_code",
                    "client_id" to clientId,
                    "client_secret" to clientSecret,
                    "redirect_uri" to KICK_REDIRECT_URI,
                    "code_verifier" to verifier,
                    "code" to code,
                ),
            ),
            FORM, emptyMap(),
        )
        if (response.code == 400 || response.code == 401) throw KickException(KickFailure.DENIED)
        if (response.code != 200) throw KickException(KickFailure.API)
        return response.json().optString("access_token").takeIf(String::isNotBlank) ?: throw KickException(KickFailure.API)
    }

    /** The signed-in user's channel, with its stream URL and key. */
    fun streamKey(token: String): KickStreamKey {
        val auth = mapOf("Authorization" to "Bearer $token")
        val channels = transport.request("GET", "https://api.kick.com/public/v1/channels", null, null, auth)
        if (channels.code == 401 || channels.code == 403) throw KickException(KickFailure.DENIED)
        if (channels.code != 200) throw KickException(KickFailure.API)
        val channel = channels.json().optJSONArray("data")?.optJSONObject(0) ?: throw KickException(KickFailure.API)
        val slug = channel.optString("slug").lowercase().takeIf { it.matches(KickConnection.KICK_SLUG) }
            ?: throw KickException(KickFailure.API)
        val stream = channel.optJSONObject("stream") ?: throw KickException(KickFailure.API)
        val key = stream.optString("key").takeIf(String::isNotBlank) ?: throw KickException(KickFailure.API)
        val serverUrl = kickServerUrl(stream.optString("url"))
        // The name as the user wrote it; the slug is only the lowercase address.
        val name = runCatching {
            val users = transport.request("GET", "https://api.kick.com/public/v1/users", null, null, auth)
            if (users.code == 200) users.json().optJSONArray("data")?.optJSONObject(0)?.optString("name") else null
        }.getOrNull()?.trim()?.takeIf(String::isNotEmpty) ?: slug
        return KickStreamKey(KickConnection(slug, name), serverUrl, key)
    }

    fun revoke(token: String) {
        val basic = Base64.getEncoder().encodeToString("$clientId:$clientSecret".toByteArray(Charsets.UTF_8))
        transport.request(
            "POST", "https://id.kick.com/oauth/revoke",
            formEncode(mapOf("token" to token, "token_type_hint" to "access_token")),
            FORM, mapOf("Authorization" to "Basic $basic"),
        )
    }

    private companion object {
        const val FORM = "application/x-www-form-urlencoded; charset=UTF-8"
    }
}

/**
 * Kick hands out its ingest as "rtmps://<host>" or with the "/app" application; the relay puts the
 * key after the application, so a bare host gets Kick's usual one. Anything else falls back to the
 * address the app already knows.
 */
internal fun kickServerUrl(value: String): String {
    val default = DestinationKind.KICK.defaultServerUrl!!
    val uri = try { URI(value.trim()) } catch (_: Exception) { return default }
    if (uri.scheme != "rtmps" || uri.host.isNullOrBlank()) return default
    val port = if (uri.port > 0) uri.port else 443
    val path = uri.path.orEmpty().trimEnd('/').ifEmpty { "/app" }
    return "rtmps://${uri.host}:$port$path"
}

/** Reads the key with a code from Kick's redirect, then revokes the token. Blocking calls. */
internal fun connectKick(api: KickApi, login: KickLogin, callbackUrl: String): KickStreamKey {
    val token = api.token(login.code(callbackUrl), login.verifier)
    try {
        return api.streamKey(token)
    } finally {
        // The key is all the app keeps; the token is useless afterwards.
        runCatching { api.revoke(token) }
    }
}

/** Kick's login in a Custom Tab, which shares the browser's Kick login; main thread only. */
internal object KickLoginFlow {
    var pending: KickLogin? = null
        private set
    /** The redirect Kick sent back, until the editor takes it. */
    var callback by mutableStateOf<String?>(null)
        private set

    /** False when no browser could open the login. */
    fun start(context: Context): Boolean {
        val login = KickLogin.create()
        callback = null
        pending = login
        return try {
            openInApp(context, login.authorizeUrl(BuildConfig.KICK_CLIENT_ID))
            true
        } catch (_: Exception) {
            pending = null
            false
        }
    }

    fun receive(url: String) {
        if (pending != null) callback = url
    }

    /** Ends the open login; the redirect is null when it was abandoned. */
    fun finish(): Pair<KickLogin, String?>? {
        val login = pending ?: return null
        val url = callback
        pending = null
        callback = null
        return login to url
    }
}

/** Receives streammydrone://kick from the Custom Tab and returns to the app, closing the tab. */
class KickRedirectActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        intent?.data?.let { KickLoginFlow.receive(it.toString()) }
        startActivity(Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP))
        finish()
    }
}

private val KICK_HOSTS = setOf("id.kick.com", "api.kick.com", "kick.com", "web.kick.com")

internal class HttpsKickTransport : KickTransport {
    override fun request(method: String, url: String, body: String?, contentType: String?, headers: Map<String, String>): KickResponse {
        val uri = URI(url)
        if (uri.scheme != "https" || uri.host !in KICK_HOSTS) throw KickException(KickFailure.API)
        val connection = uri.toURL().openConnection() as HttpURLConnection
        try {
            connection.requestMethod = method
            // Never follow a redirect with the token or the secret.
            connection.instanceFollowRedirects = false
            connection.useCaches = false
            connection.connectTimeout = 15_000
            connection.readTimeout = 15_000
            connection.setRequestProperty("Accept", "application/json")
            headers.forEach { (name, value) -> connection.setRequestProperty(name, value) }
            if (body != null) {
                connection.doOutput = true
                contentType?.let { connection.setRequestProperty("Content-Type", it) }
                connection.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
            }
            val code = connection.responseCode
            val raw = (if (code in 200..299) connection.inputStream else connection.errorStream)?.use { input ->
                val bytes = ByteArrayOutputStream()
                val buffer = ByteArray(8_192)
                while (true) {
                    val count = input.read(buffer)
                    if (count < 0) break
                    if (bytes.size() + count > 1_048_576) throw KickException(KickFailure.API)
                    bytes.write(buffer, 0, count)
                }
                bytes.toString("UTF-8")
            }.orEmpty()
            return KickResponse(code, raw)
        } catch (_: IOException) {
            // Neither the URL, token, secret, body nor exception text reaches logs or the UI.
            throw KickException(KickFailure.NETWORK)
        } finally {
            connection.disconnect()
        }
    }
}

internal fun kickError(error: Throwable): UiText {
    if (error is DestinationProfileException) return error.text
    return uiText(when ((error as? KickException)?.failure) {
        KickFailure.DENIED -> R.string.kick_error_denied
        KickFailure.SETUP -> R.string.kick_error_setup
        KickFailure.NETWORK -> R.string.kick_error_network
        else -> R.string.kick_error_api
    })
}
