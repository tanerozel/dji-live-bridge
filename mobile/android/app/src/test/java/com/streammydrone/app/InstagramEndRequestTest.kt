package com.streammydrone.app

import org.junit.Assert.*
import org.junit.Test

class InstagramEndRequestTest {
    @Test fun `ending other platforms leaves Instagram ingest alive until its own end finishes`() {
        assertEquals(listOf("youtube", "twitch"), relayEndTargets(listOf("youtube", "twitch"), listOf("instagram")))
        assertEquals(listOf("instagram"), relayEndTargets(listOf("instagram"), listOf("youtube")))
        assertEquals(emptyList<String>(), relayEndTargets(emptyList(), emptyList()))
        assertEquals(listOf(""), relayEndTargets(listOf("instagram"), emptyList()))
    }
}
