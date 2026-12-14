package dev.homedroid

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.os.Build
import java.net.Inet4Address
import java.net.Inet6Address
import java.net.NetworkInterface
import java.util.Collections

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
                    ifIndex = networkInterface.index.takeIf { it >= 0 }
                )
            }
        }.onFailure {
            warnings += "Kernel interface inventory incomplete: ${it.javaClass.simpleName}"
        }.getOrDefault(emptyList())

        val bindings = buildInterfaceBindings(networks, interfaces)

        val meta = RouterCore.ObservationMeta(
            observedAtEpochMs = now,
            component = "RouterInterfaceManager",
            accessLevel = RouterCore.AccessLevel.APP_API,
            confidence = if (warnings.isEmpty()) RouterCore.Confidence.CONFIRMED else RouterCore.Confidence.PROBABLE
        )

        return RouterCore.Inventory(
            sources = emptyList(), // No reliable physical-source inventory is exposed here.
            androidNetworks = networks,
            kernelInterfaces = interfaces,
            bindings = bindings,
            meta = meta,
            warnings = warnings,
            capabilities = capabilities(now)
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

    private fun capabilities(now: Long): List<RouterCore.Capability> {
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

        return listOf(
            available("networks.read"),
            available("interfaces.read"),
            available("routes.read"),
            available("dns.read"),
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


internal fun buildInterfaceBindings(
    networks: List<RouterCore.AndroidNetwork>,
    interfaces: List<RouterCore.KernelInterface>,
): List<RouterCore.InterfaceBinding> {
    val interfacesByName = interfaces.associateBy { it.name }
    val matchedInterfaceNames = mutableSetOf<String>()

    val networkBindings = networks.map { network ->
        val interfaceName = network.interfaceName

        if (interfaceName != null && interfacesByName.containsKey(interfaceName)) {
            matchedInterfaceNames += interfaceName

            RouterCore.InterfaceBinding(
                androidNetworkKey = network.networkKey,
                kernelInterfaceName = interfaceName,
                confidence = RouterCore.Confidence.CONFIRMED,
            )
        } else {
            RouterCore.InterfaceBinding(
                androidNetworkKey = network.networkKey,
            )
        }
    }

    val unboundKernelBindings = interfaces
        .filterNot { it.name in matchedInterfaceNames }
        .map {
            RouterCore.InterfaceBinding(
                kernelInterfaceName = it.name,
            )
        }

    return networkBindings + unboundKernelBindings
}
