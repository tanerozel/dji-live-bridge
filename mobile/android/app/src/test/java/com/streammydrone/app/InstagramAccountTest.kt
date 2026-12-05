package com.streammydrone.app

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class InstagramAccountTest {
    @Test
    fun accountIsReadFromThePageReport() {
        val reported = parseInstagramAccount(JSONObject()
            .put("username", "drone.pilot_1").put("fullName", "  Drone Pilot ")
            .put("picture", "https://instagram.fist1-1.fna.fbcdn.net/v/p.jpg?oe=1"))!!
        assertEquals("drone.pilot_1", reported.account.username)
        assertEquals("Drone Pilot", reported.account.fullName)
        assertEquals("https://instagram.fist1-1.fna.fbcdn.net/v/p.jpg?oe=1", reported.pictureUrl)
    }

    @Test
    fun oddUsernamesAndForeignPicturesAreRefused() {
        assertNull(parseInstagramAccount(null))
        assertNull(parseInstagramAccount(JSONObject().put("username", "bad name")))
        assertNull(parseInstagramAccount(JSONObject().put("username", "x".repeat(31))))
        assertNull(parseInstagramAccount(JSONObject().put("username", "pilot").put("picture", "https://evil.example/p.jpg"))!!.pictureUrl)
        assertTrue(instagramPictureAllowed("https://scontent.cdninstagram.com/p.jpg"))
        listOf("http://x.fbcdn.net/p.jpg", "https://fbcdn.net.evil.example/p.jpg", "https://u@x.fbcdn.net/p.jpg",
            "https://x.fbcdn.net:8443/p.jpg", "file:///x.fbcdn.net", null).forEach { assertFalse(instagramPictureAllowed(it)) }
    }
}
