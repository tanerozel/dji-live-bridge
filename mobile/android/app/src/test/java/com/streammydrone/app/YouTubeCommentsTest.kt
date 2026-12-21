package com.streammydrone.app

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class YouTubeCommentsTest {
    private fun page(vararg ids: String, pollMs: Long = 0) =
        YouTubeChatPage(ids.map { LiveComment(it, null, "m", 1) }, "next", pollMs)

    @Test fun `status carries the chat of the broadcast`() {
        fun status(snippet: JSONObject) = YouTubeApi { _, _, _, _ ->
            JSONObject().put("items", JSONArray().put(JSONObject().put("id", "b").put("snippet", snippet.put("channelId", "c"))
                .put("contentDetails", JSONObject().put("boundStreamId", "s"))
                .put("status", JSONObject().put("lifeCycleStatus", "live").put("privacyStatus", "public"))))
        }.broadcastStatus("b", "c", "s")
        assertEquals("chat", status(JSONObject().put("liveChatId", "chat"))?.liveChatId)
        assertNull(status(JSONObject())?.liveChatId)
    }

    @Test fun `chat reads messages oldest first and skips events without text`() {
        var path = ""
        var query = emptyMap<String, String>()
        val result = YouTubeApi { _, requestPath, requestQuery, _ ->
            path = requestPath
            query = requestQuery
            JSONObject("""{"nextPageToken":"p2","pollingIntervalMillis":5000,"items":[
                {"id":"2","snippet":{"publishedAt":"2026-12-22T10:00:20.123456+00:00","hasDisplayContent":true,"displayMessage":" Süper "},"authorDetails":{"displayName":"@fan","profileImageUrl":"https://yt3.ggpht.com/a=s88"}},
                {"id":"1","snippet":{"publishedAt":"2026-12-22T10:00:10Z","displayMessage":"first"}},
                {"id":"3","snippet":{"publishedAt":"2026-12-22T10:00:30Z","hasDisplayContent":false,"displayMessage":"hidden"}},
                {"id":"4","snippet":{"publishedAt":"2026-12-22T10:00:40Z"}}]}""")
        }.chat("chat", "p1")
        assertEquals("youtube/v3/liveChat/messages", path)
        assertEquals("chat", query["liveChatId"])
        assertEquals("p1", query["pageToken"])
        assertEquals("p2", result.nextPageToken)
        assertEquals(5_000L, result.pollMs)
        assertEquals(listOf("youtube:1", "youtube:2"), result.comments.map { it.id })
        assertEquals(listOf(null, "@fan"), result.comments.map { it.name })
        assertEquals(listOf(null, "https://yt3.ggpht.com/a=s88"), result.comments.map { it.avatar })
        assertEquals("Süper", result.comments.last().message)
        assertEquals(10L, result.comments[1].at - result.comments[0].at)
    }

    @Test fun `viewer pictures come only from the platforms' own servers`() {
        assertEquals("https://scontent.cdninstagram.com/p.jpg?x=1", commentAvatarUrl("https://scontent.cdninstagram.com/p.jpg?x=1"))
        listOf(null, "", "http://yt3.ggpht.com/a", "https://example.com/a", "https://evilggpht.com/a", "https://yt3.ggpht.com@example.com/a", "not a url")
            .forEach { assertNull(commentAvatarUrl(it)) }
        assertEquals("F", commentInitial("@fan"))
        assertNull(commentInitial("@_"))
    }

    @Test fun `reads stay twenty seconds apart and slow down in a quiet chat`() {
        val view = YouTubeCommentsView().apply { open("chat") }
        assertEquals(0L, view.waitMs(1_000))
        view.reading(1_000)
        assertEquals(20_000L, view.waitMs(1_000))
        repeat(YOUTUBE_QUIET_READS - 1) { view.read(page(), 1_000) }
        assertEquals(20_000L, view.waitMs(1_000))
        view.read(page(), 1_000)
        assertEquals(40_000L, view.waitMs(1_000))
        view.read(page("a"), 1_000)
        assertEquals(20_000L, view.waitMs(1_000))
        view.read(page("b", pollMs = 90_000), 1_000)
        assertEquals(90_000L, view.waitMs(1_000))
    }

    @Test fun `quota stops this broadcast only and network errors never do`() {
        val view = YouTubeCommentsView().apply { open("chat"); read(page("a"), 0) }
        repeat(10) { view.failed(YouTubeFailure.NETWORK) }
        assertFalse(view.stopped)
        assertEquals("next", view.pageToken)
        view.failed(YouTubeFailure.QUOTA)
        view.open("chat")
        assertTrue(view.stopped && view.quotaReached)
        assertEquals(listOf("a"), view.comments.map { it.id })
        view.open("another")
        assertFalse(view.stopped || view.quotaReached)
        assertTrue(view.comments.isEmpty())
    }

    @Test fun `refused reads restart from recent messages then give up`() {
        val view = YouTubeCommentsView().apply { open("chat"); read(page("a"), 0) }
        view.failed(YouTubeFailure.API)
        assertNull(view.pageToken)
        assertFalse(view.stopped)
        view.failed(YouTubeFailure.AUTH)
        view.failed(null)
        assertTrue(view.stopped)
        assertFalse(view.quotaReached)
    }
}
