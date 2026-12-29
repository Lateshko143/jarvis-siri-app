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
        val geminiModel: String = DEFAULT_GEMINI_MODEL,
        val enableGoogleSearch: Boolean = true
    )

    data class ChatTurn(
        val role: String, // "user" or "model"
        val text: String
    )

    data class Result(
        val text: String,
        val provider: String,
        val success: Boolean,
        val sources: List<String> = emptyList(),
        val grounded: Boolean = false
    )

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

    fun ask(question: String, history: List<ChatTurn> = emptyList(), useSearch: Boolean = keys.enableGoogleSearch): Result {
        val instruction = "You are Jarvis Pro (Autonomous Life OS), a smart Indian Android assistant. " +
            "Reply naturally in Hinglish/Hindi or English matching the user. Be accurate, warm, and concise."
        return dispatch(instruction, question, history, maxTokens = 1200, useSearch = useSearch)
    }

    fun askAgent(
        goal: String,
        inventoryContext: String,
        screenContext: String,
        lifeContext: String = "",
        history: List<ChatTurn> = emptyList(),
        lastObservation: String = ""
    ): Result {
        val instruction = """
            You are Jarvis Pro v2.0 (Autonomous Life OS), an intelligent Android AI agent.
            Understand follow-up questions using conversation history.
            For live facts (share market, trade, news, weather, cricket score, latest events), use Google Search grounding when available.
            For short high-level goals like "resume bana", "market check", "morning briefing", break it into a clear 3-5 step plan.
            Return ONLY valid JSON (no markdown code fences) with this exact schema:
            {"plan":"short Hinglish summary explaining maine kya aur kaise kiya","actions":[{"action":"..."}]}
            Available actions:
            - {"action":"open_app","app":"app name or package"}
            - {"action":"open_url","url":"https://..."}
            - {"action":"delay","ms":700}
            - {"action":"click_text","text":"visible label or button"}
            - {"action":"type_text","text":"value","field":"optional hint","submit":false}
            - {"action":"press_enter"}
            - {"action":"scroll","direction":"up|down|left|right"}
            - {"action":"swipe","direction":"up|down|left|right"}
            - {"action":"global_action","name":"home|back|recents|notifications|quick_settings|lock_screen|screenshot|power_dialog"}
            - {"action":"torch","mode":"on|off|toggle","duration_ms":0}
            - {"action":"volume","mode":"up|down|mute|unmute|max|set","level":50,"stream":"music|ring|alarm"}
            - {"action":"set_alarm","hour":7,"minute":30,"label":"Wake up"}
            - {"action":"set_timer","seconds":300,"label":"Timer"}
            - {"action":"dial","number":"9876543210"}
            - {"action":"sms","number":"9876543210","body":"msg"}
            - {"action":"open_panel","panel":"wifi|internet|bluetooth|display|volume|settings|battery|accessibility|storage|overlay"}
            - {"action":"find_file","query":"filename"}
            - {"action":"create_pdf","title":"Document Title","content":"well-structured text with headings:","filename":"name.pdf","share":false}
            - {"action":"read_file_summary","path":"/sdcard/..."}
            - {"action":"create_image_prompt","prompt":"detailed visual prompt"}
            - {"action":"open_media_tool","tool":"camera|video|gallery|audio"}
            - {"action":"save_memory","key":"short_key","content":"fact to remember","category":"note|habit|birthday|deadline|routine"}
            - {"action":"get_memory","query":"keyword"}
            - {"action":"add_task","title":"task text","due":"Today","priority":"high|normal"}
            - {"action":"list_tasks"}
            - {"action":"complete_task","query":"id or title"}
            - {"action":"check_link","url":"https://..."}
            - {"action":"emergency_sos"}
            - {"action":"morning_briefing"}
            - {"action":"run_local_task","task":"time|date|battery|scan_phone|read_screen|list_apps|list_models"}
            - {"action":"reply","text":"direct Hinglish answer for conversation, live info, coding, explanations"}
            IMPORTANT: Never return raw action lists as plain text. If answering a question ("tum kon ho", explanations, market/news, coding), put the full helpful answer inside {"plan":"...","actions":[{"action":"reply","text":"..."}]}.
        """.trimIndent()

        val userPrompt = buildString {
            append("Goal: ").append(goal).append('\n')
            if (lifeContext.isNotBlank()) append(lifeContext).append('\n')
            if (inventoryContext.isNotBlank()) append(inventoryContext).append('\n')
            if (screenContext.isNotBlank()) append(screenContext).append('\n')
            if (lastObservation.isNotBlank()) append("LastObservation: ").append(lastObservation).append('\n')
            append("Respond with valid JSON only.")
        }

        return dispatch(
            instruction = instruction,
            question = userPrompt,
            history = history,
            maxTokens = 1400,
            useSearch = keys.enableGoogleSearch
        )
    }

    private fun dispatch(
        instruction: String,
        question: String,
        history: List<ChatTurn>,
        maxTokens: Int,
        useSearch: Boolean
    ): Result {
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
                val res = request(provider, instruction, question, history, maxTokens, useSearch)
                if (res.text.isNotBlank()) return res
                lastError = "Empty response"
            } catch (e: Exception) {
                // Graceful fallback: retry Gemini once without google_search tool if HTTP 400
                if (provider.gemini && useSearch && (e.message?.contains("400") == true)) {
                    try {
                        val fallbackRes = request(provider, instruction, question, history, maxTokens, false)
                        if (fallbackRes.text.isNotBlank()) return fallbackRes
                    } catch (e2: Exception) {
                        lastError = (e2.message ?: "Network error").take(180)
                    }
                } else {
                    lastError = (e.message ?: "Network error").take(180)
                }
            }
        }

        return if (attempted == 0) {
            Result("Cloud API key set nahi hai. ⚙ Settings mein optional Gemini API Key daalein.", "No Cloud Key", false)
        } else {
            Result("Cloud AI abhi unavailable hai ($lastError).", "Cloud Error", false)
        }
    }

    private fun request(
        p: Provider,
        instruction: String,
        question: String,
        history: List<ChatTurn>,
        maxTokens: Int,
        useSearch: Boolean
    ): Result {
        val recentHistory = history.takeLast(8)
        val payload = if (p.gemini) {
            val contents = JSONArray()
            for (turn in recentHistory) {
                val role = if (turn.role == "model") "model" else "user"
                contents.put(
                    JSONObject()
                        .put("role", role)
                        .put("parts", JSONArray().put(JSONObject().put("text", turn.text.take(600))))
                )
            }
            contents.put(
                JSONObject()
                    .put("role", "user")
                    .put("parts", JSONArray().put(JSONObject().put("text", question)))
            )

            JSONObject().apply {
                put(
                    "systemInstruction",
                    JSONObject().put("parts", JSONArray().put(JSONObject().put("text", instruction)))
                )
                put("contents", contents)
                put("generationConfig", JSONObject().put("maxOutputTokens", maxTokens))
                if (useSearch) {
                    put("tools", JSONArray().put(JSONObject().put("google_search", JSONObject())))
                }
            }
        } else {
            val messages = JSONArray()
                .put(JSONObject().put("role", "system").put("content", instruction))
            for (turn in recentHistory) {
                val role = if (turn.role == "model") "assistant" else "user"
                messages.put(JSONObject().put("role", role).put("content", turn.text.take(600)))
            }
            messages.put(JSONObject().put("role", "user").put("content", question))
            JSONObject()
                .put("model", p.model)
                .put("messages", messages)
                .put("max_tokens", maxTokens)
        }

        val connection = URL(p.endpoint).openConnection() as HttpURLConnection
        try {
            connection.requestMethod = "POST"
            connection.connectTimeout = 10000
            connection.readTimeout = 30000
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
            val sources = mutableListOf<String>()
            var grounded = false

            val text = if (p.gemini) {
                val candidate = json.optJSONArray("candidates")?.optJSONObject(0)
                val groundingMeta = candidate?.optJSONObject("groundingMetadata")
                val chunks = groundingMeta?.optJSONArray("groundingChunks")
                if (chunks != null && chunks.length() > 0) {
                    grounded = true
                    for (i in 0 until minOf(chunks.length(), 4)) {
                        val web = chunks.optJSONObject(i)?.optJSONObject("web") ?: continue
                        val title = web.optString("title", "").trim()
                        val uri = web.optString("uri", "").trim()
                        if (uri.isNotEmpty()) {
                            sources.add(if (title.isNotEmpty()) "$title: $uri" else uri)
                        }
                    }
                }

                val parts = candidate?.optJSONObject("content")?.optJSONArray("parts")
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

            return Result(
                text = text.trim(),
                provider = if (grounded) "${p.name} • Live Web" else p.name,
                success = true,
                sources = sources,
                grounded = grounded
            )
        } finally {
            connection.disconnect()
        }
    }
}
