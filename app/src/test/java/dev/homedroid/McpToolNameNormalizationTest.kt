package dev.homedroid

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class McpToolNameNormalizationTest {
    private fun harsStatusTool(name: String = "hars_get_node_status") = McpCore.Tool(
        name,
        "Read one HARS NODE status",
        "Fetch the compact live status of exactly one HARS NODE.",
        JSONObject()
            .put("type", "object")
            .put("properties", JSONObject().put("node", JSONObject().put("type", "string")))
            .put("required", JSONArray().put("node"))
            .put("additionalProperties", false),
    )

    @Test
    fun agentTreatsSpacesAsUnderscoreSeparatorsAndExecutesCanonicalHarsTool() {
        val tool = harsStatusTool()
        val function = JSONObject()
            .put("name", "hars get node status")
            .put("arguments", """{"node":"SORTOWNIK"}""")
        val toolCall = JSONObject()
            .put("id", "call-1")
            .put("type", "function")
            .put("function", function)
        val assistantMessage = JSONObject()
            .put("role", "assistant")
            .put("content", JSONObject.NULL)
            .put("tool_calls", JSONArray().put(toolCall))
        val completionMessage = JSONObject().put("message", assistantMessage)
        val completion = JSONObject().put(
            "choices",
            JSONArray().put(completionMessage),
        )

        var executedName = ""
        var executedNode = ""
        val result = McpCore.agent(
            messages = JSONArray(),
            tools = listOf(tool),
            complete = { completion },
            execute = { selected, args ->
                executedName = selected.name
                executedNode = args.getString("node")
                "SORTOWNIK ONLINE"
            },
            queue = { _, _ -> error("Read-only HARS tool must not be queued") },
            rounds = 1,
        )

        assertEquals("hars_get_node_status", executedName)
        assertEquals("SORTOWNIK", executedNode)
        val call = result.getJSONArray("toolCalls").getJSONObject(0)
        assertEquals("hars_get_node_status", call.getString("name"))
        assertEquals("hars get node status", call.getString("requested_name"))
        assertEquals("SORTOWNIK ONLINE", call.getString("result"))
    }

    @Test
    fun openAiToolDescriptionExplainsUnderscoreWordSeparatorsForHarsCatalog() {
        val tool = harsStatusTool()
        val function = McpCore.openAiTools(listOf(tool))
            .getJSONObject(0).getJSONObject("function")

        assertEquals("hars_get_node_status", function.getString("name"))
        assertTrue(function.getString("description").contains("Tool name words: hars get node status"))
        assertTrue(function.getString("description").contains("underscore means a space"))
    }

    @Test
    fun agentTreatsCompactAndHyphenatedNamesAsTheSameFedoraTool() {
        val tool = harsStatusTool()
        val function = JSONObject()
            .put("name", "harsgetnodestatus")
            .put("arguments", """{"node":"ZASYP"}""")
        val toolCall = JSONObject()
            .put("id", "call-compact")
            .put("type", "function")
            .put("function", function)
        val assistantMessage = JSONObject().put("tool_calls", JSONArray().put(toolCall))
        val completionMessage = JSONObject().put("message", assistantMessage)
        val completion = JSONObject().put(
            "choices",
            JSONArray().put(completionMessage),
        )

        var executedName = ""
        val result = McpCore.agent(
            messages = JSONArray(),
            tools = listOf(tool),
            complete = { completion },
            execute = { selected, args ->
                executedName = selected.name
                "status for ${args.getString("node")}"
            },
            queue = { _, _ -> error("Read-only HARS tool must not be queued") },
            rounds = 1,
        )

        assertEquals("hars_get_node_status", executedName)
        val call = result.getJSONArray("toolCalls").getJSONObject(0)
        assertEquals("hars_get_node_status", call.getString("name"))
        assertEquals("harsgetnodestatus", call.getString("requested_name"))
        assertEquals("status for ZASYP", call.getString("result"))
    }

    @Test
    fun ambiguousNormalizedNameIsRejectedInsteadOfChoosingArbitrarily() {
        val tools = listOf(harsStatusTool(), harsStatusTool("HARS_get_node_status"))
        val ambiguousFunction = JSONObject()
            .put("name", "hars get node status")
            .put("arguments", """{"node":"SORTOWNIK"}""")
        val ambiguousToolCall = JSONObject()
            .put("id", "call-ambiguous")
            .put("type", "function")
            .put("function", ambiguousFunction)
        val assistantMessage = JSONObject().put("tool_calls", JSONArray().put(ambiguousToolCall))
        val completionMessage = JSONObject().put("message", assistantMessage)
        val completion = JSONObject().put(
            "choices",
            JSONArray().put(completionMessage),
        )

        var executed = false
        val result = McpCore.agent(
            messages = JSONArray(),
            tools = tools,
            complete = { completion },
            execute = { _, _ ->
                executed = true
                "unexpected"
            },
            queue = { _, _ -> error("No tool should be queued") },
            rounds = 1,
        )

        assertFalse(executed)
        assertTrue(
            result.getJSONArray("toolCalls").getJSONObject(0)
                .getString("error").contains("unambiguous"),
        )
    }

    @Test
    fun agentRecordsToolExecutionTimingOnlyWhenRequested() {
        val tool = harsStatusTool()
        val function = JSONObject()
            .put("name", tool.name)
            .put("arguments", """{"node":"SORTOWNIK"}""")
        val toolCall = JSONObject()
            .put("id", "call-timed")
            .put("type", "function")
            .put("function", function)
        val completion = JSONObject().put(
            "choices",
            JSONArray().put(JSONObject().put(
                "message",
                JSONObject().put("role", "assistant")
                    .put("content", JSONObject.NULL)
                    .put("tool_calls", JSONArray().put(toolCall)),
            )),
        )

        val result = McpCore.agent(
            messages = JSONArray(),
            tools = listOf(tool),
            complete = { completion },
            execute = { _, _ -> "SORTOWNIK ONLINE" },
            queue = { _, _ -> error("Read-only HARS tool must not be queued") },
            rounds = 1,
            recordTiming = true,
        )
        val call = result.getJSONArray("toolCalls").getJSONObject(0)

        assertTrue(call.has("startedAt"))
        assertTrue(call.has("completedAt"))
        assertTrue(call.has("durationMs"))
        assertTrue(call.getLong("completedAt") >= call.getLong("startedAt"))
        assertTrue(call.getLong("durationMs") >= 0L)
    }
}
