package com.latesh.jarvis

import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

class AiRouter(private val keys: Keys) {
    data class Keys(
        val groq: String = "",
        val gemini: String = "",
        val openRouter: String = "",
        val geminiModel: String = DEFAULT_GEMINI_MODEL
    )

    data class Result(val text: String, val provider: String, val success: Boolean)

    private data class Provider(
        val name: String,
        val key: String,
        val endpoint: String,
        val model: String,
        val gemini: Boolean = false
    )

    companion object {
        const val DEFAULT_GEMINI_MODEL = "gemini-3.5-flash-lite"
    }

    fun hasAnyKey(): Boolean =
        keys.gemini.isNotBlank() || keys.groq.isNotBlank() || keys.openRouter.isNotBlank()

    fun hasGeminiKey(): Boolean = keys.gemini.isNotBlank()

    fun ask(question: String): Result {
        val instruction = "You are Jarvis Pro, a helpful Android assistant. Reply naturally in Hinglish/Hindi or English matching the user. Be concise and practical."
        return dispatch(instruction, question, maxTokens = 1024)
    }

    fun askAgent(
        goal: String,
        inventoryContext: String,
        screenContext: String,
        lastObservation: String = ""
    ): Result {
        val instruction = """
            You are Jarvis Pro, an autonomous Android AI agent.
            Return ONLY valid JSON (no markdown fences) with this schema:
            {"plan":"short Hinglish explanation of maine is tarah se kaam kiya","actions":[{"action":"..."}]}
            Available actions:
            - {"action":"open_app","app":"app name or package"}
            - {"action":"click_text","text":"button or visible label"}
            - {"action":"type_text","text":"text to type","field":"optional hint","submit":true}
            - {"action":"scroll","direction":"up|down|left|right"}
            - {"action":"swipe","direction":"up|down|left|right"}
            - {"action":"global_action","name":"home|back|recents|notifications|quick_settings|lock_screen|screenshot|power_dialog"}
            - {"action":"torch","mode":"on|off|toggle","duration_ms":0}
            - {"action":"volume","mode":"up|down|mute|unmute|max|set","level":50,"stream":"music|ring|alarm"}
            - {"action":"set_alarm","hour":7,"minute":30,"label":"Wake up"}
            - {"action":"set_timer","seconds":300,"label":"Timer"}
            - {"action":"dial","number":"9876543210"}
            - {"action":"sms","number":"9876543210","body":"message"}
            - {"action":"open_panel","panel":"wifi|internet|bluetooth|display|volume|settings|battery|accessibility|storage|overlay"}
            - {"action":"find_file","query":"filename"}
            - {"action":"run_local_task","task":"time|date|battery|scan_phone|read_screen|list_apps|list_models"}
            - {"action":"reply","text":"direct Hinglish answer for coding/planning/general questions"}
            If the user asks for coding, explanation, or a complex plan without phone UI changes, put the full helpful answer inside {"plan":"Hinglish summary","actions":[{"action":"reply","text":"..."}]}.
            Keep action sequences concise (1 to 6 steps).
        """.trimIndent()

        val userPrompt = buildString {
            append("Goal: ").append(goal).append('\n')
            if (inventoryContext.isNotBlank()) append(inventoryContext).append('\n')
            if (screenContext.isNotBlank()) append(screenContext).append('\n')
            if (lastObservation.isNotBlank()) append("LastObservation: ").append(lastObservation).append('\n')
            append("Respond with JSON only.")
        }

        return dispatch(instruction, userPrompt, maxTokens = 1024)
    }

    private fun dispatch(instruction: String, question: String, maxTokens: Int): Result {
        if (question.isBlank()) return Result("Sawal likhiye.", "Error", false)

        val gModel = keys.geminiModel.trim().ifBlank { DEFAULT_GEMINI_MODEL }
        val providers = listOf(
            Provider(
                name = "Gemini Cloud",
                key = keys.gemini.trim(),
                endpoint = "https://generativelanguage.googleapis.com/v1beta/models/$gModel:generateContent",
                model = gModel,
                gemini = true
            ),
            Provider(
                name = "Groq Cloud",
                key = keys.groq.trim(),
                endpoint = "https://api.groq.com/openai/v1/chat/completions",
                model = "openai/gpt-oss-120b"
            ),
            Provider(
                name = "OpenRouter Cloud",
                key = keys.openRouter.trim(),
                endpoint = "https://openrouter.ai/api/v1/chat/completions",
                model = "openrouter/free"
            )
        )

        var attempted = 0
        var lastError = ""
        for (provider in providers) {
            if (provider.key.isBlank()) continue
            attempted++
            try {
                val answer = request(provider, instruction, question, maxTokens)
                if (answer.isNotBlank()) return Result(answer, provider.name, true)
                lastError = "Empty response"
            } catch (e: Exception) {
                lastError = (e.message ?: "Network error").take(180)
            }
        }

        return if (attempted == 0) {
            Result("Cloud API key set nahi hai. Settings mein optional Gemini API Key daalein.", "No Cloud Key", false)
        } else {
            Result("Cloud AI abhi unavailable hai ($lastError).", "Cloud Error", false)
        }
    }

    private fun request(
        p: Provider,
        instruction: String,
        question: String,
        maxTokens: Int
    ): String {
        val payload = if (p.gemini) {
            JSONObject()
                .put(
                    "systemInstruction",
                    JSONObject().put("parts", JSONArray().put(JSONObject().put("text", instruction)))
                )
                .put(
                    "contents",
                    JSONArray().put(
                        JSONObject()
                            .put("role", "user")
                            .put("parts", JSONArray().put(JSONObject().put("text", question)))
                    )
                )
                .put("generationConfig", JSONObject().put("maxOutputTokens", maxTokens))
        } else {
            JSONObject()
                .put("model", p.model)
                .put(
                    "messages",
                    JSONArray()
                        .put(JSONObject().put("role", "system").put("content", instruction))
                        .put(JSONObject().put("role", "user").put("content", question))
                )
                .put("max_tokens", maxTokens)
        }

        val connection = URL(p.endpoint).openConnection() as HttpURLConnection
        try {
            connection.requestMethod = "POST"
            connection.connectTimeout = 9000
            connection.readTimeout = 25000
            connection.doOutput = true
            connection.setRequestProperty("Content-Type", "application/json; charset=UTF-8")
            if (p.gemini) {
                connection.setRequestProperty("x-goog-api-key", p.key)
            } else {
                connection.setRequestProperty("Authorization", "Bearer ${p.key}")
            }
            connection.outputStream.use { it.write(payload.toString().toByteArray(Charsets.UTF_8)) }

            val status = connection.responseCode
            val stream = if (status in 200..299) connection.inputStream else connection.errorStream
            val raw = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() } ?: ""
            if (status !in 200..299) {
                throw IllegalStateException("${p.name} HTTP $status")
            }

            val json = JSONObject(raw)
            val text = if (p.gemini) {
                val parts = json.optJSONArray("candidates")
                    ?.optJSONObject(0)
                    ?.optJSONObject("content")
                    ?.optJSONArray("parts")
                buildString {
                    if (parts != null) {
                        for (i in 0 until parts.length()) {
                            val part = parts.optJSONObject(i) ?: continue
                            if (!part.optBoolean("thought", false)) {
                                val value = part.optString("text", "")
                                if (value.isNotBlank()) {
                                    if (isNotEmpty()) append('\n')
                                    append(value)
                                }
                            }
                        }
                    }
                }
            } else {
                json.optJSONArray("choices")
                    ?.optJSONObject(0)
                    ?.optJSONObject("message")
                    ?.optString("content", "")
                    .orEmpty()
            }
            return text.trim()
        } finally {
            connection.disconnect()
        }
    }
}
