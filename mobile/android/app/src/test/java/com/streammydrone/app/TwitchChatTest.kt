package com.streammydrone.app

import java.io.ByteArrayInputStream
import java.io.InputStream
import java.net.SocketTimeoutException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TwitchChatTest {
    // Lines as Twitch sent them on 2026-12-22, shortened.
    private val message = "@badge-info=subscriber/17;badges=subscriber/12;color=#AE8EE5;display-name=EnroyJ;emotes=;" +
        "first-msg=0;flags=;id=3b9fc1cf-77b0-4e05-a75f-8b4b81514ef6;mod=0;room-id=71092938;subscriber=1;" +
        "tmi-sent-ts=1797956140110;turbo=0;user-id=88707193;user-type= :enroyj!enroyj@enroyj.tmi.twitch.tv PRIVMSG #xqc :coolWhiteT catKISS"

    @Test
    fun readsAChatMessage() {
        val event = parseTwitchChatLine("$message\r") as ChatEvent.Message
        assertEquals(LiveComment("twitch:3b9fc1cf-77b0-4e05-a75f-8b4b81514ef6", "EnroyJ", "coolWhiteT catKISS", 1_797_956_140L), event.comment)
        assertEquals("88707193", event.userId)
    }

    @Test
    fun keepsColonsInTheMessageAndUnescapesTags() {
        val line = "@display-name=;id=m1;reply-parent-msg-body=Chat\\sit's\\smine\\:\\sok;tmi-sent-ts=1000 " +
            ":pilot_fan!pilot_fan@pilot_fan.tmi.twitch.tv PRIVMSG #drone :@SeanxZona time: 12:30"
        val event = parseTwitchChatLine(line) as ChatEvent.Message
        // An empty display name falls back to the login.
        assertEquals(LiveComment("twitch:m1", "pilot_fan", "@SeanxZona time: 12:30", 1L), event.comment)
    }

    @Test
    fun unwrapsSlashMe() {
        val line = "@display-name=Ali;id=m2;tmi-sent-ts=2000 :ali!ali@ali.tmi.twitch.tv PRIVMSG #drone :\u0001ACTION waves\u0001"
        assertEquals("waves", (parseTwitchChatLine(line) as ChatEvent.Message).comment.message)
    }

    @Test
    fun readsServerCommands() {
        assertEquals(ChatEvent.Ping("tmi.twitch.tv"), parseTwitchChatLine("PING :tmi.twitch.tv"))
        assertEquals(ChatEvent.Reconnect, parseTwitchChatLine(":tmi.twitch.tv RECONNECT"))
        assertEquals(ChatEvent.Deleted("twitch:m1"),
            parseTwitchChatLine("@login=ali;room-id=;target-msg-id=m1;tmi-sent-ts=1 :tmi.twitch.tv CLEARMSG #drone :bad"))
        assertEquals(ChatEvent.Cleared("42"),
            parseTwitchChatLine("@ban-duration=600;room-id=1;target-user-id=42;tmi-sent-ts=1 :tmi.twitch.tv CLEARCHAT #drone :ali"))
        assertEquals(ChatEvent.Cleared(null), parseTwitchChatLine("@room-id=1;tmi-sent-ts=1 :tmi.twitch.tv CLEARCHAT #drone"))
    }

    @Test
    fun ignoresWhatIsNotChat() {
        assertNull(parseTwitchChatLine(":tmi.twitch.tv 001 justinfan123 :Welcome, GLHF!"))
        assertNull(parseTwitchChatLine(":justinfan123!justinfan123@justinfan123.tmi.twitch.tv JOIN #drone"))
        assertNull(parseTwitchChatLine("@id=m3 :a!a@a.tmi.twitch.tv PRIVMSG #drone :   "))
        assertNull(parseTwitchChatLine(":a!a@a.tmi.twitch.tv PRIVMSG #drone :no id"))
    }

    @Test
    fun moderatorsRemoveMessagesFromThePilotsList() {
        val view = ChatCommentsView()
        fun line(id: String, user: String) =
            parseTwitchChatLine("@display-name=$user;id=$id;tmi-sent-ts=1000;user-id=$user :$user!$user@$user.tmi.twitch.tv PRIVMSG #d :hi")!!
        view.apply(line("a", "1"))
        view.apply(line("b", "2"))
        view.apply(line("c", "1"))
        view.apply(line("b", "2"))
        assertEquals(listOf("twitch:a", "twitch:b", "twitch:c"), view.comments.map { it.id })
        view.apply(ChatEvent.Deleted("twitch:b"))
        assertEquals(listOf("twitch:a", "twitch:c"), view.comments.map { it.id })
        view.apply(ChatEvent.Cleared("1"))
        assertTrue(view.comments.isEmpty())
    }

    @Test
    fun aTimedOutReadLosesNothing() {
        // Half a line, a timeout, then the rest: the line arrives whole.
        val parts = ArrayDeque<Any>(listOf("PING :tm".toByteArray(), SocketTimeoutException(), "i.twitch.tv\r\nPI".toByteArray(), "NG :x\r\n".toByteArray()))
        val input = object : InputStream() {
            override fun read(): Int = throw UnsupportedOperationException()
            override fun read(b: ByteArray, off: Int, len: Int): Int {
                val part = parts.removeFirstOrNull() ?: return -1
                if (part is SocketTimeoutException) throw part
                part as ByteArray
                part.copyInto(b, off)
                return part.size
            }
        }
        val reader = TwitchLineReader(input)
        val first = try { reader.next() } catch (_: SocketTimeoutException) { reader.next() }
        assertEquals("PING :tmi.twitch.tv", first)
        assertEquals("PING :x", reader.next())
        assertNull(reader.next())
        assertNull(TwitchLineReader(ByteArrayInputStream(ByteArray(0))).next())
    }

    @Test
    fun reconnectsSlowerWhileTwitchRefuses() {
        assertEquals(2_000L, twitchReconnectDelayMs(0))
        assertEquals(4_000L, twitchReconnectDelayMs(2))
        assertEquals(60_000L, twitchReconnectDelayMs(10))
    }
}
