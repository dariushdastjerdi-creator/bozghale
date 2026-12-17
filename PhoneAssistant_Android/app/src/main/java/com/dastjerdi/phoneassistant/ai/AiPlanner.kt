package com.dastjerdi.phoneassistant.ai

/** Provider-neutral contract; concrete adapters can implement other APIs later. */
interface AiPlanner {
    fun createTaskPlan(instruction: String): List<String>
}
