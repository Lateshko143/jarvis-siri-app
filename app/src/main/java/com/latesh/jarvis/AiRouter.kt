package com.latesh.jarvis

import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

class AiRouter(private val keys: Keys) {
    data class Keys(val groq: String, val gemini: String, val openRouter: String)
    data class Result(val text: String, val provider: String, val success: Boolean)
    private data class Provider(val name: String, val key: String, val endpoint: String, val model: String, val gemini: Boolean = false)

    fun ask(question: String): Result {
        if (question.isBlank()) return Result("Sawal likhiye.", "Error", false)
        val providers = listOf(
            Provider("Groq", keys.groq, "https://api.groq.com/openai/v1/chat/completions", "llama-3.3-70b-versatile"),
            Provider("Gemini", keys.gemini, "https://generativelanguage.googleapis.com/v1beta/models/gemini-2.5-flash-lite:generateContent", "gemini-2.5-flash-lite", true),
            Provider("OpenRouter", keys.openRouter, "https://openrouter.ai/api/v1/chat/completions", "openrouter/free")
        )
        var attempted = 0
        var lastError = ""
        for (provider in providers) {
            if (provider.key.isBlank()) continue
            attempted++
            try {
                val answer = request(provider, question)
                if (answer.isNotBlank()) return Result(answer, provider.name, true)
                lastError = "Empty response"
            } catch (e: Exception) {
                lastError = (e.message ?: "Network error").take(180)
            }
        }
        return if (attempted == 0) Result("Pehle API Keys Settings mein kam se kam ek key save karein.", "Error", false)
        else Result("Abhi AI service available nahi hai. Internet ya API quota check karke dobara try karein. $lastError", "Error", false)
    }

    private fun request(p: Provider, question: String): String {
        val instruction = "You are Jarvis, a helpful Android assistant. Reply naturally in the user's language, preferably Hindi/Hinglish when appropriate. Be accurate and concise."
        val payload = if (p.gemini) JSONObject()
            .put("systemInstruction", JSONObject().put("parts", JSONArray().put(JSONObject().put("text", instruction))))
            .put("contents", JSONArray().put(JSONObject().put("role", "user").put("parts", JSONArray().put(JSONObject().put("text", question)))))
            .put("generationConfig", JSONObject().put("maxOutputTokens", 1024))
        else JSONObject().put("model", p.model)
            .put("messages", JSONArray().put(JSONObject().put("role", "system").put("content", instruction)).put(JSONObject().put("role", "user").put("content", question)))
            .put("max_tokens", 1024)
        val connection = URL(p.endpoint).openConnection() as HttpURLConnection
        try {
            connection.requestMethod = "POST"
            connection.connectTimeout = 8000
            connection.readTimeout = 20000
            connection.doOutput = true
            connection.setRequestProperty("Content-Type", "application/json; charset=UTF-8")
            if (p.gemini) connection.setRequestProperty("x-goog-api-key", p.key.trim())
            else connection.setRequestProperty("Authorization", "Bearer ${p.key.trim()}")
            connection.outputStream.use { it.write(payload.toString().toByteArray(Charsets.UTF_8)) }
            val status = connection.responseCode
            val stream = if (status in 200..299) connection.inputStream else connection.errorStream
            val raw = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() } ?: ""
            if (status !in 200..299) throw IllegalStateException("${p.name} HTTP $status")
            val json = JSONObject(raw)
            val text = if (p.gemini) {
                val parts = json.optJSONArray("candidates")?.optJSONObject(0)?.optJSONObject("content")?.optJSONArray("parts")
                buildString {
                    if (parts != null) for (i in 0 until parts.length()) {
                        val part = parts.optJSONObject(i) ?: continue
                        if (!part.optBoolean("thought", false)) {
                            val value = part.optString("text", "")
                            if (value.isNotBlank()) { if (isNotEmpty()) append('\n'); append(value) }
                        }
                    }
                }
            } else json.optJSONArray("choices")?.optJSONObject(0)?.optJSONObject("message")?.optString("content", "") ?: ""
            return text.trim()
        } finally { connection.disconnect() }
    }
}
