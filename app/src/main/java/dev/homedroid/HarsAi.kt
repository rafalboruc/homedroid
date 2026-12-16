package dev.homedroid

import android.content.Context
import org.json.JSONObject

/**
 * HARS AI's isolated configuration boundary.
 *
 * This first slice stores the HARS Bridge and HARS MCP connection details securely and exposes
 * an explicit, read-only policy. It deliberately does not contact Fedora or execute NODE tools:
 * those require a separately agreed HARS Bridge API and MCP trust contract.
 */
class HarsAi(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences("hars_ai", Context.MODE_PRIVATE)
    private val secrets = SecretStore(prefs)

    private var enabled: Boolean
        get() = prefs.getBoolean("enabled", false)
        set(value) { prefs.edit().putBoolean("enabled", value).apply() }

    private var mode: String
        get() = prefs.getString("mode", "read_only")?.takeIf(HarsAiCore::validMode) ?: "read_only"
        set(value) { prefs.edit().putString("mode", value).apply() }

    private var bridgeUrl: String
        get() = prefs.getString("bridge_url", "").orEmpty()
        set(value) { prefs.edit().putString("bridge_url", value).apply() }

    private var mcpEnabled: Boolean
        get() = prefs.getBoolean("mcp_enabled", false)
        set(value) { prefs.edit().putBoolean("mcp_enabled", value).apply() }

    private var mcpUrl: String
        get() = prefs.getString("mcp_url", "").orEmpty()
        set(value) { prefs.edit().putString("mcp_url", value).apply() }

    private val bridgeHasToken get() = !secrets.get("bridge_token").isNullOrEmpty()
    private val mcpHasToken get() = !secrets.get("mcp_token").isNullOrEmpty()

    fun json(): JSONObject = JSONObject()
        .put("enabled", enabled)
        .put("mode", mode)
        .put("bridgeUrl", bridgeUrl)
        .put("bridgeConfigured", bridgeUrl.isNotBlank())
        .put("bridgeHasToken", bridgeHasToken)
        .put("bridgeConnection", if (bridgeUrl.isBlank()) "not_configured" else "not_tested")
        .put("mcpEnabled", mcpEnabled)
        .put("mcpUrl", mcpUrl)
        .put("mcpConfigured", mcpUrl.isNotBlank())
        .put("mcpHasToken", mcpHasToken)
        .put("mcpConnection", when {
            !mcpEnabled -> "disabled"
            mcpUrl.isBlank() -> "not_configured"
            else -> "not_tested"
        })
        .put("readAccess", false)
        .put("diagnosticAccess", false)
        .put("writeAccess", false)
        .put("autonomousAccess", false)

    fun handle(r: Request, seg: List<String>): Response = when {
        r.method == "GET" && seg.isEmpty() -> Response.json(json())
        r.method == "POST" && seg == listOf("settings") -> save(r)
        else -> Response.error(404, "No such HARS AI endpoint")
    }

    private fun save(r: Request): Response {
        val body = try { r.json() } catch (_: Exception) {
            return Response.error(400, "Invalid JSON settings")
        }
        val nextMode = body.optString("mode", mode)
        if (!HarsAiCore.validMode(nextMode)) return Response.error(400, "Unsupported HARS AI mode")
        val nextBridge = body.optString("bridgeUrl", bridgeUrl).trim()
        HarsAiCore.endpointProblem(nextBridge)?.let { return Response.error(400, "HARS Bridge: $it") }
        val nextMcp = body.optString("mcpUrl", mcpUrl).trim()
        HarsAiCore.endpointProblem(nextMcp)?.let { return Response.error(400, "HARS MCP: $it") }

        enabled = body.optBoolean("enabled", enabled)
        mode = nextMode
        bridgeUrl = nextBridge
        mcpEnabled = body.optBoolean("mcpEnabled", mcpEnabled)
        mcpUrl = nextMcp

        body.optString("bridgeToken").takeIf { it.isNotBlank() }?.let { secrets.put("bridge_token", it) }
        body.optString("mcpToken").takeIf { it.isNotBlank() }?.let { secrets.put("mcp_token", it) }
        if (body.optBoolean("clearBridgeToken", false)) secrets.remove("bridge_token")
        if (body.optBoolean("clearMcpToken", false)) secrets.remove("mcp_token")
        return Response.json(json())
    }
}
