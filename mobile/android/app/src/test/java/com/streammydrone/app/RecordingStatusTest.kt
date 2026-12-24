package com.streammydrone.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RecordingStatusTest {
    @Test
    fun theRelaysReportIsRead() {
        val status = RecordingStatus.fromJson(
            """{"state":"storage_full","needsFile":false,"recordedMs":9100,
               "files":[{"name":"41","durationMs":9133,"failed":false},{"name":"42","durationMs":0,"failed":true}]}""",
        )
        assertTrue(status.cutShort)
        assertEquals(9100, status.recordedMs)
        assertEquals(
            listOf(
                RecordingStatus.RecordedFile(41, 9133, failed = false),
                RecordingStatus.RecordedFile(42, 0, failed = true),
            ),
            status.files,
        )
        val running = RecordingStatus.fromJson("""{"state":"recording","needsFile":true,"recordedMs":0,"files":[]}""")
        assertFalse(running.cutShort)
        assertTrue(running.needsFile)
    }
}
