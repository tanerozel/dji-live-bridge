package com.streammydrone.app

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.Socket
import java.net.SocketTimeoutException
import java.security.MessageDigest
import java.security.SecureRandom
import java.time.OffsetDateTime
import java.util.Base64
import java.util.UUID
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import org.json.JSONObject

/*
 * A Kick channel's chat, read-only, for the pilot's screen. Kick's official API delivers chat only
 * to a server (webhooks) and the app has none, so it reads chat the way kick.com's own page does:
 * anonymously, over Pusher. Kick does not document that way in; if it ever stops working the
 * comments only go quiet: nothing here can touch the broadcast.
 */

/** Kick's page asks for its Pusher key; these are what it answered on 2026-12-22, used if asking fails. */
private const val KICK_PUSHER_KEY = "34bf7a0ff419a2a775b9"
private const val KICK_PUSHER_CLUSTER = "us2"

private const val KICK_READ_WAKE_MS = 1_000

/** A frame larger than this is not chat; the connection is dropped rather than buffered. */
private const val KICK_FRAME_MAX_BYTES = 262_144

/** Where a channel's chat lives: Kick's channel id and the id of its chat room. */
internal class KickChatroom(val channelId: Long, val chatroomId: Long)

internal class KickPusher(val key: String, val cluster: String) {
    init {
        require(key.matches(Regex("[A-Za-z0-9]{8,64}")) && cluster.matches(Regex("[a-z0-9-]{1,32}")))
    }

    val host: String get() = "ws-$cluster.pusher.com"
}

internal sealed interface KickPusherEvent {
    /** Pusher's welcome; [activityTimeoutSeconds] is how long it waits before asking for a ping. */
    data class Connected(val activityTimeoutSeconds: Int) : KickPusherEvent
    data object Ping : KickPusherEvent
    /** Pusher refused or is going away; 4200–4299 mean "connect again". */
    data class Failed(val code: Int?) : KickPusherEvent
    data class Chat(val event: ChatEvent) : KickPusherEvent
}

private val KICK_EMOTE = Regex("""\[emote:\d+:([^\]]{0,100})\]""")

/** One Pusher message from Kick's chat, or null for the ones the app has no use for. */
internal fun parseKickPusherMessage(text: String): KickPusherEvent? {
    val root = runCatching { JSONObject(text) }.getOrNull() ?: return null
    val name = root.optString("event")
    // Pusher sends each event's data as a JSON string inside the JSON.
    fun data(): JSONObject? = when (val value = root.opt("data")) {
        is JSONObject -> value
        is String -> runCatching { JSONObject(value) }.getOrNull()
        else -> null
    }
    return when (name) {
        "pusher:connection_established" -> KickPusherEvent.Connected(data()?.optInt("activity_timeout", 120)?.coerceIn(10, 600) ?: 120)
        "pusher:ping" -> KickPusherEvent.Ping
        "pusher:error" -> KickPusherEvent.Failed(data()?.let { if (it.has("code") && !it.isNull("code")) it.optInt("code") else null })
        "App\\Events\\ChatMessageEvent" -> {
            val body = data() ?: return null
            val id = body.optString("id").takeIf { it.isNotBlank() && it.length <= 120 } ?: return null
            val message = KICK_EMOTE.replace(body.optString("content")) { it.groupValues[1] }
                .trim().take(FACEBOOK_COMMENT_MAX_CHARS)
            if (message.isEmpty()) return null
            val sender = body.optJSONObject("sender")
            val writer = sender?.optString("username")?.trim()?.takeIf(String::isNotEmpty)
            val userId = sender?.opt("id")?.toString()?.takeIf { it.isNotEmpty() && it != "null" }
            KickPusherEvent.Chat(ChatEvent.Message(LiveComment("kick:$id", writer, message, kickTime(body.optString("created_at"))), userId))
        }
        "App\\Events\\MessageDeletedEvent" -> {
            val id = data()?.optJSONObject("message")?.optString("id")?.takeIf(String::isNotBlank) ?: return null
            KickPusherEvent.Chat(ChatEvent.Deleted("kick:$id"))
        }
        "App\\Events\\UserBannedEvent" -> {
            val userId = data()?.optJSONObject("user")?.opt("id")?.toString()?.takeIf { it.isNotEmpty() && it != "null" } ?: return null
            KickPusherEvent.Chat(ChatEvent.Cleared(userId))
        }
        "App\\Events\\ChatroomClearEvent" -> KickPusherEvent.Chat(ChatEvent.Cleared(null))
        else -> null
    }
}

/** Kick's created_at, e.g. 2026-12-22T10:15:30+00:00, in seconds since 1970; now if unreadable. */
internal fun kickTime(value: String): Long = try {
    OffsetDateTime.parse(value).toEpochSecond()
} catch (_: Exception) {
    System.currentTimeMillis() / 1000
}

/** The channel's chat room, from the same address kick.com's own page reads. */
internal fun kickChatroom(transport: KickTransport, slug: String): KickChatroom {
    require(slug.matches(KickConnection.KICK_SLUG))
    val response = transport.request("GET", "https://kick.com/api/v2/channels/$slug", null, null, emptyMap())
    if (response.code != 200) throw KickException(KickFailure.API)
    val body = response.json()
    val channelId = body.optLong("id", -1)
    val chatroomId = body.optJSONObject("chatroom")?.optLong("id", -1) ?: -1
    if (channelId <= 0 || chatroomId <= 0) throw KickException(KickFailure.API)
    return KickChatroom(channelId, chatroomId)
}

/** The Pusher app kick.com's page is told to use; the known one when Kick does not say. */
internal fun kickPusher(transport: KickTransport, channelId: Long): KickPusher {
    val answer = runCatching {
        val body = JSONObject()
            .put("client", JSONObject().put("id", UUID.randomUUID().toString()).put("type", "web"))
            .put("capabilities", JSONObject().put("accepted_providers", org.json.JSONArray().put(JSONObject().put("provider", "pusher"))))
        val response = transport.request(
            "POST", "https://web.kick.com/api/v1/realtime/channels/$channelId/chat/connection",
            body.toString(), "application/json", mapOf("x-app-platform" to "web"),
        )
        if (response.code != 200) return@runCatching null
        val connections = response.json().optJSONObject("data")?.optJSONArray("connections") ?: return@runCatching null
        (0 until connections.length()).asSequence().mapNotNull(connections::optJSONObject)
            .firstOrNull { it.optString("provider") == "pusher" }
            ?.optJSONObject("credentials")
            ?.let { KickPusher(it.optString("app_key"), it.optString("cluster")) }
    }.getOrNull()
    return answer ?: KickPusher(KICK_PUSHER_KEY, KICK_PUSHER_CLUSTER)
}

/**
 * Just enough of a WebSocket client (RFC 6455) for Pusher's small text messages. Frames are
 * assembled from a buffer, so a read that times out loses nothing already received.
 */
internal class KickWebSocket(private val input: InputStream, private val output: OutputStream, private val random: SecureRandom = SecureRandom()) {
    private var pending = ByteArray(16_384)
    private var size = 0
    private val message = java.io.ByteArrayOutputStream()
    private val buffer = ByteArray(8_192)

    /** The next text message, or null once the server closed. May throw SocketTimeoutException. */
    fun next(): String? {
        while (true) {
            val frame = takeFrame()
            if (frame == null) {
                val count = input.read(buffer)
                if (count < 0) return null
                append(buffer, count)
                continue
            }
            val (fin, opcode, payload) = frame
            when (opcode) {
                0x0, 0x1 -> {
                    message.write(payload)
                    if (message.size() > KICK_FRAME_MAX_BYTES) throw IOException("message too long")
                    if (fin) {
                        val text = message.toString(Charsets.UTF_8.name())
                        message.reset()
                        return text
                    }
                }
                0x8 -> {
                    runCatching { send(0x8, payload.copyOf(minOf(payload.size, 2))) }
                    return null
                }
                0x9 -> send(0xA, payload)
                else -> Unit
            }
        }
    }

    fun sendText(text: String) = send(0x1, text.toByteArray(Charsets.UTF_8))

    fun close() = runCatching { send(0x8, byteArrayOf(0x03, 0xE8.toByte())) }

    /** Every frame a client sends is masked. */
    private fun send(opcode: Int, payload: ByteArray) {
        val header = java.io.ByteArrayOutputStream()
        header.write(0x80 or opcode)
        when {
            payload.size < 126 -> header.write(0x80 or payload.size)
            payload.size < 65_536 -> {
                header.write(0x80 or 126)
                header.write(payload.size shr 8)
                header.write(payload.size and 0xFF)
            }
            else -> throw IOException("frame too long")
        }
        val mask = ByteArray(4).also(random::nextBytes)
        header.write(mask)
        val masked = ByteArray(payload.size) { (payload[it].toInt() xor mask[it % 4].toInt()).toByte() }
        synchronized(output) {
            output.write(header.toByteArray())
            output.write(masked)
            output.flush()
        }
    }

    private fun append(bytes: ByteArray, count: Int) {
        if (size + count > pending.size) {
            if (size + count > KICK_FRAME_MAX_BYTES + 16) throw IOException("frame too long")
            pending = pending.copyOf(maxOf(pending.size * 2, size + count))
        }
        System.arraycopy(bytes, 0, pending, size, count)
        size += count
    }

    private fun takeFrame(): Triple<Boolean, Int, ByteArray>? {
        if (size < 2) return null
        val first = pending[0].toInt() and 0xFF
        val second = pending[1].toInt() and 0xFF
        var offset = 2
        var length = (second and 0x7F).toLong()
        if (length == 126L) {
            if (size < 4) return null
            length = ((pending[2].toInt() and 0xFF) shl 8 or (pending[3].toInt() and 0xFF)).toLong()
            offset = 4
        } else if (length == 127L) {
            if (size < 10) return null
            length = 0
            for (index in 2 until 10) length = (length shl 8) or (pending[index].toLong() and 0xFF)
            offset = 10
        }
        if (length > KICK_FRAME_MAX_BYTES) throw IOException("frame too long")
        val maskKey = if (second and 0x80 != 0) {
            if (size < offset + 4) return null
            pending.copyOfRange(offset, offset + 4).also { offset += 4 }
        } else null
        val end = offset + length.toInt()
        if (size < end) return null
        val payload = pending.copyOfRange(offset, end)
        if (maskKey != null) for (index in payload.indices) payload[index] = (payload[index].toInt() xor maskKey[index % 4].toInt()).toByte()
        System.arraycopy(pending, end, pending, 0, size - end)
        size -= end
        return Triple(first and 0x80 != 0, first and 0x0F, payload)
    }

    companion object {
        /** Opens the TLS socket and upgrades it; the certificate must be the host's own. */
        fun connect(host: String, path: String): Pair<SSLSocket, KickWebSocket> {
            val plain = Socket()
            try {
                plain.connect(InetSocketAddress(host, 443), 15_000)
                val socket = (SSLSocketFactory.getDefault() as SSLSocketFactory).createSocket(plain, host, 443, true) as SSLSocket
                socket.sslParameters = socket.sslParameters.apply { endpointIdentificationAlgorithm = "HTTPS" }
                socket.soTimeout = 15_000
                socket.startHandshake()
                val random = SecureRandom()
                val key = Base64.getEncoder().encodeToString(ByteArray(16).also(random::nextBytes))
                val request = "GET $path HTTP/1.1\r\nHost: $host\r\nUpgrade: websocket\r\nConnection: Upgrade\r\n" +
                    "Sec-WebSocket-Key: $key\r\nSec-WebSocket-Version: 13\r\nOrigin: https://kick.com\r\n\r\n"
                socket.outputStream.write(request.toByteArray(Charsets.US_ASCII))
                socket.outputStream.flush()
                // The handshake answer, byte by byte so nothing after it is swallowed.
                val head = StringBuilder()
                while (!head.endsWith("\r\n\r\n")) {
                    val byte = socket.inputStream.read()
                    if (byte < 0 || head.length > 8_192) throw IOException("bad handshake")
                    head.append(byte.toChar())
                }
                val lines = head.split("\r\n")
                if (lines.first().split(' ').getOrNull(1) != "101") throw IOException("refused")
                val expected = Base64.getEncoder().encodeToString(
                    MessageDigest.getInstance("SHA-1").digest("${key}258EAFA5-E914-47DA-95CA-C5AB0DC85B11".toByteArray(Charsets.US_ASCII)),
                )
                val accept = lines.firstOrNull { it.startsWith("sec-websocket-accept:", ignoreCase = true) }?.substringAfter(':')?.trim()
                if (accept != expected) throw IOException("bad handshake")
                return socket to KickWebSocket(socket.inputStream, socket.outputStream, random)
            } catch (failure: Exception) {
                runCatching { plain.close() }
                throw failure
            }
        }
    }
}

/**
 * Reads [slug]'s chat until Kick closes the connection, handing each event to [onEvent] in
 * [eventContext], the main thread unless a test says otherwise. Throws on network failures;
 * cancel to stop.
 */
internal suspend fun readKickChat(
    slug: String,
    transport: KickTransport = HttpsKickTransport(),
    eventContext: CoroutineContext = Dispatchers.Main,
    onEvent: (ChatEvent) -> Unit,
) = withContext(Dispatchers.IO) {
    val room = kickChatroom(transport, slug)
    val pusher = kickPusher(transport, room.channelId)
    val (socket, websocket) = KickWebSocket.connect(pusher.host, "/app/${pusher.key}?protocol=7&client=js&version=8.4.0&flash=false")
    socket.use {
        socket.soTimeout = KICK_READ_WAKE_MS
        var activityTimeoutMs = 120_000L
        var heardAt = System.currentTimeMillis()
        var pingedAt = 0L
        try {
            while (true) {
                ensureActive()
                val text = try {
                    websocket.next() ?: return@use
                } catch (_: SocketTimeoutException) {
                    val now = System.currentTimeMillis()
                    // Pusher wants a ping after its activity timeout and drops a client that does not answer.
                    if (pingedAt == 0L && now - heardAt > activityTimeoutMs) {
                        websocket.sendText("""{"event":"pusher:ping","data":{}}""")
                        pingedAt = now
                    } else if (pingedAt != 0L && now - pingedAt > 30_000L) {
                        throw IOException("Kick chat went silent")
                    }
                    continue
                }
                heardAt = System.currentTimeMillis()
                pingedAt = 0L
                when (val event = parseKickPusherMessage(text)) {
                    null -> Unit
                    is KickPusherEvent.Connected -> {
                        activityTimeoutMs = event.activityTimeoutSeconds * 1_000L
                        websocket.sendText(
                            JSONObject().put("event", "pusher:subscribe")
                                .put("data", JSONObject().put("auth", "").put("channel", "chatrooms.${room.chatroomId}.v2"))
                                .toString(),
                        )
                    }
                    KickPusherEvent.Ping -> websocket.sendText("""{"event":"pusher:pong","data":{}}""")
                    is KickPusherEvent.Failed -> throw IOException("Pusher error ${event.code}")
                    is KickPusherEvent.Chat -> withContext(eventContext) { onEvent(event.event) }
                }
            }
        } finally {
            websocket.close()
        }
    }
}

/** Reads the channel's chat while the app is on screen and [enabled] is true. */
@Composable
internal fun rememberKickComments(connection: KickConnection, enabled: Boolean): ChatCommentsView {
    val lifecycle = LocalLifecycleOwner.current
    val view = remember(connection.slug) { ChatCommentsView() }
    LaunchedEffect(view, lifecycle, enabled) {
        if (!enabled) return@LaunchedEffect
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            var failures = 0
            while (true) {
                try {
                    readKickChat(connection.slug) { event ->
                        failures = 0
                        view.apply(event)
                    }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    failures += 1
                }
                delay(twitchReconnectDelayMs(failures))
            }
        }
    }
    return view
}
