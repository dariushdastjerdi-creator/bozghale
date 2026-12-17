package com.dastjerdi.phoneassistant.agent

import org.json.JSONObject

data class AgentToolSpec(
    val name: String,
    val description: String,
    val requiresApproval: Boolean = false,
    val parametersJson: String = """{"type":"object","properties":{},"additionalProperties":false}"""
)

data class AgentToolResult(
    val output: String,
    val verified: Boolean,
    val metadata: JSONObject = JSONObject()
)

sealed class AgentDecision {
    data class CallTool(val name: String, val arguments: JSONObject) : AgentDecision()
    data class Finish(val answer: String) : AgentDecision()
}

data class AgentObservation(
    val step: Int,
    val toolName: String,
    val arguments: JSONObject,
    val output: String,
    val verified: Boolean,
    val error: String? = null
)

enum class AgentRunStatus { COMPLETED, AWAITING_APPROVAL, FAILED, STEP_LIMIT }

data class AgentRunReport(
    val status: AgentRunStatus,
    val answer: String = "",
    val observations: List<AgentObservation> = emptyList(),
    val pendingTool: String? = null,
    val pendingArguments: JSONObject? = null,
    val error: String? = null
)

interface AgentBrain {
    suspend fun decide(goal: String, observations: List<AgentObservation>): AgentDecision
}

interface AgentTool {
    val spec: AgentToolSpec
    suspend fun execute(arguments: JSONObject): AgentToolResult
}

class AgentToolRegistry {
    private val tools = linkedMapOf<String, AgentTool>()

    fun register(tool: AgentTool) {
        require(tool.spec.name.matches(Regex("[a-z][a-z0-9_]{1,63}"))) { "نام ابزار نامعتبر است." }
        require(tools.putIfAbsent(tool.spec.name, tool) == null) { "ابزار تکراری است: ${tool.spec.name}" }
    }

    fun find(name: String): AgentTool? = tools[name]
    fun descriptions(): List<AgentToolSpec> = tools.values.map { it.spec }
}
