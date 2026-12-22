package com.streammydrone.app

import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.net.SocketTimeoutException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class KickChatTest {
    // A message as Kick's Pusher sent it on 2026-12-22, shortened: the data is a JSON string.
    private val message = """{"event":"App\\Events\\ChatMessageEvent","data":"{\"id\":\"5f0f9a1e-2c4b-4d39-9d0e-1b2c3d4e5f60\",""" +
        """\"chatroom_id\":11677377,\"content\":\"selam [emote:5882722:BANG] dostlar\",\"type\":\"message\",""" +
        """\"created_at\":\"2026-12-22T10:15:30+00:00\",\"sender\":{\"id\":42,\"username\":\"DronFan\",\"slug\":\"dronfan\",""" +
        """\"identity\":{\"color\":\"#E9113C\",\"badges\":[]}}}","channel":"chatrooms.11677377.v2"}"""

    @Test
    fun readsAChatMessageAndNamesItsEmotes() {
        val event = (parseKickPusherMessage(message) as KickPusherEvent.Chat).event as ChatEvent.Message
        assertEquals(LiveComment("kick:5f0f9a1e-2c4b-4d39-9d0e-1b2c3d4e5f60", "DronFan", "selam BANG dostlar", 1_797_934_530L), event.comment)
        assertEquals("42", event.userId)
    }

    @Test
    fun readsPusherControlAndModeration() {
        assertEquals(KickPusherEvent.Connected(120),
            parseKickPusherMessage("""{"event":"pusher:connection_established","data":"{\"socket_id\":\"1.2\",\"activity_timeout\":120}"}"""))
        assertEquals(KickPusherEvent.Ping, parseKickPusherMessage("""{"event":"pusher:ping","data":{}}"""))
        assertEquals(KickPusherEvent.Failed(4201), parseKickPusherMessage("""{"event":"pusher:error","data":{"code":4201,"message":"x"}}"""))
        assertEquals(KickPusherEvent.Chat(ChatEvent.Deleted("kick:m1")),
            parseKickPusherMessage("""{"event":"App\\Events\\MessageDeletedEvent","data":"{\"id\":\"e1\",\"message\":{\"id\":\"m1\"}}"}"""))
        assertEquals(KickPusherEvent.Chat(ChatEvent.Cleared("42")),
            parseKickPusherMessage("""{"event":"App\\Events\\UserBannedEvent","data":"{\"id\":\"e2\",\"user\":{\"id\":42,\"username\":\"x\"}}"}"""))
        assertEquals(KickPusherEvent.Chat(ChatEvent.Cleared(null)),
            parseKickPusherMessage("""{"event":"App\\Events\\ChatroomClearEvent","data":"{\"id\":\"e3\"}"}"""))
        assertNull(parseKickPusherMessage("""{"event":"pusher_internal:subscription_succeeded","data":"{}"}"""))
        assertNull(parseKickPusherMessage("not json"))
    }

    @Test
    fun dropsEmptyMessages() {
        assertNull(parseKickPusherMessage("""{"event":"App\\Events\\ChatMessageEvent","data":"{\"id\":\"m\",\"content\":\"  \"}"}"""))
    }

    /** Hands out the bytes in the given pieces, timing out between them like a 1 s read wake. */
    private class Pieces(pieces: List<ByteArray>) : InputStream() {
        private val left = ArrayDeque(pieces.flatMap { listOf(it, null) })
        override fun read(): Int = throw UnsupportedOperationException()
        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (left.isEmpty()) return -1
            val next = left.removeFirst() ?: throw SocketTimeoutException()
            next.copyInto(b, off)
            return next.size
        }
    }

    private fun frame(opcode: Int, payload: ByteArray, fin: Boolean = true): ByteArray {
        val out = ByteArrayOutputStream()
        out.write((if (fin) 0x80 else 0) or opcode)
        if (payload.size < 126) out.write(payload.size) else {
            out.write(126); out.write(payload.size shr 8); out.write(payload.size and 0xFF)
        }
        out.write(payload)
        return out.toByteArray()
    }

    @Test
    fun assemblesFramesAcrossTimeoutsAndAnswersPings() {
        val long = "x".repeat(300)
        val bytes = frame(0x1, "hel".toByteArray(), fin = false) + frame(0x0, "lo".toByteArray()) +
            frame(0x9, "p".toByteArray()) + frame(0x1, long.toByteArray()) + frame(0x8, byteArrayOf(0x03, 0xE8.toByte()))
        // Split mid-header and mid-payload: a timeout there must lose nothing.
        val input = Pieces(listOf(bytes.copyOfRange(0, 1), bytes.copyOfRange(1, 7), bytes.copyOfRange(7, 20), bytes.copyOfRange(20, bytes.size)))
        val output = ByteArrayOutputStream()
        val socket = KickWebSocket(input, output)
        fun next(): String? {
            while (true) {
                try { return socket.next() } catch (_: SocketTimeoutException) { }
            }
        }
        assertEquals("hello", next())
        assertEquals(long, next())
        assertNull(next())
        // The pong (and the close answer) went out masked.
        val sent = output.toByteArray()
        assertEquals(0x8A, sent[0].toInt() and 0xFF)
        assertEquals(0x81, sent[1].toInt() and 0xFF)
        val mask = sent.copyOfRange(2, 6)
        assertEquals('p'.code, sent[6].toInt() xor mask[0].toInt())
        assertTrue(sent.size > 7)
    }

    @Test
    fun findsTheChatroomAndPusherApp() {
        val transport = KickTransport { method, url, body, _, headers ->
            when (url) {
                "https://kick.com/api/v2/channels/maherco" -> KickResponse(200, """{"id":11853347,"slug":"maherco","chatroom":{"id":11677377}}""")
                "https://web.kick.com/api/v1/realtime/channels/11853347/chat/connection" -> {
                    assertEquals("POST", method)
                    assertEquals("web", headers["x-app-platform"])
                    assertTrue(body!!.contains("pusher"))
                    KickResponse(200, """{"data":{"connections":[{"credentials":{"app_key":"abcdef0123456789","cluster":"eu"},"provider":"pusher"}],"mode":"websocket"}}""")
                }
                else -> KickResponse(404, "")
            }
        }
        val room = kickChatroom(transport, "maherco")
        assertEquals(11_853_347L, room.channelId)
        assertEquals(11_677_377L, room.chatroomId)
        val pusher = kickPusher(transport, room.channelId)
        assertEquals("abcdef0123456789", pusher.key)
        assertEquals("ws-eu.pusher.com", pusher.host)
        // Kick not answering falls back to the app it used on 2026-12-22.
        assertEquals("ws-us2.pusher.com", kickPusher({ _, _, _, _, _ -> KickResponse(500, "") }, 1).host)
    }
}
