package com.streammydrone.app

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/** Exercises real request construction and compensation without publishing to a real account. */
class FacebookApiTest {
    private val profile = FacebookConnection("user-a", "Ayşe", "user-a", "Ayşe", false, "Drone flight", "SELF")
    private val page = FacebookConnection("user-a", "Ayşe", "page-a", "Farm Page", true, "Drone flight", "EVERYONE")
    private val streamUrl = "rtmps://live-api-s.facebook.com:443/rtmp/FB-123-0-AbC?s_bl=1&s_psm=1&s_sw=0&s_vt=api-s&a=XyZ"

    private class Request(val method: String, val path: String, val params: Map<String, String>, val token: String)

    private class FakeTransport(val answer: (Request) -> JSONObject) : FacebookTransport {
        val requests = mutableListOf<Request>()
        override fun request(method: String, path: String, params: Map<String, String>, token: String): JSONObject =
            Request(method, path, params, token).let { request -> requests += request; answer(request) }
    }

    private fun me(id: String = "user-a") = JSONObject().put("id", id).put("name", "Ayşe")

    private fun created(url: String = streamUrl) = JSONObject().put("id", "video-a").put("secure_stream_url", url)

    private fun status(value: String) = JSONObject().put("id", "video-a").put("status", value)

    private fun graphError(code: Int, subcode: Int = 0): FacebookLiveException =
        FacebookLiveException(facebookFailure(JSONObject().put("code", code).put("error_subcode", subcode)))

    @Test fun `prepare creates a profile live video and records its ID before handing out the stream`() {
        var recorded: String? = null
        val transport = FakeTransport { request ->
            when (request.path) {
                "me" -> me()
                "user-a/live_videos" -> created()
                else -> error("Unexpected ${request.path}")
            }
        }
        val video = prepareFacebookLiveVideo(FacebookApi(transport), profile, "Morning flight", "user-token") { recorded = it }
        assertEquals("video-a", recorded)
        assertEquals("rtmps://live-api-s.facebook.com:443/rtmp", video.serverUrl)
        assertEquals("FB-123-0-AbC?s_bl=1&s_psm=1&s_sw=0&s_vt=api-s&a=XyZ", video.key)
        val create = transport.requests.single { it.method == "POST" }
        assertEquals("user-token", create.token)
        assertEquals("LIVE_NOW", create.params["status"])
        assertEquals("Morning flight", create.params["title"])
        assertEquals("SELF", JSONObject(create.params.getValue("privacy")).getString("value"))
    }

    @Test fun `a Page live video uses the Page token and never sends a profile audience`() {
        val transport = FakeTransport { request ->
            when (request.path) {
                "me" -> me()
                "page-a" -> JSONObject().put("access_token", "page-token")
                "page-a/live_videos" -> created()
                else -> error("Unexpected ${request.path}")
            }
        }
        prepareFacebookLiveVideo(FacebookApi(transport), page, "Drone flight", "user-token") { }
        val create = transport.requests.single { it.method == "POST" }
        assertEquals("page-token", create.token)
        assertFalse("privacy" in create.params)
        assertEquals("user-token", transport.requests.single { it.path == "page-a" }.token)
    }

    @Test fun `another signed-in Facebook user can never create a live video`() {
        val transport = FakeTransport { me("user-b") }
        val error = assertThrows(FacebookLiveException::class.java) {
            prepareFacebookLiveVideo(FacebookApi(transport), profile, "Drone flight", "user-token") { error("Must not persist a session") }
        }
        assertEquals(FacebookFailure.WRONG_ACCOUNT, error.failure)
        assertEquals(listOf("GET"), transport.requests.map { it.method })
    }

    @Test fun `a lost Page reports the Page, not a broken login`() {
        val transport = FakeTransport { request ->
            if (request.path == "me") me() else throw graphError(100, 33)
        }
        val error = assertThrows(FacebookLiveException::class.java) {
            prepareFacebookLiveVideo(FacebookApi(transport), page, "Drone flight", "user-token") { }
        }
        assertEquals(FacebookFailure.PAGE, error.failure)
    }

    @Test fun `an unusable stream URL deletes the live video nobody saw`() {
        val transport = FakeTransport { request ->
            when {
                request.path == "me" -> me()
                request.method == "POST" -> created("rtmp://insecure.example/rtmp/key")
                request.method == "GET" -> status("UNPUBLISHED")
                else -> JSONObject().put("success", true)
            }
        }
        val error = assertThrows(FacebookLiveException::class.java) {
            prepareFacebookLiveVideo(FacebookApi(transport), profile, "Drone flight", "user-token") { error("Must not persist a session") }
        }
        assertEquals(FacebookFailure.API, error.failure)
        assertEquals("video-a", transport.requests.single { it.method == "DELETE" }.path)
    }

    @Test fun `failing to record the ID ends the live video instead of leaving it behind`() {
        val transport = FakeTransport { request ->
            when {
                request.path == "me" -> me()
                request.method == "POST" && request.path.endsWith("live_videos") -> created()
                request.method == "GET" -> status("LIVE")
                else -> JSONObject().put("success", true)
            }
        }
        assertThrows(IllegalStateException::class.java) {
            prepareFacebookLiveVideo(FacebookApi(transport), profile, "Drone flight", "user-token") { error("disk full") }
        }
        val end = transport.requests.last()
        assertEquals("POST", end.method)
        assertEquals("video-a", end.path)
        assertEquals("true", end.params["end_live_video"])
    }

    @Test fun `finish is idempotent for ended and missing live videos`() {
        for (ended in listOf("LIVE_STOPPED", "VOD", "PROCESSING")) {
            val transport = FakeTransport { status(ended) }
            FacebookApi(transport).finish("video-a", "token")
            assertEquals(listOf("GET"), transport.requests.map { it.method })
        }
        val missing = FakeTransport { throw graphError(100, 33) }
        FacebookApi(missing).finish("video-a", "token")
        assertEquals(1, missing.requests.size)
    }

    @Test fun `status reads only, and names the live video's Facebook page`() {
        val transport = FakeTransport { status("LIVE").put("permalink_url", "/user-a/videos/video-a/") }
        val result = FacebookApi(transport).status("video-a", "token")!!
        assertEquals("LIVE", result.status)
        assertEquals("https://www.facebook.com/user-a/videos/video-a/", result.permalink)
        assertEquals(listOf("GET"), transport.requests.map { it.method })
    }

    @Test fun `only facebook addresses are ever opened`() {
        assertEquals("https://m.facebook.com/x", facebookPermalink("https://m.facebook.com/x"))
        assertNull(facebookPermalink("https://facebook.com.evil.example/x"))
        assertNull(facebookPermalink("http://www.facebook.com/x"))
        assertNull(facebookPermalink(""))
    }

    @Test fun `graph errors map to what the user can do about them`() {
        assertEquals(FacebookFailure.LIVE_DISABLED, graphError(200, 1363144).failure)
        assertEquals(FacebookFailure.LIVE_DISABLED, graphError(200, 1363120).failure)
        assertEquals(FacebookFailure.AUTH, graphError(190).failure)
        assertEquals(FacebookFailure.AUTH, graphError(200).failure)
        assertEquals(FacebookFailure.RATE, graphError(613).failure)
        assertEquals(FacebookFailure.RATE, graphError(4).failure)
        assertEquals(FacebookFailure.NOT_FOUND, graphError(100, 33).failure)
        assertEquals(FacebookFailure.API, graphError(368).failure)
    }

    @Test fun `stream URLs split into the relay's server and key`() {
        val (server, key) = splitFacebookStreamUrl(streamUrl)
        assertEquals("rtmps://live-api-s.facebook.com:443/rtmp", server)
        assertTrue(key.startsWith("FB-123-0-AbC"))
        assertThrows(FacebookLiveException::class.java) { splitFacebookStreamUrl("rtmps://live-api-s.facebook.com:443/live/key") }
        assertThrows(FacebookLiveException::class.java) { splitFacebookStreamUrl("rtmps://live-api-s.facebook.com:443/rtmp/") }
    }

    @Test fun `the login redirect needs the same state and reads the token`() {
        val url = "fb123://authorize/#access_token=EAAB%2Bx&expires_in=5184000&state=s1"
        val result = parseFacebookCallback(url, "s1", nowMillis = 1_000)
        assertEquals("EAAB+x", result.token)
        assertEquals(1_000 + 5_184_000_000L, result.expiresAtMillis)
        assertThrows(FacebookLiveException::class.java) { parseFacebookCallback(url, "other") }
        assertThrows(FacebookLiveException::class.java) {
            parseFacebookCallback("fb123://authorize/?error=access_denied&error_reason=user_denied&state=s1#_=_", "s1")
        }
        assertNull(parseFacebookCallback("fb123://authorize/#access_token=t&state=s1", "s1").expiresAtMillis)
    }

    @Test fun `only granted permissions count`() {
        val transport = FakeTransport {
            JSONObject().put("data", org.json.JSONArray()
                .put(JSONObject().put("permission", "publish_video").put("status", "granted"))
                .put(JSONObject().put("permission", "pages_manage_posts").put("status", "declined")))
        }
        val granted = FacebookApi(transport).grantedPermissions("token")
        assertEquals(listOf("publish_video"), granted)
        val login = FacebookLogin("user-a", "token", null, granted)
        assertTrue(facebookLoginAllows(login, page = false))
        assertFalse(facebookLoginAllows(login, page = true))
        assertEquals(granted, FacebookLogin.fromJson(login.toJson()).scopes)
    }

    @Test fun `Page selection includes classic and New Pages Experience publishing access`() {
        val items = org.json.JSONArray()
        fun add(id: String, vararg tasks: String) {
            items.put(JSONObject().put("id", id).put("name", id)
                .put("tasks", org.json.JSONArray(tasks.toList())))
        }
        add("classic", "CREATE_CONTENT")
        add("new-content", "PROFILE_PLUS_CREATE_CONTENT")
        add("new-full-control", "PROFILE_PLUS_FULL_CONTROL")
        add("moderator", "MODERATE", "PROFILE_PLUS_MODERATE")
        add("advertiser", "ADVERTISE")
        add("no-access")
        val transport = FakeTransport { request ->
            assertEquals("GET", request.method)
            assertEquals("me/accounts", request.path)
            assertEquals("id,name,tasks", request.params["fields"])
            JSONObject().put("data", items)
        }
        assertEquals(listOf("classic", "new-content", "new-full-control"),
            FacebookApi(transport).pages("token").map { it.id })
    }

    @Test fun `saved connections round-trip and reject a profile aimed at someone else`() {
        assertEquals(page, FacebookConnection.fromJson(page.toJson()))
        assertEquals(profile, FacebookConnection.fromJson(profile.toJson()))
        assertThrows(IllegalArgumentException::class.java) {
            FacebookConnection.fromJson(profile.copy(targetId = "user-b").toJson())
        }
        assertThrows(IllegalArgumentException::class.java) {
            FacebookConnection.fromJson(profile.copy(privacy = "CUSTOM").toJson())
        }
    }
    @Test fun `comments are read newest first and returned oldest first, without empty ones`() {
        val data = JSONArray()
            .put(JSONObject().put("id", "c3").put("message", "  Harika görüntü  ").put("from", JSONObject().put("name", "Mehmet"))
                .put("created_time", "2026-12-20T13:22:10+0000"))
            .put(JSONObject().put("id", "c2").put("message", "   "))
            .put(JSONObject().put("id", "c1").put("message", "👍"))
        val transport = FakeTransport { JSONObject().put("data", data) }
        val comments = FacebookApi(transport).comments("video-a", "page-token")
        assertEquals(listOf(LiveComment("c1", null, "👍"), LiveComment("c3", "Mehmet", "Harika görüntü", 1_797_772_930L)), comments)
        val request = transport.requests.single()
        assertEquals("GET", request.method)
        assertEquals("video-a/comments", request.path)
        assertEquals("page-token", request.token)
        assertEquals("reverse_chronological", request.params["order"])
        assertEquals("no_filter", request.params["live_filter"])
    }

    @Test fun `merging comments skips ones already shown and keeps the newest`() {
        val first = listOf(LiveComment("c1", "A", "one"), LiveComment("c2", "B", "two"))
        val merged = mergeComments(first, listOf(LiveComment("c2", "B", "two"), LiveComment("c3", null, "three")))
        assertEquals(listOf("c1", "c2", "c3"), merged.map { it.id })
        val many = (1..150).map { LiveComment("x$it", null, "m$it") }
        val kept = mergeComments(emptyList(), many)
        assertEquals("x150", kept.last().id)
        assertTrue(kept.size < many.size)
    }

    @Test fun `instagram comments come oldest first with a prefixed id and skip empty ones`() {
        val result = JSONObject().put("state", "ok").put("comments", JSONArray()
            .put(JSONObject().put("id", "180").put("name", "pilot.fan").put("message", " Süper ").put("at", 1_797_772_940L))
            .put(JSONObject().put("id", "179").put("name", JSONObject.NULL).put("message", "first").put("at", 1_797_772_930L))
            .put(JSONObject().put("id", "181").put("message", "   ").put("at", 1_797_772_950L))
            .put(JSONObject().put("message", "no id")))
        assertEquals(
            listOf(LiveComment("instagram:179", null, "first", 1_797_772_930L), LiveComment("instagram:180", "pilot.fan", "Süper", 1_797_772_940L)),
            instagramComments(result),
        )
        assertEquals(emptyList<LiveComment>(), instagramComments(JSONObject().put("state", "ok")))
    }
}
