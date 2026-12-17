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
 * Observation tools read fixed HARS-LAB paths with GET. A single constrained diagnostic MCP
 * tools may POST named tests or bounded sequences to Fedora's diagnostic engine; Android never constructs raw
 * HARS LINK frames or directly transmits CAN/Wi-Fi. Fedora enforces the test policy and currently
 * exposes no physical actuator control. Heartbeat and text-task endpoints remain separate.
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
            "hars_list_nodes", "List HARS nodes",
            "List only the names of HARS NODE devices. Use this before selecting a node when its name is unknown. Does not fetch the full lab snapshot.",
            emptySchema(),
        ),
        McpCore.Tool(
            "hars_get_node_status", "Read one NODE status",
            "Fetch the compact live status of exactly one HARS NODE (SORTOWNIK or ZASYP). Use when asked whether a node is online or for its CAN/Wi-Fi link status. Does not read other nodes.",
            nodeSchema(),
        ),
        McpCore.Tool(
            "hars_get_node_reading", "Read one NODE value",
            "Fetch exactly one allowlisted observation for one HARS NODE. Available readings: status, can_status, can_rx_frames, can_tx_frames, can_last_counter, can_last_seen, can_age_seconds, wifi_status, wifi_rx, wifi_tx, wifi_bytes, wifi_tx_bytes, wifi_source_ip, wifi_last_seen, wifi_age_seconds, protocol_last_type, protocol_message_id, tof_initialized, tof_measurement_valid, tof_distance_mm, tof_sample_count, tof_error_count, tof_timeout_count, tof_last_sample_age_ms. Sensor values are returned as unavailable when no valid telemetry was observed. Does not fetch a full status JSON.",
            nodeReadingSchema(),
        ),
        McpCore.Tool(
            "hars_run_diagnostic", "Run one HARS diagnostic test",
            "Run one real diagnostic through Fedora's HARS-LAB test engine. Use for requests such as SORTOWNIK test ACK, SORTOWNIK test STATUS, ZASYP test HALL, ZASYP test krańcówki or ZASYP test siłownika. Exact participant: SORTOWNIK, ZASYP, FEDORA or ALL (both NODEs plus Fedora host status). Tests: STATUS, TELEMETRY, EVENT, ACK, PING, PONG, TOF, HALL, KRAŃCÓWKA, SIŁOWNIK, CAN, WIFI. Transport: CAN, WIFI or BOTH. Fedora enforces the safety policy and returns PASS, FAIL, TIMEOUT, PARTIAL, BLOCKED or UNEXPECTED_ACK. Never claim a test passed unless the returned status is PASS. Physical actuation is currently disabled.",
            diagnosticSchema(),
        ),
        McpCore.Tool(
            "hars_run_diagnostic_sequence", "Run a HARS diagnostic sequence",
            "Run an ordered sequence of up to 8 real diagnostic tests through Fedora. Use for requests such as run the HARS diagnostic tree/choinka or test several nodes and transports. Fedora serializes execution, applies its safety policy and returns every step result. Unsupported sensor and actuator tests remain BLOCKED; never describe a blocked test as passed.",
            diagnosticSequenceSchema(),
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
     * It never falls back to a cloud provider; only the read-only NODE tools are exposed.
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
            val requiredNodes = setOf("SORTOWNIK", "ZASYP").filter { node ->
                Regex("\\b$node\\b", RegexOption.IGNORE_CASE).containsMatchIn(prompt)
            }.toSet()
            val diagnosticRequested = Regex("(test|przetest|diagnostyk|sprawdź|sprawdz|uruchom|choink)",
                RegexOption.IGNORE_CASE).containsMatchIn(prompt) &&
                (requiredNodes.isNotEmpty() || Regex("(FEDORA|wszystk|all|choink)", RegexOption.IGNORE_CASE).containsMatchIn(prompt))
            val successfulNodeReads = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()
            val messages = JSONArray()
                .put(JSONObject().put("role", "system").put("content", AGENT_PROMPT +
                    " You are answering a queued HARS task. Use read tools for requested observations and hars_run_diagnostic for one explicit test and hars_run_diagnostic_sequence for a requested multi-test suite. " +
                    "When the task names SORTOWNIK or ZASYP, use that exact NODE name; never substitute another NODE. " +
                    "If the task asks about FEDORA, do not present a NODE as FEDORA."))
                .put(JSONObject().put("role", "user").put("content", prompt))
            answer = McpCore.agent(
                messages, tools,
                complete = { msgs ->
                    val hasToolResult = (0 until msgs.length()).any { msgs.optJSONObject(it)?.optString("role") == "tool" }
                    val choice = if ((requiredNodes.isNotEmpty() || diagnosticRequested) && !hasToolResult) "required" else "auto"
                    ai.complete(target, JSONObject().put("messages", msgs).put("tools", McpCore.openAiTools(tools))
                        .put("tool_choice", choice).put("stream", false).put("max_tokens", 700).put("temperature", 0.2))
                },
                execute = { tool, args ->
                    val requested = args.optString("node").ifBlank { args.optString("participant") }.uppercase()
                    if (requiredNodes.isNotEmpty() && tool.name !in setOf("hars_list_nodes", "hars_run_diagnostic_sequence") &&
                        requested != "ALL" && requested !in requiredNodes) {
                        throw McpCore.ToolError("Task names ${requiredNodes.joinToString()} but requested NODE was $requested")
                    }
                    if (tool.name == "hars_run_diagnostic_sequence" && requiredNodes.isNotEmpty()) {
                        val steps = args.optJSONArray("steps")
                            ?: throw McpCore.ToolError("Diagnostic sequence is missing steps")
                        for (i in 0 until steps.length()) {
                            val targetNode = steps.optJSONObject(i)?.optString("participant").orEmpty().uppercase()
                            val allowed = if (targetNode == "ALL") requiredNodes.size > 1
                                else targetNode in requiredNodes
                            if (!allowed) throw McpCore.ToolError(
                                "Task names ${requiredNodes.joinToString()} but sequence target $targetNode is not allowed")
                        }
                    }
                    val result = executeReadTool(host, prefs.getInt("port", HarsLabCore.DEFAULT_PORT), "ANDROID_AI_TASK", tool, args)
                    if (tool.name in setOf("hars_get_node_status", "hars_get_node_reading")) successfulNodeReads.add(requested)
                    if (tool.name == "hars_run_diagnostic") {
                        if (requested == "ALL") successfulNodeReads.addAll(requiredNodes) else successfulNodeReads.add(requested)
                    }
                    if (tool.name == "hars_run_diagnostic_sequence") {
                        args.optJSONArray("steps")?.let { steps ->
                            for (i in 0 until steps.length()) {
                                val participant = steps.optJSONObject(i)?.optString("participant").orEmpty().uppercase()
                                if (participant == "ALL") successfulNodeReads.addAll(requiredNodes)
                                else if (participant in requiredNodes) successfulNodeReads.add(participant)
                            }
                        }
                    }
                    result
                },
                queue = { _, _ -> throw McpCore.ToolError("HARS AI does not queue physical actions; run only named diagnostics through Fedora's constrained test engine") },
            ).optString("reply").take(8000)
            if (requiredNodes.isNotEmpty() && !successfulNodeReads.containsAll(requiredNodes)) {
                status = "ERROR"
                answer = "Nie uzyskano poprawnych odczytów dla wszystkich wymaganych NODE: " +
                    requiredNodes.filterNot { it in successfulNodeReads }.joinToString() +
                    ". Odpowiedź modelu nie została uznana za wynik diagnostyczny."
            } else if (answer.isBlank()) {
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
            val historyTurns = if (target.local) 4 else 20
            val historyChars = if (target.local) 1000 else 4000
            for (i in maxOf(0, history.length() - historyTurns) until history.length()) {
                val item = history.optJSONObject(i) ?: continue
                val role = item.optString("role")
                val content = item.opt("content") as? String ?: continue
                if (role in setOf("user", "assistant")) messages.put(JSONObject().put("role", role).put("content", content.take(historyChars)))
            }
        }
        messages.put(JSONObject().put("role", "user").put("content", message))
        val requiredNodes = setOf("SORTOWNIK", "ZASYP").filter { node ->
            Regex("\\b$node\\b", RegexOption.IGNORE_CASE).containsMatchIn(message)
        }.toSet()
        val diagnosticRequested = Regex("(test|przetest|diagnostyk|sprawdź|sprawdz|uruchom|choink)",
            RegexOption.IGNORE_CASE).containsMatchIn(message) &&
            (requiredNodes.isNotEmpty() || Regex("(FEDORA|wszystk|all|choink)", RegexOption.IGNORE_CASE).containsMatchIn(message))
        val out = try {
            McpCore.agent(
                messages, tools,
                complete = { msgs ->
                    val hasToolResult = (0 until msgs.length()).any { msgs.optJSONObject(it)?.optString("role") == "tool" }
                    val choice = if (diagnosticRequested && !hasToolResult) "required" else "auto"
                    ai.complete(target, JSONObject().put("messages", msgs).put("tools", McpCore.openAiTools(tools))
                        .put("tool_choice", choice).put("stream", false).put("max_tokens", 1000).put("temperature", 0.2))
                },
                execute = { tool, args ->
                    if (tool.name == "hars_run_diagnostic" && requiredNodes.isNotEmpty()) {
                        val requested = args.optString("participant").uppercase()
                        val allowed = if (requested == "ALL") requiredNodes.size > 1
                            else requested in requiredNodes
                        if (!allowed) throw McpCore.ToolError(
                            "User explicitly requested " + requiredNodes.joinToString() +
                                "; diagnostic target " + requested + " is not allowed")
                    }
                    if (tool.name == "hars_run_diagnostic_sequence" && requiredNodes.isNotEmpty()) {
                        val steps = args.optJSONArray("steps")
                            ?: throw McpCore.ToolError("Diagnostic sequence is missing steps")
                        for (i in 0 until steps.length()) {
                            val requested = steps.optJSONObject(i)?.optString("participant").orEmpty().uppercase()
                            val allowed = if (requested == "ALL") requiredNodes.size > 1
                                else requested in requiredNodes
                            if (!allowed) throw McpCore.ToolError(
                                "User explicitly requested " + requiredNodes.joinToString() +
                                    "; sequence target " + requested + " is not allowed")
                        }
                    }
                    executeReadTool(host, port, remote, tool, args)
                },
                queue = { _, _ -> throw McpCore.ToolError("HARS AI does not queue physical actions; run only named diagnostics through Fedora's constrained test engine") },
            )
        } catch (e: Exception) {
            return Response.error(502, e.message ?: "The model failed")
        }
        if (out.optString("reply").isBlank()) {
            return Response.error(502, "The selected model returned an empty HARS AI answer. Check the AI model status and local model log.")
        }
        return Response.json(out.put("model", target.id).put("where", if (target.local) "local" else "cloud"))
    }

    private fun executeReadTool(host: String, port: Int, remote: String, tool: McpCore.Tool, args: JSONObject): String {
        if (tool.name in setOf("hars_run_diagnostic", "hars_run_diagnostic_sequence")) {
            return try {
                val response = if (tool.name == "hars_run_diagnostic")
                    postHarsLabDiagnostic(host, port, args)
                else postHarsLabDiagnosticSequence(host, port, args)
                val passed = response.optString("status") == "PASS" && response.optBoolean("ok")
                record(remote, tool.name, passed,
                    if (passed) null else response.optString("error", response.optString("status", "Diagnostic did not pass")),
                    args, response.toString())
                response.toString()
            } catch (e: Exception) {
                record(remote, tool.name, false, e.message, args, null)
                throw McpCore.ToolError(e.message ?: "HARS-LAB diagnostic request failed")
            }
        }
        val path = when (tool.name) {
            "hars_list_nodes" -> HarsLabCore.NODES_PATH
            "hars_get_node_status" -> HarsLabCore.nodeStatusPath(args.getString("node"))
            "hars_get_node_reading" -> HarsLabCore.nodeReadingPath(args.getString("node"), args.getString("reading"))
            else -> throw McpCore.ToolError("Unknown HARS AI read tool")
        }
        val requestedNode = args.optString("node").takeIf { it.isNotBlank() }
        return try {
            val response = readHarsLab(host, port, path)
            val json = JSONObject(response)
            val returnedNode = if (json.has("node") && json.opt("node") is JSONObject)
                json.optJSONObject("node")?.optString("name") else json.optString("node").takeIf { it.isNotBlank() }
            if (requestedNode != null && !returnedNode.equals(requestedNode, true)) {
                record(remote, tool.name, false, "NODE identity mismatch", args, response)
                throw McpCore.ToolError("HARS-LAB identity mismatch: requested $requestedNode but received ${returnedNode ?: "no NODE identity"}")
            }
            record(remote, tool.name, true, null, args, response)
            response
        } catch (e: Exception) {
            if (e is McpCore.ToolError && e.message?.contains("identity mismatch") == true) throw e
            record(remote, tool.name, false, e.message, args, null)
            throw McpCore.ToolError(e.message ?: "HARS-LAB request failed")
        }
    }

    private fun postHarsLabDiagnostic(host: String, port: Int, args: JSONObject): JSONObject {
        val participant = args.optString("participant").uppercase()
        val test = args.optString("test").uppercase()
        val transport = args.optString("transport", "BOTH").uppercase()
        if (participant !in setOf("SORTOWNIK", "ZASYP", "FEDORA", "ALL")) {
            throw McpCore.ToolError("Choose SORTOWNIK, ZASYP, FEDORA or ALL")
        }
        if (transport !in setOf("CAN", "WIFI", "BOTH")) {
            throw McpCore.ToolError("Choose CAN, WIFI or BOTH transport")
        }
        val timeout = args.optDouble("timeout", 4.0).coerceIn(0.2, 8.0)
        val endpoint = HarsLabCore.diagnosticEndpoint(host, port)
        val payload = JSONObject().put("participant", participant).put("test", test)
            .put("transport", transport).put("timeout", timeout)
            .toString().toByteArray(Charsets.UTF_8)
        val connection = (URL(endpoint).openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            connectTimeout = 2500
            readTimeout = 45_000
            instanceFollowRedirects = false
            doOutput = true
            setRequestProperty("Content-Type", "application/json; charset=utf-8")
            setRequestProperty("Accept", "application/json")
            setFixedLengthStreamingMode(payload.size)
        }
        try {
            connection.outputStream.use { it.write(payload) }
            val status = connection.responseCode
            val stream = if (status in 200..299) connection.inputStream else connection.errorStream
            val bytes = stream?.use { it.readBytes() } ?: ByteArray(0)
            if (bytes.size > HarsLabCore.MAX_RESPONSE_BYTES) throw IOException("HARS-LAB diagnostic response is too large")
            if (status !in 200..499) throw IOException("HARS-LAB diagnostic HTTP $status")
            val json = try { JSONObject(bytes.toString(Charsets.UTF_8)) }
                catch (_: Exception) { throw IOException("HARS-LAB returned an invalid diagnostic response (HTTP $status)") }
            if (status >= 400 && !json.has("status") && !json.has("error")) {
                throw IOException("HARS-LAB diagnostic HTTP $status")
            }
            return json
        } finally { connection.disconnect() }
    }

    private fun postHarsLabDiagnosticSequence(host: String, port: Int, args: JSONObject): JSONObject {
        val steps = args.optJSONArray("steps")
            ?: throw McpCore.ToolError("Provide a diagnostic steps array")
        if (steps.length() !in 1..8) throw McpCore.ToolError("A diagnostic sequence must contain 1–8 steps")
        val allowedParticipants = setOf("SORTOWNIK", "ZASYP", "FEDORA", "ALL")
        val allowedTests = setOf("STATUS", "TELEMETRY", "EVENT", "ACK", "PING", "PONG", "TOF",
            "HALL", "KRAŃCÓWKA", "SIŁOWNIK", "CAN", "WIFI")
        val allowedTransports = setOf("CAN", "WIFI", "BOTH")
        val normalized = JSONArray()
        for (i in 0 until steps.length()) {
            val step = steps.optJSONObject(i) ?: throw McpCore.ToolError("Sequence step ${i + 1} must be an object")
            val participant = step.optString("participant").uppercase()
            val test = step.optString("test").uppercase()
            val transport = step.optString("transport", "BOTH").uppercase()
            if (participant !in allowedParticipants) throw McpCore.ToolError("Invalid participant in step ${i + 1}")
            if (test !in allowedTests) throw McpCore.ToolError("Invalid diagnostic test in step ${i + 1}")
            if (transport !in allowedTransports) throw McpCore.ToolError("Invalid transport in step ${i + 1}")
            normalized.put(JSONObject().put("participant", participant).put("test", test).put("transport", transport))
        }
        val timeout = args.optDouble("timeout", 4.0).coerceIn(0.2, 8.0)
        val endpoint = HarsLabCore.diagnosticSequenceEndpoint(host, port)
        val payload = JSONObject().put("steps", normalized).put("timeout", timeout)
            .toString().toByteArray(Charsets.UTF_8)
        val connection = (URL(endpoint).openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            connectTimeout = 2500
            readTimeout = 90_000
            instanceFollowRedirects = false
            doOutput = true
            setRequestProperty("Content-Type", "application/json; charset=utf-8")
            setRequestProperty("Accept", "application/json")
            setFixedLengthStreamingMode(payload.size)
        }
        try {
            connection.outputStream.use { it.write(payload) }
            val status = connection.responseCode
            val stream = if (status in 200..299) connection.inputStream else connection.errorStream
            val bytes = stream?.use { it.readBytes() } ?: ByteArray(0)
            if (bytes.size > HarsLabCore.MAX_RESPONSE_BYTES) throw IOException("HARS-LAB diagnostic sequence response is too large")
            if (status !in 200..499) throw IOException("HARS-LAB diagnostic sequence HTTP $status")
            val json = try { JSONObject(bytes.toString(Charsets.UTF_8)) }
                catch (_: Exception) { throw IOException("HARS-LAB returned an invalid sequence response (HTTP $status)") }
            if (status >= 400 && !json.has("status") && !json.has("error")) {
                throw IOException("HARS-LAB diagnostic sequence HTTP $status")
            }
            return json
        } finally { connection.disconnect() }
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

    @Synchronized private fun record(
        client: String, tool: String, ok: Boolean, error: String?,
        args: JSONObject? = null, response: String? = null,
    ) {
        val requestNode = args?.optString("node")?.takeIf { it.isNotBlank() }
        val requestReading = args?.optString("reading")?.takeIf { it.isNotBlank() }
        val parsed = response?.let { runCatching { JSONObject(it) }.getOrNull() }
        val returnedNode = parsed?.optJSONObject("node")?.optString("name")
            ?.takeIf { it.isNotBlank() } ?: parsed?.optString("node")?.takeIf { it.isNotBlank() }
        val returnedHwid = (parsed?.optJSONObject("node")?.optString("hardware_id")
            ?: parsed?.optString("hardware_id"))?.takeIf { it.isNotBlank() }
        val line = JSONObject().put("time", System.currentTimeMillis()).put("client", client)
            .put("via", "hars-ai").put("tool", tool).put("ok", ok)
            .apply {
                args?.let { put("arguments", JSONObject(it.toString())) }
                requestNode?.let { put("requested_node", it) }
                requestReading?.let { put("requested_reading", it) }
                returnedNode?.let { put("returned_node", it) }
                returnedHwid?.let { put("returned_hardware_id", it) }
                parsed?.takeIf { it.has("reading") }?.let { put("returned_reading", it.optString("reading")) }
                parsed?.takeIf { it.has("value") }?.let { put("returned_value", it.opt("value")) }
                error?.let { put("error", it.take(300)) }
            }.toString()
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

    private fun nodeSchema() = JSONObject().put("type", "object")
        .put("properties", JSONObject().put("node", JSONObject().put("type", "string")
            .put("enum", JSONArray().put("SORTOWNIK").put("ZASYP"))
            .put("description", "Exact NODE name: SORTOWNIK or ZASYP")))
        .put("required", JSONArray().put("node")).put("additionalProperties", false)

    private fun nodeReadingSchema() = JSONObject().put("type", "object")
        .put("properties", JSONObject()
            .put("node", JSONObject().put("type", "string").put("enum", JSONArray().put("SORTOWNIK").put("ZASYP"))
                .put("description", "Exact NODE name: SORTOWNIK or ZASYP"))
            .put("reading", JSONObject().put("type", "string").put("enum", JSONArray().apply {
                listOf("status", "can_status", "can_rx_frames", "can_tx_frames", "can_last_counter", "can_last_seen", "can_age_seconds",
                    "wifi_status", "wifi_rx", "wifi_tx", "wifi_bytes", "wifi_tx_bytes", "wifi_source_ip", "wifi_last_seen", "wifi_age_seconds",
                    "protocol_last_type", "protocol_message_id", "tof_initialized", "tof_measurement_valid", "tof_distance_mm",
                    "tof_sample_count", "tof_error_count", "tof_timeout_count", "tof_last_sample_age_ms")
                    .forEach { put(it) }
            }).put("description", "One individual observed value; do not request multiple readings at once")))
        .put("required", JSONArray().put("node").put("reading")).put("additionalProperties", false)

    private fun diagnosticSequenceSchema() = JSONObject().put("type", "object")
        .put("properties", JSONObject()
            .put("steps", JSONObject().put("type", "array").put("minItems", 1).put("maxItems", 8)
                .put("items", JSONObject().put("type", "object")
                    .put("properties", JSONObject()
                        .put("participant", JSONObject().put("type", "string")
                            .put("enum", JSONArray().put("SORTOWNIK").put("ZASYP").put("FEDORA").put("ALL")))
                        .put("test", JSONObject().put("type", "string").put("enum", JSONArray().apply {
                            listOf("STATUS", "TELEMETRY", "EVENT", "ACK", "PING", "PONG", "TOF", "HALL", "KRAŃCÓWKA", "SIŁOWNIK", "CAN", "WIFI")
                                .forEach { put(it) }
                        }))
                        .put("transport", JSONObject().put("type", "string")
                            .put("enum", JSONArray().put("CAN").put("WIFI").put("BOTH")))
                    .put("required", JSONArray().put("participant").put("test"))
                    .put("additionalProperties", false)))
            .put("timeout", JSONObject().put("type", "number").put("minimum", 0.2).put("maximum", 8)))
        .put("required", JSONArray().put("steps"))
        .put("additionalProperties", false)

    private fun diagnosticSchema() = JSONObject().put("type", "object")
        .put("properties", JSONObject()
            .put("participant", JSONObject().put("type", "string")
                .put("enum", JSONArray().put("SORTOWNIK").put("ZASYP").put("FEDORA").put("ALL"))
                .put("description", "Exact participant to test"))
            .put("test", JSONObject().put("type", "string").put("enum", JSONArray().apply {
                listOf("STATUS", "TELEMETRY", "EVENT", "ACK", "PING", "PONG", "TOF", "HALL", "KRAŃCÓWKA", "SIŁOWNIK", "CAN", "WIFI")
                    .forEach { put(it) }
            }).put("description", "Exact diagnostic test requested by the user"))
            .put("transport", JSONObject().put("type", "string")
                .put("enum", JSONArray().put("CAN").put("WIFI").put("BOTH"))
                .put("description", "Transport to test; default BOTH"))
            .put("timeout", JSONObject().put("type", "number")
                .put("minimum", 0.2).put("maximum", 8).put("description", "Maximum wait in seconds; default 4")))
        .put("required", JSONArray().put("participant").put("test"))
        .put("additionalProperties", false)

    companion object {
        private const val AGENT_PROMPT =
            "You are HARS AI, an observer and engineering assistant for the HARS system. " +
            "There is no preloaded HARS snapshot. Never ask the app to load a full status JSON. " +
            "For any question about current NODE state or telemetry, call the narrowest read-only tool needed. " +
            "First identify the NODE, then request its status or exactly one individual reading; make additional calls only when necessary. " +
            "Do not invent values and state clearly when a requested sensor value is not exposed by the monitor. " +
            "Read tools fetch current data on demand using GET. The hars_run_diagnostic tool sends only a constrained test request to Fedora; Fedora owns test execution and safety policy. " +
            "When the user asks for one test, call hars_run_diagnostic with the exact participant and requested test. For a full HARS diagnostic tree/choinka or several ordered tests, call hars_run_diagnostic_sequence with a short explicit step list. Use participant ALL only when the user asks to test all participants. Do not claim completion without returned results. " +
            "Relay PASS, FAIL, TIMEOUT, PARTIAL, BLOCKED or UNEXPECTED_ACK honestly. HALL, limit-switch and actuator tests may be unavailable; never claim physical movement or sensor verification unless the returned result proves it. " +
            "Never construct raw CAN/Wi-Fi frames or send HARS LINK commands directly from Android. " +
            "Tool names are technical identifiers: every underscore character (_) is a word separator equivalent to a space. Read and interpret each underscore-separated segment as an ordinary word; select only a tool present in the supplied catalogue and never invent a tool name. " +
            "Distinguish MOCK simulated data from LIVE host-observed traffic and distinguish observed packets from physical actuation."
    }
}
