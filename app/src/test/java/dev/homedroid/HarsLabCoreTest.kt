package dev.homedroid

import org.junit.Assert.*
import org.junit.Test

class HarsLabCoreTest {
    @Test fun acceptsPrivateLanAndTailscaleIpv4Addresses() {
        assertTrue(HarsLabCore.isPrivateIpv4("192.168.4.1"))
        assertTrue(HarsLabCore.isPrivateIpv4("10.0.0.12"))
        assertTrue(HarsLabCore.isPrivateIpv4("172.20.1.9"))
        assertTrue(HarsLabCore.isPrivateIpv4("100.100.10.2"))
    }

    @Test fun rejectsPublicMalformedAndNonIpv4Addresses() {
        listOf("8.8.8.8", "127.0.0.1", "169.254.1.1", "192.168.1", "192.168.1.999",
            "192.168.01.2", "example.com", "0.0.0.0", "224.0.0.1").forEach {
            assertFalse(it, HarsLabCore.isPrivateIpv4(it))
        }
    }

    @Test fun validatesActualMonitorStatusAndEventsPayloads() {
        val status = """{"ok":true,"source":"MOCK","source_mode":"MOCK","nodes":[],"can":{},"wifi":{},"read_only":true}"""
        val events = """{"events":[{"time":"2026-12-16T12:00:00Z","level":"INFO","origin":"LAB","message":"started","details":{}}]}"""
        assertEquals("MOCK", HarsLabCore.parseResponse(HarsLabCore.STATUS_PATH, 200, status.toByteArray()).getString("source"))
        assertEquals(1, HarsLabCore.parseResponse(HarsLabCore.EVENTS_PATH, 200, events.toByteArray())
            .getJSONArray("events").length())
    }

    @Test fun rejectsUnexpectedMonitorPayloadsAndTransportErrors() {
        val invalid = """{"ok":true,"source":"MOCK"}"""
        assertTrue(runCatching {
            HarsLabCore.parseResponse(HarsLabCore.STATUS_PATH, 200, invalid.toByteArray())
        }.exceptionOrNull() is IllegalArgumentException)
        assertTrue(runCatching {
            HarsLabCore.parseResponse(HarsLabCore.EVENTS_PATH, 200, """{"items":[]}""".toByteArray())
        }.exceptionOrNull() is IllegalArgumentException)
        assertTrue(runCatching {
            HarsLabCore.parseResponse(HarsLabCore.STATUS_PATH, 503, "{}".toByteArray())
        }.exceptionOrNull() is IllegalStateException)
        assertTrue(runCatching {
            HarsLabCore.parseResponse(HarsLabCore.STATUS_PATH, 200, "{bad".toByteArray())
        }.exceptionOrNull() is IllegalArgumentException)
    }

    @Test fun rejectsOversizedMonitorResponses() {
        val oversized = ByteArray(HarsLabCore.MAX_RESPONSE_BYTES + 1) { 0x20 }
        assertTrue(runCatching {
            HarsLabCore.parseResponse(HarsLabCore.EVENTS_PATH, 200, oversized)
        }.exceptionOrNull() is IllegalStateException)
    }

    @Test fun endpointAllowsOnlyReadOnlyMonitorPaths() {
        assertEquals("http://192.168.4.2:8080/api/status",
            HarsLabCore.endpoint("192.168.4.2", 8080, HarsLabCore.STATUS_PATH))
        assertEquals("http://100.100.10.2:8081/api/events",
            HarsLabCore.endpoint("100.100.10.2", 8081, HarsLabCore.EVENTS_PATH))
        assertTrue(runCatching { HarsLabCore.endpoint("8.8.8.8", 8080, HarsLabCore.STATUS_PATH) }.exceptionOrNull() is IllegalArgumentException)
        assertTrue(runCatching { HarsLabCore.endpoint("192.168.1.2", 0, HarsLabCore.STATUS_PATH) }.exceptionOrNull() is IllegalArgumentException)
        assertTrue(runCatching { HarsLabCore.endpoint("192.168.1.2", 8080, "/api/anything") }.exceptionOrNull() is IllegalArgumentException)
    }
}
