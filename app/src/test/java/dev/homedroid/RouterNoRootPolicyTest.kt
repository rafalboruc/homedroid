package dev.homedroid

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class RouterNoRootPolicyTest {
    private fun capabilities(api: Int = 36, writeSettings: Boolean = false, tetherPrivileged: Boolean = false, ownerWifi: Boolean = false) =
        RouterNoRootPolicy.evaluate(api, writeSettings, tetherPrivileged, ownerWifi).associateBy { it.id }

    @Test fun ordinaryAndroid16InstallGetsObservationButNotSystemRouterPrivileges() {
        val result = capabilities()
        assertEquals("AVAILABLE", result.getValue("network.inventory").status)
        assertEquals("AVAILABLE", result.getValue("traffic.interface_counters").status)
        assertEquals("AVAILABLE", result.getValue("tethering.inventory").status)
        assertEquals("UNAVAILABLE", result.getValue("tethering.control").status)
        assertEquals("UNAVAILABLE", result.getValue("routes.apply").status)
        assertEquals("UNAVAILABLE", result.getValue("nat.configure").status)
        assertEquals("UNAVAILABLE", result.getValue("forwarding.configure").status)
        assertEquals("UNAVAILABLE", result.getValue("firewall.packet_rules.apply").status)
        assertEquals("UNAVAILABLE", result.getValue("wan.failover").status)
    }

    @Test fun androidVersionGatesTetheringAndTrafficCapabilities() {
        val api29 = capabilities(api = 29)
        assertEquals("UNAVAILABLE", api29.getValue("traffic.interface_counters").status)
        assertEquals("UNAVAILABLE", api29.getValue("tethering.inventory").status)
        assertEquals("UNAVAILABLE", api29.getValue("tethering.control").status)
        assertEquals("USER_ACTION_REQUIRED", api29.getValue("wifi.station.control").status)
        val api30 = capabilities(api = 30)
        assertEquals("UNAVAILABLE", api30.getValue("tethering.inventory").status)
        assertEquals("UNAVAILABLE", api30.getValue("tethering.control").status)
        val api31 = capabilities(api = 31)
        assertEquals("AVAILABLE", api31.getValue("traffic.interface_counters").status)
        val api35 = capabilities(api = 35)
        assertEquals("UNAVAILABLE", api35.getValue("tethering.inventory").status)
        assertEquals("UNAVAILABLE", api35.getValue("tethering.control").status)
        val api36 = capabilities(api = 36)
        assertEquals("AVAILABLE", api36.getValue("tethering.inventory").status)
        assertEquals("UNAVAILABLE", api36.getValue("tethering.control").status)
    }

    @Test fun tetheringControlRemainsUnavailableEvenWhenPermissionPathExists() {
        assertEquals("UNAVAILABLE", capabilities(api = 36, writeSettings = true).getValue("tethering.control").status)
        assertEquals("UNAVAILABLE", capabilities(api = 36, tetherPrivileged = true).getValue("tethering.control").status)
        assertEquals("UNAVAILABLE", capabilities(api = 35, writeSettings = true).getValue("tethering.control").status)
    }

    @Test fun ownerWifiExemptionDoesNotClaimAnUnimplementedAdapterOrGrantRouterPrivileges() {
        val result = capabilities(ownerWifi = true)
        assertEquals("UNAVAILABLE", result.getValue("wifi.station.control").status)
        assertEquals("UNAVAILABLE", result.getValue("wifi.station.control").accessLevel)
        assertEquals("NONE", result.getValue("wifi.station.control").adapterId)
        assertEquals("UNAVAILABLE", result.getValue("routes.apply").status)
        assertEquals("UNAVAILABLE", result.getValue("nat.configure").status)
        assertEquals("UNAVAILABLE", result.getValue("firewall.packet_rules.apply").status)
    }

    @Test fun unsupportedCapabilitiesAlwaysExplainTheirAbsence() {
        val unsupported = capabilities().values.filter { it.status == "UNAVAILABLE" }
        assertTrue(unsupported.isNotEmpty())
        assertTrue(unsupported.all { it.reason.isNotBlank() && it.adapterId == "NONE" })
    }
}
