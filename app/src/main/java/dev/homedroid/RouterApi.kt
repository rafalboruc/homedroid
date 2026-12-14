package dev.homedroid

import org.json.JSONArray
import org.json.JSONObject

/** Authenticated, read-only HTTP projection of the shared RouterCore inventory. */
class RouterApi(context: android.content.Context) {
    private val interfaces = RouterInterfaceManager(context)

    fun handle(request: Request, path: List<String>): Response {
        if (request.method != "GET") return Response.error(405, "Router inventory API is read-only")
        if (path.firstOrNull() != "v1") return Response.error(404, "Unknown Router API version")
        return when (path.drop(1)) {
            listOf("inventory") -> Response.json(interfaces.snapshot().toJson())
            listOf("interfaces") -> Response.json(
                JSONObject().put("items", interfaces.snapshot().kernelInterfaces.interfacesToJsonArray())
            )
            listOf("networks") -> Response.json(
                JSONObject().put("items", interfaces.snapshot().androidNetworks.networksToJsonArray())
            )
            listOf("capabilities") -> Response.json(
                JSONObject().put("items", interfaces.snapshot().capabilities.capabilitiesToJsonArray())
            )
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
