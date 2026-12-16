package dev.homedroid

/**
 * Address and endpoint policy for the HARS-LAB observer.
 *
 * The monitor is currently an unauthenticated, read-only HTTP service. Restrict
 * this client to explicitly supplied private IPv4 addresses and the two fixed
 * GET endpoints; do not turn an AI tool argument into a general URL fetcher.
 */
object HarsLabCore {
    const val DEFAULT_PORT = 8080
    const val MAX_RESPONSE_BYTES = 128 * 1024
    const val HEALTH_PATH = "/api/health"
    const val STATUS_PATH = "/api/status"
    const val EVENTS_PATH = "/api/events"
    const val PROTOCOL_STATUS_PATH = "/api/protocol/status"
    const val PROTOCOL_EVENTS_PATH = "/api/protocol/events"
    const val TRANSPORT_COMPARISON_PATH = "/api/transport-comparison"
    val OBSERVER_PATHS = setOf(HEALTH_PATH, STATUS_PATH, EVENTS_PATH, PROTOCOL_STATUS_PATH, PROTOCOL_EVENTS_PATH, TRANSPORT_COMPARISON_PATH)

    fun endpoint(host: String, port: Int, path: String): String {
        require(isPrivateIpv4(host)) { "Use a private IPv4 address for the HARS-LAB host" }
        require(port in 1..65535) { "HARS-LAB port must be between 1 and 65535" }
        require(path in OBSERVER_PATHS) { "Unsupported HARS-LAB endpoint" }
        return "http://$host:$port$path"
    }

    fun isPrivateIpv4(host: String): Boolean {
        val parts = host.split('.')
        if (parts.size != 4) return false
        val octets = IntArray(4)
        for (index in parts.indices) {
            val part = parts[index]
            if (part.isEmpty() || (part.length > 1 && part[0] == '0') || part.any { !it.isDigit() }) return false
            octets[index] = part.toIntOrNull()?.takeIf { it in 0..255 } ?: return false
        }
        val a = octets[0]
        val b = octets[1]
        return a == 10 ||
            (a == 172 && b in 16..31) ||
            (a == 192 && b == 168) ||
            (a == 100 && b in 64..127)
    }
}
