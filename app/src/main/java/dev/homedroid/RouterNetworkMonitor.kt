package dev.homedroid

import android.content.Context
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import android.net.NetworkCapabilities
import android.os.Build
import org.json.JSONArray
import org.json.JSONObject

/**
 * Lifecycle-bound observer for Android's default network.
 *
 * It records connectivity transitions while ServerService is alive. It does not infer WAN,
 * SIM, modem, hotspot-client or routing roles, and it never changes network configuration.
 */
internal class RouterNetworkMonitor(context: Context) {
    private val appContext = context.applicationContext
    private val preferences = appContext.getSharedPreferences(
        "router_network_events", Context.MODE_PRIVATE
    )
    private val lock = Any()
    private val networkKeys = mutableMapOf<Network, String>()
    private val capabilityFingerprints = mutableMapOf<Network, String>()
    private val linkFingerprints = mutableMapOf<Network, String>()
    @Volatile private var registered = false

    private val callback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) {
            val key = networkKey(network)
            synchronized(lock) {
                networkKeys[network] = key
                capabilityFingerprints.remove(network)
                linkFingerprints.remove(network)
            }
            record("NETWORK_AVAILABLE", key, null, "Android reported a default network as available.")
        }

        override fun onCapabilitiesChanged(network: Network, capabilities: NetworkCapabilities) {
            val key = networkKey(network)
            val fingerprint = buildString {
                append(capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET))
                append('|')
                append(capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED))
                append('|')
                append(capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED))
                append('|')
                append(listOf(
                    NetworkCapabilities.TRANSPORT_WIFI to "wifi",
                    NetworkCapabilities.TRANSPORT_CELLULAR to "cellular",
                    NetworkCapabilities.TRANSPORT_ETHERNET to "ethernet",
                    NetworkCapabilities.TRANSPORT_BLUETOOTH to "bluetooth",
                    NetworkCapabilities.TRANSPORT_VPN to "vpn",
                ).filter { capabilities.hasTransport(it.first) }.joinToString(",") { it.second })
            }
            val changed = synchronized(lock) {
                networkKeys.putIfAbsent(network, key)
                capabilityFingerprints.put(network, fingerprint) != fingerprint
            }
            if (changed) {
                val validated = capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
                val internet = capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                record(
                    "NETWORK_CAPABILITIES_CHANGED", key, null,
                    "Network capabilities changed (internet=$internet, validated=$validated)."
                )
            }
        }

        override fun onLinkPropertiesChanged(network: Network, linkProperties: LinkProperties) {
            val key = networkKey(network)
            val iface = linkProperties.interfaceName
            val fingerprint = "${iface.orEmpty()}|${linkProperties.mtu}"
            val changed = synchronized(lock) {
                networkKeys.putIfAbsent(network, key)
                linkFingerprints.put(network, fingerprint) != fingerprint
            }
            if (changed) {
                record(
                    "NETWORK_LINK_CHANGED", key, iface,
                    "Network link properties changed (interface=${iface ?: "unknown"})."
                )
            }
        }

        override fun onLost(network: Network) {
            val key = synchronized(lock) {
                networkKeys.remove(network) ?: networkKey(network)
            }
            synchronized(lock) {
                capabilityFingerprints.remove(network)
                linkFingerprints.remove(network)
            }
            record("NETWORK_LOST", key, null, "Android reported that the default network was lost.")
        }
    }

    @Synchronized
    fun start() {
        if (registered) return
        val connectivity = appContext.getSystemService(ConnectivityManager::class.java) ?: return
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                connectivity.registerDefaultNetworkCallback(callback)
                registered = true
            }
        } catch (_: RuntimeException) {
            // Network monitoring is optional; a registration failure must not stop the server.
        }
    }

    @Synchronized
    fun stop() {
        if (!registered) return
        val connectivity = appContext.getSystemService(ConnectivityManager::class.java)
        runCatching { connectivity?.unregisterNetworkCallback(callback) }
        registered = false
        synchronized(lock) {
            networkKeys.clear()
            capabilityFingerprints.clear()
            linkFingerprints.clear()
        }
    }

    private fun networkKey(network: Network): String =
        "android-network-${network.hashCode().toUInt().toString(16)}"

    private fun record(type: String, networkKey: String, interfaceName: String?, message: String) {
        synchronized(lock) {
            val events = readStoredEvents()
            // Ignore malformed/overflowed IDs so corrupted preferences cannot wrap the
            // sequence into negative values or permanently poison subsequent event writes.
            val nextId = (0 until events.length())
                .mapNotNull { index ->
                    events.optJSONObject(index)?.optLong("id")?.takeIf { it > 0L && it < Long.MAX_VALUE }
                }
                .maxOrNull()?.plus(1L) ?: 1L
            events.put(JSONObject()
                .put("id", nextId)
                .put("observedAtEpochMs", System.currentTimeMillis())
                .put("type", type)
                .put("networkKey", networkKey)
                .put("interfaceName", interfaceName ?: JSONObject.NULL)
                .put("message", message))
            while (events.length() > MAX_EVENTS) events.remove(0)
            preferences.edit().putString(KEY_EVENTS, events.toString()).apply()
        }
    }

    private fun readStoredEvents(): JSONArray {
        val raw = preferences.getString(KEY_EVENTS, null) ?: return JSONArray()
        return runCatching { JSONArray(raw) }.getOrDefault(JSONArray())
    }

    companion object {
        private const val KEY_EVENTS = "events"
        private const val MAX_EVENTS = 100

        fun events(context: Context): List<JSONObject> {
            val raw = context.applicationContext
                .getSharedPreferences("router_network_events", Context.MODE_PRIVATE)
                .getString(KEY_EVENTS, null) ?: return emptyList()
            return runCatching {
                val array = JSONArray(raw)
                (0 until array.length()).mapNotNull { index ->
                    val stored = array.optJSONObject(index) ?: return@mapNotNull null
                    val id = stored.optLong("id", -1L)
                    val observedAt = stored.optLong("observedAtEpochMs", -1L)
                    val type = stored.optString("type").trim()
                    val networkKey = stored.optString("networkKey").trim()
                    val message = stored.optString("message").trim()
                    if (id <= 0L || observedAt < 0L || type.isEmpty() ||
                        networkKey.isEmpty() || message.isEmpty()
                    ) return@mapNotNull null

                    JSONObject()
                        .put("id", id)
                        .put("observedAtEpochMs", observedAt)
                        .put("type", type)
                        .put("networkKey", networkKey)
                        .put("interfaceName", stored.optString("interfaceName")
                            .takeIf { it.isNotBlank() && it != "null" } ?: JSONObject.NULL)
                        .put("message", message)
                }
            }.getOrDefault(emptyList())
        }
    }
}
