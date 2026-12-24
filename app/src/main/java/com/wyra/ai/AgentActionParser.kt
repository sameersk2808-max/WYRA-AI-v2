
package com.wyra.ai

import org.json.JSONArray
import org.json.JSONObject

data class WyraAgentAction(
    val type: String,
    val value: String = "",
    val direction: String = "",
    val duration: Int = 0
)

data class WyraAgentResponse(
    val reply: String,
    val actions: List<WyraAgentAction>
)

object AgentActionParser {

    fun parse(json: String): WyraAgentResponse {
        return try {
            val root = JSONObject(json)

            val reply = root.optString(
                "reply",
                "I couldn't understand that."
            )

            val actionsJson = root.optJSONArray("actions")
                ?: JSONArray()

            val actions = mutableListOf<WyraAgentAction>()

            for (i in 0 until minOf(actionsJson.length(), 5)) {
                val item = actionsJson.optJSONObject(i) ?: continue

                val type = item.optString("type")
                    .trim()
                    .uppercase()

                if (!ActionSafetyManager.isAllowedAction(type)) {
                    continue
                }

                var value = item.optString("value").trim()

                if (value.isEmpty()) {
                    value = item.optString("text").trim()
                }

                if (value.isEmpty()) {
                    value = item.optString("content").trim()
                }

                if (value.isEmpty()) {
                    value = item.optString("message").trim()
                }

                if (value.isEmpty()) {
                    value = item.optString("input").trim()
                }

                val direction = item.optString("direction")
                    .trim()
                    .take(20)

                val duration = item.optInt("duration", 0)
                    .coerceIn(0, 3000)

                actions.add(
                    WyraAgentAction(
                        type = type,
                        value = value.take(300),
                        direction = direction,
                        duration = duration
                    )
                )
            }

            WyraAgentResponse(
                reply = reply,
                actions = actions
            )

        } catch (e: Exception) {
            WyraAgentResponse(
                reply = "I couldn't read the AI response.",
                actions = emptyList()
            )
        }
    }
}
