package dev.homedroid

import android.content.Context
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.TetheringManager
import android.net.TetheringInterface
import android.net.wifi.WifiManager
import android.telephony.TelephonyManager
import android.telephony.SubscriptionManager
import android.telephony.SmsManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.TrafficStats
import android.os.Build
import java.net.Inet4Address
import java.net.Inet6Address
import java.net.NetworkInterface
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

/**
 * Android-backed, read-only adapter for the RouterCore inventory.
 *
 * It deliberately does not infer a physical modem/SIM from a transport, nor a HOST/WAN/LAN
 * role from a netdev name. Android Network and kernel interfaces remain separate until a
 * defensible mapping source exists.
 */
class RouterInterfaceManager(context: Context) {
    private val appContext = context.applicationContext

    fun snapshot(): RouterCore.Inventory {
        val now = System.currentTimeMillis()
        val warnings = mutableListOf<String>()
        val connectivity = runCatching {
            appContext.getSystemService(ConnectivityManager::class.java)
        }.onFailure {
            warnings += "ConnectivityManager unavailable: ${it.javaClass.simpleName}"
        }.getOrNull()

        val activeNetwork = runCatching { connectivity?.activeNetwork }
            .onFailure { warnings += "Active network unavailable: ${it.javaClass.simpleName}" }
            .getOrNull()

        val networks = if (connectivity == null) {
            emptyList()
        } else {
            runCatching {
                connectivity.allNetworks.map { network ->
                    val capabilities = runCatching { connectivity.getNetworkCapabilities(network) }
                        .onFailure { warnings += "Network capabilities unavailable: ${it.javaClass.simpleName}" }
                        .getOrNull()
                    val links = runCatching { connectivity.getLinkProperties(network) }
                        .onFailure { warnings += "Network link properties unavailable: ${it.javaClass.simpleName}" }
                        .getOrNull()
                    networkSnapshot(network, capabilities, links, network == activeNetwork, now)
                }
            }.onFailure {
                warnings += "Android network inventory incomplete: ${it.javaClass.simpleName}"
            }.getOrDefault(emptyList())
        }

        val interfaces = runCatching {
            Collections.list(NetworkInterface.getNetworkInterfaces()).map { networkInterface ->
                val addresses = runCatching {
                    networkInterface.interfaceAddresses.mapNotNull { link ->
                        val address = link.address.hostAddress ?: return@mapNotNull null
                        RouterCore.InterfaceAddress(
                            address = address,
                            prefixLength = link.networkPrefixLength.toInt().takeIf { it >= 0 },
                            family = addressFamily(link.address)
                        )
                    }
                }.getOrDefault(emptyList())

                val rxBytes = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    runCatching { TrafficStats.getRxBytes(networkInterface.name) }
                        .getOrNull()?.takeIf { it >= 0L }
                } else null
                val txBytes = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    runCatching { TrafficStats.getTxBytes(networkInterface.name) }
                        .getOrNull()?.takeIf { it >= 0L }
                } else null

                RouterCore.KernelInterface(
                    name = networkInterface.name,
                    state = if (runCatching { networkInterface.isUp }.getOrDefault(false))
                        RouterCore.InterfaceState.UP else RouterCore.InterfaceState.DOWN,
                    isLoopback = runCatching { networkInterface.isLoopback }.getOrDefault(false),
                    mtu = runCatching { networkInterface.mtu }.getOrNull()?.takeIf { it > 0 },
                    addresses = addresses,
                    meta = RouterCore.ObservationMeta(
                        observedAtEpochMs = now,
                        component = "java.net.NetworkInterface",
                        accessLevel = RouterCore.AccessLevel.OBSERVE,
                        confidence = RouterCore.Confidence.CONFIRMED
                    ),
                    ifIndex = networkInterface.index.takeIf { it >= 0 },
                    rxBytes = rxBytes,
                    txBytes = txBytes
                )
            }
        }.onFailure {
            warnings += "Kernel interface inventory incomplete: ${it.javaClass.simpleName}"
        }.getOrDefault(emptyList())

        val localNetworkAccess = LocalNetworkAccess.snapshot(appContext, now)
        val cellularPermissionGranted = hasCellularServicePermissions()
        val cellularRadioAccessSupported = appContext.packageManager
            .hasSystemFeature(PackageManager.FEATURE_TELEPHONY_RADIO_ACCESS)
        val cellularDataFeatureSupported = appContext.packageManager
            .hasSystemFeature(PackageManager.FEATURE_TELEPHONY_DATA)
        val cellularSubscriptionFeatureSupported = appContext.packageManager
            .hasSystemFeature(PackageManager.FEATURE_TELEPHONY_SUBSCRIPTION)
        val cellularHardware = readCellularHardware(now, warnings, cellularSubscriptionFeatureSupported)
        val wifiHardware = readWifiHardware(now, warnings)
        val tethering = readTetheringInventory(now, warnings, networks)
        val sources = listOfNotNull(readCellularSource(now, warnings)) + readWifiSource(now, warnings)
        val bindings = buildInterfaceBindings(networks, interfaces, tethering)

        val meta = RouterCore.ObservationMeta(
            observedAtEpochMs = now,
            component = "RouterInterfaceManager",
            accessLevel = RouterCore.AccessLevel.APP_API,
            confidence = if (warnings.isEmpty()) RouterCore.Confidence.CONFIRMED else RouterCore.Confidence.PROBABLE
        )

        return RouterCore.Inventory(
            sources = sources,
            androidNetworks = networks,
            kernelInterfaces = interfaces,
            bindings = bindings,
            meta = meta,
            warnings = warnings,
            capabilities = capabilities(
                now, cellularPermissionGranted, cellularRadioAccessSupported,
                cellularDataFeatureSupported, cellularSubscriptionFeatureSupported,
                Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                    appContext.checkSelfPermission(android.Manifest.permission.READ_BASIC_PHONE_STATE) == PackageManager.PERMISSION_GRANTED,
                wifiHardwareReadAvailable = wifiHardware != null,
                localNetworkAccess = localNetworkAccess
            ),
            cellularHardware = cellularHardware,
            wifiHardware = wifiHardware,
            tethering = tethering,
            localNetworkAccess = localNetworkAccess
        )
    }

    /**
     * Reads active tethered interfaces using the public Android 16 API. This is observation only:
     * it does not start, stop, or configure tethering. Older Android versions report unavailable.
     */
    private fun readTetheringInventory(
        now: Long,
        warnings: MutableList<String>,
        networks: List<RouterCore.AndroidNetwork>,
    ): RouterCore.TetheringInventory? {
        if (Build.VERSION.SDK_INT < 36) return null

        val manager = runCatching {
            appContext.getSystemService(TetheringManager::class.java)
        }.onFailure {
            warnings += "TetheringManager unavailable: ${it.javaClass.simpleName}"
        }.getOrNull() ?: return null

        val result = AtomicReference<List<RouterCore.TetheredInterface>?>(null)
        val received = CountDownLatch(1)
        val callback = object : TetheringManager.TetheringEventCallback {
            override fun onTetheredInterfacesChanged(interfaces: MutableSet<TetheringInterface>) {
                result.set(interfaces.map { item ->
                    val interfaceName = item.getInterface()
                    // The public tethering type currently exposes Wi-Fi only. For other
                    // downstream types, use only a unique Android Network matched by exact
                    // interface name; never infer a transport from a netdev naming convention.
                    val matchingNetwork = networks.singleOrNull { it.interfaceName == interfaceName }
                    val transport = matchingNetwork?.transports
                        ?.singleOrNull { it != RouterCore.Transport.UNKNOWN }
                    val type = when {
                        item.type == TetheringManager.TETHERING_WIFI -> "WIFI"
                        else -> when (transport) {
                            RouterCore.Transport.WIFI -> "WIFI"
                            RouterCore.Transport.USB -> "USB"
                            RouterCore.Transport.BLUETOOTH -> "BLUETOOTH"
                            RouterCore.Transport.ETHERNET -> "ETHERNET"
                            else -> "UNKNOWN"
                        }
                    }
                    RouterCore.TetheredInterface(
                        type = type,
                        interfaceName = interfaceName,
                        networkTransport = transport,
                    )
                })
                received.countDown()
            }
        }

        return try {
            manager.registerTetheringEventCallback({ command -> command.run() }, callback)
            val interfacesReceived = received.await(1200, TimeUnit.MILLISECONDS)
            if (!interfacesReceived) {
                warnings += "Tethered interface inventory timed out."
                null
            } else {
                RouterCore.TetheringInventory(
                    interfaces = result.get().orEmpty(),
                    observedAtEpochMs = now,
                    confidence = RouterCore.Confidence.CONFIRMED,
                )
            }
        } catch (error: Exception) {
            warnings += "Tethered interface inventory unavailable: ${error.javaClass.simpleName}"
            null
        } finally {
            runCatching { manager.unregisterTetheringEventCallback(callback) }
        }
    }

    /**
     * Reports public Android telephony state. Persistent SIM/device identifiers and cellular
     * control are intentionally out of scope.
     */
    private fun hasPhoneStatePermission(): Boolean =
        appContext.checkSelfPermission(android.Manifest.permission.READ_PHONE_STATE) == PackageManager.PERMISSION_GRANTED

    private fun hasCellularServicePermissions(): Boolean =
        hasPhoneStatePermission() &&
            appContext.checkSelfPermission(android.Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED

    /**
     * Reads logical modem counts and active subscription metadata only.
     * No SIM serial, ICCID, IMSI, IMEI, phone number or cell location is requested.
     */
    private fun readCellularHardware(
        now: Long,
        warnings: MutableList<String>,
        subscriptionFeatureSupported: Boolean,
    ): RouterCore.CellularHardware? {
        if (!subscriptionFeatureSupported) return null

        val telephony = runCatching {
            appContext.getSystemService(TelephonyManager::class.java)
        }.onFailure {
            warnings += "Cellular modem inventory unavailable: ${it.javaClass.simpleName}"
        }.getOrNull()

        val activeModemCount = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            runCatching { telephony?.activeModemCount }
                .onFailure { warnings += "Active modem count unavailable: ${it.javaClass.simpleName}" }
                .getOrNull()
        } else null

        val supportedModemCount = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            runCatching { telephony?.supportedModemCount }
                .onFailure { warnings += "Supported modem count unavailable: ${it.javaClass.simpleName}" }
                .getOrNull()
        } else null

        val subscriptionInfos = if (hasPhoneStatePermission()) {
            runCatching {
                appContext.getSystemService(SubscriptionManager::class.java)
                    ?.activeSubscriptionInfoList.orEmpty()
            }.onFailure {
                warnings += "Active SIM subscriptions unavailable: ${it.javaClass.simpleName}"
            }.getOrNull()
        } else null

        val activeDataSubId = if (
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && hasPhoneStatePermission()
        ) {
            runCatching { SubscriptionManager.getActiveDataSubscriptionId() }
                .getOrDefault(SubscriptionManager.INVALID_SUBSCRIPTION_ID)
        } else SubscriptionManager.INVALID_SUBSCRIPTION_ID

        val subscriptions = subscriptionInfos?.map { info ->
            RouterCore.CellularSubscription(
                slotIndex = info.simSlotIndex.takeIf { it >= 0 },
                carrierName = info.carrierName?.toString()?.takeIf { it.isNotBlank() },
                isEmbedded = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) info.isEmbedded else null,
                isOpportunistic = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) info.isOpportunistic else null,
                isActiveDataSubscription = if (activeDataSubId >= 0)
                    info.subscriptionId == activeDataSubId else null,
            )
        }

        fun defaultSelection(label: String, readSubscriptionId: () -> Int): RouterCore.DefaultSubscriptionSelection {
            if (!hasPhoneStatePermission()) {
                return RouterCore.DefaultSubscriptionSelection(
                    RouterCore.SubscriptionSelectionState.UNKNOWN
                )
            }
            val subscriptionId = runCatching(readSubscriptionId).onFailure {
                warnings += "Default SIM selection ($label) unavailable: ${it.javaClass.simpleName}"
            }.getOrNull() ?: return RouterCore.DefaultSubscriptionSelection(
                RouterCore.SubscriptionSelectionState.UNKNOWN
            )
            if (subscriptionId == SubscriptionManager.INVALID_SUBSCRIPTION_ID) {
                return RouterCore.DefaultSubscriptionSelection(RouterCore.SubscriptionSelectionState.NOT_SET)
            }
            val selected = subscriptionInfos?.firstOrNull { it.subscriptionId == subscriptionId }
            return RouterCore.DefaultSubscriptionSelection(
                state = RouterCore.SubscriptionSelectionState.SELECTED,
                slotIndex = selected?.simSlotIndex?.takeIf { it >= 0 },
                carrierName = selected?.carrierName?.toString()?.takeIf { it.isNotBlank() },
            )
        }

        val defaultDataSelection = defaultSelection("DATA") {
            SubscriptionManager.getDefaultDataSubscriptionId()
        }
        val defaultVoiceSelection = defaultSelection("VOICE") {
            SubscriptionManager.getDefaultVoiceSubscriptionId()
        }
        val defaultSmsSelection = defaultSelection("SMS") {
            SubscriptionManager.getDefaultSmsSubscriptionId()
        }
        val telephonyMessagingSupported = appContext.packageManager
            .hasSystemFeature(PackageManager.FEATURE_TELEPHONY_MESSAGING)
        val smsManagerDefaultSelection = if (telephonyMessagingSupported) {
            defaultSelection("SMS_MANAGER") { SmsManager.getDefaultSmsSubscriptionId() }
        } else null

        val physicalCards = if (
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            appContext.checkSelfPermission(android.Manifest.permission.READ_BASIC_PHONE_STATE) ==
            PackageManager.PERMISSION_GRANTED
        ) {
            runCatching {
                telephony?.getUiccCardsInfo().orEmpty().map { card ->
                    RouterCore.CellularCard(
                        physicalSlotIndex = card.physicalSlotIndex.takeIf { it >= 0 },
                        isEuicc = card.isEuicc,
                        isRemovable = card.isRemovable,
                        supportsMultipleEnabledProfiles = card.isMultipleEnabledProfilesSupported,
                    )
                }
            }.onFailure {
                warnings += "Physical UICC inventory unavailable: ${it.javaClass.simpleName}"
            }.getOrNull()
        } else null

        return RouterCore.CellularHardware(
            activeModemCount = activeModemCount,
            supportedModemCount = supportedModemCount,
            activeSubscriptions = subscriptions,
            physicalCards = physicalCards,
            defaultDataSelection = defaultDataSelection,
            defaultVoiceSelection = defaultVoiceSelection,
            defaultSmsSelection = defaultSmsSelection,
            telephonyMessagingSupported = telephonyMessagingSupported,
            smsManagerDefaultSelection = smsManagerDefaultSelection,
            observedAtEpochMs = now,
            accessLevel = if (subscriptions != null) RouterCore.AccessLevel.USER_CONSENT
                else RouterCore.AccessLevel.APP_API,
            confidence = if (activeModemCount != null || subscriptions != null || physicalCards != null || telephonyMessagingSupported)
                RouterCore.Confidence.CONFIRMED else RouterCore.Confidence.UNKNOWN,
        )
    }

    private fun readCellularSource(
        now: Long,
        warnings: MutableList<String>,
    ): RouterCore.PhysicalSource? {
        val supported = runCatching {
            appContext.packageManager.hasSystemFeature(PackageManager.FEATURE_TELEPHONY)
        }.onFailure {
            warnings += "Cellular telephony feature status unavailable: ${it.javaClass.simpleName}"
        }.getOrNull()

        if (supported == false) return null

        val telephony = runCatching {
            appContext.getSystemService(TelephonyManager::class.java)
        }.onFailure {
            warnings += "TelephonyManager unavailable: ${it.javaClass.simpleName}"
        }.getOrNull()

        val dataFeatureSupported = appContext.packageManager
            .hasSystemFeature(PackageManager.FEATURE_TELEPHONY_DATA)
        val dataEnabled = if (
            dataFeatureSupported &&
            appContext.checkSelfPermission(android.Manifest.permission.READ_PHONE_STATE) == PackageManager.PERMISSION_GRANTED
        ) {
            runCatching { telephony?.isDataEnabled }
                .onFailure { warnings += "Cellular data setting unavailable: ${it.javaClass.simpleName}" }
                .getOrNull()
        } else {
            null
        }

        var voiceServiceState: String? = null
        var isRoaming: Boolean? = null
        var operatorName: String? = null
        var emergencyOnly: Boolean? = null
        var dataConnectionState: String? = null
        var dataConnectionAllowed: Boolean? = null
        var dataActivity: String? = null
        var dataNetworkType: Int? = null
        var dataNetworkTypeName: String? = null

        if (telephony != null && hasCellularServicePermissions() &&
            appContext.packageManager.hasSystemFeature(PackageManager.FEATURE_TELEPHONY_RADIO_ACCESS)
        ) {
            runCatching {
                val state = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    telephony.getServiceState(TelephonyManager.INCLUDE_LOCATION_DATA_NONE)
                } else {
                    telephony.serviceState
                }
                if (state != null) {
                    voiceServiceState = cellularServiceStateName(state.state)
                    isRoaming = state.roaming
                    operatorName = state.operatorAlphaLong?.takeIf { it.isNotBlank() }
                    emergencyOnly = voiceServiceState == "EMERGENCY_ONLY"
                }
                dataNetworkType = telephony.dataNetworkType
                dataNetworkTypeName = dataNetworkType?.let(::cellularDataNetworkTypeName)
            }.onFailure {
                warnings += "Cellular service state unavailable: ${it.javaClass.simpleName}"
            }
        }

        if (telephony != null && dataFeatureSupported && hasPhoneStatePermission()) {
            runCatching {
                dataConnectionState = cellularDataConnectionStateName(telephony.dataState)
                dataActivity = cellularDataActivityName(telephony.dataActivity)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    dataConnectionAllowed = telephony.isDataConnectionAllowed
                }
            }.onFailure {
                warnings += "Cellular data connection status unavailable: ${it.javaClass.simpleName}"
            }
        }

        return cellularSourceFromFeature(
            supported = supported,
            dataEnabled = dataEnabled,
            now = now,
            voiceServiceState = voiceServiceState,
            isRoaming = isRoaming,
            operatorName = operatorName,
            emergencyOnly = emergencyOnly,
            dataConnectionState = dataConnectionState,
            dataConnectionAllowed = dataConnectionAllowed,
            dataActivity = dataActivity,
            dataNetworkType = dataNetworkType,
            dataNetworkTypeName = dataNetworkTypeName,
        )
    }

    /**
     * Reads public Wi-Fi chipset capabilities. This does not start scans or alter radio state.
     * API-age gaps are represented as null rather than unsupported.
     */
    private fun readWifiHardware(
        now: Long,
        warnings: MutableList<String>,
    ): RouterCore.WifiHardware? {
        val wifi = runCatching {
            appContext.getSystemService(WifiManager::class.java)
        }.onFailure {
            warnings += "Wi-Fi hardware inventory unavailable: ${it.javaClass.simpleName}"
        }.getOrNull() ?: return null

        fun readFlag(name: String, read: () -> Boolean): Boolean? =
            runCatching(read).onFailure {
                warnings += "Wi-Fi capability $name unavailable: ${it.javaClass.simpleName}"
            }.getOrNull()

        val band24 = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S)
            readFlag("2.4GHz") { wifi.is24GHzBandSupported() } else null
        val band5 = readFlag("5GHz") { wifi.is5GHzBandSupported() }
        val band6 = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R)
            readFlag("6GHz") { wifi.is6GHzBandSupported() } else null
        val band60 = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S)
            readFlag("60GHz") { wifi.is60GHzBandSupported() } else null
        val p2p = readFlag("Wi-Fi Direct") { wifi.isP2pSupported() }
        val staAp = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R)
            readFlag("STA+AP") { wifi.isStaApConcurrencySupported() } else null
        val bridgedAp = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S)
            readFlag("bridged AP") { wifi.isBridgedApConcurrencySupported() } else null
        val staBridgedAp = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S)
            readFlag("STA+bridged AP") { wifi.isStaBridgedApConcurrencySupported() } else null
        val staLocalOnly = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S)
            readFlag("multiple STA local-only") { wifi.isStaConcurrencyForLocalOnlyConnectionsSupported() } else null
        val staMultiInternet = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU)
            readFlag("multiple STA internet") { wifi.isStaConcurrencyForMultiInternetSupported() } else null
        val dualBandSimultaneous = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE)
            readFlag("dual-band simultaneous") { wifi.isDualBandSimultaneousSupported() } else null

        val multiInternetMode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            runCatching {
                when (wifi.staConcurrencyForMultiInternetMode) {
                    WifiManager.WIFI_MULTI_INTERNET_MODE_DISABLED -> "DISABLED"
                    WifiManager.WIFI_MULTI_INTERNET_MODE_DBS_AP -> "DBS_AP"
                    WifiManager.WIFI_MULTI_INTERNET_MODE_MULTI_AP -> "MULTI_AP"
                    else -> "UNKNOWN"
                }
            }.onFailure {
                warnings += "Wi-Fi multi-internet mode unavailable: ${it.javaClass.simpleName}"
            }.getOrNull()
        } else null

        val standards = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            runCatching {
                buildMap {
                    put("802.11n", wifi.isWifiStandardSupported(android.net.wifi.ScanResult.WIFI_STANDARD_11N))
                    put("802.11ac", wifi.isWifiStandardSupported(android.net.wifi.ScanResult.WIFI_STANDARD_11AC))
                    put("802.11ax", wifi.isWifiStandardSupported(android.net.wifi.ScanResult.WIFI_STANDARD_11AX))
                    put("802.11ad", wifi.isWifiStandardSupported(android.net.wifi.ScanResult.WIFI_STANDARD_11AD))
                    if (Build.VERSION.SDK_INT >= 34) {
                        put("802.11be", wifi.isWifiStandardSupported(android.net.wifi.ScanResult.WIFI_STANDARD_11BE))
                    }
                }
            }.onFailure {
                warnings += "Wi-Fi standard support unavailable: ${it.javaClass.simpleName}"
            }.getOrNull()
        } else null

        val channels = if (Build.VERSION.SDK_INT >= 34 &&
            appContext.checkSelfPermission(android.Manifest.permission.NEARBY_WIFI_DEVICES) == PackageManager.PERMISSION_GRANTED
        ) {
            val channelBands = listOf(
                "2.4GHz" to 1,  // WIFI_BAND_24_GHZ
                "5GHz" to 6,    // WIFI_BAND_5_GHZ_WITH_DFS
                "6GHz" to 8,    // WIFI_BAND_6_GHZ
                "60GHz" to 16,  // WIFI_BAND_60_GHZ
            )
            val channelModes = listOf(
                "STA" to android.net.wifi.WifiAvailableChannel.OP_MODE_STA,
                "SAP" to android.net.wifi.WifiAvailableChannel.OP_MODE_SAP,
            )
            buildList {
                channelBands.forEach { (bandName, bandValue) ->
                    channelModes.forEach { (modeName, modeValue) ->
                        runCatching {
                            wifi.getUsableChannels(bandValue, modeValue).forEach { channel ->
                                add(
                                    RouterCore.WifiChannel(
                                        band = bandName,
                                        mode = modeName,
                                        frequencyMhz = channel.frequencyMhz,
                                        // WifiAvailableChannel.getChannelWidth() was added in API 36.
                                        channelWidthCode = if (Build.VERSION.SDK_INT >= 36) {
                                            channel.channelWidth
                                        } else null,
                                    )
                                )
                            }
                        }.onFailure {
                            warnings += "Wi-Fi usable channels $bandName/$modeName unavailable: ${it.javaClass.simpleName}"
                        }
                    }
                }
            }.distinctBy { Triple(it.band, it.mode, it.frequencyMhz) }
        } else null

        val observedValues = listOf(
            band24, band5, band6, band60, p2p, staAp, bridgedAp, staBridgedAp,
            staLocalOnly, staMultiInternet, dualBandSimultaneous
        )
        return RouterCore.WifiHardware(
            band24GhzSupported = band24,
            band5GhzSupported = band5,
            band6GhzSupported = band6,
            band60GhzSupported = band60,
            wifiDirectSupported = p2p,
            staApConcurrencySupported = staAp,
            bridgedApConcurrencySupported = bridgedAp,
            staBridgedApConcurrencySupported = staBridgedAp,
            staConcurrencyForLocalOnlyConnectionsSupported = staLocalOnly,
            staConcurrencyForMultiInternetSupported = staMultiInternet,
            dualBandSimultaneousSupported = dualBandSimultaneous,
            multiInternetMode = multiInternetMode,
            standards = standards,
            channels = channels,
            observedAtEpochMs = now,
            confidence = if (observedValues.any { it != null }) RouterCore.Confidence.CONFIRMED
                else RouterCore.Confidence.UNKNOWN,
        )
    }

    /**
     * WifiManager.wifiState reflects the regular Wi-Fi client/STA state on devices that
     * separate it from tethered SoftAP. It must not be interpreted as the SoftAP state.
     */
    private fun readWifiSource(
        now: Long,
        warnings: MutableList<String>,
    ): RouterCore.PhysicalSource {
        val supported = runCatching {
            appContext.packageManager.hasSystemFeature(PackageManager.FEATURE_WIFI)
        }.onFailure {
            warnings += "Wi-Fi feature status unavailable: ${it.javaClass.simpleName}"
        }.getOrNull()

        val radioState = runCatching {
            appContext.getSystemService(WifiManager::class.java)
                ?.wifiState
                ?.let(::wifiRadioStateFromPlatformState)
                ?: RouterCore.RadioState.UNKNOWN
        }.onFailure {
            warnings += "Wi-Fi radio state unavailable: ${it.javaClass.simpleName}"
        }.getOrDefault(RouterCore.RadioState.UNKNOWN)

        return RouterCore.PhysicalSource(
            id = "wifi-radio",
            kind = RouterCore.SourceKind.WIFI,
            label = "Wi-Fi client (STA)",
            meta = RouterCore.ObservationMeta(
                observedAtEpochMs = now,
                component = "WifiManager.wifiState (STA/client)",
                accessLevel = RouterCore.AccessLevel.APP_API,
                confidence = if (supported != null && radioState != RouterCore.RadioState.UNKNOWN)
                    RouterCore.Confidence.CONFIRMED else RouterCore.Confidence.PROBABLE,
            ),
            isSupported = supported,
            radioState = radioState,
        )
    }

    private fun networkSnapshot(
        network: Network,
        caps: NetworkCapabilities?,
        links: android.net.LinkProperties?,
        active: Boolean,
        now: Long
    ): RouterCore.AndroidNetwork {
        val transports = buildSet {
            if (caps?.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) == true) add(RouterCore.Transport.CELLULAR)
            if (caps?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true) add(RouterCore.Transport.WIFI)
            if (caps?.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) == true) add(RouterCore.Transport.ETHERNET)
            if (caps?.hasTransport(NetworkCapabilities.TRANSPORT_BLUETOOTH) == true) add(RouterCore.Transport.BLUETOOTH)
            if (caps?.hasTransport(NetworkCapabilities.TRANSPORT_VPN) == true) add(RouterCore.Transport.VPN)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
                caps?.hasTransport(NetworkCapabilities.TRANSPORT_USB) == true) add(RouterCore.Transport.USB)
            if (isEmpty()) add(RouterCore.Transport.UNKNOWN)
        }

        val capabilityNames = buildSet {
            if (caps?.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) == true) add("INTERNET")
            if (caps?.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED) == true) add("VALIDATED")
            if (caps?.hasCapability(NetworkCapabilities.NET_CAPABILITY_CAPTIVE_PORTAL) == true) add("CAPTIVE_PORTAL")
            if (caps?.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED) == true) add("NOT_METERED")
            if (caps?.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_ROAMING) == true) add("NOT_ROAMING")
            if (caps?.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_RESTRICTED) == true) add("NOT_RESTRICTED")
            if (caps?.hasCapability(NetworkCapabilities.NET_CAPABILITY_FOREGROUND) == true) add("FOREGROUND")
            if (caps?.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN) == true) add("NOT_VPN")
        }

        return RouterCore.AndroidNetwork(
            networkKey = "android-network-${network.hashCode().toUInt().toString(16)}",
            interfaceName = links?.interfaceName?.takeIf { it.isNotBlank() },
            transports = transports,
            capabilities = capabilityNames,
            isActive = active,
            isValidated = caps?.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED),
            isMetered = caps?.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)?.not(),
            isRoaming = if (transports.contains(RouterCore.Transport.CELLULAR))
                caps?.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_ROAMING)?.not() else null,
            linkAddresses = links?.linkAddresses.orEmpty().map { link ->
                RouterCore.InterfaceAddress(
                    address = link.address.hostAddress.orEmpty(),
                    prefixLength = link.prefixLength,
                    family = addressFamily(link.address)
                )
            },
            routes = links?.routes.orEmpty().map { route ->
                RouterCore.NetworkRoute(
                    destination = route.destination.toString(),
                    gateway = route.gateway?.hostAddress,
                    isDefault = route.isDefaultRoute
                )
            },
            dnsServers = links?.dnsServers.orEmpty().mapNotNull { it.hostAddress },
            meta = RouterCore.ObservationMeta(
                observedAtEpochMs = now,
                component = "ConnectivityManager",
                accessLevel = RouterCore.AccessLevel.APP_API,
                confidence = if (caps != null) RouterCore.Confidence.CONFIRMED else RouterCore.Confidence.UNKNOWN
            )
        )
    }

    private fun capabilities(
        now: Long,
        cellularServicePermissionsGranted: Boolean,
        cellularRadioAccessSupported: Boolean,
        cellularDataFeatureSupported: Boolean,
        cellularSubscriptionFeatureSupported: Boolean,
        cellularUiccReadAvailable: Boolean,
        wifiHardwareReadAvailable: Boolean,
        localNetworkAccess: RouterCore.LocalNetworkAccess,
    ): List<RouterCore.Capability> {
        val adapter = "android-read-only"
        fun available(operation: String) = RouterCore.Capability(
            id = operation,
            operation = operation,
            accessLevel = RouterCore.AccessLevel.APP_API,
            available = true,
            adapterId = adapter,
            verifiedAtEpochMs = now
        )
        fun unavailable(operation: String, reason: String) = RouterCore.Capability(
            id = operation,
            operation = operation,
            accessLevel = RouterCore.AccessLevel.UNAVAILABLE,
            available = false,
            reason = reason,
            adapterId = adapter,
            verifiedAtEpochMs = now
        )

        val localNetworkCapability = when (localNetworkAccess.state) {
            RouterCore.LocalNetworkAccessState.NOT_REQUIRED -> available("local.network.access")
            RouterCore.LocalNetworkAccessState.GRANTED -> RouterCore.Capability(
                id = "local.network.access",
                operation = "local.network.access",
                accessLevel = RouterCore.AccessLevel.USER_CONSENT,
                available = true,
                adapterId = adapter,
                verifiedAtEpochMs = now
            )
            RouterCore.LocalNetworkAccessState.DENIED -> unavailable(
                "local.network.access",
                "Android 17 blocks local-network traffic for targetSdk 37+ until ACCESS_LOCAL_NETWORK is granted."
            )
        }

        return listOf(
            localNetworkCapability,
            available("networks.read"),
            available("interfaces.read"),
            available("routes.read"),
            available("dns.read"),
            available("wifi.radio.read"),
            if (wifiHardwareReadAvailable) available("wifi.hardware.read") else unavailable(
                "wifi.hardware.read",
                "WifiManager hardware capability inventory is unavailable."
            ),
            if (Build.VERSION.SDK_INT >= 34 &&
                appContext.checkSelfPermission(android.Manifest.permission.NEARBY_WIFI_DEVICES) == PackageManager.PERMISSION_GRANTED
            ) available("wifi.channels.read") else unavailable(
                "wifi.channels.read",
                if (Build.VERSION.SDK_INT < 34) "Usable-channel inventory requires Android 14 (API 34) or newer."
                else "Grant NEARBY_WIFI_DEVICES to read channels allowed for STA and SoftAP modes."
            ),
            if (Build.VERSION.SDK_INT >= 36) available("tethering.interfaces.read") else unavailable(
                "tethering.interfaces.read",
                "Requires Android 16 (API 36) public tethered-interface inventory API."
            ),
            available("cellular.source.read"),
            available("cellular.data_setting.read"),
            if (cellularSubscriptionFeatureSupported && Build.VERSION.SDK_INT >= Build.VERSION_CODES.R)
                available("cellular.modem_inventory.read")
            else unavailable("cellular.modem_inventory.read", "Logical modem counts are unavailable on this Android version or device."),
            if (cellularUiccReadAvailable) available("cellular.uicc_inventory.read") else unavailable(
                "cellular.uicc_inventory.read",
                "Requires Android 13+ and READ_BASIC_PHONE_STATE for non-sensitive physical UICC metadata."
            ),
            if (cellularSubscriptionFeatureSupported && appContext.checkSelfPermission(android.Manifest.permission.READ_PHONE_STATE) == PackageManager.PERMISSION_GRANTED)
                RouterCore.Capability(
                    id = "cellular.defaults.read",
                    operation = "cellular.defaults.read",
                    accessLevel = RouterCore.AccessLevel.USER_CONSENT,
                    available = true,
                    adapterId = adapter,
                    verifiedAtEpochMs = now
                )
            else RouterCore.Capability(
                id = "cellular.defaults.read",
                operation = "cellular.defaults.read",
                accessLevel = RouterCore.AccessLevel.UNAVAILABLE,
                available = false,
                reason = if (!cellularSubscriptionFeatureSupported) "This device does not expose telephony subscriptions." else "Grant READ_PHONE_STATE to inspect default DATA, VOICE and SMS subscriptions.",
                adapterId = adapter,
                verifiedAtEpochMs = now
            ),
            if (appContext.packageManager.hasSystemFeature(PackageManager.FEATURE_TELEPHONY_MESSAGING))
                available("cellular.messaging.read")
            else unavailable("cellular.messaging.read", "This device does not expose Android telephony messaging."),
            if (cellularSubscriptionFeatureSupported && appContext.checkSelfPermission(android.Manifest.permission.READ_PHONE_STATE) == PackageManager.PERMISSION_GRANTED)
                RouterCore.Capability(
                    id = "cellular.subscriptions.read",
                    operation = "cellular.subscriptions.read",
                    accessLevel = RouterCore.AccessLevel.USER_CONSENT,
                    available = true,
                    adapterId = adapter,
                    verifiedAtEpochMs = now
                )
            else RouterCore.Capability(
                id = "cellular.subscriptions.read",
                operation = "cellular.subscriptions.read",
                accessLevel = RouterCore.AccessLevel.UNAVAILABLE,
                available = false,
                reason = if (!cellularSubscriptionFeatureSupported) "This device does not expose telephony subscriptions." else "Grant READ_PHONE_STATE to inspect active subscriptions.",
                adapterId = adapter,
                verifiedAtEpochMs = now
            ),
            if (cellularDataFeatureSupported) available("cellular.data_connection.read") else unavailable(
                "cellular.data_connection.read",
                "This device does not expose the telephony data feature."
            ),
            if (cellularServicePermissionsGranted && cellularRadioAccessSupported) RouterCore.Capability(
                id = "cellular.service_state.read",
                operation = "cellular.service_state.read",
                accessLevel = RouterCore.AccessLevel.USER_CONSENT,
                available = true,
                adapterId = adapter,
                verifiedAtEpochMs = now
            ) else RouterCore.Capability(
                id = "cellular.service_state.read",
                operation = "cellular.service_state.read",
                accessLevel = RouterCore.AccessLevel.UNAVAILABLE,
                available = false,
                reason = if (!cellularServicePermissionsGranted) "Grant READ_PHONE_STATE and approximate location permission to read cellular service state." else "This device does not expose the telephony radio access feature.",
                adapterId = adapter,
                verifiedAtEpochMs = now
            ),
            unavailable("routes.apply", "The current adapter is read-only."),
            unavailable("firewall.rules.apply", "System packet filtering is not implemented."),
            unavailable("nat.configure", "NAT configuration is not implemented."),
            unavailable("forwarding.configure", "IP forwarding changes are not implemented.")
        )
    }

    private fun addressFamily(address: java.net.InetAddress): RouterCore.AddressFamily = when (address) {
        is Inet4Address -> RouterCore.AddressFamily.IPV4
        is Inet6Address -> RouterCore.AddressFamily.IPV6
        else -> RouterCore.AddressFamily.UNKNOWN
    }
}


internal fun cellularSourceFromFeature(
    supported: Boolean?,
    dataEnabled: Boolean?,
    now: Long,
    voiceServiceState: String? = null,
    isRoaming: Boolean? = null,
    operatorName: String? = null,
    emergencyOnly: Boolean? = null,
    dataConnectionState: String? = null,
    dataConnectionAllowed: Boolean? = null,
    dataActivity: String? = null,
    dataNetworkType: Int? = null,
    dataNetworkTypeName: String? = null,
): RouterCore.PhysicalSource? {
    if (supported == false) return null

    return RouterCore.PhysicalSource(
        id = "cellular-telephony",
        kind = RouterCore.SourceKind.CELLULAR,
        label = "Cellular telephony",
        meta = RouterCore.ObservationMeta(
            observedAtEpochMs = now,
            component = "TelephonyManager",
            accessLevel = RouterCore.AccessLevel.APP_API,
            confidence = if (supported == true)
                RouterCore.Confidence.CONFIRMED else RouterCore.Confidence.UNKNOWN,
        ),
        isSupported = supported,
        radioState = if (voiceServiceState == "POWER_OFF") RouterCore.RadioState.DISABLED else RouterCore.RadioState.UNKNOWN,
        dataEnabled = dataEnabled,
        voiceServiceState = voiceServiceState,
        isRoaming = isRoaming,
        operatorName = operatorName,
        emergencyOnly = emergencyOnly,
        dataConnectionState = dataConnectionState,
        dataConnectionAllowed = dataConnectionAllowed,
        dataActivity = dataActivity,
        dataNetworkType = dataNetworkType,
        dataNetworkTypeName = dataNetworkTypeName,
    )
}


internal fun cellularServiceStateName(state: Int): String = when (state) {
    android.telephony.ServiceState.STATE_IN_SERVICE -> "IN_SERVICE"
    android.telephony.ServiceState.STATE_OUT_OF_SERVICE -> "OUT_OF_SERVICE"
    android.telephony.ServiceState.STATE_EMERGENCY_ONLY -> "EMERGENCY_ONLY"
    android.telephony.ServiceState.STATE_POWER_OFF -> "POWER_OFF"
    else -> "UNKNOWN"
}

internal fun cellularDataNetworkTypeName(type: Int): String = when (type) {
    TelephonyManager.NETWORK_TYPE_UNKNOWN -> "UNKNOWN"
    TelephonyManager.NETWORK_TYPE_GPRS -> "GPRS"
    TelephonyManager.NETWORK_TYPE_EDGE -> "EDGE"
    TelephonyManager.NETWORK_TYPE_UMTS -> "UMTS"
    TelephonyManager.NETWORK_TYPE_CDMA -> "CDMA"
    TelephonyManager.NETWORK_TYPE_1xRTT -> "1xRTT"
    TelephonyManager.NETWORK_TYPE_IDEN -> "IDEN"
    TelephonyManager.NETWORK_TYPE_EVDO_0 -> "EVDO_0"
    TelephonyManager.NETWORK_TYPE_EVDO_A -> "EVDO_A"
    TelephonyManager.NETWORK_TYPE_EVDO_B -> "EVDO_B"
    TelephonyManager.NETWORK_TYPE_EHRPD -> "EHRPD"
    TelephonyManager.NETWORK_TYPE_HSDPA -> "HSDPA"
    TelephonyManager.NETWORK_TYPE_HSUPA -> "HSUPA"
    TelephonyManager.NETWORK_TYPE_HSPA -> "HSPA"
    TelephonyManager.NETWORK_TYPE_HSPAP -> "HSPAP"
    TelephonyManager.NETWORK_TYPE_LTE -> "LTE"
    19 -> "LTE_CA" // NETWORK_TYPE_LTE_CA
    TelephonyManager.NETWORK_TYPE_NR -> "NR"
    TelephonyManager.NETWORK_TYPE_IWLAN -> "IWLAN"
    TelephonyManager.NETWORK_TYPE_TD_SCDMA -> "TD_SCDMA"
    else -> "UNKNOWN"
}


internal fun cellularDataConnectionStateName(state: Int): String = when (state) {
    TelephonyManager.DATA_DISCONNECTED -> "DISCONNECTED"
    TelephonyManager.DATA_CONNECTING -> "CONNECTING"
    TelephonyManager.DATA_CONNECTED -> "CONNECTED"
    TelephonyManager.DATA_SUSPENDED -> "SUSPENDED"
    else -> if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && state == TelephonyManager.DATA_DISCONNECTING)
        "DISCONNECTING" else "UNKNOWN"
}

internal fun cellularDataActivityName(state: Int): String = when (state) {
    TelephonyManager.DATA_ACTIVITY_NONE -> "NONE"
    TelephonyManager.DATA_ACTIVITY_IN -> "IN"
    TelephonyManager.DATA_ACTIVITY_OUT -> "OUT"
    TelephonyManager.DATA_ACTIVITY_INOUT -> "INOUT"
    TelephonyManager.DATA_ACTIVITY_DORMANT -> "DORMANT"
    else -> "UNKNOWN"
}


internal fun wifiRadioStateFromPlatformState(state: Int): RouterCore.RadioState = when (state) {
    WifiManager.WIFI_STATE_ENABLED -> RouterCore.RadioState.ENABLED
    WifiManager.WIFI_STATE_DISABLED -> RouterCore.RadioState.DISABLED
    WifiManager.WIFI_STATE_ENABLING -> RouterCore.RadioState.ENABLING
    WifiManager.WIFI_STATE_DISABLING -> RouterCore.RadioState.DISABLING
    else -> RouterCore.RadioState.UNKNOWN
}


internal fun buildInterfaceBindings(
    networks: List<RouterCore.AndroidNetwork>,
    interfaces: List<RouterCore.KernelInterface>,
    tethering: RouterCore.TetheringInventory? = null,
): List<RouterCore.InterfaceBinding> {
    val interfacesByName = interfaces.associateBy { it.name }
    val tetheredInterfaceNames = tethering?.interfaces
        ?.mapTo(mutableSetOf()) { it.interfaceName }
        .orEmpty()
    val matchedInterfaceNames = mutableSetOf<String>()

    val networkBindings = networks.map { network ->
        val interfaceName = network.interfaceName
        val isTetheredDownstream = interfaceName != null && interfaceName in tetheredInterfaceNames
        val kernelInterfacePresent = interfaceName != null && interfacesByName.containsKey(interfaceName)

        if (kernelInterfacePresent) {
            matchedInterfaceNames += interfaceName!!

            RouterCore.InterfaceBinding(
                androidNetworkKey = network.networkKey,
                kernelInterfaceName = interfaceName,
                zone = if (isTetheredDownstream) RouterCore.Zone.DOWNLINK else RouterCore.Zone.UNKNOWN,
                confidence = RouterCore.Confidence.CONFIRMED,
            )
        } else {
            RouterCore.InterfaceBinding(
                androidNetworkKey = network.networkKey,
                zone = if (isTetheredDownstream) RouterCore.Zone.DOWNLINK else RouterCore.Zone.UNKNOWN,
                confidence = if (isTetheredDownstream) RouterCore.Confidence.CONFIRMED else RouterCore.Confidence.UNKNOWN,
            )
        }
    }

    val unboundKernelBindings = interfaces
        .filterNot { it.name in matchedInterfaceNames }
        .map { kernelInterface ->
            val isTetheredDownstream = kernelInterface.name in tetheredInterfaceNames
            RouterCore.InterfaceBinding(
                kernelInterfaceName = kernelInterface.name,
                zone = if (isTetheredDownstream) RouterCore.Zone.DOWNLINK else RouterCore.Zone.UNKNOWN,
                confidence = if (isTetheredDownstream) RouterCore.Confidence.CONFIRMED else RouterCore.Confidence.UNKNOWN,
            )
        }

    return networkBindings + unboundKernelBindings
}
