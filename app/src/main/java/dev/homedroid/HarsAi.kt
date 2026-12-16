package dev.homedroid

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

/**
 * HARS-only assistant surface. It deliberately owns its endpoint configuration, audit trail and
 * tool catalogue; only the model/agent loop is shared with the existing HomeDroid MCP.
 *
 * The first integration is observational: the only network operations are GETs to the two fixed
 * HARS-LAB monitor paths validated by [HarsLabCore].
 */
class HarsAi(private val ctx: Context, private val ai: Ai) {
    private val prefs = ctx.getSharedPreferences("hars_ai", Context.MODE_PRIVATE)
    private val auditFile = File(Paths(ctx).logs, "hars-ai-audit.jsonl")
    private val memoryAudit = LogRing(500)

    private val tools = listOf(
        McpCore.Tool(
            "hars_lab_status", "HARS-LAB status",
            "Read the configured Fedora HARS-LAB monitor status. Observational only: does not start tests, send packets or control a NODE.",
            emptySchema(),
        ),
        McpCore.Tool(
            "hars_lab_events", "HARS-LAB recent events",
            "Read recent events from the configured HARS-LAB monitor. Observed events are not proof that a test or physical NODE action was executed.",
            emptySchema(),
        ),
        McpCore.Tool(
            "hars_protocol_status", "HARS LINK protocol status",
            "Read the Fedora HARS LINK protocol testbench status, peer leases, pending responses and measured frame counters. Read-only; does not send frames.",
            emptySchema(),
        ),
        McpCore.Tool(
            "hars_protocol_events", "HARS LINK protocol events",
            "Read recent observed HARS LINK protocol events. TX/RX entries are host observations, not proof of physical actuation. Read-only.",
            emptySchema(),
        ),
    )

    fun handle(r: Request, seg: List<String>, fromPeer: Boolean = false): Response {
        if (fromPeer) return Response.error(403, "HARS AI is available only on this phone's dashboard")
        val body by lazy { if (r.method == "POST") r.json() else JSONObject() }
        return when {
            r.method == "GET" && seg == listOf("settings") -> Response.json(settings())
            r.method == "POST" && seg == listOf("settings") -> saveSettings(body)
            r.method == "GET" && seg == listOf("status") -> observe(HarsLabCore.STATUS_PATH)
            r.method == "GET" && seg == listOf("events") -> observe(HarsLabCore.EVENTS_PATH)
            r.method == "GET" && seg == listOf("protocol", "status") -> observe(HarsLabCore.PROTOCOL_STATUS_PATH)
            r.method == "GET" && seg == listOf("protocol", "events") -> observe(HarsLabCore.PROTOCOL_EVENTS_PATH)
            r.method == "GET" && seg == listOf("audit") ->
                Response.json(JSONObject().put("entries", auditTail((r.query["limit"]?.toIntOrNull() ?: 60).coerceIn(1, 500))))
            r.method == "POST" && seg == listOf("agent") -> agent(body, r.client)
            else -> Response.error(404, "No such HARS AI endpoint")
        }
    }

    private fun settings() = JSONObject()
        .put("host", prefs.getString("host", "").orEmpty())
        .put("port", prefs.getInt("port", HarsLabCore.DEFAULT_PORT))
        .put("configured", prefs.getString("host", "").orEmpty().isNotBlank())
        .put("tools", JSONArray().apply { tools.forEach { put(JSONObject().put("name", it.name).put("title", it.title)) } })

    private fun saveSettings(body: JSONObject): Response {
        val host = body.optString("host").trim()
        val port = body.optInt("port", HarsLabCore.DEFAULT_PORT)
        if (host.isNotEmpty()) {
            try { HarsLabCore.endpoint(host, port, HarsLabCore.STATUS_PATH) }
            catch (e: IllegalArgumentException) { return Response.error(400, e.message ?: "Invalid HARS-LAB address") }
        } else if (port !in 1..65535) return Response.error(400, "HARS-LAB port must be between 1 and 65535")
        prefs.edit().putString("host", host).putInt("port", port).apply()
        return Response.json(settings())
    }

    private fun observe(path: String): Response {
        val host = prefs.getString("host", "").orEmpty()
        if (host.isBlank()) return Response.error(409, "Configure the HARS-LAB private IPv4 address first")
        return try {
            Response.json(JSONObject(readHarsLab(host, prefs.getInt("port", HarsLabCore.DEFAULT_PORT), path)))
        } catch (e: Exception) {
            Response.error(502, e.message ?: "HARS-LAB is unavailable")
        }
    }

    private fun agent(body: JSONObject, remote: String): Response {
        val message = body.optString("message").trim()
        if (message.isEmpty() || message.length > 8000) return Response.error(400, "Write a message (up to 8000 characters)")
        val host = prefs.getString("host", "").orEmpty()
        if (host.isBlank()) return Response.error(409, "Configure the HARS-LAB private IPv4 address first")
        val port = prefs.getInt("port", HarsLabCore.DEFAULT_PORT)
        val models = ai.models()
        val model = body.optString("model").ifEmpty { if (models.length() > 0) models.getJSONObject(0).getString("id") else "" }
        if (model.isEmpty()) return Response.error(409, "Set up a model in AI first: one on this phone or a cloud service")
        val target = try { ai.target(model) }
        catch (e: IllegalArgumentException) { return Response.error(404, e.message ?: "Unknown model") }
        catch (e: IllegalStateException) { return Response.error(503, e.message ?: "The model isn't available") }

        val messages = JSONArray().put(JSONObject().put("role", "system").put("content", AGENT_PROMPT))
        // Small local models often ignore OpenAI tool calls. Preload live HARS data so
        // answering node questions does not depend on the model choosing a function.
        messages.put(JSONObject().put("role", "system").put("content", liveSnapshot(host, port, remote)))
        body.optJSONArray("history")?.let { history ->
            for (i in maxOf(0, history.length() - 20) until history.length()) {
                val item = history.optJSONObject(i) ?: continue
                val role = item.optString("role")
                val content = item.opt("content") as? String ?: continue
                if (role in setOf("user", "assistant")) messages.put(JSONObject().put("role", role).put("content", content.take(4000)))
            }
        }
        messages.put(JSONObject().put("role", "user").put("content", message))
        val out = try {
            McpCore.agent(
                messages, tools,
                complete = { msgs ->
                    ai.complete(target, JSONObject().put("messages", msgs).put("tools", McpCore.openAiTools(tools))
                        .put("tool_choice", "auto").put("stream", false).put("max_tokens", 1000).put("temperature", 0.2))
                },
                execute = { tool, _ ->
                    val path = when (tool.name) {
                        "hars_lab_status" -> HarsLabCore.STATUS_PATH
                        "hars_lab_events" -> HarsLabCore.EVENTS_PATH
                        "hars_protocol_status" -> HarsLabCore.PROTOCOL_STATUS_PATH
                        "hars_protocol_events" -> HarsLabCore.PROTOCOL_EVENTS_PATH
                        else -> throw McpCore.ToolError("Unknown HARS AI tool")
                    }
                    try {
                        readHarsLab(host, port, path).also { record(remote, tool.name, true, null) }
                    } catch (e: Exception) {
                        record(remote, tool.name, false, e.message)
                        throw McpCore.ToolError(e.message ?: "HARS-LAB request failed")
                    }
                },
                queue = { _, _ -> throw McpCore.ToolError("HARS AI currently exposes read-only tools only") },
            )
        } catch (e: Exception) {
            return Response.error(502, e.message ?: "The model failed")
        }
        return Response.json(out.put("model", target.id).put("where", if (target.local) "local" else "cloud"))
    }

    /**
     * Fetches a compact live snapshot before generation. This bypasses function-calling
     * dependence for small on-device models, while keeping every network operation GET-only.
     */
    private fun liveSnapshot(host: String, port: Int, remote: String): String {
        val snapshot = JSONObject().put("kind", "LIVE HARS-LAB observer snapshot")
            .put("captured_at_epoch_ms", System.currentTimeMillis())
        try {
            val status = JSONObject(readHarsLab(host, port, HarsLabCore.STATUS_PATH))
            record(remote, "hars_lab_status", true, null)
            snapshot.put("source", status.optString("source"))
                .put("source_mode", status.optString("source_mode"))
                .put("interface", status.optString("interface"))
                .put("host", status.optJSONObject("host") ?: JSONObject.NULL)
                .put("can", status.optJSONObject("can") ?: JSONObject.NULL)
                .put("wifi", status.optJSONObject("wifi") ?: JSONObject.NULL)
                .put("transport_comparison", status.optJSONObject("transport_comparison") ?: JSONObject.NULL)
            val nodes = JSONArray()
            status.optJSONArray("nodes")?.let { source ->
                for (i in 0 until source.length()) {
                    val node = source.optJSONObject(i) ?: continue
                    nodes.put(JSONObject(node.toString().take(1800)))
                }
            }
            snapshot.put("nodes", nodes)
        } catch (e: Exception) {
            record(remote, "hars_lab_status", false, e.message)
            snapshot.put("live_status_error", e.message ?: "HARS-LAB status unavailable")
        }
        try {
            val protocol = JSONObject(readHarsLab(host, port, HarsLabCore.PROTOCOL_STATUS_PATH))
            record(remote, "hars_protocol_status", true, null)
            val protocolStatus = protocol.optJSONObject("status")
            snapshot.put("hars_link", JSONObject()
                .put("enabled", protocol.optBoolean("enabled"))
                .put("status", protocolStatus?.toString()?.take(1800)?.let { JSONObject(it) } ?: JSONObject.NULL))
        } catch (e: Exception) {
            record(remote, "hars_protocol_status", false, e.message)
            snapshot.put("hars_link_error", e.message ?: "HARS LINK status unavailable")
        }
        return "CURRENT HARS-LAB DATA fetched live for this message. Use these facts directly. " +
            "Do not claim you cannot inspect nodes: the nodes array contains current monitor observations. " +
            "Do not invent missing fields. This is host-observed telemetry, not cryptographic identity proof " +
            "or confirmation of physical actuation. JSON: " + snapshot.toString().take(6500)
    }

    private fun readHarsLab(host: String, port: Int, path: String): String {
        val target = try { HarsLabCore.endpoint(host, port, path) }
        catch (e: IllegalArgumentException) { throw McpCore.ToolError(e.message ?: "Invalid HARS-LAB address") }
        val connection = try { URL(target).openConnection() as HttpURLConnection }
        catch (e: Exception) { throw McpCore.ToolError("HARS-LAB address could not be opened: ${e.message}") }
        try {
            connection.requestMethod = "GET"
            connection.connectTimeout = 2500
            connection.readTimeout = 3500
            connection.instanceFollowRedirects = false
            connection.setRequestProperty("Accept", "application/json")
            val status = connection.responseCode
            if (status != HttpURLConnection.HTTP_OK) throw McpCore.ToolError("HARS-LAB returned HTTP $status")
            if (connection.contentLength > HarsLabCore.MAX_RESPONSE_BYTES) throw McpCore.ToolError("HARS-LAB response is too large")
            val output = ByteArrayOutputStream()
            connection.inputStream.use { input ->
                val buffer = ByteArray(4096)
                while (true) {
                    val count = input.read(buffer)
                    if (count < 0) break
                    if (output.size() + count > HarsLabCore.MAX_RESPONSE_BYTES) throw McpCore.ToolError("HARS-LAB response is too large")
                    output.write(buffer, 0, count)
                }
            }
            val json = try {
                HarsLabCore.parseResponse(path, status, output.toByteArray())
            } catch (e: Exception) {
                throw McpCore.ToolError(e.message ?: "HARS-LAB returned an invalid response")
            }
            return json.toString()
        } catch (e: McpCore.ToolError) {
            throw e
        } catch (e: Exception) {
            throw McpCore.ToolError("HARS-LAB request failed: ${e.message ?: e.javaClass.simpleName}")
        } finally {
            connection.disconnect()
        }
    }

    @Synchronized private fun record(client: String, tool: String, ok: Boolean, error: String?) {
        val line = JSONObject().put("time", System.currentTimeMillis()).put("client", client)
            .put("via", "hars-ai").put("tool", tool).put("ok", ok)
            .apply { error?.let { put("error", it.take(300)) } }.toString()
        if (LogStore.memoryOnly) {
            memoryAudit.add(line)
            return
        }
        runCatching {
            auditFile.parentFile?.mkdirs()
            if (auditFile.exists() && auditFile.length() > 256 * 1024) {
                val tail = auditFile.readLines().takeLast(250)
                auditFile.writeText(tail.joinToString("\n", postfix = "\n"))
            }
            auditFile.appendText(line + "\n")
        }
    }

    @Synchronized private fun auditTail(limit: Int): JSONArray = JSONArray().apply {
        val lines = if (LogStore.memoryOnly) emptyList() else try { auditFile.readLines() } catch (_: Exception) { emptyList() }
        LogStoreCore.mergeByTime(lines, memoryAudit.tail(limit), limit).forEach { line ->
            try { put(JSONObject(line)) } catch (_: Exception) {}
        }
    }

    private fun emptySchema() = JSONObject().put("type", "object")
        .put("properties", JSONObject()).put("required", JSONArray()).put("additionalProperties", false)

    companion object {
        private const val AGENT_PROMPT =
            "You are HARS AI, an observer and engineering assistant for the HARS system. " +
            "Use the live HARS-LAB snapshot supplied in the system context to answer questions about the host and individual nodes. " +
            "The snapshot is fetched directly by the app before each answer; do not wait for a tool call to use it. " +
            "Additional tools are read-only GET observers for status and event history. " +
            "Never claim to start tests, send packets, issue NODE commands, " +
            "or verify physical actions. Distinguish MOCK simulated data from LIVE host-observed traffic; inspect source_mode/source " +
            "before describing observations. Distinguish packet sent, received, decoded, authorized, executed and physically verified."
    }
}
