package dev.homedroid

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HarsAiCoreTest {
    @Test fun profilesExposeOnlyReadOnlyObserverTools() {
        assertTrue(HarsAiCore.validMode(HarsAiCore.READ_ONLY))
        assertTrue(HarsAiCore.validMode(HarsAiCore.SAFE))
        assertTrue(HarsAiCore.validMode(HarsAiCore.DIAGNOSTICS))
        assertFalse(HarsAiCore.validMode("controlled"))
        assertFalse(HarsAiCore.validMode("autonomous"))
        assertEquals(listOf("hars_lab_health", "hars_lab_status"), HarsAiCore.toolsForMode(HarsAiCore.SAFE))
        assertTrue(HarsAiCore.toolsForMode(HarsAiCore.READ_ONLY).contains("hars_lab_events"))
        assertTrue(HarsAiCore.toolsForMode(HarsAiCore.DIAGNOSTICS).contains("hars_lab_protocol_events"))
        assertTrue(HarsAiCore.toolsForMode(HarsAiCore.DIAGNOSTICS).all { it.startsWith("hars_lab_") })
    }
}
