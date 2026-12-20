package dev.homedroid

import android.content.Context
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import android.net.NetworkCapabilities
import android.net.LinkAddress
import org.json.JSONObject
import java.io.IOException
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.util.concurrent.ConcurrentHashMap

/**
 * HDS1 IPv4 broadcast discovery. A beacon is an untrusted locator only:
 * callers must authenticate each candidate with the existing HAI1 HMAC exchange.
 */
internal class HarsUdpDiscovery(
    context: Context,
    private val onCandidate: (Network, String, Int) -> Unit,
) {
    companion object {
        const val PORT = 4212
        private const val MAGIC = "HDS1"
        private const val MAX_PACKET = 1200
    }

    private val connectivity = context.applicationContext
        .getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
    @Volatile private var worker: Thread? = null
    @Volatile private var running = false
    private val lastAttempt = ConcurrentHashMap<String, Long>()

    @Synchronized fun start() {
        if (worker?.isAlive == true) return
        running = true
        worker = Thread(::loop, "hars-udp-discovery").apply {
            isDaemon = true
            start()
        }
    }

    @Synchronized fun stop() {
        running = false
        worker?.interrupt()
        worker = null
    }

    private fun loop() {
        while (running && !Thread.currentThread().isInterrupted) {
            val network = wifiNetworks().firstOrNull()
            if (network == null) {
                sleep(2500)
                continue
            }
            try {
                listenOn(network)
            } catch (e: Exception) {
                Jobs.line("HARS UDP discovery: ${e.message ?: e.javaClass.simpleName}")
            }
            sleep(1500)
        }
    }

    private fun wifiNetworks(): List<Network> = connectivity.allNetworks.filter { network ->
        connectivity.getNetworkCapabilities(network)?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true
    }

    private fun listenOn(network: Network) {
        val properties = connectivity.getLinkProperties(network) ?: return
        val broadcasts = properties.linkAddresses.mapNotNull(::broadcastAddress).distinct()
        if (broadcasts.isEmpty()) return
        DatagramSocket(null).use { socket ->
            network.bindSocket(socket)
            socket.reuseAddress = true
            socket.broadcast = true
            socket.soTimeout = 1200
            socket.bind(InetSocketAddress(PORT))
            val probe = (MAGIC + JSONObject().put("version", 1).put("type", "PROBE").toString())
                .toByteArray(Charsets.UTF_8)
            broadcasts.forEach { address ->
                runCatching { socket.send(DatagramPacket(probe, probe.size, address, PORT)) }
            }
            val deadline = System.currentTimeMillis() + 5500L
            val buffer = ByteArray(MAX_PACKET + 1)
            while (running && System.currentTimeMillis() < deadline) {
                try {
                    val packet = DatagramPacket(buffer, buffer.size)
                    socket.receive(packet)
                    parseBeacon(packet.data.copyOfRange(packet.offset, packet.offset + packet.length))
                        ?.let { (port, candidates) ->
                            candidates.forEach { host ->
                                val key = "${network}-${host}:${port}"
                                val now = System.currentTimeMillis()
                                val shouldAttempt = synchronized(lastAttempt) {
                                    val previous = lastAttempt[key] ?: 0L
                                    if (now - previous >= 10_000L) {
                                        lastAttempt[key] = now
                                        true
                                    } else false
                                }
                                if (shouldAttempt) onCandidate(network, host, port)
                            }
                        }
                } catch (_: java.net.SocketTimeoutException) {
                    // Continue until the short discovery window expires.
                }
            }
        }
    }

    private fun parseBeacon(wire: ByteArray): Pair<Int, List<String>>? {
        if (wire.size !in 6..MAX_PACKET || !wire.copyOfRange(0, 4).contentEquals(MAGIC.toByteArray(Charsets.US_ASCII))) return null
        return runCatching {
            val json = JSONObject(String(wire, 4, wire.size - 4, Charsets.UTF_8))
            if (json.optInt("version") != 1 || json.optString("type") != "BEACON" ||
                json.optString("kind") != "FEDORA_HARS") return null
            val deviceId = json.optString("device_id")
            if (deviceId.isBlank() || deviceId.length > 80) return null
            val port = json.optInt("tcp_port", -1)
            if (port != HarsLabCore.DEFAULT_PORT) return null
            val addresses = json.optJSONArray("addresses") ?: return null
            if (addresses.length() > 16) return null
            val candidates = (0 until addresses.length()).mapNotNull { index ->
                val host = addresses.optString(index)
                if (HarsLabCore.isPrivateIpv4(host)) host else null
            }.distinct()
            if (candidates.isEmpty()) null else port to candidates
        }.getOrNull()
    }

    private fun broadcastAddress(link: LinkAddress): InetAddress? {
        val address = link.address as? Inet4Address ?: return null
        val host = address.hostAddress ?: return null
        if (!HarsLabCore.isPrivateIpv4(host)) return null
        val bytes = address.address
        val value = ((bytes[0].toInt() and 0xff) shl 24) or
            ((bytes[1].toInt() and 0xff) shl 16) or
            ((bytes[2].toInt() and 0xff) shl 8) or
            (bytes[3].toInt() and 0xff)
        val prefix = link.prefixLength.coerceIn(0, 32)
        val mask = if (prefix == 0) 0 else (-1 shl (32 - prefix))
        val broadcast = value or mask.inv()
        val out = byteArrayOf(
            (broadcast ushr 24).toByte(), (broadcast ushr 16).toByte(),
            (broadcast ushr 8).toByte(), broadcast.toByte(),
        )
        return InetAddress.getByAddress(out)
    }

    private fun sleep(ms: Long) {
        try { Thread.sleep(ms) } catch (_: InterruptedException) { Thread.currentThread().interrupt() }
    }
}
