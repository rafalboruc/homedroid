package dev.homedroid

import java.net.URI

/** Pure policy and endpoint validation for the HARS AI integration. */
object HarsAiCore {
    val MODES = setOf("read_only", "safe", "diagnostics")

    fun validMode(value: String): Boolean = value in MODES

    /**
     * Accepts an HTTP(S) base URL without embedded credentials, query or fragment.
     * An empty value is allowed while the integration is not configured.
     * No connection is attempted here; the Fedora bridge contract is a separate step.
     */
    fun endpointProblem(value: String): String? {
        val raw = value.trim()
        if (raw.isEmpty()) return null
        val uri = try { URI(raw) } catch (_: Exception) {
            return "Enter a valid HTTP or HTTPS URL"
        }
        if (uri.scheme?.lowercase() !in setOf("http", "https") || uri.host.isNullOrBlank()) {
            return "The endpoint must be an absolute HTTP or HTTPS URL with a host"
        }
        if (uri.rawUserInfo != null) return "Do not put a username or password in the URL"
        if (uri.rawQuery != null || uri.rawFragment != null) return "Query strings and fragments are not allowed in endpoint URLs"
        if (uri.port !in -1..65535) return "The endpoint port is invalid"
        return null
    }
}
