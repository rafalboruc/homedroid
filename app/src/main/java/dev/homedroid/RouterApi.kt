package dev.homedroid

import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.TrafficStats
import android.os.Build
import org.json.JSONArray
import org.json.JSONObject
import java.net.Inet6Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.net.SocketTimeoutException
import java.net.NetworkInterface
import java.util.Collections

/** Authenticated, read-only HTTP projection of the shared RouterCore inventory. */
class RouterApi(context: android.content.Context) {
    private val appContext = context.applicationContext
    private val interfaces = RouterInterfaceManager(appContext)
    private val trafficHistoryPreferences = appContext.getSharedPreferences(
        "router_traffic_history", android.content.Context.MODE_PRIVATE
    )
    private val trafficHistory = RouterTrafficHistoryCore().apply {
        restore(loadTrafficEvents())
    }

    fun handle(request: Request, path: List<String>): Response {
        if (request.method != "GET") return Response.error(405, "Router inventory API is read-only")
        if (path.firstOrNull() != "v1") return Response.error(404, "Unknown Router API version")
        return when (path.drop(1)) {
            listOf("inventory") -> Response.json(interfaces.snapshot().toJson())
            listOf("traffic") -> trafficSnapshot()
            listOf("events") -> trafficEvents()
            listOf("interfaces") -> Response.json(
                JSONObject().put("items", interfaces.snapshot().kernelInterfaces.interfacesToJsonArray())
            )
            listOf("networks") -> Response.json(
                JSONObject().put("items", interfaces.snapshot().androidNetworks.networksToJsonArray())
            )
            listOf("capabilities") -> Response.json(
                JSONObject().put("items", interfaces.snapshot().capabilities.capabilitiesToJsonArray())
            )
            listOf("control", "availability") -> Response.json(RouterControlCore.availability(appContext))
            listOf("diagnostics", "ipv6") -> ipv6Diagnostic()
            listOf("diagnostics", "telephony") -> Response.json(TelephonyDiagnosticCore.snapshot(appContext))
            else -> Response.error(404, "Unknown Router API resource")
        }
    }

    private fun RouterCore.Inventory.toJson() = JSONObject()
        .put("apiVersion", RouterCore.API_VERSION)
        .put("observedAtEpochMs", meta.observedAtEpochMs)
        .put("sources", sources.sourcesToJsonArray())
        .put("androidNetworks", androidNetworks.networksToJsonArray())
        .put("kernelInterfaces", kernelInterfaces.interfacesToJsonArray())
        .put("bindings", bindings.bindingsToJsonArray())
        .put("capabilities", capabilities.capabilitiesToJsonArray())
        .put("cellularHardware", cellularHardware?.toJson() ?: JSONObject.NULL)
        .put("wifiHardware", wifiHardware?.toJson() ?: JSONObject.NULL)
        .put("tethering", tethering?.toJson() ?: JSONObject.NULL)
        .put("localNetworkAccess", localNetworkAccess?.toJson() ?: JSONObject.NULL)
        .put("warnings", JSONArray(warnings))

    /**
     * Lightweight read-only counter sample. This deliberately avoids rebuilding the full
     * Android network inventory (routes, telephony, tethering and hardware capabilities).
     */
    @Synchronized
    private fun trafficSnapshot(): Response {
        val now = System.currentTimeMillis()
        val netdevs = runCatching {
            Collections.list(NetworkInterface.getNetworkInterfaces())
        }.getOrDefault(emptyList())

        val counters = netdevs.map { netdev ->
            val rxBytes = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                runCatching { TrafficStats.getRxBytes(netdev.name) }
                    .getOrNull()?.takeIf { it >= 0L }
            } else null
            val txBytes = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                runCatching { TrafficStats.getTxBytes(netdev.name) }
                    .getOrNull()?.takeIf { it >= 0L }
            } else null
            RouterTrafficHistoryCore.Counter(netdev.name, rxBytes, txBytes)
        }
        val previousEventId = trafficHistory.events(1).firstOrNull()?.id
        val observed = trafficHistory.observe(now, counters)
        if (observed.events.firstOrNull()?.id != previousEventId) persistTrafficEvents()
        val ratesByName = observed.rates.associateBy { it.name }
        val items = JSONArray()

        counters.forEach { item ->
            val rate = ratesByName[item.name]
            items.put(JSONObject()
                .put("name", item.name)
                .put("rxBytes", item.rxBytes ?: JSONObject.NULL)
                .put("txBytes", item.txBytes ?: JSONObject.NULL)
                .put("rxBytesPerSecond", rate?.rxBytesPerSecond ?: JSONObject.NULL)
                .put("txBytesPerSecond", rate?.txBytesPerSecond ?: JSONObject.NULL))
        }

        return Response.json(JSONObject()
            .put("observedAtEpochMs", now)
            .put("rateWindow", "since_previous_sample")
            .put("samplingMode", "DASHBOARD_POLL")
            .put("historyPersistence", "APP_PRIVATE_PREFERENCES")
            .put("items", items)
            .put("events", trafficHistory.events(20).toJsonArray()))
    }

    private fun trafficEvents(): Response {
        val combined = (trafficHistory.events(100).map { event ->
            JSONObject()
                .put("id", event.id)
                .put("observedAtEpochMs", event.observedAtEpochMs)
                .put("type", event.type)
                .put("interfaceName", event.interfaceName ?: JSONObject.NULL)
                .put("message", event.message)
        } + RouterNetworkMonitor.events(appContext)).sortedByDescending {
            it.optLong("observedAtEpochMs")
        }.take(100)
        return Response.json(JSONObject()
            .put("historyPersistence", "APP_PRIVATE_PREFERENCES")
            .put("retentionLimit", 100)
            .put("samplingMode", "SERVICE_NETWORK_CALLBACKS_AND_DASHBOARD_COUNTERS")
            .put("items", JSONArray(combined)))
    }

    private fun loadTrafficEvents(): List<RouterTrafficHistoryCore.Event> {
        val stored = trafficHistoryPreferences.getString("events", null) ?: return emptyList()
        return runCatching {
            val array = JSONArray(stored)
            buildList {
                for (index in 0 until array.length()) {
                    val item = array.getJSONObject(index)
                    add(RouterTrafficHistoryCore.Event(
                        id = item.getLong("id"),
                        observedAtEpochMs = item.getLong("observedAtEpochMs"),
                        type = item.getString("type"),
                        interfaceName = item.optString("interfaceName").takeIf { it.isNotBlank() && it != "null" },
                        message = item.getString("message"),
                    ))
                }
            }
        }.getOrDefault(emptyList())
    }

    private fun persistTrafficEvents() {
        trafficHistoryPreferences.edit()
            .putString("events", trafficHistory.events(100).toJsonArray().toString())
            .apply()
    }

    private fun List<RouterTrafficHistoryCore.Event>.toJsonArray() = JSONArray().also { out ->
        forEach { event ->
            out.put(JSONObject()
                .put("id", event.id)
                .put("observedAtEpochMs", event.observedAtEpochMs)
                .put("type", event.type)
                .put("interfaceName", event.interfaceName ?: JSONObject.NULL)
                .put("message", event.message))
        }
    }

    /**
     * Compares ordinary socket creation with a socket bound to the Android Network owning rmnet1.
     * Only the network-bound socket performs a TCP probe. No routing or network settings are changed.
     */
    private fun ipv6Diagnostic(): Response {
        val out = JSONObject()
            .put("interface", "rmnet1")
            .put("target", "2606:4700:4700::1111")
            .put("port", 443)
            .put("timeoutMs", 3000)

        val defaultSocketResult = try {
            Socket().use { }
            "CREATED"
        } catch (e: Exception) {
            out.put("defaultSocketError", "${e.javaClass.simpleName}: ${e.message.orEmpty().take(180)}")
            "ERROR"
        }
        out.put("defaultSocketStatus", defaultSocketResult)

        val connectivity = runCatching {
            appContext.getSystemService(ConnectivityManager::class.java)
        }.getOrNull() ?: return Response.json(out.put("networkStatus", "UNAVAILABLE"))

        val network = try {
            connectivity.allNetworks.firstOrNull { candidate ->
                connectivity.getLinkProperties(candidate)?.interfaceName == "rmnet1"
            }
        } catch (e: Exception) {
            return Response.json(out
                .put("networkStatus", "ERROR")
                .put("error", "Network inventory: ${e.javaClass.simpleName}"))
        }

        if (network == null) {
            return Response.json(out.put("networkStatus", "NOT_FOUND"))
        }

        out.put("networkStatus", "FOUND")
            .put("networkKey", "android-network-${network.hashCode().toUInt().toString(16)}")
            .put("isActiveNetwork", connectivity.activeNetwork == network)

        val links = runCatching { connectivity.getLinkProperties(network) }.getOrNull()
        val capabilities = runCatching { connectivity.getNetworkCapabilities(network) }.getOrNull()

        out.put("linkPropertiesAvailable", links != null)
            .put("internetCapability", capabilities?.hasCapability(
                NetworkCapabilities.NET_CAPABILITY_INTERNET) ?: JSONObject.NULL)
            .put("validatedCapability", capabilities?.hasCapability(
                NetworkCapabilities.NET_CAPABILITY_VALIDATED) ?: JSONObject.NULL)

        val ipv6Addresses = links?.linkAddresses.orEmpty()
            .mapNotNull { it.address as? Inet6Address }
            .map { it.hostAddress }
        out.put("ipv6Addresses", JSONArray(ipv6Addresses))

        val socket = try {
            network.socketFactory.createSocket()
        } catch (e: Exception) {
            return Response.json(out
                .put("socketStatus", "ERROR")
                .put("socketError", "${e.javaClass.simpleName}: ${e.message.orEmpty().take(180)}")
                .put("connectStatus", "NOT_ATTEMPTED"))
        }

        out.put("socketStatus", "CREATED")
        val targetBytes = byteArrayOf(
            0x26, 0x06, 0x47, 0x00, 0x47, 0x00, 0x00, 0x00,
            0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x11, 0x11
        )
        val startedAt = System.nanoTime()

        try {
            val target = InetAddress.getByAddress(targetBytes)
            socket.connect(InetSocketAddress(target, 443), 3000)
            out.put("connectStatus", "CONNECTED")
                .put("connectTimeMs", (System.nanoTime() - startedAt) / 1_000_000)
                .put("remoteAddress", socket.inetAddress?.hostAddress ?: JSONObject.NULL)
        } catch (e: SocketTimeoutException) {
            out.put("connectStatus", "TIMEOUT")
                .put("connectTimeMs", (System.nanoTime() - startedAt) / 1_000_000)
                .put("connectError", e.javaClass.simpleName)
        } catch (e: Exception) {
            out.put("connectStatus", "ERROR")
                .put("connectTimeMs", (System.nanoTime() - startedAt) / 1_000_000)
                .put("connectError", "${e.javaClass.simpleName}: ${e.message.orEmpty().take(180)}")
        } finally {
            runCatching { socket.close() }
        }

        return Response.json(out)
    }

    private fun RouterCore.DefaultSubscriptionSelection.toJson() = JSONObject()
        .put("state", state.name)
        .put("slotIndex", slotIndex.jsonValue())
        .put("carrierName", carrierName.jsonValue())

    private fun RouterCore.WifiHardware.toJson() = JSONObject()
        .put("band24GhzSupported", band24GhzSupported.jsonValue())
        .put("band5GhzSupported", band5GhzSupported.jsonValue())
        .put("band6GhzSupported", band6GhzSupported.jsonValue())
        .put("band60GhzSupported", band60GhzSupported.jsonValue())
        .put("wifiDirectSupported", wifiDirectSupported.jsonValue())
        .put("staApConcurrencySupported", staApConcurrencySupported.jsonValue())
        .put("bridgedApConcurrencySupported", bridgedApConcurrencySupported.jsonValue())
        .put("staBridgedApConcurrencySupported", staBridgedApConcurrencySupported.jsonValue())
        .put("staConcurrencyForLocalOnlyConnectionsSupported", staConcurrencyForLocalOnlyConnectionsSupported.jsonValue())
        .put("staConcurrencyForMultiInternetSupported", staConcurrencyForMultiInternetSupported.jsonValue())
        .put("dualBandSimultaneousSupported", dualBandSimultaneousSupported.jsonValue())
        .put("multiInternetMode", multiInternetMode.jsonValue())
        .put("standards", standards?.let { values ->
            JSONObject().also { out -> values.forEach { (name, supported) -> out.put(name, supported) } }
        } ?: JSONObject.NULL)
        .put("channels", channels?.let { values ->
            JSONArray().also { out ->
                values.forEach { channel ->
                    out.put(JSONObject()
                        .put("band", channel.band)
                        .put("mode", channel.mode)
                        .put("frequencyMhz", channel.frequencyMhz)
                        .put("channelWidthCode", channel.channelWidthCode))
                }
            }
        } ?: JSONObject.NULL)
        .put("observedAtEpochMs", observedAtEpochMs)
        .put("source", component)
        .put("accessLevel", accessLevel.name)
        .put("confidence", confidence.name)

    private fun RouterCore.LocalNetworkAccess.toJson() = JSONObject()
        .put("state", state.name)
        .put("platformApi", platformApi)
        .put("targetSdk", targetSdk)
        .put("permissionRequired", permissionRequired)
        .put("permissionGranted", permissionGranted.jsonValue())
        .put("accessAllowed", accessAllowed)
        .put("permission", LocalNetworkAccess.PERMISSION)
        .put("observedAtEpochMs", observedAtEpochMs)
        .put("source", component)

    private fun RouterCore.TetheringInventory.toJson() = JSONObject()
        .put("interfaces", JSONArray().also { out ->
            interfaces.forEach { item ->
                out.put(JSONObject()
                    .put("type", item.type)
                    .put("interfaceName", item.interfaceName)
                    .put("networkTransport", item.networkTransport?.name ?: JSONObject.NULL))
            }
        })
        .put("observedAtEpochMs", observedAtEpochMs)
        .put("source", component)
        .put("accessLevel", accessLevel.name)
        .put("confidence", confidence.name)

    private fun RouterCore.CellularHardware.toJson() = JSONObject()
        .put("activeModemCount", activeModemCount.jsonValue())
        .put("supportedModemCount", supportedModemCount.jsonValue())
        .put("activeSubscriptions", activeSubscriptions?.let { subscriptions ->
            JSONArray().also { out ->
                subscriptions.forEach { item ->
                    out.put(JSONObject()
                        .put("slotIndex", item.slotIndex.jsonValue())
                        .put("carrierName", item.carrierName.jsonValue())
                        .put("isEmbedded", item.isEmbedded.jsonValue())
                        .put("isOpportunistic", item.isOpportunistic.jsonValue())
                        .put("isActiveDataSubscription", item.isActiveDataSubscription.jsonValue()))
                }
            }
        } ?: JSONObject.NULL)
        .put("physicalCards", physicalCards?.let { cards ->
            JSONArray().also { out ->
                cards.forEach { card ->
                    out.put(JSONObject()
                        .put("physicalSlotIndex", card.physicalSlotIndex.jsonValue())
                        .put("isEuicc", card.isEuicc)
                        .put("isRemovable", card.isRemovable)
                        .put("supportsMultipleEnabledProfiles", card.supportsMultipleEnabledProfiles.jsonValue()))
                }
            }
        } ?: JSONObject.NULL)
        .put("defaultDataSelection", defaultDataSelection?.toJson() ?: JSONObject.NULL)
        .put("defaultVoiceSelection", defaultVoiceSelection?.toJson() ?: JSONObject.NULL)
        .put("defaultSmsSelection", defaultSmsSelection?.toJson() ?: JSONObject.NULL)
        .put("telephonyMessagingSupported", telephonyMessagingSupported.jsonValue())
        .put("smsManagerDefaultSelection", smsManagerDefaultSelection?.toJson() ?: JSONObject.NULL)
        .put("observedAtEpochMs", observedAtEpochMs)
        .put("source", component)
        .put("accessLevel", accessLevel.name)
        .put("confidence", confidence.name)

    private fun List<RouterCore.PhysicalSource>.sourcesToJsonArray() = JSONArray().also { out ->
        forEach { item ->
            out.put(JSONObject()
                .put("id", item.id)
                .put("kind", item.kind.name)
                .put("label", item.label.jsonValue())
                .put("isSupported", item.isSupported.jsonValue())
                .put("radioState", item.radioState?.name.jsonValue())
                .put("dataEnabled", item.dataEnabled.jsonValue())
                .put("voiceServiceState", item.voiceServiceState.jsonValue())
                .put("isRoaming", item.isRoaming.jsonValue())
                .put("operatorName", item.operatorName.jsonValue())
                .put("emergencyOnly", item.emergencyOnly.jsonValue())
                .put("dataConnectionState", item.dataConnectionState.jsonValue())
                .put("dataConnectionAllowed", item.dataConnectionAllowed.jsonValue())
                .put("dataActivity", item.dataActivity.jsonValue())
                .put("dataNetworkType", item.dataNetworkType.jsonValue())
                .put("dataNetworkTypeName", item.dataNetworkTypeName.jsonValue())
                .put("observedAtEpochMs", item.meta.observedAtEpochMs)
                .put("source", item.meta.component)
                .put("accessLevel", item.meta.accessLevel.name)
                .put("confidence", item.meta.confidence.name))
        }
    }

    private fun List<RouterCore.AndroidNetwork>.networksToJsonArray() = JSONArray().also { out ->
        forEach { item ->
            out.put(JSONObject()
                .put("networkKey", item.networkKey)
                .put("transports", JSONArray(item.transports.map { it.name }))
                .put("capabilities", JSONArray(item.capabilities))
                .put("isActive", item.isActive)
                .put("interfaceName", item.interfaceName.jsonValue())
                .put("isValidated", item.isValidated.jsonValue())
                .put("isMetered", item.isMetered.jsonValue())
                .put("isRoaming", item.isRoaming.jsonValue())
                .put("linkAddresses", item.linkAddresses.addressesToJsonArray())
                .put("routes", item.routes.routesToJsonArray())
                .put("dnsServers", JSONArray(item.dnsServers))
                .put("observedAtEpochMs", item.meta.observedAtEpochMs)
                .put("source", item.meta.component)
                .put("confidence", item.meta.confidence.name))
        }
    }

    private fun List<RouterCore.KernelInterface>.interfacesToJsonArray() = JSONArray().also { out ->
        forEach { item ->
            out.put(JSONObject()
                .put("name", item.name)
                .put("state", item.state.name)
                .put("isLoopback", item.isLoopback)
                .put("ifIndex", item.ifIndex.jsonValue())
                .put("mtu", item.mtu.jsonValue())
                .put("rxBytes", item.rxBytes.jsonValue())
                .put("txBytes", item.txBytes.jsonValue())
                .put("addresses", item.addresses.addressesToJsonArray())
                .put("observedAtEpochMs", item.meta.observedAtEpochMs)
                .put("source", item.meta.component)
                .put("confidence", item.meta.confidence.name))
        }
    }


    private fun List<RouterCore.NetworkRoute>.routesToJsonArray() = JSONArray().also { out ->
        forEach { item ->
            out.put(JSONObject()
                .put("destination", item.destination)
                .put("gateway", item.gateway.jsonValue())
                .put("isDefault", item.isDefault))
        }
    }

    private fun List<RouterCore.InterfaceAddress>.addressesToJsonArray() = JSONArray().also { out ->
        forEach { item ->
            out.put(JSONObject()
                .put("address", item.address)
                .put("prefixLength", item.prefixLength.jsonValue())
                .put("family", item.family.name))
        }
    }

    private fun List<RouterCore.InterfaceBinding>.bindingsToJsonArray() = JSONArray().also { out ->
        forEach { item ->
            out.put(JSONObject()
                .put("physicalSourceId", item.physicalSourceId.jsonValue())
                .put("androidNetworkKey", item.androidNetworkKey.jsonValue())
                .put("kernelInterfaceName", item.kernelInterfaceName.jsonValue())
                .put("zone", item.zone.name)
                .put("confidence", item.confidence.name))
        }
    }

    private fun List<RouterCore.Capability>.capabilitiesToJsonArray() = JSONArray().also { out ->
        forEach { item ->
            out.put(JSONObject()
                .put("id", item.id)
                .put("operation", item.operation)
                .put("accessLevel", item.accessLevel.name)
                .put("available", item.available)
                .put("reason", item.reason.jsonValue())
                .put("adapterId", item.adapterId)
                .put("verifiedAtEpochMs", item.verifiedAtEpochMs))
        }
    }

    private fun Any?.jsonValue(): Any = this ?: JSONObject.NULL
}
