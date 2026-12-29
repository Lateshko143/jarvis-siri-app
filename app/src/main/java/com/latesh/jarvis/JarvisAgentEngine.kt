package com.latesh.jarvis

import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.Uri
import android.os.BatteryManager
import android.os.Environment
import android.os.StatFs
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.URLEncoder
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.CopyOnWriteArrayList

class JarvisAgentEngine(context: Context) {

    data class ActionCommand(
        val action: String,
        val params: JSONObject
    )

    data class ActionResult(
        val ok: Boolean,
        val message: String,
        val healed: Boolean = false,
        val needsAccessibility: Boolean = false,
        val trace: String = ""
    )

    data class ParsedPlan(
        val plan: String,
        val actions: List<ActionCommand>
    )

    data class PendingConfirmation(
        val reason: String,
        val currentAction: ActionCommand,
        val remainingActions: List<ActionCommand>,
        val plan: String,
        val sourceLabel: String
    )

    data class DebugLogEntry(
        val id: Long,
        val time: String,
        val action: String,
        val paramsJson: String,
        val ok: Boolean,
        val detail: String,
        val retryTrace: String
    )

    data class AgentOutcome(
        val ok: Boolean,
        val provider: String,
        val body: String,
        val speakText: String,
        val healed: Boolean = false,
        val sources: List<String> = emptyList(),
        val pendingConfirmation: PendingConfirmation? = null
    )

    private val appCtx = context.applicationContext
    val cache = LocalMemoryCache(appCtx)
    val inventory = PhoneInventoryScanner(appCtx)
    val hardware = HardwareController(appCtx)
    val creator = CreatorSuite(appCtx)
    private val prefs = appCtx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    private val chatHistory = CopyOnWriteArrayList<AiRouter.ChatTurn>()
    val debugLogs = CopyOnWriteArrayList<DebugLogEntry>()

    companion object {
        const val PREFS_NAME = "jarvis_local_cfg"
        const val KEY_MODEL_PATH = "model_path"
        const val KEY_GEMINI_API_KEY = "gemini_api_key"
        const val KEY_GEMINI_MODEL = "gemini_model"
        const val KEY_USE_GOOGLE_SEARCH = "use_google_search"
        const val KEY_EMERGENCY_NUMBER = "emergency_number"
        private const val MAX_AUTONOMOUS_STEPS = 5
        private const val MAX_HISTORY_TURNS = 8
        private const val MAX_DEBUG_LOGS = 40

        @Volatile
        var modelLoaded: Boolean = false

        @Volatile
        private var sharedInstance: JarvisAgentEngine? = null

        fun get(context: Context): JarvisAgentEngine {
            return sharedInstance ?: synchronized(this) {
                sharedInstance ?: JarvisAgentEngine(context).also { sharedInstance = it }
            }
        }
    }

    fun getGeminiApiKey(): String = prefs.getString(KEY_GEMINI_API_KEY, "").orEmpty().trim()

    fun getGeminiModel(): String =
        prefs.getString(KEY_GEMINI_MODEL, AiRouter.DEFAULT_GEMINI_MODEL).orEmpty()
            .ifBlank { AiRouter.DEFAULT_GEMINI_MODEL }

    fun getSavedModelPath(): String = prefs.getString(KEY_MODEL_PATH, "").orEmpty().trim()

    fun isGoogleSearchEnabled(): Boolean = prefs.getBoolean(KEY_USE_GOOGLE_SEARCH, true)

    fun getEmergencyNumber(): String = prefs.getString(KEY_EMERGENCY_NUMBER, "").orEmpty().trim()

    fun saveSettings(
        modelPath: String,
        geminiKey: String,
        geminiModel: String,
        useGoogleSearch: Boolean,
        emergencyNumber: String
    ) {
        prefs.edit()
            .putString(KEY_MODEL_PATH, modelPath.trim())
            .putString(KEY_GEMINI_API_KEY, geminiKey.trim())
            .putString(KEY_GEMINI_MODEL, geminiModel.trim().ifBlank { AiRouter.DEFAULT_GEMINI_MODEL })
            .putBoolean(KEY_USE_GOOGLE_SEARCH, useGoogleSearch)
            .putString(KEY_EMERGENCY_NUMBER, emergencyNumber.trim())
            .apply()
    }

    fun hasCloudBrain(): Boolean = getGeminiApiKey().isNotBlank()

    fun clearHistory() {
        chatHistory.clear()
        debugLogs.clear()
    }

    private fun recordTurn(role: String, text: String) {
        val clean = text.trim().take(650)
        if (clean.isEmpty()) return
        chatHistory.add(AiRouter.ChatTurn(role, clean))
        while (chatHistory.size > MAX_HISTORY_TURNS) {
            chatHistory.removeAt(0)
        }
    }

    private fun recordLog(cmd: ActionCommand, res: ActionResult) {
        val ts = SimpleDateFormat("HH:mm:ss", Locale.getDefault()).format(Date())
        debugLogs.add(
            0,
            DebugLogEntry(
                id = System.currentTimeMillis(),
                time = ts,
                action = cmd.action,
                paramsJson = cmd.params.toString(),
                ok = res.ok,
                detail = res.message,
                retryTrace = res.trace
            )
        )
        while (debugLogs.size > MAX_DEBUG_LOGS) {
            debugLogs.removeAt(debugLogs.size - 1)
        }
    }

    fun retryDebugEntry(entry: DebugLogEntry): AgentOutcome {
        val params = try {
            JSONObject(entry.paramsJson)
        } catch (_: Exception) {
            JSONObject()
        }
        val cmd = ActionCommand(entry.action, params)
        val res = executeWithSelfHealing(cmd)
        recordLog(cmd, res)
        val suffix = if (res.trace.isNotBlank()) "\n   ↳ Retry: ${res.trace}" else ""
        return AgentOutcome(
            ok = res.ok,
            provider = if (res.healed) "Retry • Self-Heal" else "Manual Retry",
            body = "[${cmd.action}] ${res.message}$suffix",
            speakText = res.message,
            healed = res.healed
        )
    }

    fun loadLocalModel(path: String): Boolean {
        val ok = try {
            val file = File(path)
            if (file.exists() && file.canRead()) LlamaEngine.loadModel(path) else false
        } catch (_: Exception) {
            false
        }
        modelLoaded = ok
        return ok
    }

    fun resumePendingConfirmation(
        pending: PendingConfirmation,
        allowSensitive: Boolean,
        onProgress: (String, List<String>) -> Unit = { _, _ -> }
    ): AgentOutcome {
        if (!allowSensitive) {
            return AgentOutcome(
                ok = false,
                provider = "Safe Mode",
                body = "Action cancelled by user (${pending.reason}).",
                speakText = "Theek hai, action cancel kar diya."
            )
        }
        val actions = listOf(pending.currentAction) + pending.remainingActions
        return executeBatch(
            parsed = ParsedPlan(pending.plan, actions),
            sourceLabel = "${pending.sourceLabel} (Confirmed)",
            onProgress = onProgress,
            bypassFirstSafetyCheck = true
        )
    }

    fun processCommand(
        rawInput: String,
        onProgress: (status: String, lines: List<String>) -> Unit = { _, _ -> }
    ): AgentOutcome {
        val userInput = rawInput.trim()
        if (userInput.isEmpty()) {
            return AgentOutcome(false, "Input", "Command ya sawal likhiye.", "")
        }

        val outcome = routeCommand(userInput, onProgress)
        recordTurn("user", userInput)
        recordTurn("model", outcome.body)
        return outcome
    }

    private fun routeCommand(
        userInput: String,
        onProgress: (String, List<String>) -> Unit
    ): AgentOutcome {
        // 1. Direct structured JSON plan/action
        val directPlan = parseJsonPlan(userInput)
        if (directPlan.actions.isNotEmpty()) {
            onProgress("Executing JSON chain…", emptyList())
            return executeBatch(directPlan, "JSON Action", onProgress)
        }

        // 2. STRICT Short Local Command Check (<= 6 words & NOT conversational/question!)
        val strictLocal = parseStrictLocalCommand(userInput)
        if (strictLocal != null) {
            onProgress("Running local control…", emptyList())
            return executeBatch(ParsedPlan("", listOf(strictLocal)), "Local Engine", onProgress)
        }

        val cloudAvailable = hasCloudBrain()
        val shouldPreferCloud = isQuestionOrConversational(userInput) || isHeavyOrLiveIntent(userInput)

        // 3. Route questions, conversational prompts, live web queries, or >6 word commands to Gemini Cloud
        if (shouldPreferCloud && cloudAvailable) {
            onProgress("Gemini Cloud Brain thinking…", listOf("Smart Router: Cloud Brain (history + Live Web) selected."))
            val cloud = runCloudPlanner(userInput, "Gemini Cloud", onProgress)
            if (cloud != null) return cloud
        }

        // 4. Local Q&A cache hit (only if not live/realtime query)
        if (!isLiveRealtimeQuery(userInput)) {
            val hit = try {
                cache.find(userInput)
            } catch (_: Exception) {
                null
            }
            if (hit != null && !isBrokenOrRawOutput(hit.answer)) {
                return AgentOutcome(
                    ok = true,
                    provider = "Local Cache",
                    body = hit.answer,
                    speakText = hit.answer
                )
            }
        }

        // 5. Offline LlamaEngine if loaded (with automatic Gemini Cloud fallback if raw/broken output!)
        if (modelLoaded) {
            val llamaOutcome = runLlamaAutonomousLoop(userInput, onProgress)
            if (llamaOutcome.ok && !isBrokenOrRawOutput(llamaOutcome.body)) {
                return llamaOutcome
            }
            if (cloudAvailable) {
                onProgress(
                    "Rerouting to Gemini Cloud…",
                    listOf("Offline LLM ne raw/incomplete jawab diya — Gemini Cloud par reroute kar raha hoon…")
                )
                val cloud = runCloudPlanner(userInput, "Gemini Fallback", onProgress)
                if (cloud != null) return cloud
            }
            return llamaOutcome
        }

        // 6. Direct Gemini Cloud fallback when no offline .gguf model is loaded
        if (cloudAvailable) {
            onProgress("Gemini Cloud Brain thinking…", emptyList())
            val cloud = runCloudPlanner(userInput, "Gemini Cloud", onProgress)
            if (cloud != null) return cloud
        }

        // 7. Special offline fallbacks for common intents even without a Cloud key
        val q = userInput.lowercase(Locale.ROOT)
        if ("morning briefing" in q || "briefing" in q) {
            return buildMorningBriefingOutcome(includeCloudHeadline = false)
        }

        val hint = buildString {
            append("Yeh conversational/complex command hai, aur abhi Cloud AI key set nahi hai.\n")
            append("• ⚙ Settings mein optional Gemini API Key daalein taaki live search, follow-up chat, intent planner, aur PDF content automatic kaam karein.\n")
            append("• Ya direct short commands try karein: \"torch 2 sec\", \"volume 50%\", \"screenshot\", \"battery\", \"wifi panel\", \"youtube kholo\", \"tasks\", \"morning briefing\".")
        }
        return AgentOutcome(false, "No Brain", hint, "Settings mein Gemini API key ya local model set karein.")
    }

    private fun isQuestionOrConversational(raw: String): Boolean {
        val q = raw.lowercase(Locale.ROOT).trim()
        val words = q.split(Regex("\\s+")).filter { it.isNotBlank() }
        if (words.size > 6) return true
        if (q.contains('?')) return true

        val questionMarkers = listOf(
            "tum kon", "tum kaun", "kaun ho", "kon ho", "who are you", "what are you",
            "batao", "bata", "kaise", "kyun", "kyo", "kya hai", "kya ho", "detail",
            "samjhao", "explain", "plan", "why", "how", "what", "when", "where",
            "tell me", "kaisa", "kitna", "suggest", "idea", "matlab", "difference"
        )
        return questionMarkers.any { q.contains(it) }
    }

    private fun isLiveRealtimeQuery(raw: String): Boolean {
        val q = raw.lowercase(Locale.ROOT)
        val liveMarkers = listOf(
            "market", "nifty", "sensex", "stock", "share", "trade", "trading", "crypto",
            "bitcoin", "news", "headline", "weather", "mausam", "cricket", "score", "match",
            "live", "today", "aaj", "latest", "price", "rate", "gold", "dollar", "breaking"
        )
        return liveMarkers.any { it in q }
    }

    private fun isHeavyOrLiveIntent(raw: String): Boolean {
        if (isLiveRealtimeQuery(raw)) return true
        val q = raw.lowercase(Locale.ROOT)
        val heavyKeywords = listOf(
            "code", "coding", "python", "kotlin", "java", "script", "debug", "sql",
            "resume", "biodata", "letter", "pdf", "essay", "email", "draft", "report",
            "morning briefing", "briefing", "form fill", "summarize", "compare",
            "translate", "workflow", "image prompt", "aur", "phir", "then"
        )
        return heavyKeywords.any { it in q }
    }

    private fun isBrokenOrRawOutput(text: String): Boolean {
        val t = text.trim()
        if (t.length < 2) return true
        val lower = t.lowercase(Locale.ROOT)
        if (lower.contains("decode error") || lower.contains("model load nahi")) return true
        // Catch leaked raw action lists from small local LLMs
        if (lower.contains("actions:") && (lower.contains("open_app(") || lower.contains("click_text("))) return true
        if (lower.contains("open_app(") || lower.contains("global_action(") || lower.contains("type_text(")) return true
        // Unbalanced JSON braces
        val openBraces = t.count { it == '{' }
        val closeBraces = t.count { it == '}' }
        if (openBraces > 0 && openBraces != closeBraces) return true
        return false
    }

    private fun runCloudPlanner(
        goal: String,
        providerLabel: String,
        onProgress: (String, List<String>) -> Unit
    ): AgentOutcome? {
        val router = AiRouter(
            AiRouter.Keys(
                gemini = getGeminiApiKey(),
                geminiModel = getGeminiModel(),
                enableGoogleSearch = isGoogleSearchEnabled()
            )
        )
        val invCtx = inventory.buildCompactPromptContext(goal)
        val screenCtx = JarvisAccessibilityService.instance?.getCompactScreenContext(360)
            ?: "Screen: accessibility off"
        val lifeCtx = cache.buildLifeContext(280)

        val result = router.askAgent(
            goal = goal,
            inventoryContext = invCtx,
            screenContext = screenCtx,
            lifeContext = lifeCtx,
            history = chatHistory.toList()
        )
        if (!result.success) {
            return AgentOutcome(
                ok = false,
                provider = result.provider,
                body = result.text,
                speakText = "Cloud AI abhi unavailable hai."
            )
        }

        val parsed = parseJsonPlan(result.text)
        val effectiveLabel = if (result.grounded) "$providerLabel • Live Web" else providerLabel

        if (parsed.actions.isEmpty()) {
            val formattedBody = appendSources(result.text, result.sources)
            if (!isLiveRealtimeQuery(goal)) {
                try {
                    cache.save(goal, formattedBody, effectiveLabel)
                } catch (_: Exception) {
                }
            }
            return AgentOutcome(
                ok = true,
                provider = effectiveLabel,
                body = formattedBody,
                speakText = result.text.take(280),
                sources = result.sources
            )
        }

        val batch = executeBatch(parsed, effectiveLabel, onProgress)
        return batch.copy(
            body = appendSources(batch.body, result.sources),
            sources = result.sources
        )
    }

    private fun appendSources(body: String, sources: List<String>): String {
        if (sources.isEmpty()) return body
        return body + "\n\nSources:\n" + sources.joinToString("\n") { "• $it" }
    }

    private fun runLlamaAutonomousLoop(
        userInput: String,
        onProgress: (String, List<String>) -> Unit
    ): AgentOutcome {
        val logLines = mutableListOf<String>()
        var lastObservation = ""
        var finalSpeak = ""
        var overallOk = true
        var anyHealed = false
        val executedHistory = mutableSetOf<String>()

        for (step in 1..MAX_AUTONOMOUS_STEPS) {
            val prompt = buildLlamaPrompt(userInput, step, lastObservation)
            onProgress("Offline LLM step $step/$MAX_AUTONOMOUS_STEPS…", logLines.toList())

            val raw = try {
                LlamaEngine.generate(prompt).trim()
            } catch (e: Exception) {
                overallOk = false
                logLines.add("Step $step Error: ${e.message}")
                break
            }

            if (isBrokenOrRawOutput(raw)) {
                overallOk = false
                logLines.add("Offline model output unclear.")
                break
            }

            val parsed = parseJsonPlan(raw)
            if (parsed.actions.isEmpty()) {
                logLines.add(raw)
                finalSpeak = raw
                try {
                    cache.save(userInput, raw, "Offline Llama")
                } catch (_: Exception) {
                }
                break
            }

            if (parsed.plan.isNotBlank()) logLines.add("Plan: ${parsed.plan}")

            var stopLoop = false
            for ((idx, cmd) in parsed.actions.withIndex()) {
                if (cmd.action in setOf("reply", "done", "speak")) {
                    val replyMsg = cmd.params.optString(
                        "text",
                        cmd.params.optString("message", cmd.params.optString("reply", "Done."))
                    )
                    logLines.add(replyMsg)
                    finalSpeak = replyMsg
                    stopLoop = true
                    break
                }

                // Safe Assisted Mode check
                if (isSensitiveUiAction(cmd.action)) {
                    val reason = JarvisAccessibilityService.instance?.detectSensitiveScreenReason()
                    if (reason != null) {
                        val remaining = parsed.actions.drop(idx + 1)
                        return AgentOutcome(
                            ok = true,
                            provider = "Safe Mode Paused",
                            body = "🛡 Safety Pause: $reason\nPending action: ${cmd.action} ${cmd.params}",
                            speakText = "Banking ya sensitive screen detected. Kripya confirm karein.",
                            pendingConfirmation = PendingConfirmation(
                                reason = reason,
                                currentAction = cmd,
                                remainingActions = remaining,
                                plan = parsed.plan,
                                sourceLabel = "Offline Llama"
                            )
                        )
                    }
                }

                val sig = "${cmd.action}:${cmd.params}"
                if (!executedHistory.add(sig) && cmd.action != "scroll" && cmd.action != "delay") {
                    logLines.add("Loop guard: repeated '${cmd.action}' skipped.")
                    stopLoop = true
                    break
                }

                val res = executeWithSelfHealing(cmd)
                recordLog(cmd, res)
                if (res.healed) anyHealed = true
                val detail = if (res.trace.isNotBlank()) " (${res.trace})" else ""
                logLines.add("Step $step [${cmd.action}]: ${res.message}$detail")
                lastObservation = res.message
                finalSpeak = res.message
                onProgress("Running step $step…", logLines.toList())

                if (!res.ok) {
                    overallOk = false
                    if (res.needsAccessibility) {
                        stopLoop = true
                        break
                    }
                } else if (cmd.params.optBoolean("done", false)) {
                    stopLoop = true
                    break
                } else {
                    sleepQuietly(if (cmd.action == "open_app") 750L else 420L)
                }
            }
            if (stopLoop) break
        }

        val body = logLines.joinToString("\n").ifBlank { "Koi action execute nahi hua." }
        return AgentOutcome(
            ok = overallOk,
            provider = if (anyHealed) "Offline Llama • Self-Heal" else "Offline Llama",
            body = body,
            speakText = finalSpeak,
            healed = anyHealed
        )
    }

    private fun executeBatch(
        parsed: ParsedPlan,
        sourceLabel: String,
        onProgress: (String, List<String>) -> Unit,
        bypassFirstSafetyCheck: Boolean = false
    ): AgentOutcome {
        val logLines = mutableListOf<String>()
        var overallOk = true
        var anyHealed = false
        var lastSpeak = ""

        if (parsed.plan.isNotBlank()) {
            logLines.add("Plan: ${parsed.plan}")
        }

        val total = parsed.actions.size
        for ((idx, cmd) in parsed.actions.withIndex()) {
            if (cmd.action in setOf("reply", "done", "speak")) {
                val msg = cmd.params.optString(
                    "text",
                    cmd.params.optString("message", cmd.params.optString("reply", "Done."))
                )
                logLines.add(msg)
                lastSpeak = msg
                continue
            }

            // Safe Assisted Mode: pause on banking/UPI/OTP/password/payment screens
            if (!(bypassFirstSafetyCheck && idx == 0) && isSensitiveUiAction(cmd.action)) {
                val reason = JarvisAccessibilityService.instance?.detectSensitiveScreenReason()
                if (reason != null) {
                    val remaining = parsed.actions.drop(idx + 1)
                    logLines.add("🛡 Safe Assisted Mode paused: $reason")
                    return AgentOutcome(
                        ok = true,
                        provider = "Safe Mode Paused",
                        body = logLines.joinToString("\n") +
                            "\nPending: [${cmd.action}] ${cmd.params}",
                        speakText = "Sensitive screen detected. Kripya pehle confirm karein.",
                        pendingConfirmation = PendingConfirmation(
                            reason = reason,
                            currentAction = cmd,
                            remainingActions = remaining,
                            plan = parsed.plan,
                            sourceLabel = sourceLabel
                        )
                    )
                }
            }

            onProgress("Step ${idx + 1}/$total: ${cmd.action}…", logLines.toList())
            val res = executeWithSelfHealing(cmd)
            recordLog(cmd, res)
            if (res.healed) anyHealed = true

            val stepPrefix = if (total > 1) "${idx + 1}. [${cmd.action}] " else ""
            val traceSuffix = if (res.trace.isNotBlank()) "\n   ↳ Retry: ${res.trace}" else ""
            logLines.add("$stepPrefix${res.message}$traceSuffix")
            lastSpeak = res.message

            if (!res.ok) {
                overallOk = false
                if (res.needsAccessibility) break
            } else if (idx < total - 1 && cmd.action != "delay") {
                sleepQuietly(if (cmd.action == "open_app") 750L else 420L)
            }
        }

        val provider = if (anyHealed) "$sourceLabel • Self-Heal" else sourceLabel
        return AgentOutcome(
            ok = overallOk,
            provider = provider,
            body = logLines.joinToString("\n").ifBlank { "Done." },
            speakText = if (parsed.plan.isNotBlank() && total > 1) parsed.plan else lastSpeak,
            healed = anyHealed
        )
    }

    private fun isSensitiveUiAction(action: String): Boolean {
        return action in setOf("click_text", "type_text", "press_enter")
    }

    private fun executeWithSelfHealing(cmd: ActionCommand): ActionResult {
        return when (cmd.action) {
            "open_app" -> selfHealingOpenApp(cmd.params)
            "click_text" -> selfHealingClick(cmd.params)
            "type_text" -> selfHealingType(cmd.params)
            "scroll", "swipe" -> selfHealingScroll(cmd.action, cmd.params)
            "press_enter" -> selfHealingPressEnter()
            else -> executeSingleAction(cmd)
        }
    }

    private fun selfHealingOpenApp(p: JSONObject): ActionResult {
        val target = p.optString("app", p.optString("name", p.optString("package", p.optString("target", "")))).trim()
        if (target.isEmpty()) return ActionResult(false, "App ka naam missing hai.")

        val first = openAppSmart(target)
        if (first.ok) return first

        inventory.scanApps()
        val retry = openAppSmart(target)
        if (retry.ok) {
            return retry.copy(healed = true, trace = "cache miss -> live app rescan -> opened")
        }

        // Optional web fallback if requested
        if (p.optBoolean("web_fallback", false)) {
            val encoded = URLEncoder.encode(target, "UTF-8")
            val webRes = openUrl("https://www.google.com/search?q=$encoded")
            if (webRes.ok) {
                return webRes.copy(healed = true, trace = "app missing -> Chrome web fallback")
            }
        }
        return retry.copy(trace = "cache + live app rescan failed")
    }

    private fun selfHealingClick(p: JSONObject): ActionResult {
        val text = p.optString("text", p.optString("target", p.optString("label", ""))).trim()
        if (text.isEmpty()) return ActionResult(false, "Click text missing hai.")

        val service = JarvisAccessibilityService.instance
            ?: return ActionResult(
                false,
                "Accessibility Service OFF hai. Access chip se ON karein.",
                needsAccessibility = true
            )

        val tries = mutableListOf<String>()
        if (service.clickByText(text)) return ActionResult(true, "'$text' par click kar diya.")
        tries.add("direct miss")

        sleepQuietly(300L)
        if (service.clickByFuzzyText(text)) {
            tries.add("fuzzy hit")
            return ActionResult(true, "'$text' par smart match se click kar diya.", healed = true, trace = tries.joinToString(" -> "))
        }
        tries.add("fuzzy miss")

        var scrolledDown = 0
        for (i in 1..2) {
            if (!service.scroll("down")) break
            scrolledDown++
            sleepQuietly(480L)
            if (service.clickByText(text) || service.clickByFuzzyText(text)) {
                tries.add("scroll down x$scrolledDown hit")
                return ActionResult(true, "'$text' ko scroll karke click kar diya.", healed = true, trace = tries.joinToString(" -> "))
            }
        }

        if (scrolledDown > 0) {
            repeat(scrolledDown) {
                service.scroll("up")
                sleepQuietly(250L)
            }
            tries.add("scroll restored")
        }

        if (p.optBoolean("web_fallback", false)) {
            val encoded = URLEncoder.encode(text, "UTF-8")
            val webRes = openUrl("https://www.google.com/search?q=$encoded")
            if (webRes.ok) {
                tries.add("web fallback")
                return webRes.copy(healed = true, trace = tries.joinToString(" -> "))
            }
        }

        return ActionResult(false, "Screen par '$text' nahi mila.", trace = tries.joinToString(" -> "))
    }

    private fun selfHealingType(p: JSONObject): ActionResult {
        val text = p.optString("text", p.optString("value", "")).trim()
        val field = p.optString("field", p.optString("hint", "")).ifBlank { null }
        val submit = p.optBoolean("submit", false)
        if (text.isEmpty()) return ActionResult(false, "Type text missing hai.")

        val service = JarvisAccessibilityService.instance
            ?: return ActionResult(
                false,
                "Accessibility Service OFF hai. Access chip se ON karein.",
                needsAccessibility = true
            )

        if (service.typeText(text, field, submit)) {
            return ActionResult(true, "'$text' type kar diya${if (submit) " aur submit kiya." else "."}")
        }

        val candidates = buildList {
            if (!field.isNullOrBlank()) add(field)
            add("search")
            add("message")
            add("type")
        }
        for (c in candidates) {
            if (service.clickByText(c)) {
                sleepQuietly(450L)
                if (service.typeText(text, null, submit)) {
                    return ActionResult(
                        true,
                        "'$c' box kholkar '$text' type kar diya.",
                        healed = true,
                        trace = "direct miss -> clicked '$c' -> typed"
                    )
                }
            }
        }

        return ActionResult(false, "Input box nahi mila.", trace = "tried tapping search/message/type")
    }

    private fun selfHealingScroll(action: String, p: JSONObject): ActionResult {
        val dir = p.optString("direction", p.optString("dir", p.optString("target", "down")))
        val service = JarvisAccessibilityService.instance
            ?: return ActionResult(
                false,
                "Accessibility Service OFF hai. Access chip se ON karein.",
                needsAccessibility = true
            )

        val ok = if (action == "swipe") service.swipe(dir) else service.scroll(dir)
        if (ok) return ActionResult(true, "$dir direction mein $action kar diya.")

        sleepQuietly(240L)
        val retry = service.scroll(dir)
        return if (retry) {
            ActionResult(true, "$dir alternate scroll execute hua.", healed = true, trace = "gesture fail -> scroll fallback")
        } else {
            ActionResult(false, "$dir $action fail hua.", trace = "gesture + scroll fallback failed")
        }
    }

    private fun selfHealingPressEnter(): ActionResult {
        val service = JarvisAccessibilityService.instance
            ?: return ActionResult(
                false,
                "Accessibility Service OFF hai. Access chip se ON karein.",
                needsAccessibility = true
            )
        return if (service.pressEnterOrSubmit()) {
            ActionResult(true, "Enter/Submit press kar diya.")
        } else {
            ActionResult(false, "Submit/Enter button nahi mila.", trace = "ACTION_IME_ENTER + button scan miss")
        }
    }

    private fun executeSingleAction(cmd: ActionCommand): ActionResult {
        val p = cmd.params
        return when (cmd.action) {
            "delay", "wait" -> {
                val ms = p.optLong("ms", p.optLong("duration_ms", 600L)).coerceIn(100L, 10_000L)
                sleepQuietly(ms)
                ActionResult(true, "${ms}ms wait complete.")
            }

            "open_url" -> openUrl(p.optString("url", p.optString("target", "")))

            "global_action" -> {
                val name = p.optString("name", p.optString("action_name", p.optString("target", ""))).trim()
                if (name.isEmpty()) return ActionResult(false, "Global action name missing hai.")
                val service = JarvisAccessibilityService.instance
                    ?: return ActionResult(
                        false,
                        "Accessibility Service OFF hai. Access chip se ON karein.",
                        needsAccessibility = true
                    )
                val ok = service.performGlobalActionByName(name)
                if (ok) ActionResult(true, "Global action '$name' execute ho gaya.")
                else ActionResult(false, "Global action '$name' fail hua.")
            }

            "torch", "flashlight" -> {
                val mode = p.optString("mode", p.optString("state", "toggle"))
                val durationMs = when {
                    p.has("duration_ms") -> p.optLong("duration_ms", 0L)
                    p.has("duration_sec") -> (p.optDouble("duration_sec", 0.0) * 1000.0).toLong()
                    p.has("seconds") -> (p.optDouble("seconds", 0.0) * 1000.0).toLong()
                    else -> 0L
                }
                val r = hardware.setTorch(mode, durationMs)
                ActionResult(r.ok, r.message)
            }

            "volume" -> {
                val mode = p.optString("mode", p.optString("direction", ""))
                val level = if (p.has("level")) p.optInt("level")
                else if (p.has("percent")) p.optInt("percent")
                else null
                val stream = p.optString("stream", "music")
                val r = hardware.controlVolume(mode, level, stream)
                ActionResult(r.ok, r.message)
            }

            "set_alarm", "alarm" -> {
                val r = hardware.setAlarm(
                    p.optInt("hour", -1),
                    p.optInt("minute", 0),
                    p.optString("label", "Jarvis Alarm")
                )
                ActionResult(r.ok, r.message)
            }

            "set_timer", "timer" -> {
                val seconds = when {
                    p.has("seconds") -> p.optInt("seconds", 0)
                    p.has("minutes") -> p.optInt("minutes", 0) * 60
                    else -> 0
                }
                val r = hardware.setTimer(seconds, p.optString("label", "Jarvis Timer"))
                ActionResult(r.ok, r.message)
            }

            "dial", "call" -> hardware.openDialer(p.optString("number", p.optString("phone", ""))).let {
                ActionResult(it.ok, it.message)
            }

            "sms", "message" -> hardware.composeSms(
                p.optString("number", p.optString("phone", "")),
                p.optString("body", p.optString("text", ""))
            ).let { ActionResult(it.ok, it.message) }

            "open_panel", "panel" -> hardware.openSystemPanel(
                p.optString("panel", p.optString("name", "settings"))
            ).let { ActionResult(it.ok, it.message) }

            "find_file" -> {
                val query = p.optString("query", p.optString("name", "")).trim()
                val matches = inventory.findFiles(query, limit = 8)
                if (matches.isEmpty()) {
                    ActionResult(false, "'$query' se matching file nahi mili. Scan try karein.")
                } else {
                    ActionResult(true, "${matches.size} files mili:\n" + matches.joinToString("\n") {
                        "${if (it.isDir) "[DIR]" else "[FILE]"} ${it.path}"
                    })
                }
            }

            "create_pdf" -> {
                val title = p.optString("title", "Jarvis Document")
                val content = p.optString("content", p.optString("text", ""))
                val fileName = p.optString("filename", p.optString("name", ""))
                val share = p.optBoolean("share", false)
                val r = creator.createPdf(title, content, fileName, share)
                ActionResult(r.ok, r.message)
            }

            "read_file_summary" -> {
                val path = p.optString("path", p.optString("query", "")).trim()
                val resolvedPath = if (File(path).exists()) path else {
                    inventory.findFiles(path, limit = 1).firstOrNull()?.path ?: path
                }
                val read = creator.readFileText(resolvedPath)
                if (!read.ok) {
                    ActionResult(false, read.message)
                } else {
                    val fileName = File(read.filePath).name
                    ActionResult(true, creator.buildThreeLineSummary(fileName, read.message))
                }
            }

            "create_image_prompt" -> {
                val prompt = p.optString("prompt", p.optString("text", "")).trim()
                val r = creator.shareImagePrompt(prompt)
                ActionResult(r.ok, r.message)
            }

            "open_media_tool" -> {
                val r = creator.openMediaTool(p.optString("tool", p.optString("name", "gallery")))
                ActionResult(r.ok, r.message)
            }

            "save_memory" -> {
                val key = p.optString("key", p.optString("name", "note_${System.currentTimeMillis()}"))
                val content = p.optString("content", p.optString("value", p.optString("text", ""))).trim()
                val cat = p.optString("category", "note")
                if (content.isEmpty()) return ActionResult(false, "Memory content empty hai.")
                cache.saveNote(key, content, cat)
                ActionResult(true, "Memory save ho gayi: [$cat] $key = $content")
            }

            "get_memory" -> {
                val q = p.optString("query", p.optString("key", "")).trim()
                val notes = cache.getNotes(q, limit = 10)
                if (notes.isEmpty()) {
                    ActionResult(false, "Is keyword ke liye koi saved memory nahi mili.")
                } else {
                    ActionResult(true, notes.joinToString("\n") { "• [${it.category}] ${it.keyName}: ${it.content}" })
                }
            }

            "add_task" -> {
                val title = p.optString("title", p.optString("task", p.optString("text", ""))).trim()
                val due = p.optString("due", "Today")
                val priority = p.optString("priority", "normal")
                if (title.isEmpty()) return ActionResult(false, "Task title empty hai.")
                val id = cache.addTask(title, due, priority)
                ActionResult(id > 0, "Task #$id add ho gaya: $title ($due)")
            }

            "list_tasks" -> {
                val tasks = cache.listTasks(includeDone = false, limit = 20)
                if (tasks.isEmpty()) {
                    ActionResult(true, "Koi pending task nahi hai! Sab clear hai.")
                } else {
                    ActionResult(true, "Pending Tasks (${tasks.size}):\n" + tasks.joinToString("\n") {
                        "#${it.id} • ${it.title} (${it.dueText})"
                    })
                }
            }

            "complete_task" -> {
                val q = p.optString("query", p.optString("id", p.optString("title", "")))
                val done = cache.completeTaskByQuery(q)
                if (done != null) ActionResult(true, "Task done mark ho gaya: #${done.id} ${done.title}")
                else ActionResult(false, "'$q' se matching pending task nahi mila.")
            }

            "check_link" -> {
                val rawUrl = p.optString("url", p.optString("text", "")).trim()
                val extracted = SecurityWatchdog.extractFirstUrl(rawUrl) ?: rawUrl
                if (extracted.isBlank()) return ActionResult(false, "Check karne ke liye link/URL missing hai.")
                val report = SecurityWatchdog.checkLinkHeuristic(extracted)
                val body = buildString {
                    append(report.summary).append('\n')
                    append("URL: ").append(report.url).append('\n')
                    append(report.findings.joinToString("\n") { "• $it" })
                }
                ActionResult(report.riskLevel != "HIGH", body)
            }

            "emergency_sos" -> {
                val r = SecurityWatchdog.triggerEmergencySos(appCtx, getEmergencyNumber())
                ActionResult(r.ok, r.message)
            }

            "morning_briefing" -> {
                val out = buildMorningBriefingOutcome(includeCloudHeadline = hasCloudBrain())
                ActionResult(out.ok, out.body)
            }

            "run_local_task" -> runLocalTask(p.optString("task", p.optString("name", "")).trim().lowercase(Locale.ROOT))

            else -> ActionResult(false, "Unknown action: ${cmd.action}")
        }
    }

    fun buildMorningBriefingOutcome(includeCloudHeadline: Boolean): AgentOutcome {
        val now = SimpleDateFormat("EEEE, dd MMM • hh:mm a", Locale.getDefault()).format(Date())
        val battery = getBatteryText()
        val storage = getStorageText()
        val tasks = cache.listTasks(includeDone = false, limit = 5)
        val notes = cache.getNotes("", limit = 3)

        val headline = if (includeCloudHeadline && hasCloudBrain()) {
            val router = AiRouter(
                AiRouter.Keys(
                    gemini = getGeminiApiKey(),
                    geminiModel = getGeminiModel(),
                    enableGoogleSearch = isGoogleSearchEnabled()
                )
            )
            val res = router.ask(
                "Give a 2-line Morning Briefing headline for India today: weather highlight and Indian stock market/major news in Hinglish. Keep it ultra concise."
            )
            if (res.success) res.text else ""
        } else ""

        val body = buildString {
            append("☀ Morning Briefing\n")
            append("• Time: $now\n")
            append("• Battery: $battery\n")
            append("• Storage: $storage\n")
            append("• Pending Tasks (${tasks.size}): ")
            if (tasks.isEmpty()) append("None\n")
            else append("\n" + tasks.joinToString("\n") { "  - ${it.title} (${it.dueText})" } + "\n")
            if (notes.isNotEmpty()) {
                append("• Reminders/Notes: ").append(notes.joinToString(", ") { "${it.keyName}: ${it.content.take(30)}" }).append('\n')
            }
            if (headline.isNotBlank()) {
                append("\nLive Update:\n").append(headline)
            }
        }.trim()

        val speak = "Good morning! Abhi $now hai. Battery $battery. Aapke ${tasks.size} pending tasks hain." +
            if (headline.isNotBlank()) " $headline" else ""

        return AgentOutcome(
            ok = true,
            provider = if (headline.isNotBlank()) "Briefing • Live Web" else "Morning Briefing",
            body = body,
            speakText = speak.take(320)
        )
    }

    private fun openUrl(rawUrl: String): ActionResult {
        val trimmed = rawUrl.trim()
        if (trimmed.isEmpty()) return ActionResult(false, "URL missing hai.")
        val url = if (trimmed.startsWith("http://", true) || trimmed.startsWith("https://", true)) {
            trimmed
        } else {
            "https://$trimmed"
        }
        return try {
            appCtx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            })
            ActionResult(true, "Browser mein khol raha hoon: $url")
        } catch (e: Exception) {
            ActionResult(false, "URL open nahi hua: ${e.message}")
        }
    }

    private fun openAppSmart(query: String): ActionResult {
        val matched = inventory.findApp(query)
        val pkg = matched?.packageName ?: query
        val label = matched?.appName ?: query

        val launchIntent = try {
            appCtx.packageManager.getLaunchIntentForPackage(pkg)
        } catch (_: Exception) {
            null
        } ?: return ActionResult(false, "'$query' app phone mein install nahi mila.")

        launchIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        return try {
            appCtx.startActivity(launchIntent)
            ActionResult(true, "$label khol raha hoon ($pkg).")
        } catch (e: Exception) {
            ActionResult(false, "$label open nahi ho paya: ${e.message}")
        }
    }

    fun getBatteryText(): String {
        val bm = appCtx.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        val level = bm?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
        val scale = bm?.getIntExtra(BatteryManager.EXTRA_SCALE, 100) ?: 100
        val statusCode = bm?.getIntExtra(BatteryManager.EXTRA_STATUS, -1) ?: -1
        val charging = statusCode == BatteryManager.BATTERY_STATUS_CHARGING ||
            statusCode == BatteryManager.BATTERY_STATUS_FULL
        return if (level >= 0 && scale > 0) {
            val pct = (level * 100) / scale
            "$pct%${if (charging) " (charging)" else ""}"
        } else "unknown"
    }

    fun getStorageText(): String {
        return try {
            val stat = StatFs(Environment.getDataDirectory().path)
            val freeGb = stat.availableBytes / (1024.0 * 1024.0 * 1024.0)
            val totalGb = stat.totalBytes / (1024.0 * 1024.0 * 1024.0)
            String.format(Locale.US, "%.1f GB free / %.1f GB", freeGb, totalGb)
        } catch (_: Exception) {
            "unknown"
        }
    }

    private fun runLocalTask(task: String): ActionResult {
        return when (task) {
            "time", "samay" -> {
                val now = SimpleDateFormat("hh:mm a", Locale.getDefault()).format(Date())
                ActionResult(true, "Abhi samay $now hua hai.")
            }
            "date", "tarikh" -> {
                val today = SimpleDateFormat("EEEE, dd MMM yyyy", Locale.getDefault()).format(Date())
                ActionResult(true, "Aaj ki date $today hai.")
            }
            "battery" -> ActionResult(true, "Phone ki battery abhi ${getBatteryText()} hai.")
            "storage" -> ActionResult(true, "Storage: ${getStorageText()}")
            "scan_phone", "rescan", "scan" -> {
                val s = inventory.scanAll()
                ActionResult(true, "Scan complete: ${s.appCount} apps aur ${s.fileCount} files indexed.")
            }
            "read_screen", "screen" -> {
                val service = JarvisAccessibilityService.instance
                    ?: return ActionResult(false, "Accessibility Service OFF hai.", needsAccessibility = true)
                ActionResult(true, "Screen (${JarvisAccessibilityService.lastPackageName}):\n${service.readUiTreeSummary(25)}")
            }
            "list_apps" -> {
                if (inventory.cachedApps.isEmpty()) inventory.scanApps()
                val cur = inventory.cachedApps
                ActionResult(true, "Total ${cur.size} apps: ${cur.take(25).joinToString(", ") { it.appName }}")
            }
            "list_models" -> {
                val models = inventory.findGgufModels()
                if (models.isEmpty()) ActionResult(false, "Koi .gguf file nahi mili.")
                else ActionResult(true, "GGUF Models:\n" + models.joinToString("\n") { it.path })
            }
            "security_audit" -> ActionResult(true, SecurityWatchdog.getPermissionOverview(appCtx))
            else -> ActionResult(false, "Unknown local task: $task")
        }
    }

    /**
     * STRICT Local Command Parser:
     * Only matches short direct commands (<= 6 words) with NO question/explanation markers!
     */
    private fun parseStrictLocalCommand(raw: String): ActionCommand? {
        val text = raw.trim()
        val q = text.lowercase(Locale.ROOT)
        val words = q.split(Regex("\\s+")).filter { it.isNotBlank() }

        // Never hijack long prompts or questions into hardware/app commands!
        if (words.isEmpty() || words.size > 6) return null
        if (isQuestionOrConversational(raw)) return null
        if (" aur " in q || " phir " in q || " and " in q || " then " in q) return null

        // Direct link security check
        SecurityWatchdog.extractFirstUrl(text)?.let { url ->
            if (words.size <= 4) {
                return ActionCommand("check_link", JSONObject().put("url", url))
            }
        }

        // Torch short commands ("torch on", "torch off", "torch 2 sec")
        if ("torch" in q || "flashlight" in q) {
            val secMatch = Regex("(\\d+(?:\\.\\d+)?)\\s*(?:sec|second|s\\b)").find(q)
            val durationMs = secMatch?.let { ((it.groupValues[1].toDoubleOrNull() ?: 0.0) * 1000.0).toLong() } ?: 0L
            val mode = when {
                durationMs > 0L -> "on"
                "off" in q || "band" in q -> "off"
                "on" in q || "chalu" in q -> "on"
                else -> "toggle"
            }
            val obj = JSONObject().put("mode", mode)
            if (durationMs > 0L) obj.put("duration_ms", durationMs)
            return ActionCommand("torch", obj)
        }

        // Volume short commands
        if ("volume" in q || q == "mute" || q == "unmute") {
            val pctMatch = Regex("(\\d{1,3})\\s*%?").find(q)
            val obj = JSONObject().put("stream", "music")
            return when {
                q == "mute" || "mute" in q -> ActionCommand("volume", obj.put("mode", "mute"))
                "unmute" in q -> ActionCommand("volume", obj.put("mode", "unmute"))
                "max" in q || "full" in q -> ActionCommand("volume", obj.put("mode", "max"))
                pctMatch != null -> ActionCommand("volume", obj.put("mode", "set").put("level", pctMatch.groupValues[1].toInt()))
                "up" in q || "badhao" in q -> ActionCommand("volume", obj.put("mode", "up"))
                "down" in q || "kam" in q -> ActionCommand("volume", obj.put("mode", "down"))
                else -> ActionCommand("volume", obj.put("mode", "status"))
            }
        }

        // Alarm / Timer short commands
        if (q.startsWith("alarm") || q.startsWith("set alarm")) {
            val m = Regex("(\\d{1,2})(?::(\\d{2}))?\\s*(am|pm)?").find(q)
            if (m != null) {
                var hr = m.groupValues[1].toIntOrNull() ?: 7
                val min = m.groupValues[2].toIntOrNull() ?: 0
                val ap = m.groupValues[3]
                if (ap == "pm" && hr in 1..11) hr += 12
                if (ap == "am" && hr == 12) hr = 0
                if (hr in 0..23 && min in 0..59) {
                    return ActionCommand("set_alarm", JSONObject().put("hour", hr).put("minute", min))
                }
            }
        }
        if (q.startsWith("timer") || q.startsWith("set timer")) {
            val m = Regex("(\\d+)\\s*(hour|hr|minute|min|sec|second|s\\b|m\\b)?").find(q)
            if (m != null) {
                val v = m.groupValues[1].toIntOrNull() ?: 0
                val u = m.groupValues[2]
                val sec = when {
                    u.startsWith("h") -> v * 3600
                    u.startsWith("m") -> v * 60
                    else -> v
                }
                if (sec > 0) return ActionCommand("set_timer", JSONObject().put("seconds", sec))
            }
        }

        return when {
            q in setOf("sos", "emergency", "emergency sos") -> ActionCommand("emergency_sos", JSONObject())
            q in setOf("tasks", "list tasks", "pending tasks") -> ActionCommand("list_tasks", JSONObject())
            q in setOf("morning briefing", "briefing") -> ActionCommand("morning_briefing", JSONObject())
            q in setOf("security audit", "permissions", "permission check") ->
                ActionCommand("run_local_task", JSONObject().put("task", "security_audit"))
            q in setOf("time", "samay") -> ActionCommand("run_local_task", JSONObject().put("task", "time"))
            q in setOf("date", "tarikh") -> ActionCommand("run_local_task", JSONObject().put("task", "date"))
            q in setOf("battery", "battery level") -> ActionCommand("run_local_task", JSONObject().put("task", "battery"))
            q in setOf("storage", "storage status") -> ActionCommand("run_local_task", JSONObject().put("task", "storage"))
            q in setOf("scan", "scan phone", "rescan", "refresh apps") ->
                ActionCommand("run_local_task", JSONObject().put("task", "scan_phone"))
            q in setOf("read screen", "screen", "screen padho") ->
                ActionCommand("run_local_task", JSONObject().put("task", "read_screen"))
            q in setOf("list apps", "all apps") -> ActionCommand("run_local_task", JSONObject().put("task", "list_apps"))
            q in setOf("wifi", "wi-fi", "wifi panel", "wifi settings") ->
                ActionCommand("open_panel", JSONObject().put("panel", "wifi"))
            q in setOf("bluetooth", "bluetooth settings") ->
                ActionCommand("open_panel", JSONObject().put("panel", "bluetooth"))
            q in setOf("internet", "internet panel", "mobile data") ->
                ActionCommand("open_panel", JSONObject().put("panel", "internet"))
            q in setOf("brightness", "display", "display settings") ->
                ActionCommand("open_panel", JSONObject().put("panel", "display"))
            q in setOf("home", "go home", "home jao") ->
                ActionCommand("global_action", JSONObject().put("name", "home"))
            q in setOf("back", "go back", "peeche", "wapas") ->
                ActionCommand("global_action", JSONObject().put("name", "back"))
            q in setOf("recents", "recent apps") ->
                ActionCommand("global_action", JSONObject().put("name", "recents"))
            q in setOf("notifications", "notification") ->
                ActionCommand("global_action", JSONObject().put("name", "notifications"))
            q in setOf("quick settings", "control center") ->
                ActionCommand("global_action", JSONObject().put("name", "quick_settings"))
            q in setOf("screenshot", "screen shot") ->
                ActionCommand("global_action", JSONObject().put("name", "screenshot"))
            q in setOf("lock screen", "lock phone") ->
                ActionCommand("global_action", JSONObject().put("name", "lock_screen"))
            q in setOf("scroll down", "neeche scroll") ->
                ActionCommand("scroll", JSONObject().put("direction", "down"))
            q in setOf("scroll up", "upar scroll") ->
                ActionCommand("scroll", JSONObject().put("direction", "up"))
            q in setOf("swipe left", "left swipe") ->
                ActionCommand("swipe", JSONObject().put("direction", "left"))
            q in setOf("swipe right", "right swipe") ->
                ActionCommand("swipe", JSONObject().put("direction", "right"))
            q in setOf("press enter", "enter") ->
                ActionCommand("press_enter", JSONObject())
            q.startsWith("click ") ->
                ActionCommand("click_text", JSONObject().put("text", text.substring(6).trim()))
            q.startsWith("type ") ->
                ActionCommand("type_text", JSONObject().put("text", text.substring(5).trim()))
            q.startsWith("find file ") ->
                ActionCommand("find_file", JSONObject().put("query", text.substring(10).trim()))
            q.startsWith("open ") -> {
                val app = text.substring(5).trim()
                if (app.isNotEmpty()) ActionCommand("open_app", JSONObject().put("app", app)) else null
            }
            q.endsWith(" kholo") -> {
                val app = text.substring(0, text.length - 6).trim()
                if (app.isNotEmpty()) ActionCommand("open_app", JSONObject().put("app", app)) else null
            }
            else -> null
        }
    }

    fun parseJsonPlan(raw: String): ParsedPlan {
        val cleaned = raw.replace("```json", "").replace("```", "").trim()
        val result = mutableListOf<ActionCommand>()
        var planText = ""

        val objStart = cleaned.indexOf('{')
        val objEnd = cleaned.lastIndexOf('}')
        if (objStart >= 0 && arrFirstIsEarlier(cleaned, objStart)) {
            val arrParsed = tryParseArray(cleaned)
            if (arrParsed.isNotEmpty()) return ParsedPlan("", arrParsed)
        }
        if (objStart >= 0 && objEnd > objStart) {
            try {
                val obj = JSONObject(cleaned.substring(objStart, objEnd + 1))
                planText = obj.optString("plan", "").trim()
                val nestedArr = obj.optJSONArray("actions")
                if (nestedArr != null) {
                    for (i in 0 until nestedArr.length()) {
                        val item = nestedArr.optJSONObject(i) ?: continue
                        val action = normalizeAction(item.optString("action", item.optString("tool", "")))
                        if (action.isNotEmpty()) result.add(ActionCommand(action, item))
                    }
                    if (result.isNotEmpty()) return ParsedPlan(planText, result)
                }
                val action = normalizeAction(obj.optString("action", obj.optString("tool", "")))
                if (action.isNotEmpty()) {
                    result.add(ActionCommand(action, obj))
                    return ParsedPlan(planText, result)
                }
            } catch (_: Exception) {
            }
        }

        return ParsedPlan(planText, tryParseArray(cleaned))
    }

    private fun arrFirstIsEarlier(s: String, objStart: Int): Boolean {
        val arrStart = s.indexOf('[')
        return arrStart in 0 until objStart
    }

    private fun tryParseArray(cleaned: String): List<ActionCommand> {
        val arrStart = cleaned.indexOf('[')
        val arrEnd = cleaned.lastIndexOf(']')
        val out = mutableListOf<ActionCommand>()
        if (arrStart >= 0 && arrEnd > arrStart) {
            try {
                val arr = JSONArray(cleaned.substring(arrStart, arrEnd + 1))
                for (i in 0 until arr.length()) {
                    val obj = arr.optJSONObject(i) ?: continue
                    val action = normalizeAction(obj.optString("action", obj.optString("tool", "")))
                    if (action.isNotEmpty()) out.add(ActionCommand(action, obj))
                }
            } catch (_: Exception) {
            }
        }
        return out
    }

    private fun normalizeAction(raw: String): String =
        raw.trim().lowercase(Locale.ROOT).replace('-', '_').replace(' ', '_')

    private fun buildLlamaPrompt(goal: String, step: Int, lastObservation: String): String {
        val invCtx = inventory.buildCompactPromptContext(goal)
        val screenCtx = JarvisAccessibilityService.instance?.getCompactScreenContext(200) ?: "Screen: off"
        return buildString {
            append("Reply with ONLY a JSON object like {\"action\":\"open_app\",\"app\":\"youtube\"} or short Hinglish text.\n")
            append(invCtx).append('\n')
            append(screenCtx).append('\n')
            if (lastObservation.isNotEmpty()) append("Last: ").append(lastObservation.take(100)).append('\n')
            append("Step:$step User:$goal\nAnswer:")
        }
    }

    private fun sleepQuietly(ms: Long) {
        try {
            Thread.sleep(ms)
        } catch (_: InterruptedException) {
        }
    }
}
