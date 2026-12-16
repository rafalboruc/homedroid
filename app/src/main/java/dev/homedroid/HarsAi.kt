package dev.homedroid

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.util.UUID

/**
 * HARS-only assistant surface. It deliberately owns its endpoint configuration, audit trail and
 * tool catalogue; only the model/agent loop is shared with the existing HomeDroid MCP.
 *
 * The observer reads fixed HARS-LAB monitor paths with GET. A separate signed heartbeat and a
 * bounded text-task worker use dedicated POST endpoints; task inference is local-only and exposes
 * no MCP tools, HARS LINK commands, CAN/Wi-Fi transmission or actuator control.
 */
class HarsAi(private val ctx: Context, private val ai: Ai) {
    private val prefs = ctx.getSharedPreferences("hars_ai", Context.MODE_PRIVATE)
    private val secrets = SecretStore(prefs)
    private val auditFile = File(Paths(ctx).logs, "hars-ai-audit.jsonl")
    private val memoryAudit = LogRing(500)
    @Volatile private var heartbeatThread: Thread? = null
    @Volatile private var taskThread: Thread? = null
    @Volatile private var lastHeartbeatLogAt = 0L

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

    @Synchronized fun start() {
        if (heartbeatThread?.isAlive != true) {
            heartbeatThread = Thread({
                while (!Thread.currentThread().isInterrupted) {
                    try { sendAndroidHeartbeatIfConfigured() }
                    catch (e: Exception) {
                        val now = System.currentTimeMillis()
                        if (now - lastHeartbeatLogAt >= 60_000L) {
                            lastHeartbeatLogAt = now
                            Jobs.line("HARS Android heartbeat: ${e.message ?: e.javaClass.simpleName}")
                        }
                    }
                    try { Thread.sleep(HarsLabCore.ANDROID_AI_HEARTBEAT_INTERVAL_MS) }
                    catch (_: InterruptedException) { Thread.currentThread().interrupt() }
                }
            }, "hars-android-heartbeat").apply { isDaemon = true; start() }
        }
        if (taskThread?.isAlive != true) {
            taskThread = Thread({
                var lastErrorLogAt = 0L
                while (!Thread.currentThread().isInterrupted) {
                    try { pollAndroidAiTask() }
                    catch (e: Exception) {
                        val now = System.currentTimeMillis()
                        if (now - lastErrorLogAt >= 60_000L) {
                            lastErrorLogAt = now
                            Jobs.line("HARS Android task worker: ${e.message ?: e.javaClass.simpleName}")
                        }
                    }
                    try { Thread.sleep(HarsLabCore.ANDROID_AI_TASK_POLL_INTERVAL_MS) }
                    catch (_: InterruptedException) { Thread.currentThread().interrupt() }
                }
            }, "hars-android-ai-tasks").apply { isDaemon = true; start() }
        }
    }

    @Synchronized fun stop() {
        heartbeatThread?.interrupt()
        heartbeatThread = null
        taskThread?.interrupt()
        taskThread = null
    }

    private fun sendAndroidHeartbeatIfConfigured() {
        val host = prefs.getString("host", "").orEmpty()
        val token = secrets.get("android_ai_token").orEmpty()
        if (host.isBlank() || token.isBlank()) return
        val endpoint = HarsLabCore.heartbeatEndpoint(host, prefs.getInt("port", HarsLabCore.DEFAULT_PORT))
        val deviceId = synchronized(this) {
            prefs.getString("android_ai_device_id", null) ?: ("homedroid-" + UUID.randomUUID().toString()).also {
                prefs.edit().putString("android_ai_device_id", it).commit()
            }
        }
        val (model, state) = ai.harsHeartbeatSnapshot()
        val appVersion = runCatching {
            @Suppress("DEPRECATION")
            ctx.packageManager.getPackageInfo(ctx.packageName, 0).versionName.orEmpty()
        }.getOrDefault("")
        val timestamp = System.currentTimeMillis() / 1000L
        val signature = HarsLabCore.androidAiSignature(token, timestamp, deviceId, model, state, appVersion)
        val payload = JSONObject().put("timestamp", timestamp).put("device_id", deviceId)
            .put("model", model).put("local_ai_state", state).put("app_version", appVersion)
            .put("signature", signature).toString().toByteArray(Charsets.UTF_8)
        val connection = (URL(endpoint).openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            connectTimeout = 2500
            readTimeout = 3500
            instanceFollowRedirects = false
            doOutput = true
            setRequestProperty("Content-Type", "application/json; charset=utf-8")
            setRequestProperty("Accept", "application/json")
            setFixedLengthStreamingMode(payload.size)
        }
        try {
            connection.outputStream.use { it.write(payload) }
            val status = connection.responseCode
            if (status !in 200..299) throw IOException("MONITOR heartbeat HTTP $status")
        } finally { connection.disconnect() }
    }


    /**
     * Claims one text-only MONITOR task and answers with the already-running local model.
     * This intentionally never falls back to a cloud provider and never exposes NODE/MCP tools.
     */
    private fun pollAndroidAiTask() {
        val host = prefs.getString("host", "").orEmpty()
        val token = secrets.get("android_ai_token").orEmpty()
        if (host.isBlank() || token.isBlank()) return
        val (_, aiState) = ai.harsHeartbeatSnapshot()
        if (aiState != "READY") return
        val models = ai.models()
        val localModel = (0 until models.length()).mapNotNull { models.optJSONObject(it) }
            .firstOrNull { it.optString("id").startsWith("local/") }?.optString("id").orEmpty()
        if (localModel.isBlank()) return
        val target = try { ai.target(localModel) } catch (_: Exception) { return }
        if (!target.local) return

        val deviceId = prefs.getString("android_ai_device_id", null) ?: return
        val timestamp = System.currentTimeMillis() / 1000L
        val nonce = UUID.randomUUID().toString().replace("-", "")
        val signature = HarsLabCore.androidAiTaskSignature(token, "TASK_CLAIM", timestamp, deviceId, nonce)
        val claim = postTaskJson(host, HarsLabCore.ANDROID_AI_TASK_CLAIM_PATH,
            JSONObject().put("timestamp", timestamp).put("device_id", deviceId)
                .put("nonce", nonce).put("signature", signature))
        val task = claim.optJSONObject("task") ?: return
        val taskId = task.optString("task_id")
        val prompt = task.optString("prompt")
        if (taskId.isBlank() || prompt.isBlank() || prompt.length > 4000) return

        var status = "DONE"
        var answer = ""
        try {
            val wantsEvents = listOf("event", "zdarzen", "zdarzeń", "wydarzen", "wydarzeń", "log", "ostatn")
                .any { it in prompt.lowercase() }
            val liveContext = liveSnapshot(host, prefs.getInt("port", HarsLabCore.DEFAULT_PORT),
                "ANDROID_AI_TASK", wantsEvents)
            val messages = JSONArray()
                .put(JSONObject().put("role", "system").put("content",
                    "You are HARS AI running locally on the Android gateway. Answer the diagnostic text task using the current HARS-LAB observations supplied below. " +
                    "You cannot access sensors directly, send network commands, invoke MCP tools, transmit CAN/Wi-Fi packets, or control NODE actuators. " +
                    "Never claim that a physical action was performed. State uncertainty clearly. Answer in Polish when the task is Polish."))
                .put(JSONObject().put("role", "system").put("content", liveContext))
                .put(JSONObject().put("role", "user").put("content", prompt))
            answer = AiCore.content(ai.complete(target, JSONObject().put("messages", messages)
                .put("stream", false).put("max_tokens", 700).put("temperature", 0.2))).take(8000)
            if (answer.isBlank()) {
                status = "ERROR"
                answer = "Local model returned an empty answer."
            }
        } catch (e: Exception) {
            status = "ERROR"
            answer = (e.message ?: e.javaClass.simpleName).take(500)
        }
        val resultTimestamp = System.currentTimeMillis() / 1000L
        val resultNonce = UUID.randomUUID().toString().replace("-", "")
        val resultSignature = HarsLabCore.androidAiTaskSignature(token, "TASK_RESULT", resultTimestamp,
            deviceId, resultNonce, taskId, status, answer)
        postTaskJson(host, HarsLabCore.ANDROID_AI_TASK_RESULT_PATH,
            JSONObject().put("timestamp", resultTimestamp).put("device_id", deviceId)
                .put("nonce", resultNonce).put("task_id", taskId).put("status", status)
                .put("response", answer).put("signature", resultSignature))
        record("HARS-LAB", "android_ai_task_$status", status == "DONE", if (status == "ERROR") answer else null)
    }

    private fun postTaskJson(host: String, path: String, body: JSONObject): JSONObject {
        val endpoint = HarsLabCore.taskEndpoint(host, prefs.getInt("port", HarsLabCore.DEFAULT_PORT), path)
        val bytes = body.toString().toByteArray(Charsets.UTF_8)
        val connection = (URL(endpoint).openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            connectTimeout = 2500
            readTimeout = 3500
            instanceFollowRedirects = false
            doOutput = true
            setRequestProperty("Content-Type", "application/json; charset=utf-8")
            setRequestProperty("Accept", "application/json")
            setFixedLengthStreamingMode(bytes.size)
        }
        try {
            connection.outputStream.use { it.write(bytes) }
            val status = connection.responseCode
            val stream = if (status in 200..299) connection.inputStream else connection.errorStream
            val response = stream?.use { it.readBytes() } ?: ByteArray(0)
            if (response.size > 24 * 1024) throw IOException("HARS-LAB task response is too large")
            if (status !in 200..299) throw IOException("MONITOR task API HTTP $status")
            return JSONObject(response.toString(Charsets.UTF_8))
        } finally { connection.disconnect() }
    }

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
        .put("heartbeatConfigured", secrets.get("android_ai_token").orEmpty().isNotBlank())
        .put("tools", JSONArray().apply { tools.forEach { put(JSONObject().put("name", it.name).put("title", it.title)) } })

    private fun saveSettings(body: JSONObject): Response {
        val host = body.optString("host").trim()
        val port = body.optInt("port", HarsLabCore.DEFAULT_PORT)
        val token = body.optString("token").trim()
        val clearToken = body.optBoolean("clearToken")
        if (token.isNotEmpty() && (token.length !in 32..256 || token.any { it.isISOControl() })) {
            return Response.error(400, "HARS-LAB token must contain 32–256 printable characters")
        }
        if (host.isNotEmpty()) {
            try { HarsLabCore.endpoint(host, port, HarsLabCore.STATUS_PATH) }
            catch (e: IllegalArgumentException) { return Response.error(400, e.message ?: "Invalid HARS-LAB address") }
        } else if (port !in 1..65535) return Response.error(400, "HARS-LAB port must be between 1 and 65535")
        prefs.edit().putString("host", host).putInt("port", port).apply()
        when {
            clearToken -> secrets.remove("android_ai_token")
            token.isNotEmpty() -> secrets.put("android_ai_token", token)
        }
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
        body.optJSONArray("history")?.let { history ->
            // The local phone model has a much smaller context budget than cloud models.
            // Keep only a few short turns so the live HARS snapshot and current question fit too.
            val historyTurns = if (target.local) 4 else 20
            val historyChars = if (target.local) 1000 else 4000
            for (i in maxOf(0, history.length() - historyTurns) until history.length()) {
                val item = history.optJSONObject(i) ?: continue
                val role = item.optString("role")
                val content = item.opt("content") as? String ?: continue
                if (role in setOf("user", "assistant")) messages.put(JSONObject().put("role", role).put("content", content.take(historyChars)))
            }
        }
        // Place fresh facts after prior chat history so stale assistant replies cannot
        // override the current HARS monitor snapshot.
        val wantsEvents = listOf("event", "zdarzen", "zdarzeń", "wydarzen", "wydarzeń", "log", "ostatn")
            .any { it in message.lowercase() }
        val snapshotLimit = if (target.local) (ai.cfg.contextSize * 2).coerceIn(4000, 12000) else 12000
        messages.put(JSONObject().put("role", "system").put("content", liveSnapshot(host, port, remote, wantsEvents, snapshotLimit)))
        messages.put(JSONObject().put("role", "user").put("content", message))
        val out = try {
            if (target.local) {
                // Small on-device models are not reliable OpenAI tool callers. The live snapshot
                // already contains the observations needed for an answer, so ask the model
                // directly instead of making it negotiate tool_calls it may never return.
                val completion = ai.complete(target, JSONObject()
                    .put("messages", messages)
                    .put("stream", false)
                    .put("max_tokens", 1000)
                    .put("temperature", 0.2))
                JSONObject()
                    .put("reply", AiCore.content(completion))
                    .put("toolCalls", JSONArray())
            } else {
                McpCore.agent(
                    messages, tools,
                    complete = { msgs ->
                        ai.complete(target, JSONObject().put("messages", msgs).put("tools", McpCore.openAiTools(tools))
                            .put("tool_choice", "auto").put("stream", false).put("max_tokens", 1000).put("temperature", 0.2))
                    },
                    execute = { tool, _ ->
                        val toolPath = when (tool.name) {
                            "hars_lab_status" -> HarsLabCore.STATUS_PATH
                            "hars_lab_events" -> HarsLabCore.EVENTS_PATH
                            "hars_protocol_status" -> HarsLabCore.PROTOCOL_STATUS_PATH
                            "hars_protocol_events" -> HarsLabCore.PROTOCOL_EVENTS_PATH
                            else -> throw McpCore.ToolError("Unknown HARS AI tool")
                        }
                        try {
                            readHarsLab(host, port, toolPath).also { record(remote, tool.name, true, null) }
                        } catch (e: Exception) {
                            record(remote, tool.name, false, e.message)
                            throw McpCore.ToolError(e.message ?: "HARS-LAB request failed")
                        }
                    },
                    queue = { _, _ -> throw McpCore.ToolError("HARS AI currently exposes read-only tools only") },
                )
            }
        } catch (e: Exception) {
            return Response.error(502, e.message ?: "The model failed")
        }
        if (out.optString("reply").isBlank()) {
            return Response.error(502, "The selected model returned an empty HARS AI answer. Check the AI model status and local model log.")
        }
        return Response.json(out.put("model", target.id).put("where", if (target.local) "local" else "cloud"))
    }

    /**
     * Fetches a compact live snapshot before generation. This bypasses function-calling
     * dependence for small on-device models, while keeping every network operation GET-only.
     */
    private fun liveSnapshot(host: String, port: Int, remote: String, includeEvents: Boolean, maxChars: Int = 12000): String {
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
                .put("android_ai", status.optJSONArray("android_ai") ?: JSONArray())
                .put("transport_comparison", status.optJSONObject("transport_comparison") ?: JSONObject.NULL)
            val nodes = JSONArray()
            status.optJSONArray("nodes")?.let { source ->
                for (i in 0 until source.length()) {
                    val node = source.optJSONObject(i) ?: continue
                    nodes.put(node)
                }
            }
            snapshot.put("nodes", nodes)
            if (includeEvents) {
                try {
                    val events = JSONObject(readHarsLab(host, port, HarsLabCore.EVENTS_PATH)).optJSONArray("events") ?: JSONArray()
                    snapshot.put("recent_events", JSONArray().apply {
                        for (i in 0 until minOf(events.length(), 8)) events.optJSONObject(i)?.let { put(it) }
                    })
                    record(remote, "hars_lab_events", true, null)
                } catch (e: Exception) {
                    record(remote, "hars_lab_events", false, e.message)
                    snapshot.put("recent_events_error", e.message ?: "HARS-LAB events unavailable")
                }
                try {
                    val events = JSONObject(readHarsLab(host, port, HarsLabCore.PROTOCOL_EVENTS_PATH)).optJSONArray("events") ?: JSONArray()
                    snapshot.put("recent_protocol_events", JSONArray().apply {
                        for (i in 0 until minOf(events.length(), 8)) events.optJSONObject(i)?.let { put(it) }
                    })
                    record(remote, "hars_protocol_events", true, null)
                } catch (e: Exception) {
                    record(remote, "hars_protocol_events", false, e.message)
                    snapshot.put("recent_protocol_events_error", e.message ?: "HARS protocol events unavailable")
                }
            }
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
                .put("status", protocolStatus ?: JSONObject.NULL))
        } catch (e: Exception) {
            record(remote, "hars_protocol_status", false, e.message)
            snapshot.put("hars_link_error", e.message ?: "HARS LINK status unavailable")
        }
        return "CURRENT HARS-LAB DATA fetched live for this message. Answer in the same language as the user. " +
            "Use the nodes array to report each node's current status, CAN/Wi-Fi observations and last-seen age. " +
            "Use android_ai for the Android gateway participant and its model/heartbeat status. " +
            "If recent_events or recent_protocol_events are present, summarize those observations when relevant. " +
            "Do not claim you cannot inspect nodes: these are current monitor observations. " +
            "Do not invent missing fields. Distinguish MOCK from LIVE and observed telemetry from physical actuation. " +
            "JSON: " + snapshot.toString().take(maxChars.coerceIn(1000, 12000))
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
