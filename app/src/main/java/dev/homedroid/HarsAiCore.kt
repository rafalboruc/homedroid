package dev.homedroid

/** HARS AI profiles and their read-only MCP tool scopes. */
object HarsAiCore {
    const val READ_ONLY = "read_only"
    const val SAFE = "safe"
    const val DIAGNOSTICS = "diagnostics"

    val MODES = setOf(READ_ONLY, SAFE, DIAGNOSTICS)
    private val BASIC_TOOLS = listOf("hars_lab_health", "hars_lab_status")
    private val READ_TOOLS = BASIC_TOOLS + "hars_lab_events"
    private val DIAGNOSTIC_TOOLS = READ_TOOLS + listOf(
        "hars_lab_protocol_status", "hars_lab_protocol_events", "hars_lab_transport_comparison"
    )

    fun validMode(mode: String): Boolean = mode in MODES
    fun toolsForMode(mode: String): List<String> = when (mode) {
        SAFE -> BASIC_TOOLS
        DIAGNOSTICS -> DIAGNOSTIC_TOOLS
        else -> READ_TOOLS
    }
}
