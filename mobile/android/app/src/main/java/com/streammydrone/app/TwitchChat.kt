package com.streammydrone.app

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.InetSocketAddress
import java.net.Socket
import java.net.SocketTimeoutException
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory
import kotlin.coroutines.CoroutineContext
import kotlin.random.Random
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

/*
 * A Twitch channel's chat, read-only, for the pilot's screen. Twitch's chat server lets anyone read
 * a channel under a "justinfan" name without logging in, so no Twitch login or token is kept for
 * it. Twitch does not document that way in; if it ever stops working the comments only go quiet:
 * nothing here can touch the broadcast.
 */
private const val TWITCH_CHAT_HOST = "irc.chat.twitch.tv"
private const val TWITCH_CHAT_PORT = 6697

/** A blocked read wakes this often to see whether the reading should stop. */
private const val TWITCH_READ_WAKE_MS = 1_000

/** Twitch pings about every five minutes; silence well beyond that means the connection is gone. */
private const val TWITCH_SILENCE_MS = 7 * 60_000L

/** A line longer than this is not chat; the connection is dropped rather than buffered without end. */
private const val TWITCH_LINE_MAX_BYTES = 16_384

/** Waits between reconnects: short at first, longer while Twitch keeps refusing. */
internal fun twitchReconnectDelayMs(failures: Int): Long = when {
    failures <= 0 -> 2_000L
    else -> (2_000L shl (failures - 1).coerceAtMost(5)).coerceAtMost(60_000L)
}

/** What a chat reader hands on: Twitch's, and Kick's for the parts they share. */
internal sealed interface ChatEvent {
    /** [userId] is Twitch's id of the writer, for removing their messages when a moderator does. */
    data class Message(val comment: LiveComment, val userId: String?) : ChatEvent
    /** A moderator deleted one message. */
    data class Deleted(val commentId: String) : ChatEvent
    /** A moderator removed one viewer's messages, or the whole chat when [userId] is null. */
    data class Cleared(val userId: String?) : ChatEvent
    data class Ping(val payload: String) : ChatEvent
    /** Twitch is about to restart this server; connect again. */
    data object Reconnect : ChatEvent
}

/** One line from Twitch's chat server, or null for the lines the app has no use for. */
internal fun parseTwitchChatLine(line: String): ChatEvent? {
    var rest = line.trimEnd('\r', '\n')
    var tags = emptyMap<String, String>()
    if (rest.startsWith("@")) {
        val end = rest.indexOf(' ').takeIf { it > 0 } ?: return null
        tags = rest.substring(1, end).split(';').associate { tag ->
            val equals = tag.indexOf('=')
            if (equals < 0) tag to "" else tag.substring(0, equals) to unescapeTwitchTag(tag.substring(equals + 1))
        }
        rest = rest.substring(end + 1)
    }
    var prefix = ""
    if (rest.startsWith(":")) {
        val end = rest.indexOf(' ').takeIf { it > 0 } ?: return null
        prefix = rest.substring(1, end)
        rest = rest.substring(end + 1)
    }
    val command = rest.substringBefore(' ')
    val params = rest.substringAfter(' ', "")
    val trailing = params.indexOf(" :").let { if (it >= 0) params.substring(it + 2) else if (params.startsWith(":")) params.substring(1) else null }
    return when (command) {
        "PING" -> ChatEvent.Ping(trailing ?: params)
        "RECONNECT" -> ChatEvent.Reconnect
        "PRIVMSG" -> {
            val id = tags["id"]?.takeIf { it.isNotBlank() && it.length <= 120 } ?: return null
            var message = trailing ?: return null
            // "/me waves" arrives wrapped as a CTCP ACTION.
            if (message.startsWith("\u0001ACTION ") && message.endsWith("\u0001")) {
                message = message.removePrefix("\u0001ACTION ").removeSuffix("\u0001")
            }
            message = message.trim().take(FACEBOOK_COMMENT_MAX_CHARS)
            if (message.isEmpty()) return null
            val login = prefix.substringBefore('!').takeIf(String::isNotEmpty)
            val name = tags["display-name"]?.trim()?.takeIf(String::isNotEmpty) ?: login
            val at = tags["tmi-sent-ts"]?.toLongOrNull()?.div(1000)?.coerceAtLeast(0L) ?: (System.currentTimeMillis() / 1000)
            ChatEvent.Message(LiveComment("twitch:$id", name, message, at), tags["user-id"]?.takeIf(String::isNotEmpty))
        }
        "CLEARMSG" -> tags["target-msg-id"]?.takeIf(String::isNotEmpty)?.let { ChatEvent.Deleted("twitch:$it") }
        "CLEARCHAT" -> ChatEvent.Cleared(tags["target-user-id"]?.takeIf(String::isNotEmpty))
        else -> null
    }
}

/** IRCv3 tag values escape ";", spaces and backslashes. */
private fun unescapeTwitchTag(value: String): String {
    if ('\\' !in value) return value
    val out = StringBuilder(value.length)
    var index = 0
    while (index < value.length) {
        val char = value[index]
        if (char == '\\' && index + 1 < value.length) {
            when (val next = value[index + 1]) {
                ':' -> out.append(';')
                's' -> out.append(' ')
                '\\' -> out.append('\\')
                'r' -> out.append('\r')
                'n' -> out.append('\n')
                else -> out.append(next)
            }
            index += 2
        } else {
            if (char != '\\') out.append(char)
            index += 1
        }
    }
    return out.toString()
}

/** Splits the stream into lines; a read that times out loses nothing already received. */
internal class TwitchLineReader(private val input: InputStream) {
    private val pending = ByteArrayOutputStream()
    private val buffer = ByteArray(8_192)
    private val ready = ArrayDeque<String>()

    /** The next line, or null when Twitch closed the connection. May throw SocketTimeoutException. */
    fun next(): String? {
        while (ready.isEmpty()) {
            val count = input.read(buffer)
            if (count < 0) return null
            for (index in 0 until count) {
                val byte = buffer[index]
                if (byte == '\n'.code.toByte()) {
                    ready.addLast(pending.toString(Charsets.UTF_8.name()).trimEnd('\r'))
                    pending.reset()
                } else {
                    pending.write(byte.toInt())
                    if (pending.size() > TWITCH_LINE_MAX_BYTES) throw IOException("line too long")
                }
            }
        }
        return ready.removeFirst()
    }
}

private fun openTwitchChatSocket(): SSLSocket {
    val plain = Socket()
    try {
        plain.connect(InetSocketAddress(TWITCH_CHAT_HOST, TWITCH_CHAT_PORT), 15_000)
        val socket = (SSLSocketFactory.getDefault() as SSLSocketFactory)
            .createSocket(plain, TWITCH_CHAT_HOST, TWITCH_CHAT_PORT, true) as SSLSocket
        // The certificate must be Twitch's own, not just any valid one.
        socket.sslParameters = socket.sslParameters.apply { endpointIdentificationAlgorithm = "HTTPS" }
        socket.soTimeout = 15_000
        socket.startHandshake()
        return socket
    } catch (failure: Exception) {
        runCatching { plain.close() }
        throw failure
    }
}

/**
 * Reads [channel]'s chat until Twitch closes the connection or asks for a reconnect, handing each
 * event to [onEvent] in [eventContext], the main thread unless a test says otherwise. Throws on
 * network failures; cancel to stop.
 */
internal suspend fun readTwitchChat(
    channel: String,
    eventContext: CoroutineContext = Dispatchers.Main,
    onEvent: (ChatEvent) -> Unit,
) = withContext(Dispatchers.IO) {
    // The login is checked when it is saved; never send anything else into the IRC line.
    require(channel.matches(Regex("[a-z0-9_]{1,25}")))
    openTwitchChatSocket().use { socket ->
        val output = socket.outputStream
        fun send(line: String) {
            output.write("$line\r\n".toByteArray(Charsets.UTF_8))
            output.flush()
        }
        send("CAP REQ :twitch.tv/tags twitch.tv/commands")
        send("NICK justinfan${Random.nextInt(10_000, 99_999)}")
        send("JOIN #$channel")
        socket.soTimeout = TWITCH_READ_WAKE_MS
        val lines = TwitchLineReader(socket.inputStream)
        var heardAt = System.currentTimeMillis()
        while (true) {
            ensureActive()
            val line = try {
                lines.next() ?: return@use
            } catch (_: SocketTimeoutException) {
                if (System.currentTimeMillis() - heardAt > TWITCH_SILENCE_MS) throw IOException("Twitch chat went silent")
                continue
            }
            heardAt = System.currentTimeMillis()
            when (val event = parseTwitchChatLine(line)) {
                null -> Unit
                is ChatEvent.Ping -> send("PONG :${event.payload}")
                ChatEvent.Reconnect -> return@use
                else -> withContext(eventContext) { onEvent(event) }
            }
        }
    }
}

/**
 * Viewers' messages in one connected Twitch or Kick channel's chat, for the pilot's screen only. The
 * broadcast itself is never touched, and nothing that fails here can stop it.
 */
@Stable
internal class ChatCommentsView {
    var comments by mutableStateOf<List<LiveComment>>(emptyList())
        private set
    /** Who wrote each shown message, for when a moderator removes a viewer's messages. */
    private val writers = HashMap<String, String>()

    fun apply(event: ChatEvent) {
        when (event) {
            is ChatEvent.Message -> {
                comments = mergeComments(comments, listOf(event.comment))
                event.userId?.let { writers[event.comment.id] = it }
                if (writers.size > comments.size * 2) writers.keys.retainAll(comments.mapTo(HashSet(), LiveComment::id))
            }
            is ChatEvent.Deleted -> comments = comments.filterNot { it.id == event.commentId }
            is ChatEvent.Cleared -> comments = if (event.userId == null) emptyList() else comments.filterNot { writers[it.id] == event.userId }
            else -> Unit
        }
    }
}

/** Reads the channel's chat while the app is on screen and [enabled] is true. */
@Composable
internal fun rememberTwitchComments(connection: TwitchConnection, enabled: Boolean): ChatCommentsView {
    val lifecycle = LocalLifecycleOwner.current
    val view = remember(connection.login) { ChatCommentsView() }
    LaunchedEffect(view, lifecycle, enabled) {
        if (!enabled) return@LaunchedEffect
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            var failures = 0
            while (true) {
                try {
                    readTwitchChat(connection.login) { event ->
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
