package dev.homedroid

import org.junit.Assert.*
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Test

class HarsLabCoreTest {
    @Test fun advertisesTheSharedFedoraDnsSdServiceType() {
        assertEquals("_hars-ai._tcp.", HarsLabCore.DISCOVERY_SERVICE_TYPE)
        assertEquals("HARS AI", HarsLabCore.DISCOVERY_SERVICE_NAME)
    }

    @Test fun keepsHeartbeatFrequentAndTaskPollingLessFrequent() {
        assertEquals(5_000L, HarsLabCore.ANDROID_AI_HEARTBEAT_INTERVAL_MS)
        assertEquals(10_000L, HarsLabCore.ANDROID_AI_TASK_POLL_INTERVAL_MS)
    }

    @Test fun acceptsPrivateLanAndTailscaleIpv4Addresses() {
        assertTrue(HarsLabCore.isPrivateIpv4("192.168.4.1"))
        assertTrue(HarsLabCore.isPrivateIpv4("10.0.0.12"))
        assertTrue(HarsLabCore.isPrivateIpv4("172.20.1.9"))
        assertTrue(HarsLabCore.isPrivateIpv4("100.100.10.2"))
    }

    @Test fun acceptsAnyReachableIpv4Ipv6AndDnsHost() {
        listOf("8.8.8.8", "10.149.172.92", "192.168.1.10", "100.100.10.2",
            "hars-thinkpad", "hars.example.net", "fd00::10", "2001:db8::10", "[fd00::10]").forEach {
            assertTrue(it, HarsLabCore.isValidHost(it))
        }
    }

    @Test fun rejectsMalformedHostsAndUrlInjection() {
        listOf("", "192.168.1", "192.168.1.999", "192.168.01.2", "bad host",
            "http://10.0.0.1", "10.0.0.1/path", "example.com?x=1", "user@host", "bad..name",
            "999.1.1.1", "not:ipv6:address").forEach {
            assertFalse(it, HarsLabCore.isValidHost(it))
        }
    }

    @Test fun validatesActualMonitorStatusAndEventsPayloads() {
        val status = """{"ok":true,"source":"MOCK","source_mode":"MOCK","nodes":[],"can":{},"wifi":{},"read_only":true}"""
        val events = """{"events":[{"time":"2026-12-16T12:00:00Z","level":"INFO","origin":"LAB","message":"started","details":{}}]}"""
        assertEquals("MOCK", HarsLabCore.parseResponse(HarsLabCore.STATUS_PATH, 200, status.toByteArray()).getString("source"))
        assertEquals(1, HarsLabCore.parseResponse(HarsLabCore.EVENTS_PATH, 200, events.toByteArray())
            .getJSONArray("events").length())
        val protocolStatus = """{"enabled":true,"status":{"enabled":true,"host_hwid":"2A59C8E382FD","host_address":4,"address_ready":true,"peers":[],"pending":[],"faults":{},"tx_frames":2,"rx_frames":3,"rx_messages":1,"rx_invalid":0}}"""
        assertTrue(HarsLabCore.parseResponse(HarsLabCore.PROTOCOL_STATUS_PATH, 200, protocolStatus.toByteArray())
            .getJSONObject("status").getBoolean("address_ready"))
        assertEquals(1, HarsLabCore.parseResponse(HarsLabCore.PROTOCOL_EVENTS_PATH, 200,
            """{"events":[{"kind":"STATUS","message":"STATUS RX"}]}""".toByteArray()).getJSONArray("events").length())
    }

    @Test fun rejectsUnexpectedMonitorPayloadsAndTransportErrors() {
        val invalid = """{"ok":true,"source":"MOCK"}"""
        assertTrue(runCatching {
            HarsLabCore.parseResponse(HarsLabCore.STATUS_PATH, 200, invalid.toByteArray())
        }.exceptionOrNull() is IllegalArgumentException)
        assertTrue(runCatching {
            HarsLabCore.parseResponse(HarsLabCore.EVENTS_PATH, 200, """{"items":[]}""".toByteArray())
        }.exceptionOrNull() is IllegalArgumentException)
        assertTrue(runCatching {
            HarsLabCore.parseResponse(HarsLabCore.PROTOCOL_STATUS_PATH, 200, """{"enabled":true,"status":null}""".toByteArray())
        }.exceptionOrNull() is IllegalArgumentException)
        assertTrue(runCatching {
            HarsLabCore.parseResponse(HarsLabCore.PROTOCOL_EVENTS_PATH, 200, """{"events":false}""".toByteArray())
        }.exceptionOrNull() is IllegalArgumentException)
        assertTrue(runCatching {
            HarsLabCore.parseResponse(HarsLabCore.STATUS_PATH, 503, "{}".toByteArray())
        }.exceptionOrNull() is IllegalStateException)
        assertTrue(runCatching {
            HarsLabCore.parseResponse(HarsLabCore.STATUS_PATH, 200, "{bad".toByteArray())
        }.exceptionOrNull() is IllegalArgumentException)
    }

    @Test fun rejectsOversizedMonitorResponses() {
        val oversized = ByteArray(HarsLabCore.MAX_RESPONSE_BYTES + 1) { 0x20 }
        assertTrue(runCatching {
            HarsLabCore.parseResponse(HarsLabCore.EVENTS_PATH, 200, oversized)
        }.exceptionOrNull() is IllegalStateException)
    }

    @Test fun createsPrivateHeartbeatEndpointWithoutOpeningItToReadOnlyAllowlist() {
        assertEquals("http://10.149.172.73:8080/api/android-ai/heartbeat",
            HarsLabCore.heartbeatEndpoint("10.149.172.73", 8080))
        assertFalse(HarsLabCore.isReadOnlyPath(HarsLabCore.ANDROID_AI_HEARTBEAT_PATH))
        assertEquals("http://8.8.8.8:8080/api/android-ai/heartbeat",
            HarsLabCore.heartbeatEndpoint("8.8.8.8", 8080))
    }

    @Test fun createsPrivateDiagnosticSequenceEndpointOutsideReadOnlyAllowlist() {
        assertEquals("http://10.149.172.73:8080/api/diagnostics/sequence",
            HarsLabCore.diagnosticSequenceEndpoint("10.149.172.73", 8080))
        assertEquals("http://8.8.8.8:8080/api/diagnostics/sequence",
            HarsLabCore.diagnosticSequenceEndpoint("8.8.8.8", 8080))
        assertTrue(runCatching {
            HarsLabCore.endpoint("10.149.172.73", 8080, "/api/diagnostics/sequence")
        }.exceptionOrNull() is IllegalArgumentException)
    }

    @Test fun signsAndroidHeartbeatWithStableCanonicalHmacFields() {
        val signature = HarsLabCore.androidAiSignature(
            "0123456789abcdef0123456789abcdef", 1797440000L,
            "homedroid-a16-001", "qwen2.5-1.5b-instruct-q4_k_m", "READY", "1.3.0")
        assertEquals(64, signature.length)
        assertTrue(signature.matches(Regex("[0-9a-f]{64}")))
        assertEquals(signature, HarsLabCore.androidAiSignature(
            "0123456789abcdef0123456789abcdef", 1797440000L,
            "homedroid-a16-001", "qwen2.5-1.5b-instruct-q4_k_m", "READY", "1.3.0"))
        assertNotEquals(signature, HarsLabCore.androidAiSignature(
            "0123456789abcdef0123456789abcdef", 1797440001L,
            "homedroid-a16-001", "qwen2.5-1.5b-instruct-q4_k_m", "READY", "1.3.0"))
    }

    @Test fun rejectsShortHeartbeatTokensAndInvalidDeviceIdentity() {
        assertTrue(runCatching { HarsLabCore.androidAiSignature(
            "short", 1797440000L, "homedroid-a16-001", "qwen", "READY", "1.3.0"
        ) }.exceptionOrNull() is IllegalArgumentException)
        assertTrue(runCatching { HarsLabCore.androidAiSignature(
            "0123456789abcdef0123456789abcdef", 1797440000L, "bad id", "qwen", "READY", "1.3.0"
        ) }.exceptionOrNull() is IllegalArgumentException)
    }


    @Test fun signsAuthenticatedTaskRequestsAndRestrictsTaskEndpoints() {
        val token = "0123456789abcdef0123456789abcdef"
        val claim = HarsLabCore.androidAiTaskSignature(token, "TASK_CLAIM", 1797440000L,
            "homedroid-a16-001", "0123456789abcdef")
        assertEquals(64, claim.length)
        val result = HarsLabCore.androidAiTaskSignature(token, "TASK_RESULT", 1797440000L,
            "homedroid-a16-001", "fedcba9876543210", "123e4567-e89b-12d3-a456-426614174000",
            "DONE", "ZASYP OK")
        assertEquals(64, result.length)
        assertNotEquals(claim, result)
        assertEquals("http://10.149.172.73:8080/api/android-ai/tasks/claim",
            HarsLabCore.taskEndpoint("10.149.172.73", 8080, HarsLabCore.ANDROID_AI_TASK_CLAIM_PATH))
        assertEquals("http://10.149.172.73:8080/api/android-ai/tasks/result",
            HarsLabCore.taskEndpoint("10.149.172.73", 8080, HarsLabCore.ANDROID_AI_TASK_RESULT_PATH))
        assertEquals("http://hars-thinkpad:8080/api/android-ai/tasks/claim",
            HarsLabCore.taskEndpoint("hars-thinkpad", 8080, HarsLabCore.ANDROID_AI_TASK_CLAIM_PATH))
        assertTrue(runCatching { HarsLabCore.taskEndpoint("10.149.172.73", 8080, "/api/protocol/send") }
            .exceptionOrNull() is IllegalArgumentException)
        assertTrue(runCatching { HarsLabCore.androidAiTaskSignature(token, "TASK_CLAIM", 1L,
            "homedroid-a16-001", "short") }.exceptionOrNull() is IllegalArgumentException)
    }

    @Test fun nodePathsAreRestrictedToKnownDevicesAndReadings() {
        assertEquals("/api/nodes/ZASYP", HarsLabCore.nodeStatusPath("ZASYP"))
        assertEquals("/api/nodes/ZASYP/readings/tof_distance_mm",
            HarsLabCore.nodeReadingPath("ZASYP", "tof_distance_mm"))
        assertTrue(HarsLabCore.isReadOnlyPath("/api/nodes/SORTOWNIK"))
        assertTrue(HarsLabCore.isReadOnlyPath("/api/nodes/ZASYP/readings/tof_distance_mm"))
        assertFalse(HarsLabCore.isReadOnlyPath("/api/nodes/UNKNOWN"))
        assertFalse(HarsLabCore.isReadOnlyPath("/api/nodes/ZASYP/readings/temperature"))
        assertTrue(runCatching { HarsLabCore.nodeStatusPath("UNKNOWN") }.exceptionOrNull() is IllegalArgumentException)
        assertTrue(runCatching { HarsLabCore.nodeReadingPath("ZASYP", "temperature") }.exceptionOrNull() is IllegalArgumentException)
    }

    @Test fun granularResponsesAreValidatedWithoutRequiringSensorValue() {
        val list = """{"ok":true,"nodes":[{"name":"SORTOWNIK"},{"name":"ZASYP"}]}"""
        assertEquals("ZASYP", HarsLabCore.parseResponse(
            HarsLabCore.NODES_PATH, 200, list.toByteArray()).getJSONArray("nodes").getJSONObject(1).getString("name"))

        val missing = """{"ok":true,"node":"ZASYP","reading":"tof_distance_mm","available":false,"value":null}"""
        val parsed = HarsLabCore.parseResponse(
            HarsLabCore.nodeReadingPath("ZASYP", "tof_distance_mm"), 200, missing.toByteArray())
        assertFalse(parsed.getBoolean("available"))
        assertTrue(parsed.isNull("value"))
    }

    @Test fun endpointAllowsOnlyReadOnlyMonitorPaths() {
        assertEquals("http://192.168.4.2:8080/api/status",
            HarsLabCore.endpoint("192.168.4.2", 8080, HarsLabCore.STATUS_PATH))
        assertEquals("http://100.100.10.2:8081/api/events",
            HarsLabCore.endpoint("100.100.10.2", 8081, HarsLabCore.EVENTS_PATH))
        assertEquals("http://8.8.8.8:8080/api/status",
            HarsLabCore.endpoint("8.8.8.8", 8080, HarsLabCore.STATUS_PATH))
        assertEquals("http://[fd00::10]:8080/api/status",
            HarsLabCore.endpoint("fd00::10", 8080, HarsLabCore.STATUS_PATH))
        assertEquals("http://hars-thinkpad:8080/api/status",
            HarsLabCore.endpoint("hars-thinkpad", 8080, HarsLabCore.STATUS_PATH))
        assertTrue(runCatching { HarsLabCore.endpoint("192.168.1.2", 0, HarsLabCore.STATUS_PATH) }.exceptionOrNull() is IllegalArgumentException)
        assertEquals("http://192.168.4.2:8080/api/protocol/status",
            HarsLabCore.endpoint("192.168.4.2", 8080, HarsLabCore.PROTOCOL_STATUS_PATH))
        assertEquals("http://192.168.4.2:8080/api/protocol/events",
            HarsLabCore.endpoint("192.168.4.2", 8080, HarsLabCore.PROTOCOL_EVENTS_PATH))
        assertTrue(runCatching { HarsLabCore.endpoint("192.168.1.2", 8080, "/api/protocol/send") }.exceptionOrNull() is IllegalArgumentException)
        assertTrue(runCatching { HarsLabCore.endpoint("192.168.1.2", 8080, "/api/anything") }.exceptionOrNull() is IllegalArgumentException)
    }
    @Test fun toolEndpointsAreRestrictedToTheTwoFedoraOwnedRoutes() {
        assertEquals("http://10.149.172.73:8080/api/android-ai/tools/catalog",
            HarsLabCore.toolEndpoint("10.149.172.73", 8080, HarsLabCore.ANDROID_AI_TOOL_CATALOG_PATH))
        assertEquals("http://10.149.172.73:8080/api/android-ai/tools/call",
            HarsLabCore.toolEndpoint("10.149.172.73", 8080, HarsLabCore.ANDROID_AI_TOOL_CALL_PATH))
        assertEquals("http://8.8.8.8:8080/api/android-ai/tools/call",
            HarsLabCore.toolEndpoint("8.8.8.8", 8080, HarsLabCore.ANDROID_AI_TOOL_CALL_PATH))
        assertEquals("http://[fd00::10]:8080/api/android-ai/tools/call",
            HarsLabCore.toolEndpoint("fd00::10", 8080, HarsLabCore.ANDROID_AI_TOOL_CALL_PATH))
        assertTrue(runCatching { HarsLabCore.toolEndpoint("10.149.172.73", 8080, "/api/protocol/send") }
            .exceptionOrNull() is IllegalArgumentException)
    }

    @Test fun toolSignaturesUseSortedCanonicalArgumentsAndBindTheToolName() {
        val token = "0123456789abcdef0123456789abcdef"
        val first = JSONObject().put("b", 2).put("a", 1)
        val second = JSONObject().put("a", 1).put("b", 2)
        val signature = HarsLabCore.androidAiToolSignature(token, "TOOL_CALL", 1797440000L,
            "homedroid-a16-001", "0123456789abcdef", "get_node_status", first)
        assertEquals(signature, HarsLabCore.androidAiToolSignature(token, "TOOL_CALL", 1797440000L,
            "homedroid-a16-001", "0123456789abcdef", "get_node_status", second))
        assertNotEquals(signature, HarsLabCore.androidAiToolSignature(token, "TOOL_CALL", 1797440000L,
            "homedroid-a16-001", "0123456789abcdef", "get_node_reading", second))
    }

    @Test fun acceptsOnlyFedoraOwnedToolCatalogAndPreservesDiagnosticSideEffects() {
        val catalog = JSONObject().put("ok", true).put("execution_side", "FEDORA")
            .put("actuation_enabled", false).put("tools", JSONArray()
                .put(JSONObject().put("name", "get_node_status").put("description", "Read one NODE status.")
                    .put("side_effects", "none").put("parameters", JSONObject()
                        .put("type", "object").put("properties", JSONObject()).put("additionalProperties", false)))
                .put(JSONObject().put("name", "run_diagnostic").put("description", "Run a safe diagnostic.")
                    .put("side_effects", "diagnostic_network_traffic_only").put("parameters", JSONObject()
                        .put("type", "object").put("properties", JSONObject()).put("additionalProperties", false))))
        val tools = HarsLabCore.parseToolCatalog(catalog)
        assertEquals(listOf("hars.fedora.nodes.status.get", "run_diagnostic"), tools.map { it.name })
        assertTrue(tools[0].json().getJSONObject("annotations").getBoolean("readOnlyHint"))
        assertFalse(tools[1].json().getJSONObject("annotations").getBoolean("readOnlyHint"))
        assertFalse("diagnostics are not destructive write operations", tools[1].write)
        assertTrue("network-side-effect diagnostics require the write permission", tools[1].requiresWritePermission)
        assertFalse(tools[1].json().getJSONObject("annotations").getBoolean("destructiveHint"))
    }

    @Test fun rejectsToolCatalogWhenExecutionIsNotOnFedoraOrActuationIsEnabled() {
        val catalog = JSONObject().put("ok", true).put("execution_side", "ANDROID")
            .put("actuation_enabled", false).put("tools", JSONArray().put(JSONObject()
                .put("name", "get_node_status").put("description", "Read status")
                .put("side_effects", "none").put("parameters", JSONObject().put("type", "object"))))
        assertTrue(runCatching { HarsLabCore.parseToolCatalog(catalog) }.exceptionOrNull() is IllegalArgumentException)
        catalog.put("execution_side", "FEDORA").put("actuation_enabled", true)
        assertTrue(runCatching { HarsLabCore.parseToolCatalog(catalog) }.exceptionOrNull() is IllegalArgumentException)
    }

    @Test fun nodeObservationGuardAllowsOnlyOneStatusOrReadingCallPerNode() {
        val guard = HarsLabCore.NodeObservationGuard()
        assertTrue(guard.claim("hars.fedora.nodes.status.get", "SORTOWNIK"))
        assertFalse(guard.claim("hars.fedora.nodes.reading.get", "sortownik"))
        assertTrue(guard.claim("hars.fedora.nodes.reading.get", "ZASYP"))
        assertFalse(guard.claim("hars.fedora.nodes.status.get", " ZASYP "))
        assertTrue("diagnostics are governed by their own explicit permission", guard.claim("run_diagnostic", "SORTOWNIK"))
        assertFalse("observation calls must identify a NODE", guard.claim("hars.fedora.nodes.status.get", ""))

        val aggregate = HarsLabCore.NodeObservationGuard()
        assertTrue(aggregate.claim("hars.fedora.nodes.status.get", "ALL"))
        assertFalse("ALL consumes the single-read allowance for SORTOWNIK", aggregate.claim("hars.fedora.nodes.reading.get", "SORTOWNIK"))
        assertFalse("ALL consumes the single-read allowance for ZASYP", aggregate.claim("hars.fedora.nodes.status.get", "ZASYP"))
    }

    @Test fun diagnosticsRequireExplicitTestOrDiagnosticIntentAndTarget() {
        assertTrue(HarsLabCore.diagnosticRequested("Przetestuj ZASYP"))
        assertTrue(HarsLabCore.diagnosticRequested("Uruchom diagnostykę SORTOWNIK"))
        assertTrue(HarsLabCore.diagnosticRequested("Run diagnostic on FEDORA"))
        assertTrue(HarsLabCore.diagnosticRequested("Wykonaj test wszystkich NODE"))

        assertFalse(HarsLabCore.diagnosticRequested("Sprawdź status ZASYP"))
        assertFalse(HarsLabCore.diagnosticRequested("Sprawdź ZASYP"))
        assertFalse(HarsLabCore.diagnosticRequested("Uruchom ZASYP"))
        assertFalse(HarsLabCore.diagnosticRequested("Pokaż diagnostykę bez wskazania celu"))
        assertFalse("a negated request is not permission", HarsLabCore.diagnosticRequested("Nie testuj ZASYP"))
        assertFalse("an English negation is not permission", HarsLabCore.diagnosticRequested("Do not run diagnostic on ZASYP"))
        assertFalse("a past-tense report is not a current request", HarsLabCore.diagnosticRequested("Wczoraj testowałem ZASYP"))
        assertFalse("an English past-tense report is not a current request", HarsLabCore.diagnosticRequested("I tested ZASYP yesterday"))
    }

    @Test fun diagnosticExecutionGateRejectsImplicitRequestsButLeavesObservationsAlone() {
        assertNull(runCatching {
            HarsLabCore.requireExplicitDiagnosticRequest("hars.fedora.nodes.status.get", "Sprawdź status ZASYP")
        }.exceptionOrNull())

        val implicit = runCatching {
            HarsLabCore.requireExplicitDiagnosticRequest("run_diagnostic", "Sprawdź status ZASYP")
        }.exceptionOrNull()
        assertTrue(implicit is McpCore.ToolError)

        val explicit = runCatching {
            HarsLabCore.requireExplicitDiagnosticRequest("run_diagnostic_sequence", "Przetestuj ZASYP")
        }.exceptionOrNull()
        assertNull(explicit)
    }

    private fun taskTool(name: String, requiresWritePermission: Boolean) = McpCore.Tool(
        name, name, "Test tool", JSONObject().put("type", "object"),
        write = false, readOnlyHint = !requiresWritePermission, destructiveHint = false,
        requiresWritePermission = requiresWritePermission,
    )

    @Test fun queuedTaskCatalogueHidesDiagnosticToolsWithoutAllowChanges() {
        val observer = taskTool("hars.fedora.nodes.status.get", false)
        val diagnostic = taskTool("run_diagnostic", true)
        val hostSuite = taskTool("hars.fedora.diagnostics.run", false)
        assertEquals(listOf("hars.fedora.nodes.status.get", "hars.fedora.diagnostics.run"),
            HarsLabCore.taskTools(listOf(observer, diagnostic, hostSuite), false).map { it.name })
        assertEquals(listOf("hars.fedora.nodes.status.get", "run_diagnostic", "hars.fedora.diagnostics.run"),
            HarsLabCore.taskTools(listOf(observer, diagnostic, hostSuite), true).map { it.name })
    }

    @Test fun queuedTaskRechecksAllowChangesImmediatelyBeforeExecution() {
        val observer = taskTool("hars.fedora.nodes.status.get", false)
        val diagnostic = taskTool("run_diagnostic_sequence", true)
        assertNull(runCatching { HarsLabCore.requireTaskToolPermission(observer, false) }.exceptionOrNull())
        assertNull(runCatching { HarsLabCore.requireTaskToolPermission(diagnostic, true) }.exceptionOrNull())
        val denied = runCatching { HarsLabCore.requireTaskToolPermission(diagnostic, false) }.exceptionOrNull()
        assertTrue(denied is McpCore.ToolError)
        assertEquals("Diagnostic network traffic is disabled in MCP settings", denied?.message)
    }


    @Test fun verifiesSignedFedoraToolResponsesAreBoundToRequest() {
        val token = "0123456789abcdef0123456789abcdef"
        val deviceId = "homedroid-a16-001"
        val nonce = "0123456789abcdef"
        val toolName = "hars.fedora.cpu.get"
        val timestamp = System.currentTimeMillis() / 1000L
        val payload = JSONObject().put("ok", true).put("result",
            JSONObject().put("status", "OK").put("source", "FEDORA_PROCFS"))
        val signature = HarsLabCore.androidAiToolSignature(
            token, "TOOL_RESPONSE", timestamp, deviceId, nonce, toolName, payload)
        val envelope = JSONObject().put("ok", true).put("timestamp", timestamp)
            .put("device_id", deviceId).put("nonce", nonce).put("tool", toolName)
            .put("payload", payload).put("signature", signature)
        assertEquals("OK", HarsLabCore.verifyFedoraToolResponse(
            token, deviceId, nonce, toolName, envelope).getJSONObject("result").getString("status"))

        val wrongNonce = runCatching {
            HarsLabCore.verifyFedoraToolResponse(token, deviceId, "fedcba9876543210", toolName, envelope)
        }.exceptionOrNull()
        assertTrue(wrongNonce is IllegalArgumentException)

        val tampered = JSONObject(envelope.toString())
        tampered.getJSONObject("payload").put("source", "ANDROID")
        val invalidSignature = runCatching {
            HarsLabCore.verifyFedoraToolResponse(token, deviceId, nonce, toolName, tampered)
        }.exceptionOrNull()
        assertTrue(invalidSignature is IllegalArgumentException)
    }

    @Test fun acceptsNamespacedFedoraDiagnosticToolsAndRejectsOtherNamespaces() {
        val catalog = JSONObject().put("ok", true).put("execution_side", "FEDORA")
            .put("actuation_enabled", false).put("tools", JSONArray()
                .put(JSONObject().put("name", "hars.fedora.cpu.get").put("description", "Read CPU.")
                    .put("side_effects", "none").put("parameters", JSONObject()
                        .put("type", "object").put("properties", JSONObject()).put("additionalProperties", false)))
                .put(JSONObject().put("name", "hars.fedora.diagnostics.run").put("description", "Run read-only checks.")
                    .put("side_effects", "none").put("parameters", JSONObject()
                        .put("type", "object").put("properties", JSONObject()).put("additionalProperties", false)))
                .put(JSONObject().put("name", "hars.fedora.nodes.status.get").put("description", "Read NODE monitor status.")
                    .put("side_effects", "none").put("parameters", JSONObject()
                        .put("type", "object").put("properties", JSONObject().put("node", JSONObject().put("type", "string")))
                        .put("required", JSONArray().put("node")).put("additionalProperties", false)))
                .put(JSONObject().put("name", "hars.fedora.nodes.reading.get").put("description", "Read NODE monitor value.")
                    .put("side_effects", "none").put("parameters", JSONObject()
                        .put("type", "object").put("properties", JSONObject()
                            .put("node", JSONObject().put("type", "string"))
                            .put("reading", JSONObject().put("type", "string")))
                        .put("required", JSONArray().put("node").put("reading")).put("additionalProperties", false))))
        assertEquals(listOf("hars.fedora.cpu.get", "hars.fedora.diagnostics.run",
            "hars.fedora.nodes.status.get", "hars.fedora.nodes.reading.get"),
            HarsLabCore.parseToolCatalog(catalog).map { it.name })

        catalog.getJSONArray("tools").put(JSONObject().put("name", "hars.node.command.run")
            .put("description", "Not Fedora-owned.").put("side_effects", "none")
            .put("parameters", JSONObject().put("type", "object").put("properties", JSONObject())))
        assertTrue(runCatching { HarsLabCore.parseToolCatalog(catalog) }
            .exceptionOrNull() is IllegalArgumentException)
    }

    @Test fun onlyExplicitFedoraDiagnosticIntentEnablesTheHostSuite() {
        assertTrue(HarsLabCore.fedoraDiagnosticsRequested("Uruchom pełną diagnostykę FEDORA"))
        assertTrue(HarsLabCore.fedoraDiagnosticsRequested("Run diagnostics on Fedora"))
        assertFalse(HarsLabCore.fedoraDiagnosticsRequested("Przetestuj ZASYP"))
        assertFalse(HarsLabCore.fedoraDiagnosticsRequested("Pokaż CPU FEDORA"))
        assertFalse(HarsLabCore.fedoraDiagnosticsRequested("Nie uruchamiaj diagnostyki FEDORA"))
    }

    @Test fun fullFedoraDiagnosticsRequireAnExplicitFedoraDiagnosticRequest() {
        assertTrue(HarsLabCore.diagnosticRequested("Uruchom pełną diagnostykę FEDORA"))
        assertFalse(HarsLabCore.diagnosticRequested("Pokaż CPU FEDORA"))
        assertTrue(runCatching {
            HarsLabCore.requireExplicitDiagnosticRequest("hars.fedora.diagnostics.run", "Pokaż CPU FEDORA")
        }.exceptionOrNull() is McpCore.ToolError)
        assertNull(runCatching {
            HarsLabCore.requireExplicitDiagnosticRequest("hars.fedora.cpu.get", "Pokaż CPU FEDORA")
        }.exceptionOrNull())
    }



    @Test fun toolSignaturesRejectInvalidTokenDeviceAndNonce() {
        val arguments = JSONObject()
        assertTrue(runCatching {
            HarsLabCore.androidAiToolSignature("short", "TOOL_CALL", 1797440000L,
                "homedroid-a16-001", "0123456789abcdef", "hars.fedora.cpu.get", arguments)
        }.exceptionOrNull() is IllegalArgumentException)
        assertTrue(runCatching {
            HarsLabCore.androidAiToolSignature("0123456789abcdef0123456789abcdef", "TOOL_CALL", 1797440000L,
                "bad id", "0123456789abcdef", "hars.fedora.cpu.get", arguments)
        }.exceptionOrNull() is IllegalArgumentException)
        assertTrue(runCatching {
            HarsLabCore.androidAiToolSignature("0123456789abcdef0123456789abcdef", "TOOL_CALL", 1797440000L,
                "homedroid-a16-001", "short", "hars.fedora.cpu.get", arguments)
        }.exceptionOrNull() is IllegalArgumentException)
    }

    @Test fun rejectsFedoraToolResponsesWithMismatchedToolOrStaleTimestamp() {
        val token = "0123456789abcdef0123456789abcdef"
        val deviceId = "homedroid-a16-001"
        val nonce = "0123456789abcdef"
        val toolName = "hars.fedora.cpu.get"
        val payload = JSONObject().put("ok", true).put("result", JSONObject().put("status", "OK"))

        val currentTimestamp = System.currentTimeMillis() / 1000L
        val validSignature = HarsLabCore.androidAiToolSignature(
            token, "TOOL_RESPONSE", currentTimestamp, deviceId, nonce, toolName, payload)
        val wrongToolEnvelope = JSONObject().put("ok", true).put("timestamp", currentTimestamp)
            .put("device_id", deviceId).put("nonce", nonce).put("tool", "hars.fedora.memory.get")
            .put("payload", payload).put("signature", validSignature)
        assertTrue(runCatching {
            HarsLabCore.verifyFedoraToolResponse(token, deviceId, nonce, toolName, wrongToolEnvelope)
        }.exceptionOrNull() is IllegalArgumentException)

        val staleTimestamp = currentTimestamp - 300L
        val staleSignature = HarsLabCore.androidAiToolSignature(
            token, "TOOL_RESPONSE", staleTimestamp, deviceId, nonce, toolName, payload)
        val staleEnvelope = JSONObject().put("ok", true).put("timestamp", staleTimestamp)
            .put("device_id", deviceId).put("nonce", nonce).put("tool", toolName)
            .put("payload", payload).put("signature", staleSignature)
        assertTrue(runCatching {
            HarsLabCore.verifyFedoraToolResponse(token, deviceId, nonce, toolName, staleEnvelope)
        }.exceptionOrNull() is IllegalArgumentException)
    }

}
