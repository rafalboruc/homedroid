package dev.homedroid

import org.junit.Assert.*
import org.junit.Test

class RouterCoreTest {
    private fun meta(component: String = "test") = RouterCore.ObservationMeta(
        observedAtEpochMs = 1_765_000_000_000,
        component = component,
    )

    @Test fun physicalSourceAndroidNetworkAndKernelInterfaceAreIndependentModels() {
        val source = RouterCore.PhysicalSource("modem-1", RouterCore.SourceKind.CELLULAR, meta = meta())
        val network = RouterCore.AndroidNetwork(
            networkKey = "network-session-1",
            transports = setOf(RouterCore.Transport.CELLULAR),
            capabilities = setOf("INTERNET", "VALIDATED"),
            isActive = true,
            isValidated = true,
            isMetered = true,
            isRoaming = false,
            linkAddresses = emptyList(),
            dnsServers = listOf("1.1.1.1"),
            meta = meta("ConnectivityManager"),
        )
        val netdev = RouterCore.KernelInterface(
            name = "rmnet_data0",
            state = RouterCore.InterfaceState.UP,
            isLoopback = false,
            mtu = 1500,
            addresses = emptyList(),
            meta = meta("NetworkInterface"),
        )

        val inventory = RouterCore.Inventory(
            sources = listOf(source),
            androidNetworks = listOf(network),
            kernelInterfaces = listOf(netdev),
            bindings = listOf(
                RouterCore.InterfaceBinding(
                    physicalSourceId = source.id,
                    androidNetworkKey = network.networkKey,
                    kernelInterfaceName = netdev.name,
                    zone = RouterCore.Zone.UPLINK,
                    confidence = RouterCore.Confidence.PROBABLE,
                ),
            ),
            meta = meta("RouterInterfaceManager"),
        )

        assertEquals(1, inventory.sources.size)
        assertEquals(1, inventory.androidNetworks.size)
        assertEquals(1, inventory.kernelInterfaces.size)
        assertEquals(RouterCore.Zone.UPLINK, inventory.bindings.single().zone)
        assertEquals(RouterCore.Confidence.PROBABLE, inventory.bindings.single().confidence)
    }

    @Test fun unknownAndUnmappedRelationshipsAreValid() {
        val inventory = RouterCore.Inventory(
            sources = emptyList(),
            androidNetworks = listOf(
                RouterCore.AndroidNetwork(
                    networkKey = "opaque-network",
                    transports = setOf(RouterCore.Transport.UNKNOWN),
                    capabilities = emptySet(),
                    isActive = false,
                    isValidated = null,
                    isMetered = null,
                    isRoaming = null,
                    linkAddresses = emptyList(),
                    dnsServers = emptyList(),
                    meta = meta(),
                ),
            ),
            kernelInterfaces = listOf(
                RouterCore.KernelInterface(
                    name = "vendor_net0",
                    state = RouterCore.InterfaceState.UNKNOWN,
                    isLoopback = false,
                    mtu = null,
                    addresses = emptyList(),
                    meta = meta(),
                ),
            ),
            bindings = listOf(RouterCore.InterfaceBinding()),
            meta = meta(),
        )

        assertFalse(inventory.isEmpty)
        assertEquals(RouterCore.Zone.UNKNOWN, inventory.bindings.single().zone)
        assertEquals(RouterCore.Confidence.UNKNOWN, inventory.bindings.single().confidence)
        assertNull(inventory.bindings.single().androidNetworkKey)
    }

    @Test fun emptyInventoryIsNotAnObservationOfZeroTrafficOrNoConnectivity() {
        val inventory = RouterCore.Inventory(
            sources = emptyList(),
            androidNetworks = emptyList(),
            kernelInterfaces = emptyList(),
            bindings = emptyList(),
            meta = meta(),
        )

        assertTrue(inventory.isEmpty)
        assertTrue(inventory.androidNetworks.isEmpty())
        assertTrue(inventory.kernelInterfaces.isEmpty())
    }

    @Test fun metadataRequiresAnOriginAndNonNegativeTimestamp() {
        assertThrows(IllegalArgumentException::class.java) {
            RouterCore.ObservationMeta(-1, "test")
        }
        assertThrows(IllegalArgumentException::class.java) {
            RouterCore.ObservationMeta(1, " ")
        }
    }

    @Test fun inventoryRejectsDanglingBindings() {
        val invalid = RouterCore.InterfaceBinding(androidNetworkKey = "missing")
        assertThrows(IllegalArgumentException::class.java) {
            RouterCore.Inventory(
                sources = emptyList(),
                androidNetworks = emptyList(),
                kernelInterfaces = emptyList(),
                bindings = listOf(invalid),
                meta = meta(),
            )
        }
    }

    @Test fun capabilityReportsAvailabilityPerOperation() {
        val read = RouterCore.Capability(
            id = "interfaces.read",
            operation = "interfaces.read",
            accessLevel = RouterCore.AccessLevel.APP_API,
            available = true,
            adapterId = "android-read-only",
            verifiedAtEpochMs = 10,
        )
        val write = RouterCore.Capability(
            id = "routes.apply",
            operation = "routes.apply",
            accessLevel = RouterCore.AccessLevel.UNAVAILABLE,
            available = false,
            reason = "The current adapter is read-only.",
            adapterId = "android-read-only",
            verifiedAtEpochMs = 10,
        )
        assertTrue(read.available)
        assertFalse(write.available)
        assertEquals(RouterCore.AccessLevel.UNAVAILABLE, write.accessLevel)
    }

    @Test fun unavailableCapabilityCannotBeMarkedAvailable() {
        assertThrows(IllegalArgumentException::class.java) {
            RouterCore.Capability(
                id = "routes.apply",
                operation = "routes.apply",
                accessLevel = RouterCore.AccessLevel.UNAVAILABLE,
                available = true,
                adapterId = "test",
                verifiedAtEpochMs = 10,
            )
        }
    }

}
