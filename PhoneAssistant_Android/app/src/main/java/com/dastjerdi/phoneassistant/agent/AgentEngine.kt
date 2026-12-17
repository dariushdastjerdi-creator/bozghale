package com.dastjerdi.phoneassistant.agent

import kotlinx.coroutines.CancellationException
import org.json.JSONObject

/**
 * Bounded observe/decide/execute loop. Tools are injected by the host app;
 * the engine cannot access Android capabilities unless an explicitly registered tool exposes them.
 */
class AgentEngine(
    private val brain: AgentBrain,
    private val tools: AgentToolRegistry,
    private val checkpoints: AgentCheckpointStore,
    private val maxSteps: Int = 12,
    private val maxRetries: Int = 2
) {
    init {
        require(maxSteps in 1..30)
        require(maxRetries in 0..3)
    }

    suspend fun run(taskId: String, goal: String, approvedPending: Boolean = false): AgentRunReport {
        require(goal.isNotBlank())
        val observations = mutableListOf<AgentObservation>()
        val saved = checkpoints.load(taskId)
        if (saved != null && saved.optString("goal") == goal) {
            val rows = saved.optJSONArray("observations")
            if (rows != null) {
                for (index in 0 until rows.length()) {
                    val row = rows.optJSONObject(index) ?: continue
                    observations += AgentObservation(
                        step = row.optInt("step"),
                        toolName = row.optString("tool"),
                        arguments = row.optJSONObject("arguments") ?: JSONObject(),
                        output = row.optString("output"),
                        verified = row.optBoolean("verified"),
                        error = row.optString("error").takeIf { it.isNotBlank() && it != "null" }
                    )
                }
            }
        }
        val pendingToolName = saved?.optString("pendingTool")?.takeIf { it.isNotBlank() && it != "null" }
        val pendingArguments = saved?.optJSONObject("pendingArgs")
        if (pendingToolName != null) {
            val pendingTool = tools.find(pendingToolName)
                ?: return AgentRunReport(AgentRunStatus.FAILED, observations = observations, error = "ابزار معلق دیگر ثبت نشده است: $pendingToolName")
            if (!approvedPending) {
                return AgentRunReport(
                    AgentRunStatus.AWAITING_APPROVAL,
                    observations = observations,
                    pendingTool = pendingToolName,
                    pendingArguments = pendingArguments
                )
            }
            val args = pendingArguments ?: JSONObject()
            val result = try {
                pendingTool.execute(JSONObject(args.toString()))
            } catch (cancelled: CancellationException) {
                checkpoints.save(taskId, goal, observations, pendingToolName, args)
                throw cancelled
            } catch (error: Exception) {
                checkpoints.save(taskId, goal, observations, pendingToolName, args)
                return AgentRunReport(
                    AgentRunStatus.FAILED,
                    observations = observations,
                    pendingTool = pendingToolName,
                    pendingArguments = JSONObject(args.toString()),
                    error = error.message ?: "خطای اجرای ابزار تأییدشده"
                )
            }
            observations += AgentObservation(
                step = observations.size + 1,
                toolName = pendingToolName,
                arguments = JSONObject(args.toString()),
                output = result.output,
                verified = result.verified
            )
            checkpoints.save(taskId, goal, observations)
        }
        for (step in 1..maxSteps) {
            val decision = try {
                brain.decide(goal, observations.toList())
            } catch (cancelled: CancellationException) {
                checkpoints.save(taskId, goal, observations)
                throw cancelled
            } catch (error: Exception) {
                checkpoints.save(taskId, goal, observations)
                return AgentRunReport(AgentRunStatus.FAILED, observations = observations, error = error.message ?: "خطای برنامه‌ریز")
            }

            when (decision) {
                is AgentDecision.Finish -> {
                    checkpoints.delete(taskId)
                    return AgentRunReport(AgentRunStatus.COMPLETED, decision.answer, observations)
                }
                is AgentDecision.CallTool -> {
                    val tool = tools.find(decision.name)
                        ?: return AgentRunReport(AgentRunStatus.FAILED, observations = observations, error = "ابزار ثبت نشده است: ${decision.name}")
                    if (tool.spec.requiresApproval) {
                        checkpoints.save(taskId, goal, observations, decision.name, decision.arguments)
                        return AgentRunReport(
                            AgentRunStatus.AWAITING_APPROVAL,
                            observations = observations,
                            pendingTool = decision.name,
                            pendingArguments = JSONObject(decision.arguments.toString())
                        )
                    }

                    var lastError: String? = null
                    var result: AgentToolResult? = null
                    repeat(maxRetries + 1) {
                        if (result != null) return@repeat
                        try {
                            result = tool.execute(JSONObject(decision.arguments.toString()))
                        } catch (cancelled: CancellationException) {
                            checkpoints.save(taskId, goal, observations, decision.name, decision.arguments)
                            throw cancelled
                        } catch (error: Exception) {
                            lastError = error.message ?: "خطای اجرای ابزار"
                        }
                    }
                    val observation = AgentObservation(
                        step = step,
                        toolName = decision.name,
                        arguments = JSONObject(decision.arguments.toString()),
                        output = result?.output ?: "",
                        verified = result?.verified == true,
                        error = lastError
                    )
                    observations += observation
                    checkpoints.save(taskId, goal, observations)
                    if (result == null) {
                        return AgentRunReport(AgentRunStatus.FAILED, observations = observations, error = lastError)
                    }
                    // Unverified output is returned to the brain as an observation, never treated as success.
                }
            }
        }
        checkpoints.save(taskId, goal, observations)
        return AgentRunReport(AgentRunStatus.STEP_LIMIT, observations = observations, error = "سقف تعداد مراحل اجرا شد؛ نقطه بازیابی ذخیره شد.")
    }
}
