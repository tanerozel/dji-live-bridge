package com.streammydrone.app

import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class TwitchConnectTest {
    private class Call(val method: String, val url: String, val form: Map<String, String>, val headers: Map<String, String>)

    /** Answers each URL (without its query) from a queue of responses. */
    private class FakeTwitch(responses: Map<String, List<Pair<Int, String>>>) : TwitchTransport {
        val calls = mutableListOf<Call>()
        private val queues = responses.mapValues { ArrayDeque(it.value) }.toMutableMap()

        override fun request(method: String, url: String, form: Map<String, String>, headers: Map<String, String>): TwitchResponse {
            calls += Call(method, url, form, headers)
            val queue = queues[url.substringBefore('?')] ?: error("unexpected $url")
            val (code, body) = if (queue.size > 1) queue.removeFirst() else queue.first()
            if (code == -1) throw TwitchException(TwitchFailure.NETWORK)
            return TwitchResponse(code, JSONObject(body))
        }
    }

    private val device = "https://id.twitch.tv/oauth2/device"
    private val token = "https://id.twitch.tv/oauth2/token"
    private val validate = "https://id.twitch.tv/oauth2/validate"
    private val key = "https://api.twitch.tv/helix/streams/key"
    private val revoke = "https://id.twitch.tv/oauth2/revoke"
    private val users = "https://api.twitch.tv/helix/users"
    private val usersOk = 200 to """{"data":[{"id":"141981764","login":"dronepilot","display_name":"DronePilot"}]}"""

    private val deviceOk = 200 to """{"device_code":"dev123","expires_in":1800,"interval":5,"user_code":"ABCDEFGH",
        "verification_uri":"https://www.twitch.tv/activate?public=true&device-code=ABCDEFGH"}"""
    private val pending = 400 to """{"status":400,"message":"authorization_pending"}"""
    private val granted = 200 to """{"access_token":"tok","refresh_token":"r","expires_in":14000,"scope":["channel:read:stream_key"],"token_type":"bearer"}"""
    private val validOk = 200 to """{"client_id":"cid","login":"dronepilot","scopes":["channel:read:stream_key"],"user_id":"141981764","expires_in":14000}"""
    private val keyOk = 200 to """{"data":[{"stream_key":"live_141981764_abc"}]}"""

    private fun run(fake: FakeTwitch, opened: MutableList<TwitchDeviceCode> = mutableListOf(), clock: () -> Long = { 0L }): TwitchStreamKey = runBlocking {
        connectTwitch(TwitchApi(fake, "cid"), open = { opened += it }, nowMillis = clock, sleep = {})
    }

    @Test
    fun readsTheKeyAfterApprovalAndRevokesTheToken() {
        val fake = FakeTwitch(mapOf(device to listOf(deviceOk), token to listOf(pending, pending, granted),
            validate to listOf(validOk), users to listOf(usersOk), key to listOf(keyOk), revoke to listOf(200 to "{}")))
        val opened = mutableListOf<TwitchDeviceCode>()
        val result = run(fake, opened)

        assertEquals("live_141981764_abc", result.key)
        assertEquals(TwitchConnection("dronepilot", "DronePilot"), result.connection)
        assertEquals("https://www.twitch.tv/dronepilot", result.connection.channelUrl)
        assertEquals("$users?id=141981764", fake.calls.single { it.url.startsWith(users) }.url)
        assertEquals(listOf("https://www.twitch.tv/activate?public=true&device-code=ABCDEFGH"), opened.map { it.verificationUri })
        assertEquals(listOf("ABCDEFGH"), opened.map { it.userCode })
        assertEquals(3, fake.calls.count { it.url == token })
        val start = fake.calls.first()
        assertEquals(mapOf("client_id" to "cid", "scopes" to "channel:read:stream_key"), start.form)
        val poll = fake.calls.first { it.url == token }
        assertEquals("dev123", poll.form["device_code"])
        assertEquals("urn:ietf:params:oauth:grant-type:device_code", poll.form["grant_type"])
        val keyCall = fake.calls.single { it.url.startsWith(key) }
        assertEquals("$key?broadcaster_id=141981764", keyCall.url)
        assertEquals("Bearer tok", keyCall.headers["Authorization"])
        assertEquals("cid", keyCall.headers["Client-Id"])
        assertEquals(mapOf("client_id" to "cid", "token" to "tok"), fake.calls.last().form)
    }

    @Test
    fun declinedStopsPolling() {
        val fake = FakeTwitch(mapOf(device to listOf(deviceOk), token to listOf(pending, 400 to """{"status":400,"message":"authorization_declined"}""")))
        assertFailure(TwitchFailure.DENIED) { run(fake) }
        assertEquals(2, fake.calls.count { it.url == token })
    }

    @Test
    fun accountThatMayNotStreamIsReportedAndTheTokenStillRevoked() {
        val fake = FakeTwitch(mapOf(device to listOf(deviceOk), token to listOf(granted), validate to listOf(validOk),
            users to listOf(usersOk), key to listOf(403 to """{"status":403,"message":"The user must complete additional steps in order to stream."}"""),
            revoke to listOf(200 to "{}")))
        assertFailure(TwitchFailure.STREAMING_BLOCKED) { run(fake) }
        assertEquals(revoke, fake.calls.last().url)
    }

    @Test
    fun tokenForAnotherAppOrWithoutTheScopeIsRefused() {
        for (validation in listOf(
            """{"client_id":"other","login":"x","scopes":["channel:read:stream_key"],"user_id":"1"}""",
            """{"client_id":"cid","login":"x","scopes":[],"user_id":"1"}""",
        )) {
            val fake = FakeTwitch(mapOf(device to listOf(deviceOk), token to listOf(granted), validate to listOf(200 to validation),
                revoke to listOf(200 to "{}")))
            assertFailure(TwitchFailure.DENIED) { run(fake) }
            assertFalse(fake.calls.any { it.url.startsWith(key) })
        }
    }

    @Test
    fun networkDropsWhileWaitingAreRetriedAndSlowDownIsHonoured() {
        val fake = FakeTwitch(mapOf(device to listOf(deviceOk), token to listOf(-1 to "", 400 to """{"status":400,"message":"slow_down"}""", granted),
            validate to listOf(validOk), users to listOf(500 to "{}"), key to listOf(keyOk), revoke to listOf(200 to "{}")))
        val sleeps = mutableListOf<Long>()
        val result = runBlocking {
            connectTwitch(TwitchApi(fake, "cid"), open = {}, nowMillis = { 0L }, sleep = { sleeps += it })
        }
        assertEquals("live_141981764_abc", result.key)
        assertEquals(listOf(5_000L, 5_000L, 10_000L), sleeps)
        // Without Twitch's display name the login stands in.
        assertEquals("dronepilot", result.connection.displayName)
    }

    @Test
    fun connectionIsKeptAsPlainJsonAndRefusesOddNames() {
        val connection = TwitchConnection("drone_pilot_7", "Drone_Pilot_7")
        assertEquals(connection, TwitchConnection.fromJson(JSONObject(connection.toJson().toString())))
        assertEquals("drone_pilot_7", TwitchConnection.fromJson(JSONObject().put("login", "drone_pilot_7")).displayName)
        for (login in listOf("", "Drone", "a/b", "../x", "a".repeat(26))) {
            try {
                TwitchConnection(login, "x")
                fail("accepted $login")
            } catch (_: IllegalArgumentException) {}
        }
    }

    @Test
    fun expiredCodeStops() {
        var now = 0L
        val fake = FakeTwitch(mapOf(device to listOf(200 to """{"device_code":"d","expires_in":60,"interval":5,
            "verification_uri":"https://www.twitch.tv/activate?device-code=X"}"""), token to listOf(pending)))
        assertFailure(TwitchFailure.EXPIRED) {
            runBlocking { connectTwitch(TwitchApi(fake, "cid"), open = {}, nowMillis = { now }, sleep = { now += it }) }
        }
    }

    @Test
    fun onlyTwitchPagesAreOpened() {
        assertTrue(isTwitchPage("https://www.twitch.tv/activate?public=true&device-code=AB"))
        assertTrue(isTwitchPage("https://twitch.tv/activate"))
        assertFalse(isTwitchPage("http://www.twitch.tv/activate"))
        assertFalse(isTwitchPage("https://twitch.tv.example.com/activate"))
        assertFalse(isTwitchPage("https://eviltwitch.tv/activate"))
        val fake = FakeTwitch(mapOf(device to listOf(200 to """{"device_code":"d","verification_uri":"https://example.com/"}""")))
        assertFailure(TwitchFailure.API) { run(fake) }
    }

    private fun assertFailure(expected: TwitchFailure, block: () -> Unit) {
        try {
            block()
            fail("expected $expected")
        } catch (error: TwitchException) {
            assertEquals(expected, error.failure)
        }
    }
}
