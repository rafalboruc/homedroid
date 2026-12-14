package dev.homedroid

import android.net.wifi.WifiManager
import org.junit.Assert.*
import org.junit.Test

class RouterCoreTest {
    private fun meta(component: String = "test") = RouterCore.ObservationMeta(
        observedAtEpochMs = 1_765_000_000_000,
        component = component,
    )

    @Test fun physicalSourceAndroidNetworkAndKernelInterfaceAreIndependentModels() {
        val source = RouterCore.PhysicalSource(
            id = "modem-1",
            kind = RouterCore.SourceKind.CELLULAR,
            meta = meta(),
            isSupported = true,
            radioState = RouterCore.RadioState.ENABLED,
        )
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
        assertTrue(inventory.sources.single().isSupported == true)
        assertEquals(RouterCore.RadioState.ENABLED, inventory.sources.single().radioState)
        assertEquals(1, inventory.androidNetworks.size)
        assertEquals(1, inventory.kernelInterfaces.size)
        assertEquals(RouterCore.Zone.UPLINK, inventory.bindings.single().zone)
        assertEquals(RouterCore.Confidence.PROBABLE, inventory.bindings.single().confidence)
    }

    @Test fun cellularHardwareSeparatesLogicalModemsFromActiveSubscriptions() {
        val hardware = RouterCore.CellularHardware(
            activeModemCount = 1,
            supportedModemCount = 2,
            activeSubscriptions = listOf(
                RouterCore.CellularSubscription(
                    slotIndex = 0,
                    carrierName = "Example Carrier",
                    isEmbedded = false,
                    isOpportunistic = false,
                    isActiveDataSubscription = true,
                ),
            ),
            observedAtEpochMs = 100,
            accessLevel = RouterCore.AccessLevel.USER_CONSENT,
        )

        assertEquals(1, hardware.activeModemCount)
        assertEquals(2, hardware.supportedModemCount)
        assertEquals(1, hardware.activeSubscriptions!!.size)
        assertEquals(0, hardware.activeSubscriptions!!.single().slotIndex)
        assertEquals(true, hardware.activeSubscriptions!!.single().isActiveDataSubscription)
    }

    @Test fun cellularHardwareTracksIndependentDefaultDataVoiceAndSmsSelections() {
        val hardware = RouterCore.CellularHardware(
            activeModemCount = 2,
            supportedModemCount = 2,
            activeSubscriptions = listOf(
                RouterCore.CellularSubscription(
                    slotIndex = 0,
                    carrierName = "Carrier A",
                    isEmbedded = false,
                    isOpportunistic = false,
                    isActiveDataSubscription = true,
                ),
                RouterCore.CellularSubscription(
                    slotIndex = 1,
                    carrierName = "Carrier B",
                    isEmbedded = false,
                    isOpportunistic = false,
                    isActiveDataSubscription = false,
                ),
            ),
            defaultDataSelection = RouterCore.DefaultSubscriptionSelection(
                RouterCore.SubscriptionSelectionState.SELECTED,
                slotIndex = 0,
                carrierName = "Carrier A",
            ),
            defaultVoiceSelection = RouterCore.DefaultSubscriptionSelection(
                RouterCore.SubscriptionSelectionState.SELECTED,
                slotIndex = 1,
                carrierName = "Carrier B",
            ),
            defaultSmsSelection = RouterCore.DefaultSubscriptionSelection(
                RouterCore.SubscriptionSelectionState.NOT_SET,
            ),
            observedAtEpochMs = 100,
        )

        assertEquals(0, hardware.defaultDataSelection!!.slotIndex)
        assertEquals(1, hardware.defaultVoiceSelection!!.slotIndex)
        assertEquals(RouterCore.SubscriptionSelectionState.NOT_SET, hardware.defaultSmsSelection!!.state)
    }

    @Test fun telephonyMessagingAndSmsManagerSelectionAreSeparateFromSmsDefaultSelection() {
        val hardware = RouterCore.CellularHardware(
            activeSubscriptions = listOf(
                RouterCore.CellularSubscription(
                    slotIndex = 0,
                    carrierName = "Carrier A",
                    isEmbedded = false,
                    isOpportunistic = false,
                    isActiveDataSubscription = true,
                ),
            ),
            defaultSmsSelection = RouterCore.DefaultSubscriptionSelection(
                RouterCore.SubscriptionSelectionState.NOT_SET,
            ),
            telephonyMessagingSupported = true,
            smsManagerDefaultSelection = RouterCore.DefaultSubscriptionSelection(
                RouterCore.SubscriptionSelectionState.SELECTED,
                slotIndex = 0,
                carrierName = "Carrier A",
            ),
            observedAtEpochMs = 100,
        )

        assertEquals(RouterCore.SubscriptionSelectionState.NOT_SET, hardware.defaultSmsSelection!!.state)
        assertEquals(true, hardware.telephonyMessagingSupported)
        assertEquals(RouterCore.SubscriptionSelectionState.SELECTED, hardware.smsManagerDefaultSelection!!.state)
        assertEquals(0, hardware.smsManagerDefaultSelection!!.slotIndex)
    }

    @Test fun defaultSubscriptionSelectionCanRemainUnknownWithoutLeakingSubscriptionIds() {
        val selection = RouterCore.DefaultSubscriptionSelection(
            RouterCore.SubscriptionSelectionState.UNKNOWN,
        )

        assertNull(selection.slotIndex)
        assertNull(selection.carrierName)
        assertEquals(RouterCore.SubscriptionSelectionState.UNKNOWN, selection.state)
    }

    @Test fun cellularHardwareModelsPhysicalUiccCardsWithoutPersistentIdentifiers() {
        val hardware = RouterCore.CellularHardware(
            activeModemCount = 2,
            supportedModemCount = 2,
            activeSubscriptions = emptyList(),
            physicalCards = listOf(
                RouterCore.CellularCard(
                    physicalSlotIndex = 0,
                    isEuicc = false,
                    isRemovable = true,
                    supportsMultipleEnabledProfiles = false,
                ),
                RouterCore.CellularCard(
                    physicalSlotIndex = 1,
                    isEuicc = true,
                    isRemovable = false,
                    supportsMultipleEnabledProfiles = true,
                ),
            ),
            observedAtEpochMs = 100,
        )

        assertEquals(2, hardware.physicalCards!!.size)
        assertEquals(false, hardware.physicalCards!![0].isEuicc)
        assertEquals(true, hardware.physicalCards!![1].isEuicc)
        assertEquals(true, hardware.physicalCards!![1].supportsMultipleEnabledProfiles)
    }

    @Test fun wifiHardwareSeparatesBandsFromConcurrencyCapabilities() {
        val hardware = RouterCore.WifiHardware(
            band24GhzSupported = true,
            band5GhzSupported = true,
            band6GhzSupported = false,
            band60GhzSupported = false,
            wifiDirectSupported = true,
            staApConcurrencySupported = true,
            bridgedApConcurrencySupported = false,
            staBridgedApConcurrencySupported = false,
            staConcurrencyForLocalOnlyConnectionsSupported = true,
            staConcurrencyForMultiInternetSupported = false,
            dualBandSimultaneousSupported = true,
            multiInternetMode = "DISABLED",
            observedAtEpochMs = 100,
        )

        assertTrue(hardware.band24GhzSupported == true)
        assertTrue(hardware.band5GhzSupported == true)
        assertFalse(hardware.band6GhzSupported == true)
        assertTrue(hardware.wifiDirectSupported == true)
        assertTrue(hardware.staApConcurrencySupported == true)
        assertTrue(hardware.staConcurrencyForLocalOnlyConnectionsSupported == true)
        assertTrue(hardware.dualBandSimultaneousSupported == true)
        assertEquals("DISABLED", hardware.multiInternetMode)
    }

    @Test fun wifiHardwareAllowsUnknownValuesForUnavailablePlatformApis() {
        val hardware = RouterCore.WifiHardware(
            band24GhzSupported = null,
            band5GhzSupported = true,
            band6GhzSupported = null,
            band60GhzSupported = null,
            wifiDirectSupported = true,
            staApConcurrencySupported = null,
            bridgedApConcurrencySupported = null,
            staBridgedApConcurrencySupported = null,
            staConcurrencyForLocalOnlyConnectionsSupported = null,
            staConcurrencyForMultiInternetSupported = null,
            dualBandSimultaneousSupported = null,
            multiInternetMode = null,
            observedAtEpochMs = 100,
            confidence = RouterCore.Confidence.UNKNOWN,
        )

        assertNull(hardware.band24GhzSupported)
        assertNull(hardware.staApConcurrencySupported)
        assertEquals(RouterCore.Confidence.UNKNOWN, hardware.confidence)
    }

    @Test fun cellularFeatureAndDataSettingRemainSeparateFromRadioState() {
        val enabled = cellularSourceFromFeature(true, true, 100)
        val disabled = cellularSourceFromFeature(true, false, 100)
        val unknown = cellularSourceFromFeature(true, null, 100)

        assertNotNull(enabled)
        assertEquals("cellular-telephony", enabled!!.id)
        assertEquals(RouterCore.SourceKind.CELLULAR, enabled.kind)
        assertEquals(true, enabled.isSupported)
        assertEquals(true, enabled.dataEnabled)
        assertEquals(RouterCore.RadioState.UNKNOWN, enabled.radioState)
        assertEquals(RouterCore.Confidence.CONFIRMED, enabled.meta.confidence)

        assertEquals(false, disabled!!.dataEnabled)
        assertNull(unknown!!.dataEnabled)
        assertNull(cellularSourceFromFeature(false, null, 100))
        assertEquals(
            RouterCore.Confidence.UNKNOWN,
            cellularSourceFromFeature(null, null, 100)!!.meta.confidence,
        )
    }

    @Test fun cellularServiceStateIsNormalizedAndRadioPowerOffIsExplicit() {
        assertEquals("IN_SERVICE", cellularServiceStateName(android.telephony.ServiceState.STATE_IN_SERVICE))
        assertEquals("OUT_OF_SERVICE", cellularServiceStateName(android.telephony.ServiceState.STATE_OUT_OF_SERVICE))
        assertEquals("EMERGENCY_ONLY", cellularServiceStateName(android.telephony.ServiceState.STATE_EMERGENCY_ONLY))
        assertEquals("POWER_OFF", cellularServiceStateName(android.telephony.ServiceState.STATE_POWER_OFF))
        assertEquals("UNKNOWN", cellularServiceStateName(-1))

        val poweredOff = cellularSourceFromFeature(
            supported = true,
            dataEnabled = false,
            now = 100,
            voiceServiceState = "POWER_OFF",
            emergencyOnly = false,
        )
        assertEquals(RouterCore.RadioState.DISABLED, poweredOff!!.radioState)
    }

    @Test fun cellularSourceCarriesPublicServiceAndDataTelemetrySeparately() {
        val source = cellularSourceFromFeature(
            supported = true,
            dataEnabled = true,
            now = 100,
            voiceServiceState = "IN_SERVICE",
            isRoaming = false,
            operatorName = "Example Operator",
            emergencyOnly = false,
            dataConnectionState = "CONNECTED",
            dataConnectionAllowed = true,
            dataActivity = "INOUT",
            dataNetworkType = 20,
            dataNetworkTypeName = "NR",
        )

        assertNotNull(source)
        assertEquals("IN_SERVICE", source!!.voiceServiceState)
        assertEquals(false, source.isRoaming)
        assertEquals("Example Operator", source.operatorName)
        assertEquals(false, source.emergencyOnly)
        assertEquals("CONNECTED", source.dataConnectionState)
        assertEquals(true, source.dataConnectionAllowed)
        assertEquals("INOUT", source.dataActivity)
        assertEquals(20, source.dataNetworkType)
        assertEquals("NR", source.dataNetworkTypeName)
        assertEquals(RouterCore.RadioState.UNKNOWN, source.radioState)
    }

    @Test fun cellularDataConnectionAndActivityStatesAreNormalized() {
        assertEquals("DISCONNECTED", cellularDataConnectionStateName(android.telephony.TelephonyManager.DATA_DISCONNECTED))
        assertEquals("CONNECTING", cellularDataConnectionStateName(android.telephony.TelephonyManager.DATA_CONNECTING))
        assertEquals("CONNECTED", cellularDataConnectionStateName(android.telephony.TelephonyManager.DATA_CONNECTED))
        assertEquals("SUSPENDED", cellularDataConnectionStateName(android.telephony.TelephonyManager.DATA_SUSPENDED))
        assertEquals("UNKNOWN", cellularDataConnectionStateName(-1))
        assertEquals("NONE", cellularDataActivityName(android.telephony.TelephonyManager.DATA_ACTIVITY_NONE))
        assertEquals("INOUT", cellularDataActivityName(android.telephony.TelephonyManager.DATA_ACTIVITY_INOUT))
        assertEquals("UNKNOWN", cellularDataActivityName(-1))
    }

    @Test fun wifiRadioStateMapsAndroidPlatformStates() {
        assertEquals(
            RouterCore.RadioState.ENABLED,
            wifiRadioStateFromPlatformState(WifiManager.WIFI_STATE_ENABLED),
        )
        assertEquals(
            RouterCore.RadioState.DISABLED,
            wifiRadioStateFromPlatformState(WifiManager.WIFI_STATE_DISABLED),
        )
        assertEquals(
            RouterCore.RadioState.ENABLING,
            wifiRadioStateFromPlatformState(WifiManager.WIFI_STATE_ENABLING),
        )
        assertEquals(
            RouterCore.RadioState.DISABLING,
            wifiRadioStateFromPlatformState(WifiManager.WIFI_STATE_DISABLING),
        )
        assertEquals(RouterCore.RadioState.UNKNOWN, wifiRadioStateFromPlatformState(-1))
    }

    @Test fun android17LocalNetworkPermissionIsNotRequiredForTarget36() {
        assertEquals(
            RouterCore.LocalNetworkAccessState.NOT_REQUIRED,
            localNetworkAccessState(platformApi = 37, targetSdk = 36, permissionGranted = false),
        )
    }

    @Test fun android16DoesNotEnforceAndroid17LocalNetworkPermissionForTarget37() {
        assertEquals(
            RouterCore.LocalNetworkAccessState.NOT_REQUIRED,
            localNetworkAccessState(platformApi = 36, targetSdk = 37, permissionGranted = false),
        )
    }

    @Test fun android17Target37RequiresExplicitLocalNetworkGrant() {
        assertEquals(
            RouterCore.LocalNetworkAccessState.DENIED,
            localNetworkAccessState(platformApi = 37, targetSdk = 37, permissionGranted = false),
        )
        assertEquals(
            RouterCore.LocalNetworkAccessState.GRANTED,
            localNetworkAccessState(platformApi = 37, targetSdk = 37, permissionGranted = true),
        )
    }

    @Test fun tetheringInventoryRecordsAndroidReportedInterfacesWithoutInferringZones() {
        val inventory = RouterCore.TetheringInventory(
            interfaces = listOf(
                RouterCore.TetheredInterface(
                    type = "WIFI",
                    interfaceName = "swlan0",
                    networkTransport = RouterCore.Transport.WIFI,
                ),
                RouterCore.TetheredInterface(
                    type = "UNKNOWN",
                    interfaceName = "rndis0",
                    networkTransport = RouterCore.Transport.USB,
                ),
            ),
            observedAtEpochMs = 100,
        )

        assertEquals(2, inventory.interfaces.size)
        assertEquals("WIFI", inventory.interfaces[0].type)
        assertEquals("swlan0", inventory.interfaces[0].interfaceName)
        assertEquals(RouterCore.Transport.WIFI, inventory.interfaces[0].networkTransport)
        assertEquals("UNKNOWN", inventory.interfaces[1].type)
        assertEquals("rndis0", inventory.interfaces[1].interfaceName)
        assertEquals(RouterCore.Transport.USB, inventory.interfaces[1].networkTransport)
        assertEquals(RouterCore.Confidence.CONFIRMED, inventory.confidence)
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

    @Test fun interfaceNameProducesConfirmedAndroidNetworkBinding() {
        val network = RouterCore.AndroidNetwork(
            networkKey = "network-cellular",
            transports = setOf(RouterCore.Transport.CELLULAR),
            capabilities = emptySet(),
            isActive = true,
            isValidated = true,
            isMetered = true,
            isRoaming = false,
            linkAddresses = emptyList(),
            dnsServers = emptyList(),
            meta = meta(),
            interfaceName = "rmnet0",
        )
        val netdev = RouterCore.KernelInterface(
            name = "rmnet0",
            state = RouterCore.InterfaceState.UP,
            isLoopback = false,
            mtu = 1500,
            addresses = emptyList(),
            meta = meta(),
        )

        val binding = buildInterfaceBindings(listOf(network), listOf(netdev)).single()

        assertEquals("network-cellular", binding.androidNetworkKey)
        assertEquals("rmnet0", binding.kernelInterfaceName)
        assertEquals(RouterCore.Confidence.CONFIRMED, binding.confidence)
        assertEquals(RouterCore.Zone.UNKNOWN, binding.zone)
        assertNull(binding.physicalSourceId)
    }

    @Test fun unmatchedNetworkAndKernelInterfaceRemainSeparateAndUnknown() {
        val network = RouterCore.AndroidNetwork(
            networkKey = "network-wifi",
            transports = setOf(RouterCore.Transport.WIFI),
            capabilities = emptySet(),
            isActive = false,
            isValidated = null,
            isMetered = null,
            isRoaming = null,
            linkAddresses = emptyList(),
            dnsServers = emptyList(),
            meta = meta(),
            interfaceName = "swlan0",
        )
        val netdev = RouterCore.KernelInterface(
            name = "wlan-test0",
            state = RouterCore.InterfaceState.UP,
            isLoopback = false,
            mtu = 1500,
            addresses = emptyList(),
            meta = meta(),
        )

        val bindings = buildInterfaceBindings(listOf(network), listOf(netdev))

        assertEquals(2, bindings.size)
        assertEquals("network-wifi", bindings[0].androidNetworkKey)
        assertNull(bindings[0].kernelInterfaceName)
        assertEquals(RouterCore.Confidence.UNKNOWN, bindings[0].confidence)
        assertNull(bindings[1].androidNetworkKey)
        assertEquals("wlan-test0", bindings[1].kernelInterfaceName)
        assertEquals(RouterCore.Confidence.UNKNOWN, bindings[1].confidence)
    }

    @Test fun multipleAndroidNetworksCanShareOneConfirmedKernelInterface() {
        fun network(key: String) = RouterCore.AndroidNetwork(
            networkKey = key,
            transports = setOf(RouterCore.Transport.CELLULAR),
            capabilities = emptySet(),
            isActive = false,
            isValidated = null,
            isMetered = null,
            isRoaming = null,
            linkAddresses = emptyList(),
            dnsServers = emptyList(),
            meta = meta(),
            interfaceName = "rmnet0",
        )
        val netdev = RouterCore.KernelInterface(
            name = "rmnet0",
            state = RouterCore.InterfaceState.UP,
            isLoopback = false,
            mtu = 1500,
            addresses = emptyList(),
            meta = meta(),
        )

        val bindings = buildInterfaceBindings(
            listOf(network("network-a"), network("network-b")),
            listOf(netdev),
        )

        assertEquals(2, bindings.size)
        assertEquals(
            setOf("network-a", "network-b"),
            bindings.mapNotNull { it.androidNetworkKey }.toSet(),
        )
        assertTrue(bindings.all { it.kernelInterfaceName == "rmnet0" })
        assertTrue(bindings.all { it.confidence == RouterCore.Confidence.CONFIRMED })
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


    @Test fun wifiHardwareRecordsStandardsAndModeSpecificUsableChannels() {
        val hardware = RouterCore.WifiHardware(
            band24GhzSupported = true,
            band5GhzSupported = true,
            band6GhzSupported = false,
            band60GhzSupported = false,
            wifiDirectSupported = false,
            staApConcurrencySupported = true,
            bridgedApConcurrencySupported = false,
            staBridgedApConcurrencySupported = false,
            staConcurrencyForLocalOnlyConnectionsSupported = false,
            staConcurrencyForMultiInternetSupported = false,
            dualBandSimultaneousSupported = false,
            multiInternetMode = "DISABLED",
            standards = mapOf("802.11n" to true, "802.11ac" to true, "802.11ax" to false),
            channels = listOf(
                RouterCore.WifiChannel("2.4GHz", "STA", 2412, 0),
                RouterCore.WifiChannel("5GHz", "SAP", 5180, 2),
            ),
            observedAtEpochMs = 100,
        )

        assertEquals(true, hardware.standards!!["802.11n"])
        assertEquals(false, hardware.standards!!["802.11ax"])
        assertEquals(2, hardware.channels!!.size)
        assertEquals("STA", hardware.channels!![0].mode)
        assertEquals(2412, hardware.channels!![0].frequencyMhz)
        assertEquals("SAP", hardware.channels!![1].mode)
    }

    @Test fun wifiChannelRejectsUnknownBandOrMode() {
        assertThrows(IllegalArgumentException::class.java) {
            RouterCore.WifiChannel("900MHz", "STA", 900, 0)
        }
        assertThrows(IllegalArgumentException::class.java) {
            RouterCore.WifiChannel("5GHz", "P2P", 5180, 0)
        }
    }

}
