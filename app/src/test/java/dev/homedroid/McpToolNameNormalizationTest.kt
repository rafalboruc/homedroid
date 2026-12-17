package dev.homedroid

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class McpToolNameNormalizationTest {
    @Test
    fun agentTreatsSpacesAsUnderscoreSeparatorsAndExecutesCanonicalTool() {
        val tool = McpCore.TOOLS.first { it.name == "get_status" }
        val completion = JSONObject().put("choices", JSONArray().put(
            JSONObject().put("message", JSONObject()
                .put("role", "assistant")
                .put("content", JSONObject.NULL)
                .put("tool_calls", JSONArray().put(
                    JSONObject().put("id", "call-1").put("type", "function")
                        .put("function", JSONObject()
                            .put("name", "get status")
                            .put("arguments", "{}"))
                ))
        ))
        var executedName = ""
        val result = McpCore.agent(
            messages = JSONArray(),
            tools = listOf(tool),
            complete = { completion },
            execute = { selected, _ -> executedName = selected.name; "ok" },
            queue = { _, _ -> error("Read-only tool must not be queued") },
            rounds = 1,
        )

        assertEquals("get_status", executedName)
        val call = result.getJSONArray("toolCalls").getJSONObject(0)
        assertEquals("get_status", call.getString("name"))
        assertEquals("get status", call.getString("requested_name"))
        assertEquals("ok", call.getString("result"))
    }

    @Test
    fun openAiToolDescriptionExplainsUnderscoreWordSeparators() {
        val tool = McpCore.TOOLS.first { it.name == "get_status" }
        val function = McpCore.openAiTools(listOf(tool))
            .getJSONObject(0).getJSONObject("function")

        assertTrue(function.getString("description").contains("Tool name words: get status"))
        assertTrue(function.getString("description").contains("underscore means a space"))
    }
}
