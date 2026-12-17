package dev.homedroid

/**
 * Read-only domain model for HomeDroid Router.
 *
 * This file deliberately has no Android dependencies. Android framework objects are translated
 * into these snapshots by the platform adapter, while the Web and Android clients consume the
 * same model. A missing relationship is represented as null/UNKNOWN, never guessed.
 */
object RouterCore {
    const val API_VERSION = 1

    enum class Zone {
        HOST, UPLINK, DOWNLINK, TRANSIT, UNKNOWN
    }

    enum class AccessLevel {
        OBSERVE, APP_API, USER_CONSENT, ROOT, SYSTEM, UNAVAILABLE
    }

    enum class Transport {
        CELLULAR, WIFI, ETHERNET, BLUETOOTH, VPN, USB, OTHER, UNKNOWN
    }

    enum class SourceKind {
        CELLULAR, WIFI, USB, ETHERNET, VPN, OTHER, UNKNOWN
    }

    enum class Confidence {
        CONFIRMED, PROBABLE, UNKNOWN
    }

    enum class InterfaceState {
        UP, DOWN, UNKNOWN
    }

    enum class RadioState {
        ENABLED, DISABLED, ENABLING, DISABLING, UNKNOWN
    }

    enum class LocalNetworkAccessState {
        NOT_REQUIRED, GRANTED, DENIED
    }

    enum class AddressFamily {
        IPV4, IPV6, UNKNOWN
    }

    /** Origin and time of an observation. Timestamps are Unix epoch milliseconds. */
    data class ObservationMeta(
        val observedAtEpochMs: Long,
        val component: String,
        val accessLevel: AccessLevel = AccessLevel.OBSERVE,
        val confidence: Confidence = Confidence.CONFIRMED,
    ) {
        init {
            require(observedAtEpochMs >= 0)
            require(component.isNotBlank())
        }
    }

    /** A physical or logical source such as a modem, Wi-Fi radio, USB adapter or VPN. */
    data class PhysicalSource(
        val id: String,
        val kind: SourceKind,
        val label: String? = null,
        val meta: ObservationMeta,
        val isSupported: Boolean? = null,
        val radioState: RadioState? = null,
        /** User's mobile-data setting for the default data subscription; not link availability. */
        val dataEnabled: Boolean? = null,
        /** Coarse service registration state; no cell/location identifiers are exposed. */
        val voiceServiceState: String? = null,
        val isRoaming: Boolean? = null,
        val operatorName: String? = null,
        val emergencyOnly: Boolean? = null,
        val dataConnectionState: String? = null,
        val dataConnectionAllowed: Boolean? = null,
        val dataActivity: String? = null,
        val dataNetworkType: Int? = null,
        val dataNetworkTypeName: String? = null,
    ) {
        init {
            require(id.isNotBlank())
            require(label == null || label.length <= 128)
        }
    }

    enum class SubscriptionSelectionState {
        SELECTED, NOT_SET, UNKNOWN
    }

    /** Default Android subscription choice. Subscription IDs are resolved internally and never exposed. */
    data class DefaultSubscriptionSelection(
        val state: SubscriptionSelectionState,
        val slotIndex: Int? = null,
        val carrierName: String? = null,
    ) {
        init {
            require(slotIndex == null || slotIndex >= 0)
            require(carrierName == null || carrierName.length <= 128)
            require(state == SubscriptionSelectionState.SELECTED || (slotIndex == null && carrierName == null))
        }
    }

    /** Logical modem configuration and currently active subscriptions; never a physical modem/SIM serial inventory. */
    data class CellularHardware(
        val activeModemCount: Int? = null,
        val supportedModemCount: Int? = null,
        val activeSubscriptions: List<CellularSubscription>? = null,
        val physicalCards: List<CellularCard>? = null,
        val defaultDataSelection: DefaultSubscriptionSelection? = null,
        val defaultVoiceSelection: DefaultSubscriptionSelection? = null,
        val defaultSmsSelection: DefaultSubscriptionSelection? = null,
        /** Whether Android exposes the telephony messaging feature on this device. */
        val telephonyMessagingSupported: Boolean? = null,
        /** SmsManager's resolved default; can differ from SubscriptionManager when only one SIM is active. */
        val smsManagerDefaultSelection: DefaultSubscriptionSelection? = null,
        val observedAtEpochMs: Long,
        val component: String = "SubscriptionManager/TelephonyManager",
        val accessLevel: AccessLevel = AccessLevel.APP_API,
        val confidence: Confidence = Confidence.CONFIRMED,
    ) {
        init {
            require(activeModemCount == null || activeModemCount >= 0)
            require(supportedModemCount == null || supportedModemCount >= 0)
            require(observedAtEpochMs >= 0)
            require(component.isNotBlank())
        }
    }

    /** Public Wi-Fi chipset capabilities and supported concurrency modes. Null means not exposed by this API/version. */
    data class WifiHardware(
        val band24GhzSupported: Boolean?,
        val band5GhzSupported: Boolean?,
        val band6GhzSupported: Boolean?,
        val band60GhzSupported: Boolean?,
        val wifiDirectSupported: Boolean?,
        val staApConcurrencySupported: Boolean?,
        val bridgedApConcurrencySupported: Boolean?,
        val staBridgedApConcurrencySupported: Boolean?,
        val staConcurrencyForLocalOnlyConnectionsSupported: Boolean?,
        val staConcurrencyForMultiInternetSupported: Boolean?,
        val dualBandSimultaneousSupported: Boolean?,
        val multiInternetMode: String?,
        /** IEEE 802.11 generations reported by WifiManager; missing keys are not inferred. */
        val standards: Map<String, Boolean>? = null,
        /** Channels currently usable per Android regulatory and radio-concurrency policy. */
        val channels: List<WifiChannel>? = null,
        val observedAtEpochMs: Long,
        val component: String = "WifiManager",
        val accessLevel: AccessLevel = AccessLevel.APP_API,
        val confidence: Confidence = Confidence.CONFIRMED,
    ) {
        init {
            require(observedAtEpochMs >= 0)
            require(component.isNotBlank())
            require(multiInternetMode == null || multiInternetMode in setOf("DISABLED", "DBS_AP", "MULTI_AP", "UNKNOWN"))
        }
    }

    /** A channel exposed by WifiManager for a specific band and operational mode. */
    data class WifiChannel(
        val band: String,
        val mode: String,
        val frequencyMhz: Int,
        /** Raw WifiAvailableChannel channel-width enum value, or null when the platform API is unavailable. */
        val channelWidthCode: Int?,
    ) {
        init {
            require(band in setOf("2.4GHz", "5GHz", "6GHz", "60GHz"))
            require(mode in setOf("STA", "SAP"))
            require(frequencyMhz > 0)
            require(channelWidthCode == null || channelWidthCode >= 0)
        }
    }

    /** Effective Android 17 local-network permission state for this app and platform/target pair. */
    data class LocalNetworkAccess(
        val state: LocalNetworkAccessState,
        val platformApi: Int,
        val targetSdk: Int,
        val permissionRequired: Boolean,
        val permissionGranted: Boolean?,
        val observedAtEpochMs: Long,
        val component: String = "PackageManager.checkSelfPermission(ACCESS_LOCAL_NETWORK)",
    ) {
        init {
            require(platformApi >= 1)
            require(targetSdk >= 1)
            require(observedAtEpochMs >= 0)
            require(permissionRequired == (state != LocalNetworkAccessState.NOT_REQUIRED))
            require(permissionGranted == null || permissionRequired)
            require((state == LocalNetworkAccessState.GRANTED) == (permissionGranted == true))
        }

        val accessAllowed: Boolean
            get() = state != LocalNetworkAccessState.DENIED
    }

    /** Currently tethered downstream interfaces reported by Android's public tethering API. */
    data class TetheringInventory(
        val interfaces: List<TetheredInterface>,
        val observedAtEpochMs: Long,
        val component: String = "TetheringManager.TetheringEventCallback",
        val accessLevel: AccessLevel = AccessLevel.APP_API,
        val confidence: Confidence = Confidence.CONFIRMED,
    ) {
        init {
            require(observedAtEpochMs >= 0)
            require(component.isNotBlank())
        }
    }

    /** Interface name and type from the public tethering API or an exact Android Network transport match. */
    data class TetheredInterface(
        val type: String,
        val interfaceName: String,
        /** Transport reported for the exact same interface by ConnectivityManager, if matched. */
        val networkTransport: Transport? = null,
    ) {
        init {
            require(type.isNotBlank())
            require(interfaceName.isNotBlank())
        }
    }

    /** Non-sensitive physical UICC/eUICC metadata. No card or profile identifiers are retained. */
    data class CellularCard(
        val physicalSlotIndex: Int?,
        val isEuicc: Boolean,
        val isRemovable: Boolean,
        val supportsMultipleEnabledProfiles: Boolean?,
    ) {
        init {
            require(physicalSlotIndex == null || physicalSlotIndex >= 0)
        }
    }

    /** Deliberately excludes subscription IDs, ICCID, phone number and other persistent identifiers. */
    data class CellularSubscription(
        val slotIndex: Int?,
        val carrierName: String?,
        val isEmbedded: Boolean?,
        val isOpportunistic: Boolean?,
        val isActiveDataSubscription: Boolean?,
    ) {
        init {
            require(slotIndex == null || slotIndex >= 0)
        }
    }

    /**
     * Snapshot of an Android Network. networkKey is opaque and valid only for the current
     * observation/session; it must not be treated as a permanent hardware identifier.
     */
    data class AndroidNetwork(
        val networkKey: String,
        val transports: Set<Transport>,
        val capabilities: Set<String>,
        val isActive: Boolean,
        val isValidated: Boolean?,
        val isMetered: Boolean?,
        val isRoaming: Boolean?,
        val linkAddresses: List<InterfaceAddress>,
        val dnsServers: List<String>,
        val meta: ObservationMeta,
        val routes: List<NetworkRoute> = emptyList(),
        val interfaceName: String? = null,
    ) {
        init {
            require(networkKey.isNotBlank())
            require(capabilities.all { it.isNotBlank() })
            require(dnsServers.all { it.isNotBlank() })
        }
    }

    /** Snapshot of one kernel netdev as visible to the app process. */
    data class KernelInterface(
        val name: String,
        val state: InterfaceState,
        val isLoopback: Boolean,
        val mtu: Int?,
        val addresses: List<InterfaceAddress>,
        val meta: ObservationMeta,
        val ifIndex: Int? = null,
        val rxBytes: Long? = null,
        val txBytes: Long? = null,
    ) {
        init {
            require(name.isNotBlank())
            require(ifIndex == null || ifIndex >= 0)
            require(rxBytes == null || rxBytes >= 0)
            require(txBytes == null || txBytes >= 0)
            require(mtu == null || mtu > 0)
        }
    }


    data class NetworkRoute(
        val destination: String,
        val gateway: String?,
        val isDefault: Boolean,
    ) {
        init {
            require(destination.isNotBlank())
        }
    }

    data class InterfaceAddress(
        val address: String,
        val prefixLength: Int?,
        val family: AddressFamily,
    ) {
        init {
            require(address.isNotBlank())
            require(prefixLength == null || prefixLength in 0..128)
        }
    }

    /**
     * Explicit, confidence-labelled association between otherwise independent models.
     * Null identifiers are normal: Android Network, physical source and netdev are not 1:1.
     */
    data class InterfaceBinding(
        val physicalSourceId: String? = null,
        val androidNetworkKey: String? = null,
        val kernelInterfaceName: String? = null,
        val zone: Zone = Zone.UNKNOWN,
        val confidence: Confidence = Confidence.UNKNOWN,
    ) {
        init {
            require(physicalSourceId == null || physicalSourceId.isNotBlank())
            require(androidNetworkKey == null || androidNetworkKey.isNotBlank())
            require(kernelInterfaceName == null || kernelInterfaceName.isNotBlank())
        }
    }


    /** Availability is reported per operation, never as a blanket "root available" flag. */
    data class Capability(
        val id: String,
        val operation: String,
        val accessLevel: AccessLevel,
        val available: Boolean,
        val reason: String? = null,
        val adapterId: String,
        val verifiedAtEpochMs: Long,
    ) {
        init {
            require(id.isNotBlank())
            require(operation.isNotBlank())
            require(adapterId.isNotBlank())
            require(reason == null || reason.isNotBlank())
            require(verifiedAtEpochMs >= 0)
            require(!available || accessLevel != AccessLevel.UNAVAILABLE)
        }
    }

    data class Inventory(
        val sources: List<PhysicalSource>,
        val androidNetworks: List<AndroidNetwork>,
        val kernelInterfaces: List<KernelInterface>,
        val bindings: List<InterfaceBinding>,
        val meta: ObservationMeta,
        val warnings: List<String> = emptyList(),
        val capabilities: List<Capability> = emptyList(),
        val cellularHardware: CellularHardware? = null,
        val wifiHardware: WifiHardware? = null,
        val tethering: TetheringInventory? = null,
        val localNetworkAccess: LocalNetworkAccess? = null,
    ) {
        init {
            require(warnings.all { it.isNotBlank() })
            require(capabilities.map { it.id }.distinct().size == capabilities.size)
            require(bindings.all { binding ->
                binding.physicalSourceId == null || sources.any { it.id == binding.physicalSourceId }
            })
            require(bindings.all { binding ->
                binding.androidNetworkKey == null || androidNetworks.any { it.networkKey == binding.androidNetworkKey }
            })
            require(bindings.all { binding ->
                binding.kernelInterfaceName == null || kernelInterfaces.any { it.name == binding.kernelInterfaceName }
            })
        }

        val isEmpty: Boolean
            get() = sources.isEmpty() && androidNetworks.isEmpty() && kernelInterfaces.isEmpty()
    }
}
