package dev.homedroid

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

/** HARS AI's dedicated configuration and dashboard API; inference/tools are reused from [Mcp]. */
class HarsAi(context: Context, private val mcp: Mcp) {
    private val prefs = context.applicationContext.getSharedPreferences("hars_ai", Context.MODE_PRIVATE)

    private var enabled: Boolean
        get() = prefs.getBoolean("enabled", false)
        set(value) { prefs.edit().putBoolean("enabled", value).apply() }

    private var mode: String
        get() = prefs.getString("mode", HarsAiCore.READ_ONLY)?.takeIf(HarsAiCore::validMode) ?: HarsAiCore.READ_ONLY
        set(value) { prefs.edit().putString("mode", value).apply() }

    private var host: String
        get() = prefs.getString("host", "").orEmpty()
        set(value) { prefs.edit().putString("host", value).apply() }

    private var port: Int
        get() = prefs.getInt("port", HarsLabCore.DEFAULT_PORT).coerceIn(1, 65535)
        set(value) { prefs.edit().putInt("port", value).apply() }

    fun json(): JSONObject = JSONObject()
        .put("enabled", enabled).put("mode", mode).put("host", host).put("port", port)
        .put("configured", HarsLabCore.isPrivateIpv4(host)).put("readOnly", true).put("autonomous", false)
        .put("tools", JSONArray().apply {
            HarsAiCore.toolsForMode(mode).forEach { name ->
                McpCore.TOOLS.firstOrNull { it.name == name }?.let { tool ->
                    put(JSONObject().put("name", tool.name).put("title", tool.title).put("description", tool.description).put("readOnly", !tool.write))
                }
            }
        })

    fun handle(r: Request, seg: List<String>, remote: String): Response = when {
        r.method == "GET" && seg.isEmpty() -> Response.json(json())
        r.method == "POST" && seg == listOf("settings") -> save(r)
        r.method == "POST" && seg == listOf("check") -> check(remote)
        r.method == "POST" && seg == listOf("chat") -> chat(r, remote)
        else -> Response.error(404, "No such HARS AI endpoint")
    }

    private fun save(r: Request): Response {
        val body = try { r.json() } catch (_: Exception) { return Response.error(400, "Invalid JSON settings") }
        if (body.has("enabled") && body.opt("enabled") !is Boolean) return Response.error(400, "enabled must be true or false")
        val nextMode = body.optString("mode", mode)
        if (!HarsAiCore.validMode(nextMode)) return Response.error(400, "Unsupported HARS AI mode")
        val nextHost = body.optString("host", host).trim()
        if (nextHost.isNotEmpty() && !HarsLabCore.isPrivateIpv4(nextHost))
            return Response.error(400, "Use a private IPv4 address for the Fedora HARS-LAB monitor")
        val nextPort = when (val raw = body.opt("port")) {
            null -> port
            is Number -> raw.toDouble().takeIf { it % 1.0 == 0.0 && it in 1.0..65535.0 }?.toInt()
                ?: return Response.error(400, "port must be a whole number between 1 and 65535")
            else -> return Response.error(400, "port must be a number")
        }
        enabled = body.optBoolean("enabled", enabled); mode = nextMode; host = nextHost; port = nextPort
        return Response.json(json())
    }

    private fun check(remote: String): Response {
        if (!HarsLabCore.isPrivateIpv4(host)) return Response.error(409, "Configure the private Fedora host address first")
        return try {
            val args = JSONObject().put("host", host).put("port", port)
            val health = JSONObject(mcp.runTool(McpCore.TOOLS.first { it.name == "hars_lab_health" }, args, remote, "hars-ai-check"))
            val status = JSONObject(mcp.runTool(McpCore.TOOLS.first { it.name == "hars_lab_status" }, args, remote, "hars-ai-check"))
            Response.json(JSONObject().put("ok", true).put("checkedAt", System.currentTimeMillis()).put("health", health).put("status", status))
        } catch (e: Exception) { Response.error(502, e.message ?: "HARS-LAB monitor could not be reached") }
    }

    private fun chat(r: Request, remote: String): Response {
        if (!enabled) return Response.error(409, "Enable HARS AI first")
        if (!HarsLabCore.isPrivateIpv4(host)) return Response.error(409, "Configure the private Fedora host address first")
        val body = try { r.json() } catch (_: Exception) { return Response.error(400, "Invalid chat request") }
        return mcp.harsAgent(body, remote, host, port, mode)
    }
}
