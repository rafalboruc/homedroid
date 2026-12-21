package dev.homedroid

/**
 * Capability policy for an ordinary, non-root HomeDroid installation.
 *
 * This is deliberately a declaration of what the app can observe or request through public
 * Android APIs, not an executor. A capability is never reported as available merely because
 * Android exposes a related API: an implemented adapter and its required access must both exist.
 */
internal object RouterNoRootPolicy {
    data class Capability(
        val id: String,
        val status: String,
        val accessLevel: String,
        val adapterId: String,
        val reason: String,
    )

    fun evaluate(
        androidApi: Int,
        writeSettingsGranted: Boolean,
        tetherPrivilegedGranted: Boolean,
        ownerOrSystemWifiControl: Boolean,
    ): List<Capability> {
        require(androidApi >= 26)

        val tetherInventory = androidApi >= 30
        val tetherControl = androidApi >= 36
        val tetherPermission = writeSettingsGranted || tetherPrivilegedGranted

        return listOf(
            Capability(
                "network.inventory", "AVAILABLE", "OBSERVE", "CONNECTIVITY_MANAGER",
                "Reads Android Network, LinkProperties and available interface metadata.",
            ),
            Capability(
                "traffic.interface_counters",
                if (androidApi >= 31) "AVAILABLE" else "UNAVAILABLE",
                "OBSERVE", "TRAFFIC_STATS",
                if (androidApi >= 31) "Per-interface TrafficStats is available on this Android version."
                else "Per-interface TrafficStats requires Android 12 (API 31) or newer.",
            ),
            Capability(
                "tethering.inventory",
                if (tetherInventory) "AVAILABLE" else "UNAVAILABLE",
                "APP_API", "TETHERING_MANAGER",
                if (tetherInventory) "Public tethering inventory callbacks are available; client enumeration is not implied."
                else "Public TetheringManager inventory requires Android 11 (API 30) or newer.",
            ),
            Capability(
                "tethering.control",
                when {
                    !tetherControl -> "UNAVAILABLE"
                    tetherPermission -> "AVAILABLE"
                    else -> "REQUIRES_PERMISSION"
                },
                if (tetherControl) "USER_CONSENT" else "UNAVAILABLE",
                if (tetherControl) "TETHERING_MANAGER" else "NONE",
                when {
                    !tetherControl -> "Public startTethering/stopTethering control requires Android 16 (API 36) or newer."
                    tetherPermission -> "A permission path is present; the operation still needs runtime callback and state verification."
                    else -> "Requires TETHER_PRIVILEGED or the user's special WRITE_SETTINGS access."
                },
            ),
            Capability(
                "wifi.station.control",
                when {
                    ownerOrSystemWifiControl -> "AVAILABLE"
                    androidApi >= 29 -> "USER_ACTION_REQUIRED"
                    else -> "AVAILABLE"
                },
                if (ownerOrSystemWifiControl || androidApi < 29) "APP_API" else "USER_CONSENT",
                if (ownerOrSystemWifiControl || androidApi < 29) "WIFI_MANAGER" else "SYSTEM_SETTINGS",
                if (androidApi >= 29 && !ownerOrSystemWifiControl)
                    "Android 10+ prevents ordinary apps from toggling Wi-Fi directly; open system Wi-Fi settings."
                else "Wi-Fi radio control is exposed by this installation; verify the resulting radio state.",
            ),
            Capability(
                "lan.client_inventory", "UNAVAILABLE", "UNAVAILABLE", "NONE",
                "The public tethering inventory does not expose a reliable, supported list of connected hotspot clients.",
            ),
            Capability(
                "vpn.packet_tunnel", "UNAVAILABLE", "UNAVAILABLE", "NONE",
                "A VpnService adapter and user-consent flow are not implemented in this build.",
            ),
            Capability(
                "routes.apply", "UNAVAILABLE", "UNAVAILABLE", "NONE",
                "Ordinary third-party apps cannot apply system routing-table changes without privileged system access.",
            ),
            Capability(
                "nat.configure", "UNAVAILABLE", "UNAVAILABLE", "NONE",
                "System NAT configuration is not exposed to ordinary third-party apps.",
            ),
            Capability(
                "forwarding.configure", "UNAVAILABLE", "UNAVAILABLE", "NONE",
                "Kernel IP forwarding is controlled by the system and is not writable by an ordinary app.",
            ),
            Capability(
                "firewall.packet_rules.apply", "UNAVAILABLE", "UNAVAILABLE", "NONE",
                "The existing HomeDroid dashboard firewall is not a packet filter for Android forwarding traffic.",
            ),
            Capability(
                "wan.failover", "UNAVAILABLE", "UNAVAILABLE", "NONE",
                "No system route-selection adapter is implemented; Android network observation is not WAN failover.",
            ),
        )
    }
}
