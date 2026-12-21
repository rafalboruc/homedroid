package dev.homedroid

import android.content.Context
import android.net.Network
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.net.DatagramSocket
import java.net.DatagramPacket
import java.net.InetAddress
import java.util.UUID
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec
import java.security.MessageDigest

/**
 * HARS-only assistant surface. Fedora owns the HARS tool catalog, schemas, validation and execution;
 * Android fetches that catalog and acts only as the local-model tool client.
 *
 * The model receives only the current tool definitions published by Fedora. Android forwards each
 * signed invocation; Fedora validates and executes it. Android never constructs raw HARS LINK frames,
 * directly transmits CAN/Wi-Fi or owns a duplicate HARS tool implementation.
 */
class HarsAi(private val ctx: Context, private val ai: Ai, private val mcp: Mcp) {
    init { mcp.attachHarsAi(this) }

    private val prefs = ctx.getSharedPreferences("hars_ai", Context.MODE_PRIVATE)
    private val secrets = SecretStore(prefs)
    private val auditFile = File(Paths(ctx).logs, "hars-ai-audit.jsonl")
    private val memoryAudit = LogRing(500)
    @Volatile private var heartbeatThread: Thread? = null
    @Volatile private var taskThread: Thread? = null
    @Volatile private var lastHeartbeatLogAt = 0L
    @Volatile private var nsdManager: NsdManager? = null
    @Volatile private var discoveryListener: NsdManager.DiscoveryListener? = null
    @Volatile private var resolvedDiscoveryHost: String? = null
    @Volatile private var discoveryEnabled = false
    @Volatile private var udpDiscovery: HarsUdpDiscovery? = null

    @Synchronized fun start() {
        startDiscovery()
        startUdpDiscovery()
        if (heartbeatThread?.isAlive != true) {
            heartbeatThread = Thread({
                while (!Thread.currentThread().isInterrupted) {
                    try { sendAndroidUdpHeartbeatIfConfigured() }
                    catch (e: Exception) {
                        val now = System.currentTimeMillis()
                        if (now - lastHeartbeatLogAt >= 60_000L) {
                            lastHeartbeatLogAt = now
                            Jobs.line("HARS Android UDP heartbeat: ${e.message ?: e.javaClass.simpleName}")
                        }
                    }
                    try { sendAndroidHeartbeatIfConfigured() }
                    catch (e: Exception) {
                        val now = System.currentTimeMillis()
                        if (now - lastHeartbeatLogAt >= 60_000L) {
                            lastHeartbeatLogAt = now
                            Jobs.line("HARS Android HTTP task gateway: ${e.message ?: e.javaClass.simpleName}")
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
        stopDiscovery()
        udpDiscovery?.stop()
        udpDiscovery = null
        heartbeatThread?.interrupt()
        heartbeatThread = null
        taskThread?.interrupt()
        taskThread = null
    }

    /** Discover the session-scoped Fedora HARS service without a fixed LAN address. */
    @Synchronized private fun startDiscovery() {
        discoveryEnabled = true
        if (discoveryListener != null) return
        val manager = (ctx.getSystemService(Context.NSD_SERVICE) as? NsdManager) ?: return
        nsdManager = manager
        val listener = object : NsdManager.DiscoveryListener {
            override fun onDiscoveryStarted(serviceType: String) {
                prefs.edit().putString("discovery_state", "SEARCHING").apply()
                Jobs.line("HARS discovery: searching for ${HarsLabCore.DISCOVERY_SERVICE_TYPE}")
            }
            override fun onServiceFound(service: NsdServiceInfo) {
                val type = service.serviceType.orEmpty().trimEnd('.')
                if (type != HarsLabCore.DISCOVERY_SERVICE_TYPE.trimEnd('.') ||
                    !service.serviceName.orEmpty().equals(HarsLabCore.DISCOVERY_SERVICE_NAME, ignoreCase = true)) return
                try {
                    manager.resolveService(service, object : NsdManager.ResolveListener {
                        override fun onResolveFailed(info: NsdServiceInfo, errorCode: Int) {
                            Jobs.line("HARS discovery: service resolution failed ($errorCode)")
                        }
                        override fun onServiceResolved(info: NsdServiceInfo) {
                            val resolved = info.host ?: return
                            val address = resolved.hostAddress?.substringBefore('%') ?: return
                            if (!(resolved.isSiteLocalAddress || resolved.isLinkLocalAddress) ||
                                info.port != HarsLabCore.DEFAULT_PORT) return
                            val token = secrets.get("android_ai_token").orEmpty()
                            if (token.isBlank()) {
                                prefs.edit().putString("discovery_state", "TOKEN_REQUIRED").apply()
                                return
                            }
                            Thread({
                                try {
                                    // A DNS-SD announcement is only a locator. The signed heartbeat
                                    // must be accepted by Fedora before the endpoint is persisted.
                                    sendAndroidUdpHeartbeat(address, HarsLabCore.ANDROID_AI_UDP_PORT)
                                    prefs.edit().putString("host", address).putInt("port", info.port)
                                        .putString("discovery_state", "CONNECTED").apply()
                                    // Keep the HTTP gateway for the existing Fedora task/tool API;
                                    // HARS UDP is the independent participant-presence transport.
                                    resolvedDiscoveryHost = address
                                    Jobs.line("HARS discovery: authenticated Fedora at $address:${info.port}")
                                } catch (e: Exception) {
                                    prefs.edit().putString("discovery_state", "AUTHENTICATION_FAILED").apply()
                                    Jobs.line("HARS discovery: candidate rejected (${e.message ?: e.javaClass.simpleName})")
                                }
                            }, "hars-discovery-auth").apply { isDaemon = true; start() }
                        }
                    })
                } catch (e: Exception) {
                    Jobs.line("HARS discovery: resolve request failed (${e.message ?: e.javaClass.simpleName})")
                }
            }
            override fun onServiceLost(service: NsdServiceInfo) {
                val previous = resolvedDiscoveryHost
                if (previous != null && prefs.getString("host", "").orEmpty() == previous) {
                    prefs.edit().remove("host").putString("discovery_state", "SEARCHING").apply()
                    resolvedDiscoveryHost = null
                }
            }
            override fun onDiscoveryStopped(serviceType: String) {
                prefs.edit().putString("discovery_state", "STOPPED").apply()
            }
            override fun onStartDiscoveryFailed(serviceType: String, errorCode: Int) {
                prefs.edit().putString("discovery_state", "UNAVAILABLE").apply()
                runCatching { manager.stopServiceDiscovery(this) }
                synchronized(this@HarsAi) { if (discoveryListener === this) discoveryListener = null }
                Jobs.line("HARS discovery: start failed ($errorCode)")
                Thread({
                    try { Thread.sleep(5_000L) } catch (_: InterruptedException) { return@Thread }
                    if (discoveryEnabled) startDiscovery()
                }, "hars-discovery-retry").apply { isDaemon = true; start() }
            }
            override fun onStopDiscoveryFailed(serviceType: String, errorCode: Int) {
                Jobs.line("HARS discovery: stop failed ($errorCode)")
            }
        }
        discoveryListener = listener
        try {
            manager.discoverServices(HarsLabCore.DISCOVERY_SERVICE_TYPE, NsdManager.PROTOCOL_DNS_SD, listener)
        } catch (e: Exception) {
            discoveryListener = null
            prefs.edit().putString("discovery_state", "UNAVAILABLE").apply()
            Jobs.line("HARS discovery: ${e.message ?: e.javaClass.simpleName}")
        }
    }

    @Synchronized private fun stopDiscovery() {
        discoveryEnabled = false
        val listener = discoveryListener ?: run { nsdManager = null; resolvedDiscoveryHost = null; return }
        discoveryListener = null
        runCatching { nsdManager?.stopServiceDiscovery(listener) }
        nsdManager = null
        resolvedDiscoveryHost = null
    }

    /** HDS1 supplements DNS-SD when multicast is filtered by a Wi-Fi repeater. */
    @Synchronized private fun startUdpDiscovery() {
        if (udpDiscovery != null) return
        udpDiscovery = HarsUdpDiscovery(ctx) { network, host, port ->
            Thread({
                try {
                    val token = secrets.get("android_ai_token").orEmpty()
                    if (token.length !in 32..256) {
                        prefs.edit().putString("discovery_state", "TOKEN_REQUIRED").apply()
                        return@Thread
                    }
                    // HDS1 is only a locator. Persist this route only after both authenticated
                    // HAI1 UDP presence and the existing signed HTTP heartbeat are accepted.
                    sendAndroidUdpHeartbeat(host, HarsLabCore.ANDROID_AI_UDP_PORT, network)
                    sendAndroidHeartbeatIfConfigured(host, port, network)
                    prefs.edit().putString("host", host).putInt("port", port)
                        .putString("discovery_state", "CONNECTED").apply()
                    resolvedDiscoveryHost = host
                    Jobs.line("HARS HDS1: authenticated Fedora route $host:$port via Wi-Fi")
                } catch (e: Exception) {
                    Jobs.line("HARS HDS1: candidate $host rejected (${e.message ?: e.javaClass.simpleName})")
                }
            }, "hars-hds1-auth").apply { isDaemon = true; start() }
        }.also { it.start() }
    }

    private fun androidDeviceId(): String = synchronized(this) {
        prefs.getString("android_ai_device_id", null) ?: ("homedroid-" + UUID.randomUUID().toString()).also {
            prefs.edit().putString("android_ai_device_id", it).commit()
        }
    }

    /** Pull the current function definitions from Fedora; Android does not own the HARS tool catalog. */
    private fun fetchFedoraTools(host: String, port: Int, token: String, deviceId: String): List<McpCore.Tool> {
        val timestamp = System.currentTimeMillis() / 1000L
        val nonce = UUID.randomUUID().toString().replace("-", "")
        val arguments = JSONObject()
        val signature = HarsLabCore.androidAiToolSignature(token, "TOOL_CATALOG", timestamp, deviceId, nonce, "CATALOG", arguments)
        val request = JSONObject().put("timestamp", timestamp).put("device_id", deviceId)
            .put("nonce", nonce).put("tool", "CATALOG").put("arguments", arguments).put("signature", signature)
        val envelope = postToolJson(host, port, HarsLabCore.ANDROID_AI_TOOL_CATALOG_PATH, request)
        val response = HarsLabCore.verifyFedoraToolResponse(token, deviceId, nonce, "CATALOG", envelope)
        return HarsLabCore.parseToolCatalog(response)
    }

    /** The tool name and schema came from Fedora; this signed call makes Fedora execute it. */
    private fun callFedoraTool(host: String, port: Int, token: String, deviceId: String,
        tool: McpCore.Tool, args: JSONObject, client: String): String {
        val timestamp = System.currentTimeMillis() / 1000L
        val nonce = UUID.randomUUID().toString().replace("-", "")
        val arguments = JSONObject(args.toString())
        val signature = HarsLabCore.androidAiToolSignature(token, "TOOL_CALL", timestamp, deviceId, nonce, tool.name, arguments)
        val request = JSONObject().put("timestamp", timestamp).put("device_id", deviceId)
            .put("nonce", nonce).put("tool", tool.name).put("arguments", arguments).put("signature", signature)
        return try {
            val envelope = postToolJson(host, port, HarsLabCore.ANDROID_AI_TOOL_CALL_PATH, request)
            val response = HarsLabCore.verifyFedoraToolResponse(token, deviceId, nonce, tool.name, envelope)
            if (!response.optBoolean("ok")) throw McpCore.ToolError(response.optString("error", "Fedora tool call failed"))
            val result = response.optJSONObject("result") ?: throw McpCore.ToolError("Fedora tool response has no result")
            record(client, tool.name, true, null, arguments, result.toString())
            result.toString()
        } catch (e: Exception) {
            record(client, tool.name, false, e.message, arguments, null)
            if (e is McpCore.ToolError) throw e
            throw McpCore.ToolError(e.message ?: "Fedora tool request failed")
        }
    }

    private fun postToolJson(host: String, port: Int, path: String, body: JSONObject): JSONObject {
        var lastError: Exception? = null
        for ((candidateHost, candidatePort) in routeCandidates(host, port)) {
            try {
                val endpoint = HarsLabCore.toolEndpoint(candidateHost, candidatePort, path)
                val bytes = body.toString().toByteArray(Charsets.UTF_8)
                val connection = (URL(endpoint).openConnection() as HttpURLConnection).apply {
                    requestMethod = "POST"; connectTimeout = 2500; readTimeout = 360_000
                    instanceFollowRedirects = false; doOutput = true
                    setRequestProperty("Content-Type", "application/json; charset=utf-8")
                    setRequestProperty("Accept", "application/json"); setFixedLengthStreamingMode(bytes.size)
                }
                try {
                    connection.outputStream.use { it.write(bytes) }
                    val status = connection.responseCode
                    val stream = if (status in 200..299) connection.inputStream else connection.errorStream
                    val response = stream?.use { it.readBytes() } ?: ByteArray(0)
                    if (response.size > HarsLabCore.MAX_RESPONSE_BYTES) throw IOException("Fedora AI tool response is too large")
                    val json = try { JSONObject(response.toString(Charsets.UTF_8)) }
                        catch (_: Exception) { throw IOException("Fedora returned invalid AI tool JSON (HTTP $status)") }
                    if (status !in 200..299) throw McpCore.ToolError(json.optString("error").ifBlank { "Fedora AI tool HTTP $status" })
                    return json
                } finally { connection.disconnect() }
            } catch (e: Exception) {
                if (e is McpCore.ToolError) throw e
                lastError = e
            }
        }
        throw IOException("All configured HARS-LAB paths failed: ${lastError?.message ?: "no path configured"}", lastError)
    }
    /**
     * Authenticated Android participant heartbeat over the shared HARS UDP transport.
     * This is not a NODE frame: the HAI1 application frame has its own device identity,
     * HMAC and replay nonce, and never claims a CAN address.
     */
    private fun sendAndroidUdpHeartbeatIfConfigured(hostOverride: String? = null) {
        val primary = hostOverride ?: prefs.getString("host", "").orEmpty()
        val candidates = if (hostOverride != null) listOf(primary) else
            routeCandidates(primary, prefs.getInt("port", HarsLabCore.DEFAULT_PORT)).map { it.first }.distinct()
        if (candidates.isEmpty()) return
        var lastError: Exception? = null
        for (host in candidates) {
            try {
                sendAndroidUdpHeartbeat(host, HarsLabCore.ANDROID_AI_UDP_PORT)
                return
            } catch (e: Exception) { lastError = e }
        }
        throw IOException("All configured HARS-LAB UDP heartbeat paths failed: ${lastError?.message ?: "no path configured"}", lastError)
    }

    private fun sendAndroidUdpHeartbeat(host: String, udpPort: Int, network: Network? = null) {
        val token = secrets.get("android_ai_token").orEmpty()
        if (token.length !in 32..256) throw IOException("HARS Android pairing token is not configured")
        val deviceId = androidDeviceId()
        val (model, state) = ai.harsHeartbeatSnapshot()
        val appVersion = runCatching {
            @Suppress("DEPRECATION")
            ctx.packageManager.getPackageInfo(ctx.packageName, 0).versionName.orEmpty()
        }.getOrDefault("")
        val timestamp = System.currentTimeMillis() / 1000L
        val nonce = UUID.randomUUID().toString().replace("-", "") + UUID.randomUUID().toString().take(8)
        val canonical = """{"app_version":${JSONObject.quote(appVersion.take(40))},"device_id":${JSONObject.quote(deviceId)},"local_ai_state":${JSONObject.quote(state)},"model":${JSONObject.quote(model.take(100))},"nonce":${JSONObject.quote(nonce)},"timestamp":$timestamp,"type":"HEARTBEAT","version":1}"""
        val signature = hmacSha256(token, canonical)
        val packet = JSONObject().put("version", 1).put("type", "HEARTBEAT")
            .put("device_id", deviceId).put("timestamp", timestamp).put("nonce", nonce)
            .put("model", model.take(100)).put("local_ai_state", state)
            .put("app_version", appVersion.take(40)).put("signature", signature)
        val wire = "HAI1".toByteArray(Charsets.US_ASCII) + packet.toString().toByteArray(Charsets.UTF_8)
        if (wire.size > 1200) throw IOException("HARS Android UDP heartbeat exceeds datagram limit")
        DatagramSocket().use { socket ->
            network?.bindSocket(socket)
            socket.soTimeout = 2500
            val endpoint = InetAddress.getByName(host)
            socket.send(DatagramPacket(wire, wire.size, endpoint, udpPort))
            val response = ByteArray(1200)
            val received = DatagramPacket(response, response.size)
            socket.receive(received)
            val ack = JSONObject(String(received.data, received.offset, received.length, Charsets.UTF_8).removePrefix("HAI1"))
            val ackTimestamp = ack.optLong("timestamp", -1L)
            val ackCanonical = """{"device_id":${JSONObject.quote(deviceId)},"nonce":${JSONObject.quote(nonce)},"status":"ONLINE","timestamp":$ackTimestamp,"type":"HEARTBEAT_ACK","version":1}"""
            val expected = hmacSha256(token, ackCanonical)
            val supplied = ack.optString("signature")
            if (ack.optInt("version") != 1 || ack.optString("type") != "HEARTBEAT_ACK" ||
                ack.optString("device_id") != deviceId || ack.optString("nonce") != nonce ||
                ack.optString("status") != "ONLINE" || ackTimestamp < 0 ||
                kotlin.math.abs(System.currentTimeMillis() / 1000L - ackTimestamp) > 60L ||
                !MessageDigest.isEqual(expected.toByteArray(Charsets.US_ASCII), supplied.toByteArray(Charsets.US_ASCII))) {
                throw IOException("HARS UDP heartbeat acknowledgement failed authentication")
            }
        }
    }

    private fun hmacSha256(token: String, canonical: String): String {
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(token.toByteArray(Charsets.UTF_8), "HmacSHA256"))
        return mac.doFinal(canonical.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }
    }

    private fun sendAndroidHeartbeatIfConfigured(hostOverride: String? = null, portOverride: Int? = null, network: Network? = null) {
        val host = hostOverride ?: prefs.getString("host", "").orEmpty()
        val token = secrets.get("android_ai_token").orEmpty()
        if (host.isBlank() || token.isBlank()) return
        val port = portOverride ?: prefs.getInt("port", HarsLabCore.DEFAULT_PORT)
        val candidates = if (network != null || hostOverride != null) listOf(host to port) else routeCandidates(host, port)
        val deviceId = androidDeviceId()
        val (model, state) = ai.harsHeartbeatSnapshot()
        val appVersion = runCatching {
            @Suppress("DEPRECATION")
            ctx.packageManager.getPackageInfo(ctx.packageName, 0).versionName.orEmpty()
        }.getOrDefault("")
        var lastError: Exception? = null
        for ((candidateHost, candidatePort) in candidates) {
            var connection: HttpURLConnection? = null
            try {
                val endpoint = HarsLabCore.heartbeatEndpoint(candidateHost, candidatePort)
                val timestamp = System.currentTimeMillis() / 1000L
                val signature = HarsLabCore.androidAiSignature(token, timestamp, deviceId, model, state, appVersion)
                val payload = JSONObject().put("timestamp", timestamp).put("device_id", deviceId)
                    .put("model", model).put("local_ai_state", state).put("app_version", appVersion)
                    .put("signature", signature).toString().toByteArray(Charsets.UTF_8)
                connection = ((network?.openConnection(URL(endpoint)) ?: URL(endpoint).openConnection()) as HttpURLConnection).apply {
                    requestMethod = "POST"; connectTimeout = 2500; readTimeout = 3500
                    instanceFollowRedirects = false; doOutput = true
                    setRequestProperty("Content-Type", "application/json; charset=utf-8")
                    setRequestProperty("Accept", "application/json"); setFixedLengthStreamingMode(payload.size)
                }
                connection.outputStream.use { it.write(payload) }
                val status = connection.responseCode
                val stream = if (status in 200..299) connection.inputStream else connection.errorStream
                val response = stream?.use { it.readBytes() } ?: ByteArray(0)
                if (response.size > 16 * 1024) throw IOException("MONITOR heartbeat response is too large")
                if (status !in 200..299) throw IOException("MONITOR heartbeat HTTP $status")
                val acknowledgement = try { JSONObject(response.toString(Charsets.UTF_8)) }
                    catch (_: Exception) { throw IOException("MONITOR returned invalid heartbeat acknowledgement") }
                if (!acknowledgement.optBoolean("ok") || acknowledgement.optString("participant") != "ANDROID_AI")
                    throw IOException("Discovered endpoint did not authenticate this Android AI heartbeat")
                return
            } catch (e: Exception) {
                lastError = e
            } finally { connection?.disconnect() }
        }
        throw IOException("All configured HARS-LAB heartbeat paths failed: ${lastError?.message ?: "no path configured"}", lastError)
    }

    /**
     * Claims one text-only MONITOR task and answers with the already-running local model.
     * It never falls back to a cloud provider; only the authenticated Fedora allowlist is exposed.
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
            val allowDiagnosticTools = mcp.agentWriteAllowed()
            val diagnosticRequested = HarsLabCore.fedoraDiagnosticsRequested(prompt)
            val tools = HarsLabCore.taskTools(
                fetchFedoraTools(host, prefs.getInt("port", HarsLabCore.DEFAULT_PORT), token, deviceId),
                allowDiagnosticTools,
            )
            val successfulNodeReads = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()
            val observationGuard = HarsLabCore.NodeObservationGuard()
            val diagnosticPolicy = if (allowDiagnosticTools) {
                "hars.fedora.diagnostics.run is a read-only Fedora host check suite and requires an explicit FEDORA diagnostic request. No active NODE test or actuator tools are available."
            } else {
                "MCP Allow changes is off. Active NODE diagnostics requiring CAN/Wi-Fi traffic are unavailable; read-only Fedora host diagnostics remain available, including hars.fedora.diagnostics.run when explicitly requested."
            }
            val messages = JSONArray()
                .put(JSONObject().put("role", "system").put("content", AGENT_PROMPT +
                    " You are answering a queued HARS task. The tool catalog and execution are owned by Fedora; use hars.fedora.nodes.status.get or exactly one hars.fedora.nodes.reading.get for NODE monitor observations and the narrowest hars.fedora.* tool for Fedora host diagnostics. " +
                    diagnosticPolicy + " " +
                    "When the task names SORTOWNIK or ZASYP, use that exact NODE name; never substitute another NODE. " +
                    "Make at most one observation tool call total per NODE in this task. Never retry a NODE with the same or another observation tool after a result or error; report unavailable instead. " +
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
                    HarsLabCore.requireExplicitDiagnosticRequest(tool.name, prompt)
                    val requested = args.optString("node").ifBlank { args.optString("participant") }.uppercase()
                    if (requiredNodes.isNotEmpty() && tool.name !in setOf("hars.fedora.nodes.list", "hars.fedora.diagnostics.run") &&
                        requested != "ALL" && requested !in requiredNodes) {
                        throw McpCore.ToolError("Task names ${requiredNodes.joinToString()} but requested NODE was $requested")
                    }
                    if (!observationGuard.claim(tool.name, requested)) {
                        throw McpCore.ToolError("Only one observation call is allowed for NODE $requested in this task; report the first result or error without retrying")
                    }
                    // The setting can change after the catalogue is fetched; enforce it again at execution time.
                    HarsLabCore.requireTaskToolPermission(tool, mcp.agentWriteAllowed())
                    val result = callFedoraTool(host, prefs.getInt("port", HarsLabCore.DEFAULT_PORT), token, deviceId, tool, args, "ANDROID_AI_TASK")
                    if (tool.name in setOf("hars.fedora.nodes.status.get", "hars.fedora.nodes.reading.get")) successfulNodeReads.add(requested)
                    result
                },
                queue = { _, _ -> throw McpCore.ToolError("HARS AI does not queue physical NODE actions; this catalogue exposes read-only Fedora and NODE monitor observations only") },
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
        submitAndroidAiTaskResult(host, token, deviceId, taskId, status, answer)
        record("HARS-LAB", "android_ai_task_$status", status == "DONE", if (status == "ERROR") answer else null)
    }

    private class TaskHttpException(val statusCode: Int, message: String) : IOException(message)

    /**
     * Deliver a completed task reliably. Each retry gets a fresh timestamp, nonce and HMAC.
     * Fedora accepts an identical result idempotently if the previous response was lost.
     */
    private fun submitAndroidAiTaskResult(
        host: String, token: String, deviceId: String, taskId: String, status: String, answer: String,
    ): JSONObject {
        var lastError: Exception? = null
        for (attempt in 1..3) {
            val timestamp = System.currentTimeMillis() / 1000L
            val nonce = UUID.randomUUID().toString().replace("-", "")
            val signature = HarsLabCore.androidAiTaskSignature(
                token, "TASK_RESULT", timestamp, deviceId, nonce, taskId, status, answer,
            )
            val body = JSONObject().put("timestamp", timestamp).put("device_id", deviceId)
                .put("nonce", nonce).put("task_id", taskId).put("status", status)
                .put("response", answer).put("signature", signature)
            try {
                val result = postTaskJson(host, HarsLabCore.ANDROID_AI_TASK_RESULT_PATH, body)
                if (!result.optBoolean("ok")) throw IOException("MONITOR did not acknowledge the task result")
                Jobs.line("HARS Android task $taskId result $status accepted by MONITOR (attempt $attempt/3)")
                return result
            } catch (e: TaskHttpException) {
                lastError = e
                Jobs.line("HARS Android task $taskId result delivery failed: ${e.message} (attempt $attempt/3)")
                if (e.statusCode in 400..499 && e.statusCode !in setOf(408, 429)) throw e
            } catch (e: Exception) {
                lastError = e
                Jobs.line("HARS Android task $taskId result delivery failed: ${e.message ?: e.javaClass.simpleName} (attempt $attempt/3)")
            }
            if (attempt < 3) {
                try { Thread.sleep(1000L * attempt) }
                catch (e: InterruptedException) {
                    Thread.currentThread().interrupt()
                    throw IOException("Interrupted while retrying HARS Android task result delivery", e)
                }
            }
        }
        throw IOException("Could not deliver HARS Android task result after 3 attempts", lastError)
    }

    private fun postTaskJson(host: String, path: String, body: JSONObject): JSONObject {
        var lastError: Exception? = null
        for ((candidateHost, candidatePort) in routeCandidates(host, prefs.getInt("port", HarsLabCore.DEFAULT_PORT))) {
            var connection: HttpURLConnection? = null
            try {
                val endpoint = HarsLabCore.taskEndpoint(candidateHost, candidatePort, path)
                val bytes = body.toString().toByteArray(Charsets.UTF_8)
                connection = (URL(endpoint).openConnection() as HttpURLConnection).apply {
                    requestMethod = "POST"; connectTimeout = 2500; readTimeout = 15_000
                    instanceFollowRedirects = false; doOutput = true
                    setRequestProperty("Content-Type", "application/json; charset=utf-8")
                    setRequestProperty("Accept", "application/json"); setFixedLengthStreamingMode(bytes.size)
                }
                connection.outputStream.use { it.write(bytes) }
                val status = connection.responseCode
                val stream = if (status in 200..299) connection.inputStream else connection.errorStream
                val response = stream?.use { it.readBytes() } ?: ByteArray(0)
                if (response.size > 24 * 1024) throw IOException("HARS-LAB task response is too large")
                if (status !in 200..299) {
                    val bodyText = response.toString(Charsets.UTF_8)
                    val detail = try { JSONObject(bodyText).optString("error") } catch (_: Exception) { bodyText }
                    throw TaskHttpException(status, "MONITOR task API HTTP $status" +
                        if (detail.isBlank()) "" else ": ${detail.take(300)}")
                }
                return JSONObject(response.toString(Charsets.UTF_8))
            } catch (e: Exception) {
                lastError = e
            } finally { connection?.disconnect() }
        }
        throw IOException("All configured HARS-LAB task paths failed: ${lastError?.message ?: "no path configured"}", lastError)
    }

    fun handle(r: Request, seg: List<String>, fromPeer: Boolean = false): Response {
        if (fromPeer) return Response.error(403, "HARS AI is available only on this phone's dashboard")
        val body by lazy { if (r.method == "POST") r.json() else JSONObject() }
        val requestReceivedAt = System.currentTimeMillis()
        return when {
            r.method == "GET" && seg == listOf("settings") -> Response.json(settings())
            r.method == "POST" && seg == listOf("settings") -> saveSettings(body)
            r.method == "GET" && seg == listOf("status") -> observe(HarsLabCore.STATUS_PATH)
            r.method == "GET" && seg == listOf("events") -> observe(HarsLabCore.EVENTS_PATH)
            r.method == "GET" && seg == listOf("protocol", "status") -> observe(HarsLabCore.PROTOCOL_STATUS_PATH)
            r.method == "GET" && seg == listOf("protocol", "events") -> observe(HarsLabCore.PROTOCOL_EVENTS_PATH)
            r.method == "GET" && seg == listOf("audit") ->
                Response.json(JSONObject().put("entries", auditTail((r.query["limit"]?.toIntOrNull() ?: 60).coerceIn(1, 500))))
            r.method == "POST" && seg == listOf("agent") -> agent(body, r.client, requestReceivedAt)
            else -> Response.error(404, "No such HARS AI endpoint")
        }
    }

    private fun configuredRoutes(): List<JSONObject> {
        val saved = runCatching { JSONArray(prefs.getString("routes", "[]").orEmpty()) }.getOrNull()
        val routes = mutableListOf<JSONObject>()
        if (saved != null) for (i in 0 until saved.length()) {
            val item = saved.optJSONObject(i) ?: continue
            if (item.optBoolean("enabled", true) && item.optString("host").isNotBlank()) routes += item
        }
        if (routes.isEmpty()) {
            val legacyHost = prefs.getString("host", "").orEmpty()
            if (legacyHost.isNotBlank()) routes += JSONObject().put("id", "lan").put("label", "Legacy address")
                .put("host", legacyHost).put("port", prefs.getInt("port", HarsLabCore.DEFAULT_PORT))
                .put("priority", 1).put("enabled", true)
        }
        return routes.sortedBy { it.optInt("priority", 99) }
    }

    private fun routeCandidates(preferredHost: String, preferredPort: Int): List<Pair<String, Int>> {
        val result = mutableListOf<Pair<String, Int>>()
        configuredRoutes().forEach { route ->
            val candidate = route.optString("host").trim() to route.optInt("port", HarsLabCore.DEFAULT_PORT)
            if (candidate.first.isNotBlank() && candidate !in result) result += candidate
        }
        if (preferredHost.isNotBlank() && (preferredHost to preferredPort) !in result) result += preferredHost to preferredPort
        return result
    }

    private fun settings() = JSONObject()
        .put("routes", JSONArray().apply { configuredRoutes().forEach { put(JSONObject(it.toString())) } })
        .put("host", prefs.getString("host", "").orEmpty())
        .put("port", prefs.getInt("port", HarsLabCore.DEFAULT_PORT))
        .put("configured", configuredRoutes().isNotEmpty())
        .put("heartbeatConfigured", secrets.get("android_ai_token").orEmpty().isNotBlank())
        .put("automaticDiscovery", true)
        .put("discoveryState", prefs.getString("discovery_state", "SEARCHING"))
        .put("harsToolsEnabled", prefs.getBoolean("hars_tools_enabled", true))
        .put("androidToolsEnabled", prefs.getBoolean("android_tools_enabled", false))
        .put("androidWriteAllowed", mcp.agentWriteAllowed())
        .put("toolCatalogSource", "FEDORA")
        .put("tools", JSONArray())

    /** Shared policy switch for the HomeDroid MCP server and its dashboard agent. */
    fun androidSystemToolsEnabled(): Boolean = prefs.getBoolean("android_tools_enabled", false)

    private fun saveSettings(body: JSONObject): Response {
        // Toggle-only updates must preserve the configured Fedora endpoint.
        val host = if (body.has("host")) body.optString("host").trim()
            else prefs.getString("host", "").orEmpty()
        val port = if (body.has("port")) body.optInt("port", HarsLabCore.DEFAULT_PORT)
            else prefs.getInt("port", HarsLabCore.DEFAULT_PORT)
        val token = body.optString("token").trim()
        val clearToken = body.optBoolean("clearToken")
        for (key in listOf("harsToolsEnabled", "androidToolsEnabled")) {
            if (body.has(key) && body.opt(key) !is Boolean) return Response.error(400, "$key must be true or false")
        }
        if (token.isNotEmpty() && (token.length !in 32..256 || token.any { it.isISOControl() })) {
            return Response.error(400, "HARS-LAB token must contain 32–256 printable characters")
        }
        val suppliedRoutes = body.optJSONArray("routes")
        val normalizedRoutes = JSONArray()
        if (body.has("routes") && suppliedRoutes == null) return Response.error(400, "routes must be an array")
        if (suppliedRoutes != null) {
            if (suppliedRoutes.length() > 20) return Response.error(400, "At most 20 HARS-LAB paths are supported")
            for (i in 0 until suppliedRoutes.length()) {
                val route = suppliedRoutes.optJSONObject(i) ?: return Response.error(400, "Each route must be an object")
                val id = route.optString("id").trim()
                val routeHost = route.optString("host").trim()
                val routePort = route.optInt("port", HarsLabCore.DEFAULT_PORT)
                if (id.isBlank() || id.length > 40 || routeHost.length > 253 || routePort !in 1..65535)
                    return Response.error(400, "Each route needs a valid id, address and port")
                if (routeHost.isNotEmpty()) try { HarsLabCore.endpoint(routeHost, routePort, HarsLabCore.STATUS_PATH) }
                    catch (e: IllegalArgumentException) { return Response.error(400, e.message ?: "Invalid HARS-LAB route") }
                normalizedRoutes.put(JSONObject().put("id", id).put("label", route.optString("label").take(80))
                    .put("host", routeHost).put("port", routePort).put("priority", route.optInt("priority", i + 1))
                    .put("enabled", route.optBoolean("enabled", routeHost.isNotEmpty())))
            }
        } else if (host.isNotEmpty()) {
            try { HarsLabCore.endpoint(host, port, HarsLabCore.STATUS_PATH) }
            catch (e: IllegalArgumentException) { return Response.error(400, e.message ?: "Invalid HARS-LAB address") }
        } else if (port !in 1..65535) return Response.error(400, "HARS-LAB port must be between 1 and 65535")
        val editor = prefs.edit()
        if (suppliedRoutes != null) {
            editor.putString("routes", normalizedRoutes.toString())
            val first = (0 until normalizedRoutes.length()).map { normalizedRoutes.getJSONObject(it) }
                .firstOrNull { it.optBoolean("enabled") && it.optString("host").isNotBlank() }
            editor.putString("host", first?.optString("host").orEmpty())
            editor.putInt("port", first?.optInt("port", HarsLabCore.DEFAULT_PORT) ?: HarsLabCore.DEFAULT_PORT)
        } else {
            if (body.has("host")) editor.putString("host", host)
            if (body.has("port")) editor.putInt("port", port)
        }
        if (body.has("harsToolsEnabled")) editor.putBoolean("hars_tools_enabled", body.getBoolean("harsToolsEnabled"))
        if (body.has("androidToolsEnabled")) editor.putBoolean("android_tools_enabled", body.getBoolean("androidToolsEnabled"))
        check(editor.commit()) { "Could not persist HARS AI settings" }
        when {
            clearToken -> secrets.remove("android_ai_token")
            token.isNotEmpty() -> secrets.put("android_ai_token", token)
        }
        // Re-run discovery after credentials are entered so an already-advertised service
        // is resolved and authenticated without requiring a phone or server restart.
        if (token.isNotEmpty() || clearToken) {
            stopDiscovery()
            startDiscovery()
        }
        return Response.json(settings())
    }

    private fun observe(path: String): Response {
        val host = prefs.getString("host", "").orEmpty()
        if (host.isBlank()) return Response.error(409, "Configure the HARS-LAB host (IP address or DNS name) first")
        return try {
            Response.json(JSONObject(readHarsLab(host, prefs.getInt("port", HarsLabCore.DEFAULT_PORT), path)))
        } catch (e: Exception) {
            Response.error(502, e.message ?: "HARS-LAB is unavailable")
        }
    }

    private fun agent(body: JSONObject, remote: String, requestReceivedAt: Long): Response {
        val sentAt = body.optLong("sentAt", requestReceivedAt)
        val agentStartedAt = System.currentTimeMillis()
        val message = body.optString("message").trim()
        if (message.isEmpty() || message.length > 8000) return Response.error(400, "Write a message (up to 8000 characters)")
        val harsEnabled = prefs.getBoolean("hars_tools_enabled", true)
        val androidEnabled = androidSystemToolsEnabled()
        val models = ai.models()
        val model = body.optString("model").ifEmpty { if (models.length() > 0) models.getJSONObject(0).getString("id") else "" }
        if (model.isEmpty()) return Response.error(409, "Set up a model in AI first: one on this phone or a cloud service")
        val target = try { ai.target(model) }
        catch (e: IllegalArgumentException) { return Response.error(404, e.message ?: "Unknown model") }
        catch (e: IllegalStateException) { return Response.error(503, e.message ?: "The model isn't available") }

        var host = ""
        var port = HarsLabCore.DEFAULT_PORT
        var token = ""
        var deviceId = ""
        val tools = mutableListOf<McpCore.Tool>()
        if (harsEnabled) {
            host = prefs.getString("host", "").orEmpty()
            if (host.isBlank()) return Response.error(409, "Configure the HARS-LAB host (IP address or DNS name) or turn off HARS commands")
            port = prefs.getInt("port", HarsLabCore.DEFAULT_PORT)
            token = secrets.get("android_ai_token").orEmpty()
            if (token.isBlank()) return Response.error(409, "Configure the HARS-LAB Android AI token or turn off HARS commands")
            deviceId = androidDeviceId()
            try {
                sendAndroidHeartbeatIfConfigured()
                tools.addAll(fetchFedoraTools(host, port, token, deviceId))
            } catch (e: Exception) {
                return Response.error(502, e.message ?: "Could not load Fedora AI tool catalog")
            }
        }
        if (androidEnabled) tools.addAll(mcp.agentTools())

        val prompt = buildString {
            append("You are HARS AI, an engineering assistant for the HARS system and its Android host. ")
            append("Use only tools present in the supplied catalogue; never invent tool names or values. ")
            if (harsEnabled) append(
                "HARS-LAB owns HARS tool names, schemas, validation and execution. There is no preloaded HARS snapshot; do not ask for a full status JSON. " +
                "For one NODE use hars.fedora.nodes.status.get or exactly one hars.fedora.nodes.reading.get; for Fedora host diagnostics use the narrowest hars.fedora.* tool (CPU, memory, thermal, storage, network, services, logs, HARS health or NODE registry); use hars.fedora.diagnostics.run only when a full read-only check suite is requested. " +
                "Make at most one observation tool call total per NODE in this request. Never retry a NODE with the same or another observation tool after a result or error; report unavailable instead. " +
                "Per-NODE status and readings are passive Fedora monitor observations, not authenticated NODE-owned execution. No active NODE test or actuator tools are present in this catalogue. Use the narrowest Fedora tool, do not invent values, and state clearly when a requested reading is unavailable. " +
                "For diagnostics use only the explicitly requested diagnostic tool; never construct raw CAN/Wi-Fi frames or send HARS LINK commands directly. " +
                "Report Fedora result states OK, PARTIAL, UNAVAILABLE and REJECTED honestly. Distinguish MOCK simulated data from LIVE host observations and never infer physical actuation from observed packets. "
            )
            if (androidEnabled) append(
                "Android system tools are prefixed android_. Use them for questions about the HomeDroid phone, its services, modules, files or network. " +
                "Android state-changing tools, when offered, are queued for user approval; never claim they ran before approval. "
            )
            append("Tool names are technical identifiers: dots separate namespaces and underscores separate words. Do not invent tool names or claim a tool ran without its returned result.")
            if (!harsEnabled && !androidEnabled) append(" No external tools are enabled; answer conversationally without claiming live system access.")
        }
        val messages = JSONArray().put(JSONObject().put("role", "system").put("content", prompt))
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
        val requiredNodes = if (harsEnabled) setOf("SORTOWNIK", "ZASYP").filter { node ->
            Regex("\\b$node\\b", RegexOption.IGNORE_CASE).containsMatchIn(message)
        }.toSet() else emptySet()
        val diagnosticRequested = harsEnabled && HarsLabCore.fedoraDiagnosticsRequested(message)
        // Questions about live HARS state must use the live Fedora catalogue, not a conversational guess.
        val requiresLiveHarsTool = harsEnabled && tools.any { !it.name.startsWith("android_") } &&
            Regex("(hars|fedora|node|sortownik|zasyp|status|stan|odczyt|pomiar|tof|can|wifi|cpu|procesor|memory|pamięć|pamiec|ram|thermal|temperatur|storage|dysk|network|sieć|siec|service|usług|uslug|log|sprawdź|sprawdz|test|diagnostyk|narzędzi|narzedzi)",
                RegexOption.IGNORE_CASE).containsMatchIn(message)
        val observationGuard = HarsLabCore.NodeObservationGuard()
        val out = try {
            McpCore.agent(
                messages, tools,
                complete = { msgs ->
                    val hasToolResult = (0 until msgs.length()).any { msgs.optJSONObject(it)?.optString("role") == "tool" }
                    val forceHars = (requiredNodes.isNotEmpty() || diagnosticRequested || requiresLiveHarsTool) && !hasToolResult
                    val choice = if (forceHars) "required" else "auto"
                    val offeredTools = if (forceHars) tools.filterNot { it.name.startsWith("android_") } else tools
                    val request = JSONObject().put("messages", msgs).put("stream", false)
                        .put("max_tokens", 1000).put("temperature", 0.2)
                    if (offeredTools.isNotEmpty()) request.put("tools", McpCore.openAiTools(offeredTools)).put("tool_choice", choice)
                    ai.complete(target, request)
                },
                execute = { tool, args ->
                    if (tool.name.startsWith("android_")) {
                        if (!androidSystemToolsEnabled()) {
                            throw McpCore.ToolError("Android system commands are disabled in HARS AI settings")
                        }
                        mcp.runHarsAgentTool(tool, args, remote)
                    } else {
                        HarsLabCore.requireExplicitDiagnosticRequest(tool.name, message)
                        val requested = args.optString("node").ifBlank { args.optString("participant") }.uppercase()
                        if (requiredNodes.isNotEmpty() &&
                            tool.name !in setOf("hars.fedora.nodes.list", "hars.fedora.diagnostics.run") &&
                            requested != "ALL" && requested !in requiredNodes) {
                            throw McpCore.ToolError("User explicitly requested " + requiredNodes.joinToString() +
                                "; tool target " + requested + " is not allowed")
                        }
                        if (!observationGuard.claim(tool.name, requested)) {
                            throw McpCore.ToolError("Only one observation call is allowed for NODE $requested in a single HARS AI request; report the first result or error without retrying")
                        }
                        if (tool.requiresWritePermission && !mcp.agentWriteAllowed()) {
                            val reason = "Write actions are disabled in MCP settings"
                            record(remote, tool.name, false, reason, args, null)
                            throw McpCore.ToolError(reason)
                        }
                        callFedoraTool(host, port, token, deviceId, tool, args, remote)
                    }
                },
                queue = { tool, args ->
                    if (tool.name.startsWith("android_")) {
                        if (!androidSystemToolsEnabled()) {
                            throw McpCore.ToolError("Android system commands are disabled in HARS AI settings")
                        }
                        mcp.queueHarsAgentTool(tool, args)
                    } else throw McpCore.ToolError("HARS AI does not queue physical NODE actions; this catalogue exposes read-only Fedora and NODE monitor observations only")
                },
                recordTiming = true,
            )
        } catch (e: Exception) {
            return Response.error(502, e.message ?: "The model failed")
        }
        if (out.optString("reply").isBlank()) {
            return Response.error(502, "The selected model returned an empty HARS AI answer. Check the AI model status and local model log.")
        }
        val completedAt = System.currentTimeMillis()
        return Response.json(out.put("model", target.id).put("where", if (target.local) "local" else "cloud")
            .put("pending", mcp.pendingAgentActions())
            .put("sentAt", sentAt)
            .put("receivedAt", requestReceivedAt)
            .put("startedAt", agentStartedAt)
            .put("completedAt", completedAt)
            .put("durationMs", (completedAt - agentStartedAt).coerceAtLeast(0L)))
    }

    @Volatile private var externalCatalogError: String? = null
    @Volatile private var externalCatalogCount: Int = 0
    @Volatile private var externalCatalogWriteCount: Int = 0
    @Volatile private var externalCatalogCheckedAt: Long = 0L

    private fun gatewayStatusTool(): McpCore.Tool = McpCore.Tool(
        "hars_gateway_status",
        "HARS MCP gateway status",
        "Reports whether the Android HARS gateway can reach Fedora and load its current tool catalogue. Read-only diagnostic.",
        JSONObject().put("type", "object").put("properties", JSONObject())
            .put("additionalProperties", false),
        write = false,
    )

    /** Current Fedora-owned catalogue exposed through the authenticated HomeDroid MCP gateway. */
    fun externalMcpTools(): List<McpCore.Tool> {
        if (!prefs.getBoolean("hars_tools_enabled", true)) {
            externalCatalogCount = 0
            externalCatalogWriteCount = 0
            return emptyList()
        }
        val host = prefs.getString("host", "").orEmpty()
        val token = secrets.get("android_ai_token").orEmpty()
        return try {
            if (host.isBlank()) throw McpCore.ToolError("HARS-LAB host is not configured")
            if (token.isBlank()) throw McpCore.ToolError("HARS-LAB Android AI token is not configured")
            val tools = fetchFedoraTools(host, prefs.getInt("port", HarsLabCore.DEFAULT_PORT), token, androidDeviceId())
            externalCatalogError = null
            externalCatalogCount = tools.size
            externalCatalogWriteCount = tools.count { it.requiresWritePermission }
            externalCatalogCheckedAt = System.currentTimeMillis()
            tools + gatewayStatusTool()
        } catch (e: Exception) {
            externalCatalogError = (e.message ?: e.javaClass.simpleName).take(300)
            externalCatalogCount = 0
            externalCatalogWriteCount = 0
            externalCatalogCheckedAt = System.currentTimeMillis()
            listOf(gatewayStatusTool())
        }
    }

    private fun externalGatewayStatus(): String = JSONObject()
        .put("enabled", prefs.getBoolean("hars_tools_enabled", true))
        .put("hostConfigured", prefs.getString("host", "").orEmpty().isNotBlank())
        .put("port", prefs.getInt("port", HarsLabCore.DEFAULT_PORT))
        .put("catalogSource", "FEDORA")
        // Keep catalogTools for existing clients; it has always counted Fedora/HARS tools only.
        .put("catalogTools", externalCatalogCount)
        .put("catalogToolsScope", "HARS/Fedora only; totalTools is the combined HomeDroid + HARS MCP catalogue")
        .put("harsCatalogTools", externalCatalogCount)
        .put("harsWriteTools", externalCatalogWriteCount)
        .put("homeDroidTools", McpCore.TOOLS.size)
        .put("homeDroidWriteTools", McpCore.TOOLS.count { it.write })
        .put("totalTools", McpCore.TOOLS.size + if (prefs.getBoolean("hars_tools_enabled", true)) externalCatalogCount + 1 else 0)
        .put("totalWriteTools", McpCore.TOOLS.count { it.write } + externalCatalogWriteCount)
        .put("lastCheckedAt", externalCatalogCheckedAt)
        .put("lastError", externalCatalogError ?: JSONObject.NULL)
        .toString()

    /** Re-check the current Fedora catalogue before forwarding an MCP invocation. */
    fun runExternalMcpTool(name: String, args: JSONObject, client: String): String {
        if (name == "hars_gateway_status") return externalGatewayStatus()
        if (!prefs.getBoolean("hars_tools_enabled", true)) throw McpCore.ToolError("HARS commands are disabled in HARS AI settings")
        val host = prefs.getString("host", "").orEmpty()
        if (host.isBlank()) throw McpCore.ToolError("Configure the HARS-LAB host (IP address or DNS name)")
        val token = secrets.get("android_ai_token").orEmpty()
        if (token.isBlank()) throw McpCore.ToolError("Configure the HARS-LAB Android AI token")
        val port = prefs.getInt("port", HarsLabCore.DEFAULT_PORT)
        val deviceId = androidDeviceId()
        val current = try { fetchFedoraTools(host, port, token, deviceId) }
            catch (e: Exception) { throw McpCore.ToolError(e.message ?: "Could not refresh Fedora HARS tool catalogue") }
        val tool = current.firstOrNull { it.name == name }
            ?: throw McpCore.ToolError("HARS tool is no longer present in Fedora's current catalogue: $name")
        McpCore.validate(tool.schema, args)?.let { throw McpCore.ToolError(it) }
        if (tool.requiresWritePermission && !mcp.agentWriteAllowed()) {
            val reason = "Write actions are disabled in MCP settings"
            record("MCP:$client", tool.name, false, reason, args, null)
            throw McpCore.ToolError(reason)
        }
        return callFedoraTool(host, port, token, deviceId, tool, args, "MCP:$client")
    }
    private fun readHarsLab(host: String, port: Int, path: String): String {
        var lastError: Exception? = null
        for ((candidateHost, candidatePort) in routeCandidates(host, port)) {
          try {
            val target = HarsLabCore.endpoint(candidateHost, candidatePort, path)
            val connection = URL(target).openConnection() as HttpURLConnection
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
            } finally { connection.disconnect() }
          } catch (e: McpCore.ToolError) {
            throw e
          } catch (e: Exception) {
            lastError = e
          }
        }
        throw McpCore.ToolError("All configured HARS-LAB paths failed: ${lastError?.message ?: "no path configured"}")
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

    companion object {
        private const val AGENT_PROMPT =
            "You are HARS AI, an observer and engineering assistant for the HARS system. " +
            "There is no preloaded HARS snapshot. Never ask the app to load a full status JSON. " +
            "For any question about current NODE state or telemetry, use the narrowest tool from the Fedora-provided catalogue. " +
            "Fedora owns every HARS tool name, schema, validation rule and execution; Android only discovers and calls those tools. " +
            "For one NODE, use hars.fedora.nodes.status.get or exactly one hars.fedora.nodes.reading.get call; for Fedora host diagnostics use the narrowest hars.fedora.* tool; use hars.fedora.diagnostics.run only for an explicitly requested full read-only check suite. " +
            "Do not invent values and state clearly when a requested sensor value is unavailable. Do not claim completion without returned Fedora results. " +
            "Report OK, PARTIAL, UNAVAILABLE and REJECTED honestly. Per-NODE readings are only those exposed by the Fedora monitor; HALL, ToF, limit-switch and actuator tests may be unavailable. Never claim physical movement or sensor verification unless the returned result proves it. " +
            "Never construct raw CAN/Wi-Fi frames or send HARS LINK commands directly from Android. " +
            "Tool names are technical identifiers: dots separate namespaces and underscores separate words. Select only a tool present in the supplied catalogue and never invent a tool name. " +
            "Distinguish MOCK simulated data from LIVE host-observed traffic and distinguish observed packets from physical actuation."
    }
}
