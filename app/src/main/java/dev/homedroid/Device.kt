package dev.homedroid

import android.app.ActivityManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.BatteryManager
import android.os.Build
import android.os.SystemClock
import java.net.Inet4Address
import java.net.NetworkInterface

/** An IPv4 address and the interface/transport Android can associate with it. */
data class DashboardIpInterface(
    val address: String,
    val interfaceName: String?,
    val transport: String?
)

/** Health of the phone itself, for the app screen and the dashboard. */
class Device(ctx: Context) {
    val batteryPercent: Int
    val batteryTempC: Float
    val charging: Boolean
    val ramFreeMb: Long
    val ramTotalMb: Long
    val storageFreeMb: Long
    val storageTotalMb: Long
    val ips: List<String> = localIps()
    val ipInterfaces: List<DashboardIpInterface> = discoverIpInterfaces(ctx)
    val uptimeS = SystemClock.elapsedRealtime() / 1000
    val model = "${Build.MANUFACTURER} ${Build.MODEL}"
    val android = Build.VERSION.RELEASE

    init {
        val b = ctx.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        batteryPercent = b?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
        batteryTempC = (b?.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, 0) ?: 0) / 10f
        charging = (b?.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) ?: 0) != 0
        val mem = ActivityManager.MemoryInfo()
        ctx.getSystemService(ActivityManager::class.java).getMemoryInfo(mem)
        ramFreeMb = mem.availMem shr 20
        ramTotalMb = mem.totalMem shr 20
        storageFreeMb = ctx.filesDir.freeSpace shr 20
        storageTotalMb = ctx.filesDir.totalSpace shr 20
    }

    val hot get() = batteryTempC >= 45f

    companion object {
        /** An address for another device on the LAN, rather than the first up interface. */
        fun dashboardIpv4(ctx: Context): String? {
            val links = runCatching {
                val connectivity = ctx.getSystemService(ConnectivityManager::class.java)
                val active = connectivity.activeNetwork
                connectivity.allNetworks.mapNotNull { network ->
                    val capabilities = connectivity.getNetworkCapabilities(network) ?: return@mapNotNull null
                    if (capabilities.hasTransport(NetworkCapabilities.TRANSPORT_VPN) ||
                        !(capabilities.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ||
                            capabilities.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET))) return@mapNotNull null
                    val addresses = connectivity.getLinkProperties(network)?.linkAddresses ?: return@mapNotNull null
                    DashboardAddressCore.LanLink(network == active, addresses.map { it.address })
                }
            }.getOrDefault(emptyList())
            // Keep addresses available for setups such as hotspots that may not appear in allNetworks.
            return DashboardAddressCore.preferredIpv4(links, ::localIps)
        }

        /**
         * Match addresses to Android networks by exact LinkProperties address.
         * NetworkInterface names are fallback identifiers, never used to guess a transport.
         */
        private fun discoverIpInterfaces(ctx: Context): List<DashboardIpInterface> {
            val networkByAddress = mutableMapOf<String, MutableList<Pair<String?, String?>>>()
            runCatching {
                val connectivity = ctx.getSystemService(ConnectivityManager::class.java)
                connectivity.allNetworks.forEach { network ->
                    val links = connectivity.getLinkProperties(network) ?: return@forEach
                    val caps = connectivity.getNetworkCapabilities(network)
                    val transport = buildList {
                        if (caps?.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) == true) add("Mobile")
                        if (caps?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true) add("Wi-Fi")
                        if (caps?.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) == true) add("Ethernet")
                        if (caps?.hasTransport(NetworkCapabilities.TRANSPORT_BLUETOOTH) == true) add("Bluetooth")
                        if (caps?.hasTransport(NetworkCapabilities.TRANSPORT_VPN) == true) add("VPN")
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
                            caps?.hasTransport(NetworkCapabilities.TRANSPORT_USB) == true) add("USB")
                    }.distinct().joinToString(" + ").ifBlank { null }
                    links.linkAddresses.forEach addressLoop@{ link ->
                        val address = link.address as? Inet4Address ?: return@addressLoop
                        val ip = address.hostAddress ?: return@addressLoop
                        networkByAddress.getOrPut(ip) { mutableListOf() }
                            .add(links.interfaceName?.takeIf { it.isNotBlank() } to transport)
                    }
                }
            }

            return runCatching {
                NetworkInterface.getNetworkInterfaces().toList()
                    .filter { runCatching { it.isUp && !it.isLoopback }.getOrDefault(false) }
                    .flatMap { networkInterface ->
                        networkInterface.inetAddresses.toList()
                            .filterIsInstance<Inet4Address>()
                            .mapNotNull { address ->
                                val ip = address.hostAddress ?: return@mapNotNull null
                                val matches = networkByAddress[ip].orEmpty()
                                DashboardIpInterface(
                                    address = ip,
                                    interfaceName = matches.firstNotNullOfOrNull { it.first }
                                        ?: networkInterface.name.takeIf { it.isNotBlank() },
                                    transport = matches.mapNotNull { it.second }.distinct()
                                        .joinToString(" + ").ifBlank { null }
                                )
                            }
                    }
                    .distinctBy { it.address }
            }.getOrDefault(emptyList())
        }

        fun localIps(): List<String> = try {
            NetworkInterface.getNetworkInterfaces().toList()
                .filter { it.isUp && !it.isLoopback }
                .flatMap { it.inetAddresses.toList() }
                .filterIsInstance<Inet4Address>()
                .mapNotNull { it.hostAddress }
        } catch (_: Exception) {
            emptyList()
        }
    }
}
