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

    @Test fun endpointAllowsOnlyReadOnlyMonitorPaths() {
        assertEquals("http://192.168.4.2:8080/api/status",
            HarsLabCore.endpoint("192.168.4.2", 8080, HarsLabCore.STATUS_PATH))
        assertEquals("http://100.100.10.2:8081/api/events",
            HarsLabCore.endpoint("100.100.10.2", 8081, HarsLabCore.EVENTS_PATH))
        assertEquals("http://192.168.4.2:8080/api/health",
            HarsLabCore.endpoint("192.168.4.2", 8080, HarsLabCore.HEALTH_PATH))
        assertEquals("http://192.168.4.2:8080/api/protocol/events",
            HarsLabCore.endpoint("192.168.4.2", 8080, HarsLabCore.PROTOCOL_EVENTS_PATH))
        assertEquals("http://192.168.4.2:8080/api/transport-comparison",
            HarsLabCore.endpoint("192.168.4.2", 8080, HarsLabCore.TRANSPORT_COMPARISON_PATH))
        assertTrue(runCatching { HarsLabCore.endpoint("8.8.8.8", 8080, HarsLabCore.STATUS_PATH) }.exceptionOrNull() is IllegalArgumentException)
        assertTrue(runCatching { HarsLabCore.endpoint("192.168.1.2", 0, HarsLabCore.STATUS_PATH) }.exceptionOrNull() is IllegalArgumentException)
        assertTrue(runCatching { HarsLabCore.endpoint("192.168.1.2", 8080, "/api/anything") }.exceptionOrNull() is IllegalArgumentException)
        assertTrue(runCatching { HarsLabCore.endpoint("192.168.1.2", 8080, "/api/protocol/send") }.exceptionOrNull() is IllegalArgumentException)
    }
}
