package com.streammydrone.app

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class InstagramCaptureTest {
    @Test fun `closing setup cancels queued forwarding while ordinary edits never queue it`() {
        val model = ProfileEditorViewModel()
        model.open(null, DestinationKind.INSTAGRAM)
        val pending = model.state!!
        assertNull(pending.instagramStartRequest)
        pending.instagramStartRequest = BroadcastStartRequest(listOf("instagram", "youtube"), "My flight")
        model.close()
        assertNull(pending.instagramStartRequest)
        assertNull(model.state)
    }

    private fun answer(json: JSONObject): String = JSONObject.quote(json.toString())

    @Test fun `upload URL splits into Instagram's RTMPS server and its stream key`() {
        val credentials = instagramUploadCredentials("rtmps://edgetee-upload-ist2-1.xx.fbcdn.net:443/rtmp/1234567890?s_bl=1&s_ow=10&a=AbC_d-E")!!
        assertEquals("rtmps://edgetee-upload-ist2-1.xx.fbcdn.net:443/rtmp", credentials.serverUrl)
        assertEquals("1234567890?s_bl=1&s_ow=10&a=AbC_d-E", credentials.streamKey)
        listOf("rtmp://edgetee-upload-ist2-1.xx.fbcdn.net:443/rtmp/key", "rtmps://evil.example/rtmp/key1234",
            "rtmps://edgetee-upload.xx.fbcdn.net:443/live/key1234", "rtmps://edgetee-upload.xx.fbcdn.net:443/rtmp/",
            "rtmps://edgetee-upload.xx.fbcdn.net:443/rtmp/a/b/c", "").forEach {
            assertNull(it, instagramUploadCredentials(it))
        }
    }

    @Test fun `API answers decode only as one bounded JSON object`() {
        assertEquals("ok", decodeInstagramApi(answer(JSONObject().put("state", "ok")))?.optString("state"))
        listOf(null, "null", "{}", JSONObject.quote("not json"), "x".repeat(16_385)).forEach {
            assertNull(decodeInstagramApi(it))
        }
    }

    @Test fun `broadcast ids are digits only`() {
        assertEquals("1485217853002609", instagramBroadcastId("1485217853002609"))
        listOf(null, "", "123", "12345/../start", "abc12345", "1".repeat(31)).forEach { assertNull(instagramBroadcastId(it)) }
    }

    @Test fun `only exact HTTPS Instagram capture origin outside login and challenge is accepted`() {
        assertTrue(instagramCaptureOrigin("https://www.instagram.com/"))
        assertTrue(instagramCaptureOrigin("https://www.instagram.com/live/producer/"))
        listOf("http://www.instagram.com/", "https://www.instagram.com.evil.example/", "https://user@www.instagram.com/",
            "https://www.instagram.com/accounts/login/", "https://www.instagram.com/challenge/123", "https://www.instagram.com:8443/").forEach {
            assertFalse(instagramCaptureOrigin(it))
        }
    }
    @Test fun `navigation cannot leave approved HTTPS login hosts or launch external app schemes`() {
        assertTrue(instagramNavigationAllowed("https://www.instagram.com/accounts/login/"))
        assertTrue(instagramNavigationAllowed("https://www.facebook.com/login/"))
        listOf("intent://instagram", "file:///data/data/app", "javascript:alert(1)", "http://www.instagram.com/", "https://evil.example/", "https://www.instagram.com.evil.example/").forEach {
            assertFalse(instagramNavigationAllowed(it))
        }
    }

    @Test
    fun signInIsRecognisedByTheCookieNameOnly() {
        assertTrue(instagramSignedInCookies("csrftoken=a; sessionid=b; ds_user_id=c"))
        assertTrue(instagramSignedInCookies("sessionid=b"))
        assertFalse(instagramSignedInCookies("csrftoken=a; mid=x"))
        assertFalse(instagramSignedInCookies("csrftoken=sessionid=x; oldsessionid=y"))
        assertFalse(instagramSignedInCookies(""))
        assertFalse(instagramSignedInCookies(null))
    }
}
