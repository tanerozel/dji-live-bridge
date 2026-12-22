package com.streammydrone.app

import java.net.URI
import java.security.MessageDigest
import java.util.Base64
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class KickConnectTest {
    private val login = KickLogin(state = "st", verifier = "verifier-verifier-verifier-verifier-verifier-123")

    @Test
    fun authorizeUrlUsesPkce() {
        val uri = URI(login.authorizeUrl("client1"))
        assertEquals("id.kick.com", uri.host)
        val query = uri.rawQuery.split('&').associate { it.substringBefore('=') to java.net.URLDecoder.decode(it.substringAfter('='), "UTF-8") }
        assertEquals("client1", query["client_id"])
        assertEquals("https://streammydrone.com/kick-callback.html", query["redirect_uri"])
        assertEquals("user:read channel:read streamkey:read", query["scope"])
        assertEquals("S256", query["code_challenge_method"])
        val challenge = Base64.getUrlEncoder().withoutPadding()
            .encodeToString(MessageDigest.getInstance("SHA-256").digest(login.verifier.toByteArray()))
        assertEquals(challenge, query["code_challenge"])
        assertEquals("st", query["state"])
        // The scope's spaces go as %20; Kick's page reads "+" literally.
        assertTrue(uri.rawQuery.contains("scope=user%3Aread%20channel%3Aread%20streamkey%3Aread"))
    }

    @Test
    fun redirectMustAnswerThisLogin() {
        assertEquals("abc", login.code("streammydrone://kick?code=abc&state=st"))
        assertEquals(KickFailure.API, assertThrows(KickException::class.java) { login.code("streammydrone://kick?code=abc&state=other") }.failure)
        assertEquals(KickFailure.DENIED, assertThrows(KickException::class.java) { login.code("streammydrone://kick?error=access_denied&state=st") }.failure)
        assertEquals(KickFailure.API, assertThrows(KickException::class.java) { login.code("https://evil.example/kick?code=abc&state=st") }.failure)
    }

    @Test
    fun readsTheKeyAndRevokesTheToken() {
        val calls = mutableListOf<String>()
        val api = KickApi({ method, url, body, _, headers ->
            calls += "$method $url"
            when (url) {
                "https://id.kick.com/oauth/token" -> {
                    assertTrue(body!!.contains("client_secret=secret1"))
                    assertTrue(body.contains("code_verifier=${login.verifier}"))
                    assertTrue(body.contains("code=abc"))
                    KickResponse(200, """{"access_token":"tok","token_type":"Bearer"}""")
                }
                "https://api.kick.com/public/v1/channels" -> {
                    assertEquals("Bearer tok", headers["Authorization"])
                    KickResponse(200, """{"data":[{"broadcaster_user_id":7,"slug":"dron_pilot","stream":{"key":"sk_live","url":"rtmps://fa723fc1b171.global-contribute.live-video.net"}}]}""")
                }
                "https://api.kick.com/public/v1/users" -> KickResponse(200, """{"data":[{"user_id":7,"name":"Dron_Pilot"}]}""")
                "https://id.kick.com/oauth/revoke" -> {
                    assertTrue(headers["Authorization"]!!.startsWith("Basic "))
                    KickResponse(200, "")
                }
                else -> KickResponse(404, "")
            }
        }, clientId = "client1", clientSecret = "secret1")
        val result = connectKick(api, login, "streammydrone://kick?code=abc&state=st")
        assertEquals(KickConnection("dron_pilot", "Dron_Pilot"), result.connection)
        assertEquals("sk_live", result.key)
        assertEquals("rtmps://fa723fc1b171.global-contribute.live-video.net:443/app", result.serverUrl)
        assertEquals("POST https://id.kick.com/oauth/revoke", calls.last())
    }

    @Test
    fun revokesEvenWhenTheKeyIsMissing() {
        val calls = mutableListOf<String>()
        val api = KickApi({ _, url, _, _, _ ->
            calls += url
            if (url.endsWith("/token")) KickResponse(200, """{"access_token":"tok"}""") else KickResponse(200, """{"data":[]}""")
        }, clientId = "c", clientSecret = "s")
        assertThrows(KickException::class.java) { connectKick(api, login, "streammydrone://kick?code=abc&state=st") }
        assertEquals("https://id.kick.com/oauth/revoke", calls.last())
    }

    @Test
    fun normalizesTheIngestAddress() {
        assertEquals("rtmps://h.example:443/app", kickServerUrl("rtmps://h.example"))
        assertEquals("rtmps://h.example:443/app", kickServerUrl("rtmps://h.example:443/app/"))
        assertEquals(DestinationKind.KICK.defaultServerUrl, kickServerUrl("rtmp://h.example/app"))
        assertEquals(DestinationKind.KICK.defaultServerUrl, kickServerUrl(""))
    }
}
