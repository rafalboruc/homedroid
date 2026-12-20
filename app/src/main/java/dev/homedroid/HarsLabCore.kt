package dev.homedroid

import org.json.JSONObject
import java.security.MessageDigest
import java.net.Inet6Address
import java.net.InetAddress
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/**
 * Address and endpoint policy for the HARS-LAB observer.
 *
 * The monitor may be reached through any configured IP interface or DNS name. Restrict all
 * requests to fixed endpoint paths; never turn an AI tool argument into a general URL fetcher.
 */
object HarsLabCore {
    const val DEFAULT_PORT = 8080
    const val ANDROID_AI_UDP_PORT = 4211
    const val DISCOVERY_SERVICE_TYPE = "_hars-ai._tcp."
    const val DISCOVERY_SERVICE_NAME = "HARS AI"
    const val MAX_RESPONSE_BYTES = 128 * 1024
    const val STATUS_PATH = "/api/status"
    const val EVENTS_PATH = "/api/events"
    const val PROTOCOL_STATUS_PATH = "/api/protocol/status"
    const val PROTOCOL_EVENTS_PATH = "/api/protocol/events"
    const val NODES_PATH = "/api/nodes"
    const val ANDROID_AI_HEARTBEAT_PATH = "/api/android-ai/heartbeat"
    const val ANDROID_AI_TASK_CLAIM_PATH = "/api/android-ai/tasks/claim"
    const val ANDROID_AI_TASK_RESULT_PATH = "/api/android-ai/tasks/result"
    const val ANDROID_AI_TOOL_CATALOG_PATH = "/api/android-ai/tools/catalog"
    const val ANDROID_AI_TOOL_CALL_PATH = "/api/android-ai/tools/call"
    const val ANDROID_AI_HEARTBEAT_INTERVAL_MS = 5_000L
    // Task claims are asynchronous; avoid frequent idle HTTP connections to the monitor.
    const val ANDROID_AI_TASK_POLL_INTERVAL_MS = 10_000L

    fun endpoint(host: String, port: Int, path: String): String {
        require(isValidHost(host)) { "Enter a valid HARS-LAB IP address or DNS hostname" }
        require(port in 1..65535) { "HARS-LAB port must be between 1 and 65535" }
        require(isReadOnlyPath(path)) { "Unsupported HARS-LAB endpoint" }
        return "http://${urlHost(host)}:$port$path"
    }

    fun nodeStatusPath(node: String): String {
        require(isNode(node)) { "Unknown HARS NODE" }
        return "$NODES_PATH/$node"
    }

    fun nodeReadingPath(node: String, reading: String): String {
        require(isNode(node)) { "Unknown HARS NODE" }
        require(reading in NODE_READINGS) { "Unsupported HARS NODE reading" }
        return "$NODES_PATH/$node/readings/$reading"
    }

    private val NODE_READINGS = setOf(
        "status", "can_last_counter", "can_last_seen", "can_age_seconds",
        "wifi_status", "wifi_rx", "wifi_tx", "wifi_bytes", "wifi_tx_bytes", "wifi_source_ip", "wifi_last_seen", "wifi_age_seconds",
        "can_status", "can_rx_frames", "can_tx_frames", "protocol_last_type", "protocol_message_id",
        "tof_initialized", "tof_measurement_valid", "tof_distance_mm", "tof_sample_count",
        "tof_error_count", "tof_timeout_count", "tof_last_sample_age_ms"
    )

    private fun isNode(node: String) = node in setOf("SORTOWNIK", "ZASYP")

    fun isReadOnlyPath(path: String): Boolean =
        path in setOf(STATUS_PATH, EVENTS_PATH, PROTOCOL_STATUS_PATH, PROTOCOL_EVENTS_PATH, NODES_PATH) ||
            Regex("^/api/nodes/(SORTOWNIK|ZASYP)$").matches(path) ||
            (Regex("^/api/nodes/(SORTOWNIK|ZASYP)/readings/([a-z_]+)$")
                .matchEntire(path)?.groupValues?.get(2)?.let { it in NODE_READINGS } == true)

    /** Constrained diagnostic POST; separate from the GET-only observation allowlist. */
    fun diagnosticEndpoint(host: String, port: Int): String {
        require(isValidHost(host)) { "Enter a valid HARS-LAB IP address or DNS hostname" }
        require(port in 1..65535) { "HARS-LAB port must be between 1 and 65535" }
        return "http://${urlHost(host)}:$port/api/diagnostics/run"
    }

    /** Bounded multi-step diagnostic POST; separate from the GET-only observation allowlist. */
    fun diagnosticSequenceEndpoint(host: String, port: Int): String {
        require(isValidHost(host)) { "Enter a valid HARS-LAB IP address or DNS hostname" }
        require(port in 1..65535) { "HARS-LAB port must be between 1 and 65535" }
        return "http://${urlHost(host)}:$port/api/diagnostics/sequence"
    }

    /** Separate POST endpoint; never add it to the AI observer's GET-only allowlist. */
    fun heartbeatEndpoint(host: String, port: Int): String {
        require(isValidHost(host)) { "Enter a valid HARS-LAB IP address or DNS hostname" }
        require(port in 1..65535) { "HARS-LAB port must be between 1 and 65535" }
        return "http://${urlHost(host)}:$port$ANDROID_AI_HEARTBEAT_PATH"
    }


    fun taskEndpoint(host: String, port: Int, path: String): String {
        require(isValidHost(host)) { "Enter a valid HARS-LAB IP address or DNS hostname" }
        require(port in 1..65535) { "HARS-LAB port must be between 1 and 65535" }
        require(path in setOf(ANDROID_AI_TASK_CLAIM_PATH, ANDROID_AI_TASK_RESULT_PATH)) {
            "Unsupported HARS-LAB Android AI task endpoint"
        }
        return "http://${urlHost(host)}:$port$path"
    }

    fun toolEndpoint(host: String, port: Int, path: String): String {
        require(isValidHost(host)) { "Enter a valid HARS-LAB IP address or DNS hostname" }
        require(port in 1..65535) { "HARS-LAB port must be between 1 and 65535" }
        require(path in setOf(ANDROID_AI_TOOL_CATALOG_PATH, ANDROID_AI_TOOL_CALL_PATH)) {
            "Unsupported HARS-LAB Android AI tool endpoint"
        }
        return "http://${urlHost(host)}:$port$path"
    }

    /** Canonical JSON matching Python json.dumps(sort_keys=true, separators=(',', ':'), ensure_ascii=false). */
    private fun canonicalJson(value: Any?): String = when {
        value == null || value === JSONObject.NULL -> "null"
        value is JSONObject -> value.keys().asSequence().toList().sorted().joinToString(prefix = "{", postfix = "}", separator = ",") { key -> JSONObject.quote(key) + ":" + canonicalJson(value.get(key)) }
        value is org.json.JSONArray -> (0 until value.length()).joinToString(prefix = "[", postfix = "]", separator = ",") { index -> canonicalJson(value.get(index)) }
        value is String -> JSONObject.quote(value)
        value is Boolean -> value.toString()
        value is Number -> value.toString()
        else -> throw IllegalArgumentException("Unsupported JSON argument value")
    }

    fun androidAiToolSignature(token: String, action: String, timestamp: Long, deviceId: String,
        nonce: String, toolName: String, arguments: JSONObject): String {
        require(token.length in 32..256) { "HARS-LAB token must contain 32–256 characters" }
        require(action in setOf("TOOL_CATALOG", "TOOL_CALL", "TOOL_RESPONSE")) { "Unsupported HARS AI tool action" }
        require(deviceId.matches(Regex("[A-Za-z0-9._:-]{8,80}"))) { "Invalid Android AI device ID" }
        require(nonce.matches(Regex("[A-Za-z0-9._:-]{16,80}"))) { "Invalid Android AI tool nonce" }
        require(toolName.matches(Regex("[A-Za-z0-9_. -]{1,80}"))) { "Invalid HARS AI tool name" }
        val canonicalArguments = canonicalJson(arguments)
        require(canonicalArguments.length <= 8000) { "HARS AI tool arguments are too long" }
        val responseHash = java.security.MessageDigest.getInstance("SHA-256")
            .digest(canonicalArguments.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }
        val canonical = listOf(action, timestamp.toString(), deviceId, nonce, toolName, "CALL", responseHash)
            .joinToString("\n")
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(token.toByteArray(Charsets.UTF_8), "HmacSHA256"))
        return mac.doFinal(canonical.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }
    }

    /** Verify Fedora's response envelope and bind it to this request's device, nonce and tool. */
    fun verifyFedoraToolResponse(token: String, deviceId: String, nonce: String,
        toolName: String, envelope: JSONObject): JSONObject {
        require(envelope.optBoolean("ok")) { "Fedora returned an unsuccessful tool response" }
        val timestamp = envelope.optLong("timestamp", -1L)
        require(timestamp > 0L && kotlin.math.abs(System.currentTimeMillis() / 1000L - timestamp) <= 120L) {
            "Fedora tool response timestamp is outside the accepted window"
        }
        require(envelope.optString("device_id") == deviceId &&
            envelope.optString("nonce") == nonce && envelope.optString("tool") == toolName) {
            "Fedora tool response does not match the request"
        }
        val payload = envelope.optJSONObject("payload")
            ?: throw IllegalArgumentException("Fedora tool response payload is missing")
        val supplied = envelope.optString("signature")
        require(supplied.matches(Regex("[0-9a-f]{64}"))) { "Fedora tool response signature is invalid" }
        val expected = androidAiToolSignature(token, "TOOL_RESPONSE", timestamp, deviceId, nonce, toolName, payload)
        require(MessageDigest.isEqual(expected.toByteArray(Charsets.US_ASCII), supplied.toByteArray(Charsets.US_ASCII))) {
            "Fedora tool response signature verification failed"
        }
        return payload
    }

    /** Hide Fedora tools that can generate diagnostic CAN/Wi-Fi traffic unless explicitly allowed. */
    fun taskTools(tools: List<McpCore.Tool>, allowWrite: Boolean): List<McpCore.Tool> =
        tools.filter { allowWrite || !it.requiresWritePermission }

    private val DIAGNOSTIC_TOOLS = setOf("run_diagnostic", "run_diagnostic_sequence", "hars.fedora.diagnostics.run")

    /**
     * A diagnostic needs an explicit test/diagnostic term and an explicit HARS target.
     * Generic requests such as "check the status of ZASYP" remain passive observations.
     */
    fun diagnosticRequested(prompt: String): Boolean {
        // Fail closed when the same request negates the diagnostic action. This check is
        // deliberately independent of the model prompt: "do not test ZASYP" is not consent.
        val negatedAction = Regex(
            """(?<![\p{L}\p{N}_])(?:nie|not|never|don't|dont|do\s+not|bez|without)(?:\W+\p{L}+){0,3}\W+(?:test\p{L}*|diagnostyk\p{L}*|diagnostic\p{L}*)(?![\p{L}\p{N}_])""",
            RegexOption.IGNORE_CASE,
        ).containsMatchIn(prompt)
        if (negatedAction) return false

        // Accept command/infinitive forms, not past-tense reports such as "I tested ZASYP".
        val explicitAction = Regex(
            """(?<![\p{L}\p{N}_])(?:przetestuj|przetestować|testuj|test|testować|diagnostyk\p{L}*|diagnostic(?:s)?)(?![\p{L}\p{N}_])""",
            RegexOption.IGNORE_CASE,
        ).containsMatchIn(prompt)
        val explicitTarget = Regex(
            """(?<![\p{L}\p{N}_])(?:SORTOWNIK|ZASYP|FEDORA|ALL|wszystk\p{L}*|choink\p{L}*)(?![\p{L}\p{N}_])""",
            RegexOption.IGNORE_CASE,
        ).containsMatchIn(prompt)
        return explicitAction && explicitTarget
    }
    /** Enforce diagnostic intent at the execution boundary, not only in the model prompt. */
    fun fedoraDiagnosticsRequested(prompt: String): Boolean =
        diagnosticRequested(prompt) && Regex("\\bFEDORA\\b", RegexOption.IGNORE_CASE).containsMatchIn(prompt)

    fun requireExplicitDiagnosticRequest(toolName: String, prompt: String) {
        val allowed = when (toolName) {
            "hars.fedora.diagnostics.run" -> fedoraDiagnosticsRequested(prompt)
            in DIAGNOSTIC_TOOLS -> diagnosticRequested(prompt)
            else -> true
        }
        if (!allowed) throw McpCore.ToolError(
            "Active NODE diagnostics require explicit test intent; full Fedora diagnostics require an explicit FEDORA diagnostic request",
        )
    }

    /** Re-check the live permission immediately before a queued task forwards a tool call. */
    fun requireTaskToolPermission(tool: McpCore.Tool, allowWrite: Boolean) {
        if (tool.requiresWritePermission && !allowWrite) {
            throw McpCore.ToolError("Diagnostic network traffic is disabled in MCP settings")
        }
    }

    /**
     * Enforces at most one live observation call per NODE in one HARS AI request.
     * A failed attempt still consumes the allowance: the model must report the failure,
     * not retry through a second observation endpoint or tool.
     */
    class NodeObservationGuard {
        private val attemptedNodes = HashSet<String>()

        @Synchronized fun claim(toolName: String, node: String): Boolean {
            if (toolName != "hars.fedora.nodes.status.get" && toolName != "hars.fedora.nodes.reading.get") return true
            val normalized = node.trim().uppercase()
            val targets = when (normalized) {
                "ALL" -> setOf("SORTOWNIK", "ZASYP")
                else -> if (HarsLabCore.isNode(normalized)) setOf(normalized) else return false
            }
            if (targets.any { it in attemptedNodes }) return false
            attemptedNodes.addAll(targets)
            return true
        }
    }

    /** Convert the authenticated Fedora catalog into the Android model's function definitions. */
    fun parseToolCatalog(json: JSONObject): List<McpCore.Tool> {
        require(json.optBoolean("ok")) { "Fedora did not return an AI tool catalog" }
        require(json.optString("execution_side") == "FEDORA") { "HARS AI tools must execute on Fedora" }
        require(!json.optBoolean("actuation_enabled")) { "Fedora reports actuator control enabled; refusing tool catalog" }
        val entries = json.optJSONArray("tools") ?: throw IllegalArgumentException("Fedora tool catalog is missing")
        require(entries.length() in 1..32) { "Fedora tool catalog has an invalid size" }
        val result = ArrayList<McpCore.Tool>()
        val names = HashSet<String>()
        for (index in 0 until entries.length()) {
            val item = entries.optJSONObject(index) ?: throw IllegalArgumentException("Invalid Fedora tool entry")
            val suppliedName = item.optString("name")
            // Older Fedora builds exposed these short aliases; normalize them to the
            // canonical Fedora namespace before publishing or signing subsequent calls.
            val name = when (suppliedName) {
                "get_node_status" -> "hars.fedora.nodes.status.get"
                else -> suppliedName
            }
            val description = item.optString("description")
            val schema = item.optJSONObject("parameters")
            val sideEffects = item.optString("side_effects")
            require((name.matches(Regex("[A-Za-z0-9_]{1,64}")) || name.matches(Regex("hars\\.fedora\\.[a-z][a-z0-9_]*(?:\\.[a-z][a-z0-9_]*){0,2}"))) && names.add(name)) { "Fedora tool name is invalid or duplicated" }
            require(description.isNotBlank() && schema != null && schema.optString("type") == "object") { "Fedora tool definition is incomplete: $name" }
            require(sideEffects in setOf("none", "diagnostic_network_traffic_only")) { "Fedora tool has unsupported side effects: $name" }
            // A diagnostic that generates network traffic is not read-only. Keep it in the
            // published catalogue, mark it as a write-class action, and let the MCP gateway
            // enforce the user's explicit allow-write setting before execution.
            val hasSideEffects = sideEffects != "none"
            result.add(McpCore.Tool(name, name.replace('_', ' '), description, JSONObject(schema.toString()),
                write = false, readOnlyHint = !hasSideEffects, destructiveHint = false,
                requiresWritePermission = hasSideEffects))
        }
        return result
    }
    /** Must match HARS-LAB's action-specific task HMAC canonical fields. */
    fun androidAiTaskSignature(token: String, action: String, timestamp: Long, deviceId: String,
        nonce: String, taskId: String = "", status: String = "", response: String = ""): String {
        require(token.length in 32..256) { "HARS-LAB token must contain 32–256 characters" }
        require(action in setOf("TASK_CLAIM", "TASK_RESULT", "TOOL_CALL", "TOOL_CATALOG")) { "Unsupported HARS AI task/tool action" }
        require(deviceId.matches(Regex("[A-Za-z0-9._:-]{8,80}"))) { "Invalid Android AI device ID" }
        require(nonce.matches(Regex("[A-Za-z0-9._:-]{16,80}"))) { "Invalid Android AI task nonce" }
        require(response.length <= 8000) { "HARS AI task response is too long" }
        val responseHash = java.security.MessageDigest.getInstance("SHA-256")
            .digest(response.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }
        val canonical = listOf(action, timestamp.toString(), deviceId, nonce, taskId, status, responseHash)
            .joinToString("\n")
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(token.toByteArray(Charsets.UTF_8), "HmacSHA256"))
        return mac.doFinal(canonical.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }
    }

    /** Must match HARS-LAB's canonical UTF-8 fields: timestamp, id, model, state, app version. */
    fun androidAiSignature(token: String, timestamp: Long, deviceId: String, model: String,
        localAiState: String, appVersion: String): String {
        require(token.length in 32..256) { "HARS-LAB token must contain 32–256 characters" }
        require(deviceId.matches(Regex("[A-Za-z0-9._:-]{8,80}"))) { "Invalid Android AI device ID" }
        require(localAiState in setOf("READY", "LOADING", "ERROR", "UNAVAILABLE", "DISABLED")) {
            "Unsupported local AI state"
        }
        val canonical = listOf(timestamp.toString(), deviceId, model, localAiState, appVersion).joinToString("\n")
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(token.toByteArray(Charsets.UTF_8), "HmacSHA256"))
        return mac.doFinal(canonical.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }
    }

    /** Accept an IP on any reachable interface or a DNS/local hostname. Paths remain allowlisted. */
    fun isValidHost(host: String): Boolean {
        val value = host.trim().removePrefix("[").removeSuffix("]")
        if (value.isEmpty() || value.length > 253 || value.any { it.isWhitespace() || it == '/' || it == '?' || it == '#' || it == '@' || it == '%' }) return false
        if (':' in value) return runCatching { InetAddress.getByName(value) is Inet6Address }.getOrDefault(false)
        if (value.all { it.isDigit() || it == '.' }) {
            val parts = value.split('.')
            if (parts.size != 4) return false
            return parts.all { part ->
                part.isNotEmpty() && !(part.length > 1 && part[0] == '0') &&
                    part.all(Char::isDigit) && part.toIntOrNull()?.let { it in 0..255 } == true
            }
        }
        val labels = value.removeSuffix(".").split('.')
        return labels.isNotEmpty() && labels.all { label ->
            label.length in 1..63 && label.first().isLetterOrDigit() && label.last().isLetterOrDigit() &&
                label.all { it.isLetterOrDigit() || it == '-' }
        }
    }

    /** Retained as a compatibility helper for callers/tests that specifically need RFC1918/CGNAT. */
    fun isPrivateIpv4(host: String): Boolean {
        if (!isValidHost(host) || ':' in host || host.any { it.isLetter() }) return false
        val octets = host.split('.').mapNotNull { it.toIntOrNull() }
        if (octets.size != 4) return false
        val a = octets[0]
        val b = octets[1]
        return a == 10 || (a == 172 && b in 16..31) || (a == 192 && b == 168) ||
            (a == 100 && b in 64..127)
    }

    private fun urlHost(host: String): String {
        val value = host.trim().removePrefix("[").removeSuffix("]")
        return if (':' in value) "[$value]" else value
    }

    /**
     * Validates the monitor response shape as well as its transport status. This keeps a
     * reachable but unrelated HTTP service from being presented to HARS AI as live telemetry.
     */
    fun parseResponse(path: String, statusCode: Int, bytes: ByteArray): JSONObject {
        require(isReadOnlyPath(path)) { "Unsupported HARS-LAB endpoint" }
        if (statusCode != 200) throw IllegalStateException("HARS-LAB returned HTTP $statusCode")
        if (bytes.size > MAX_RESPONSE_BYTES) throw IllegalStateException("HARS-LAB response is too large")
        val json = try {
            JSONObject(bytes.toString(Charsets.UTF_8))
        } catch (_: Exception) {
            throw IllegalArgumentException("HARS-LAB returned invalid JSON")
        }
        when {
            path == NODES_PATH -> {
                if (!json.optBoolean("ok") || json.optJSONArray("nodes") == null) {
                    throw IllegalArgumentException("HARS-LAB node list response has an unexpected format")
                }
            }
            Regex("^/api/nodes/(SORTOWNIK|ZASYP)$").matches(path) -> {
                if (!json.optBoolean("ok") || json.optJSONObject("node") == null) {
                    throw IllegalArgumentException("HARS-LAB node status response has an unexpected format")
                }
            }
            Regex("^/api/nodes/(SORTOWNIK|ZASYP)/readings/[a-z_]+$").matches(path) -> {
                if (!json.optBoolean("ok") || !json.has("reading") || !json.has("value")) {
                    throw IllegalArgumentException("HARS-LAB node reading response has an unexpected format")
                }
            }
            path == STATUS_PATH -> {
                if (!json.optBoolean("ok") || json.optString("source").isBlank() || json.optJSONArray("nodes") == null) {
                    throw IllegalArgumentException("HARS-LAB status response has an unexpected format")
                }
            }
            path == EVENTS_PATH || path == PROTOCOL_EVENTS_PATH -> if (json.optJSONArray("events") == null) {
                throw IllegalArgumentException("HARS-LAB events response has an unexpected format")
            }
            path == PROTOCOL_STATUS_PATH -> {
                if (!json.has("enabled") || json.opt("enabled") !is Boolean) {
                    throw IllegalArgumentException("HARS-LAB protocol status response has an unexpected format")
                }
                if (json.optBoolean("enabled") && json.optJSONObject("status")?.optBoolean("enabled") != true) {
                    throw IllegalArgumentException("HARS-LAB protocol status payload is missing")
                }
            }
        }
        return json
    }
}
