package com.latesh.jarvis

import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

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

    data class AgentOutcome(
        val ok: Boolean,
        val provider: String,
        val body: String,
        val speakText: String,
        val healed: Boolean = false
    )

    private val appCtx = context.applicationContext
    val cache = LocalMemoryCache(appCtx)
    val inventory = PhoneInventoryScanner(appCtx)
    val hardware = HardwareController(appCtx)
    private val prefs = appCtx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    companion object {
        const val PREFS_NAME = "jarvis_local_cfg"
        const val KEY_MODEL_PATH = "model_path"
        const val KEY_GEMINI_API_KEY = "gemini_api_key"
        const val KEY_GEMINI_MODEL = "gemini_model"
        private const val MAX_AUTONOMOUS_STEPS = 4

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

    fun saveSettings(modelPath: String, geminiKey: String, geminiModel: String) {
        prefs.edit()
            .putString(KEY_MODEL_PATH, modelPath.trim())
            .putString(KEY_GEMINI_API_KEY, geminiKey.trim())
            .putString(KEY_GEMINI_MODEL, geminiModel.trim().ifBlank { AiRouter.DEFAULT_GEMINI_MODEL })
            .apply()
    }

    fun hasCloudBrain(): Boolean = getGeminiApiKey().isNotBlank()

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

    fun processCommand(
        rawInput: String,
        onProgress: (status: String, lines: List<String>) -> Unit = { _, _ -> }
    ): AgentOutcome {
        val userInput = rawInput.trim()
        if (userInput.isEmpty()) {
            return AgentOutcome(false, "Input", "Command ya sawal likhiye.", "")
        }

        // 1. Direct structured JSON command(s)
        val directPlan = parseJsonPlan(userInput)
        if (directPlan.actions.isNotEmpty()) {
            onProgress("Executing JSON plan…", emptyList())
            return executeBatch(directPlan, "JSON Action", onProgress)
        }

        // 2. Fast offline natural/Hinglish/English hardware & system commands
        val directCmd = parseDirectCommand(userInput)
        if (directCmd != null) {
            onProgress("Running local control…", emptyList())
            return executeBatch(ParsedPlan("", listOf(directCmd)), "Local Engine", onProgress)
        }

        // 3. Decide if this is a heavy/complex task that benefits from Cloud Gemini
        val cloudAvailable = hasCloudBrain()
        val isHeavy = isHeavyTask(userInput)

        if (isHeavy && cloudAvailable) {
            onProgress("Cloud Brain (Gemini) planning…", listOf("Heavy task detect hua — Gemini Cloud Brain se plan bana raha hoon…"))
            val cloudOutcome = runCloudPlanner(userInput, "Gemini Cloud", onProgress)
            if (cloudOutcome != null) return cloudOutcome
        }

        // 4. Local Q&A cache hit (only for non-action general queries)
        val hit = try {
            cache.find(userInput)
        } catch (_: Exception) {
            null
        }
        if (hit != null && !isHeavy) {
            return AgentOutcome(
                ok = true,
                provider = "Local Cache",
                body = hit.answer,
                speakText = hit.answer
            )
        }

        // 5. Offline LlamaEngine autonomous loop if loaded
        if (modelLoaded) {
            val llamaOutcome = runLlamaAutonomousLoop(userInput, onProgress)
            if (llamaOutcome.ok) return llamaOutcome

            // Automatic Cloud Fallback when offline Llama fails or gets confused
            if (cloudAvailable) {
                onProgress(
                    "Fallback to Gemini Cloud…",
                    listOf("Offline LLM confuse/fail hua, ab Gemini Cloud fallback try kar raha hoon…")
                )
                val cloudOutcome = runCloudPlanner(userInput, "Gemini Fallback", onProgress)
                if (cloudOutcome != null) return cloudOutcome
            }
            return llamaOutcome
        }

        // 6. No local model loaded -> use Cloud Gemini fallback directly if configured
        if (cloudAvailable) {
            onProgress("Cloud Brain (Gemini) soch raha hai…", emptyList())
            val cloudOutcome = runCloudPlanner(userInput, "Gemini Cloud", onProgress)
            if (cloudOutcome != null) return cloudOutcome
        }

        val hint = buildString {
            append("Yeh direct command match nahi hui aur abhi koi AI Brain ready nahi hai.\n")
            append("• Settings button se local .gguf model load karein (100% offline), YA optional Gemini API Key add karein (Cloud fallback).\n")
            append("• Direct try karein: \"torch ko 2 second ke liye on karke off kar do\", \"volume 50%\", \"alarm lagao 7:30\", \"wifi panel\", \"youtube kholo\", \"screenshot\".")
        }
        return AgentOutcome(false, "No Brain", hint, "Koi AI brain loaded nahi hai.")
    }

    private fun isHeavyTask(raw: String): Boolean {
        val q = raw.lowercase(Locale.ROOT)
        val heavyKeywords = listOf(
            "code", "coding", "python", "kotlin", "java", "javascript", "html", "sql",
            "script", "function", "debug", "algorithm", "plan", "step by step",
            "form fill", "fill form", "email", "draft", "essay", "report",
            "summarize", "compare", "explain", "translate", "architecture", "workflow"
        )
        if (heavyKeywords.any { it in q }) return true
        val multiStep = (q.contains(" aur ") || q.contains(" phir ") || q.contains(" then ") || q.contains(" and ")) &&
            raw.length >= 34
        return multiStep || raw.length >= 110
    }

    private fun runCloudPlanner(
        goal: String,
        providerLabel: String,
        onProgress: (String, List<String>) -> Unit
    ): AgentOutcome? {
        val router = AiRouter(
            AiRouter.Keys(
                gemini = getGeminiApiKey(),
                geminiModel = getGeminiModel()
            )
        )
        val invCtx = inventory.buildCompactPromptContext(goal)
        val screenCtx = JarvisAccessibilityService.instance?.getCompactScreenContext(360)
            ?: "Screen: accessibility off"

        val result = router.askAgent(goal, invCtx, screenCtx)
        if (!result.success) {
            return AgentOutcome(
                ok = false,
                provider = result.provider,
                body = result.text,
                speakText = "Cloud AI unavailable hai."
            )
        }

        val parsed = parseJsonPlan(result.text)
        if (parsed.actions.isEmpty()) {
            // Plain text response from Cloud
            try {
                cache.save(goal, result.text, providerLabel)
            } catch (_: Exception) {
            }
            return AgentOutcome(
                ok = true,
                provider = providerLabel,
                body = result.text,
                speakText = result.text.take(260)
            )
        }

        return executeBatch(parsed, providerLabel, onProgress)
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

            if (raw.isEmpty() || raw.startsWith("Model load nahi") || raw.startsWith("Decode error")) {
                overallOk = false
                logLines.add("Step $step LLM issue: ${raw.ifEmpty { "Empty response" }}")
                break
            }

            val parsed = parseJsonPlan(raw)
            if (parsed.actions.isEmpty()) {
                // Plain conversational answer from LlamaEngine
                val seemsConfused = raw.length < 4 || raw.contains("Decode error", ignoreCase = true)
                if (seemsConfused) {
                    overallOk = false
                    logLines.add("Offline model response unclear: $raw")
                } else {
                    logLines.add(raw)
                    finalSpeak = raw
                    try {
                        cache.save(userInput, raw, "Offline Llama")
                    } catch (_: Exception) {
                    }
                }
                break
            }

            if (parsed.plan.isNotBlank()) {
                logLines.add("Plan: ${parsed.plan}")
            }

            var stopLoop = false
            for (cmd in parsed.actions) {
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

                val sig = "${cmd.action}:${cmd.params}"
                if (!executedHistory.add(sig) && cmd.action != "scroll") {
                    logLines.add("Loop guard: repeated '${cmd.action}' skipped.")
                    stopLoop = true
                    break
                }

                val res = executeWithSelfHealing(cmd)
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
                } else {
                    if (cmd.params.optBoolean("done", false)) {
                        stopLoop = true
                        break
                    }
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
        onProgress: (String, List<String>) -> Unit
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

            onProgress("Step ${idx + 1}/$total: ${cmd.action}…", logLines.toList())
            val res = executeWithSelfHealing(cmd)
            if (res.healed) anyHealed = true

            val stepPrefix = if (total > 1) "${idx + 1}. [${cmd.action}] " else ""
            val traceSuffix = if (res.trace.isNotBlank()) "\n   ↳ Retry: ${res.trace}" else ""
            logLines.add("$stepPrefix${res.message}$traceSuffix")
            lastSpeak = res.message

            if (!res.ok) {
                overallOk = false
                if (res.needsAccessibility) break
            } else if (idx < total - 1) {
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

    private fun executeWithSelfHealing(cmd: ActionCommand): ActionResult {
        return when (cmd.action) {
            "open_app" -> selfHealingOpenApp(cmd.params)
            "click_text" -> selfHealingClick(cmd.params)
            "type_text" -> selfHealingType(cmd.params)
            "scroll", "swipe" -> selfHealingScroll(cmd.action, cmd.params)
            else -> executeSingleAction(cmd)
        }
    }

    private fun selfHealingOpenApp(p: JSONObject): ActionResult {
        val target = p.optString(
            "app",
            p.optString("name", p.optString("package", p.optString("target", "")))
        ).trim()
        if (target.isEmpty()) return ActionResult(false, "App ka naam missing hai.")

        val first = openAppSmart(target)
        if (first.ok) return first

        // Self-heal: refresh installed apps inventory and retry once
        inventory.scanApps()
        val retry = openAppSmart(target)
        return if (retry.ok) {
            retry.copy(healed = true, trace = "cache miss -> live app rescan -> opened")
        } else {
            retry.copy(trace = "tried cache + live app rescan, app not found")
        }
    }

    private fun selfHealingClick(p: JSONObject): ActionResult {
        val text = p.optString("text", p.optString("target", p.optString("label", ""))).trim()
        if (text.isEmpty()) return ActionResult(false, "Click karne ke liye text missing hai.")

        val service = JarvisAccessibilityService.instance
            ?: return ActionResult(
                false,
                "Accessibility Service OFF hai. Status chip ya Settings se ON karein.",
                needsAccessibility = true
            )

        val tries = mutableListOf<String>()

        // Attempt 1: direct exact/partial click
        if (service.clickByText(text)) {
            return ActionResult(true, "'$text' par click kar diya.")
        }
        tries.add("direct miss")

        // Attempt 2: wait + re-read + fuzzy token click
        sleepQuietly(300L)
        if (service.clickByFuzzyText(text)) {
            tries.add("fuzzy match hit")
            return ActionResult(true, "'$text' par smart match se click kar diya.", healed = true, trace = tries.joinToString(" -> "))
        }
        tries.add("fuzzy miss")

        // Attempt 3: scroll down up to 2 times and retry
        var scrolledDown = 0
        for (i in 1..2) {
            if (!service.scroll("down")) break
            scrolledDown++
            sleepQuietly(480L)
            if (service.clickByText(text) || service.clickByFuzzyText(text)) {
                tries.add("scroll down x$scrolledDown hit")
                return ActionResult(
                    true,
                    "'$text' ko scroll karke dhoondha aur click kar diya.",
                    healed = true,
                    trace = tries.joinToString(" -> ")
                )
            }
        }

        // Recover scroll position slightly if nothing found
        if (scrolledDown > 0) {
            repeat(scrolledDown) {
                service.scroll("up")
                sleepQuietly(280L)
            }
            tries.add("scroll down x$scrolledDown miss -> restored")
        }

        return ActionResult(
            false,
            "Screen par '$text' nahi mila.",
            trace = tries.joinToString(" -> ")
        )
    }

    private fun selfHealingType(p: JSONObject): ActionResult {
        val text = p.optString("text", p.optString("value", "")).trim()
        val field = p.optString("field", p.optString("hint", "")).ifBlank { null }
        val submit = p.optBoolean("submit", false)
        if (text.isEmpty()) return ActionResult(false, "Type karne ke liye text missing hai.")

        val service = JarvisAccessibilityService.instance
            ?: return ActionResult(
                false,
                "Accessibility Service OFF hai. Status chip ya Settings se ON karein.",
                needsAccessibility = true
            )

        if (service.typeText(text, field, submit)) {
            return ActionResult(true, "'$text' type kar diya${if (submit) " aur submit kiya." else "."}")
        }

        // Self-heal: try tapping the hinted field or common search/input controls first
        val candidateButtons = buildList {
            if (!field.isNullOrBlank()) add(field)
            add("search")
            add("message")
            add("type")
        }
        for (candidate in candidateButtons) {
            if (service.clickByText(candidate)) {
                sleepQuietly(450L)
                if (service.typeText(text, null, submit)) {
                    return ActionResult(
                        true,
                        "'$candidate' box kholkar '$text' type kar diya.",
                        healed = true,
                        trace = "direct miss -> clicked '$candidate' -> typed"
                    )
                }
            }
        }

        return ActionResult(
            false,
            "Input box nahi mila ya text type nahi ho paya.",
            trace = "direct miss -> tried tapping search/message/type"
        )
    }

    private fun selfHealingScroll(action: String, p: JSONObject): ActionResult {
        val dir = p.optString("direction", p.optString("dir", p.optString("target", "down")))
        val service = JarvisAccessibilityService.instance
            ?: return ActionResult(
                false,
                "Accessibility Service OFF hai. Status chip ya Settings se ON karein.",
                needsAccessibility = true
            )

        val primaryOk = if (action == "swipe") service.swipe(dir) else service.scroll(dir)
        if (primaryOk) {
            return ActionResult(true, "$dir direction mein $action kar diya.")
        }

        sleepQuietly(250L)
        val fallbackOk = service.scroll(dir)
        return if (fallbackOk) {
            ActionResult(true, "$dir direction mein alternate scroll execute hua.", healed = true, trace = "gesture fail -> scroll fallback")
        } else {
            ActionResult(false, "$dir direction mein $action fail hua.", trace = "gesture + scroll fallback both failed")
        }
    }

    private fun executeSingleAction(cmd: ActionCommand): ActionResult {
        val p = cmd.params
        return when (cmd.action) {
            "global_action" -> {
                val name = p.optString(
                    "name",
                    p.optString("action_name", p.optString("target", p.optString("command", "")))
                ).trim()
                if (name.isEmpty()) return ActionResult(false, "Global action name missing hai.")
                val service = JarvisAccessibilityService.instance
                    ?: return ActionResult(
                        false,
                        "Accessibility Service OFF hai. Status chip ya Settings se ON karein.",
                        needsAccessibility = true
                    )
                val ok = service.performGlobalActionByName(name)
                if (ok) ActionResult(true, "Global action '$name' execute ho gaya.")
                else ActionResult(false, "Global action '$name' fail hua ya support nahi hai.")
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
                val mode = p.optString("mode", p.optString("action_mode", p.optString("direction", "")))
                val level = if (p.has("level")) p.optInt("level")
                else if (p.has("percent")) p.optInt("percent")
                else null
                val stream = p.optString("stream", "music")
                val r = hardware.controlVolume(mode, level, stream)
                ActionResult(r.ok, r.message)
            }

            "set_alarm", "alarm" -> {
                val hour = p.optInt("hour", -1)
                val minute = p.optInt("minute", 0)
                val label = p.optString("label", p.optString("message", "Jarvis Alarm"))
                val r = hardware.setAlarm(hour, minute, label)
                ActionResult(r.ok, r.message)
            }

            "set_timer", "timer" -> {
                val seconds = when {
                    p.has("seconds") -> p.optInt("seconds", 0)
                    p.has("minutes") -> p.optInt("minutes", 0) * 60
                    else -> 0
                }
                val label = p.optString("label", p.optString("message", "Jarvis Timer"))
                val r = hardware.setTimer(seconds, label)
                ActionResult(r.ok, r.message)
            }

            "dial", "call" -> {
                val num = p.optString("number", p.optString("phone", p.optString("target", "")))
                val r = hardware.openDialer(num)
                ActionResult(r.ok, r.message)
            }

            "sms", "message" -> {
                val num = p.optString("number", p.optString("phone", ""))
                val body = p.optString("body", p.optString("text", p.optString("message", "")))
                val r = hardware.composeSms(num, body)
                ActionResult(r.ok, r.message)
            }

            "open_panel", "panel", "system_panel" -> {
                val panel = p.optString("panel", p.optString("name", p.optString("target", "settings")))
                val r = hardware.openSystemPanel(panel)
                ActionResult(r.ok, r.message)
            }

            "find_file" -> {
                val query = p.optString("query", p.optString("name", p.optString("target", ""))).trim()
                val matches = inventory.findFiles(query, limit = 8)
                if (matches.isEmpty()) {
                    ActionResult(false, "'$query' se matching koi file nahi mili. Pehle 'Scan' try karein.")
                } else {
                    val listing = matches.joinToString("\n") { f ->
                        val type = if (f.isDir) "[DIR]" else "[FILE]"
                        "$type ${f.path}"
                    }
                    ActionResult(true, "${matches.size} results mile:\n$listing")
                }
            }

            "run_local_task" -> {
                val task = p.optString("task", p.optString("name", p.optString("target", "")))
                    .trim()
                    .lowercase(Locale.ROOT)
                runLocalTask(task)
            }

            else -> ActionResult(false, "Unknown action: ${cmd.action}")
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

            "battery" -> {
                val bm = appCtx.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
                val level = bm?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
                val scale = bm?.getIntExtra(BatteryManager.EXTRA_SCALE, 100) ?: 100
                val statusCode = bm?.getIntExtra(BatteryManager.EXTRA_STATUS, -1) ?: -1
                val charging = statusCode == BatteryManager.BATTERY_STATUS_CHARGING ||
                    statusCode == BatteryManager.BATTERY_STATUS_FULL
                if (level >= 0 && scale > 0) {
                    val pct = (level * 100) / scale
                    val state = if (charging) " (charging)" else ""
                    ActionResult(true, "Phone ki battery abhi $pct%$state hai.")
                } else {
                    ActionResult(false, "Battery level read nahi ho paya.")
                }
            }

            "scan_phone", "rescan", "scan" -> {
                val s = inventory.scanAll()
                ActionResult(true, "Scan complete: ${s.appCount} apps aur ${s.fileCount} files indexed.")
            }

            "read_screen", "screen" -> {
                val service = JarvisAccessibilityService.instance
                    ?: return ActionResult(
                        false,
                        "Accessibility Service OFF hai. Status chip se ON karein.",
                        needsAccessibility = true
                    )
                val summary = service.readUiTreeSummary(maxItems = 25)
                ActionResult(true, "Screen (${JarvisAccessibilityService.lastPackageName}):\n$summary")
            }

            "list_apps" -> {
                if (inventory.cachedApps.isEmpty()) inventory.scanApps()
                val current = inventory.cachedApps
                val preview = current.take(25).joinToString(", ") { it.appName }
                ActionResult(true, "Total ${current.size} apps mile: $preview")
            }

            "list_models" -> {
                val models = inventory.findGgufModels()
                if (models.isEmpty()) {
                    ActionResult(false, "Koi .gguf model file /sdcard/ mein nahi mili.")
                } else {
                    ActionResult(true, "GGUF Models:\n" + models.joinToString("\n") { it.path })
                }
            }

            "open_accessibility" -> hardware.openSystemPanel("accessibility").let { ActionResult(it.ok, it.message) }
            "open_storage" -> hardware.openSystemPanel("storage").let { ActionResult(it.ok, it.message) }
            "open_overlay" -> hardware.openSystemPanel("overlay").let { ActionResult(it.ok, it.message) }
            else -> ActionResult(false, "Unknown local task: $task")
        }
    }

    private fun parseDirectCommand(raw: String): ActionCommand? {
        val text = raw.trim()
        val q = text.lowercase(Locale.ROOT)

        // Torch / Flashlight (supports duration like "torch ko 2 second ke liye on karke off kar do")
        if ("torch" in q || "flashlight" in q || "flash light" in q) {
            val secMatch = Regex("(\\d+(?:\\.\\d+)?)\\s*(?:sec|second|seconds|s\\b)").find(q)
            val msMatch = Regex("(\\d+)\\s*(?:ms|millisecond)").find(q)
            val durationMs = when {
                msMatch != null -> msMatch.groupValues[1].toLongOrNull() ?: 0L
                secMatch != null -> ((secMatch.groupValues[1].toDoubleOrNull() ?: 0.0) * 1000.0).toLong()
                else -> 0L
            }
            val mode = when {
                durationMs > 0L -> "on"
                "off" in q || "band" in q || "bujha" in q -> "off"
                "on" in q || "chalu" in q || "jala" in q -> "on"
                else -> "toggle"
            }
            val json = JSONObject().put("mode", mode)
            if (durationMs > 0L) json.put("duration_ms", durationMs)
            return ActionCommand("torch", json)
        }

        // Volume controls
        if ("volume" in q || "awaaz" in q || "awaz" in q || q == "mute" || q == "unmute") {
            val pctMatch = Regex("(\\d{1,3})\\s*%?").find(q)
            val stream = when {
                "ring" in q || "call" in q -> "ring"
                "alarm" in q -> "alarm"
                "notif" in q -> "notification"
                else -> "music"
            }
            val obj = JSONObject().put("stream", stream)
            return when {
                "mute" in q && "unmute" !in q -> ActionCommand("volume", obj.put("mode", "mute"))
                "unmute" in q -> ActionCommand("volume", obj.put("mode", "unmute"))
                "max" in q || "full" in q -> ActionCommand("volume", obj.put("mode", "max"))
                pctMatch != null && ("set" in q || "%" in q || "karo" in q || "kar do" in q || q.matches(Regex(".*volume\\s+\\d+.*"))) ->
                    ActionCommand("volume", obj.put("mode", "set").put("level", pctMatch.groupValues[1].toInt()))
                "up" in q || "badha" in q || "high" in q || "zyada" in q || "tezz" in q ->
                    ActionCommand("volume", obj.put("mode", "up"))
                "down" in q || "kam" in q || "low" in q || "dheema" in q ->
                    ActionCommand("volume", obj.put("mode", "down"))
                else -> ActionCommand("volume", obj.put("mode", "status"))
            }
        }

        // Alarm parser ("alarm lagao 7:30", "set alarm 6 pm")
        if ("alarm" in q) {
            val match = Regex("(\\d{1,2})(?::(\\d{2}))?\\s*(am|pm)?").find(q)
            if (match != null) {
                var hour = match.groupValues[1].toIntOrNull() ?: 7
                val minute = match.groupValues[2].toIntOrNull() ?: 0
                val ampm = match.groupValues[3]
                if (ampm == "pm" && hour in 1..11) hour += 12
                if (ampm == "am" && hour == 12) hour = 0
                if (hour in 0..23 && minute in 0..59) {
                    return ActionCommand("set_alarm", JSONObject().put("hour", hour).put("minute", minute))
                }
            }
        }

        // Timer parser ("timer 5 minute", "set timer 30 sec")
        if ("timer" in q) {
            val numMatch = Regex("(\\d+)\\s*(hour|hr|minute|min|sec|second|s\\b|m\\b)?").find(q)
            if (numMatch != null) {
                val value = numMatch.groupValues[1].toIntOrNull() ?: 0
                val unit = numMatch.groupValues[2]
                val seconds = when {
                    unit.startsWith("h") -> value * 3600
                    unit.startsWith("m") -> value * 60
                    else -> value
                }
                if (seconds > 0) {
                    return ActionCommand("set_timer", JSONObject().put("seconds", seconds))
                }
            }
        }

        // Dial / Call parser
        if (q.startsWith("call ") || q.startsWith("dial ")) {
            val num = text.substring(5).trim()
            if (num.any { it.isDigit() }) {
                return ActionCommand("dial", JSONObject().put("number", num))
            }
        }

        // SMS parser ("sms 9876543210 hello there")
        if (q.startsWith("sms ")) {
            val rest = text.substring(4).trim()
            val parts = rest.split(" ", limit = 2)
            if (parts.isNotEmpty()) {
                val num = parts[0]
                val body = if (parts.size > 1) parts[1] else ""
                if (num.any { it.isDigit() }) {
                    return ActionCommand("sms", JSONObject().put("number", num).put("body", body))
                }
            }
        }

        // System panels
        return when {
            "wifi panel" in q || "wifi settings" in q || q == "wifi" || q == "wi-fi" ->
                ActionCommand("open_panel", JSONObject().put("panel", "wifi"))
            "internet panel" in q || "mobile data" in q || "data settings" in q ->
                ActionCommand("open_panel", JSONObject().put("panel", "internet"))
            "bluetooth" in q ->
                ActionCommand("open_panel", JSONObject().put("panel", "bluetooth"))
            "brightness" in q || "display settings" in q ->
                ActionCommand("open_panel", JSONObject().put("panel", "display"))
            "sound settings" in q || "volume panel" in q ->
                ActionCommand("open_panel", JSONObject().put("panel", "volume"))

            // Local info tasks
            "time" in q || "samay" in q || "kitne baje" in q ->
                ActionCommand("run_local_task", JSONObject().put("task", "time"))
            "date" in q || "tarikh" in q || "aaj kya din" in q ->
                ActionCommand("run_local_task", JSONObject().put("task", "date"))
            "battery" in q ->
                ActionCommand("run_local_task", JSONObject().put("task", "battery"))
            "scan phone" in q || "rescan" in q || "refresh apps" in q || "apps scan" in q ->
                ActionCommand("run_local_task", JSONObject().put("task", "scan_phone"))
            "read screen" in q || "screen padho" in q || "screen par kya hai" in q ->
                ActionCommand("run_local_task", JSONObject().put("task", "read_screen"))
            "list apps" in q || "kitne apps" in q || "all apps" in q ->
                ActionCommand("run_local_task", JSONObject().put("task", "list_apps"))
            "list models" in q || "find model" in q || "gguf" in q ->
                ActionCommand("run_local_task", JSONObject().put("task", "list_models"))

            // Global actions
            q in setOf("home", "go home", "home jao", "ghar") ->
                ActionCommand("global_action", JSONObject().put("name", "home"))
            q in setOf("back", "go back", "peeche", "piche", "wapas") ->
                ActionCommand("global_action", JSONObject().put("name", "back"))
            q in setOf("recents", "recent", "recent apps", "overview") ->
                ActionCommand("global_action", JSONObject().put("name", "recents"))
            q in setOf("notifications", "notification", "open notifications", "notification kholo") ->
                ActionCommand("global_action", JSONObject().put("name", "notifications"))
            "quick settings" in q || "control center" in q ->
                ActionCommand("global_action", JSONObject().put("name", "quick_settings"))
            "lock screen" in q || q == "lock phone" ->
                ActionCommand("global_action", JSONObject().put("name", "lock_screen"))
            "screenshot" in q || "screen shot" in q ->
                ActionCommand("global_action", JSONObject().put("name", "screenshot"))

            // Scroll / Swipe
            "scroll down" in q || "neeche scroll" in q || "niche scroll" in q || "neeche jao" in q ->
                ActionCommand("scroll", JSONObject().put("direction", "down"))
            "scroll up" in q || "upar scroll" in q || "upar jao" in q ->
                ActionCommand("scroll", JSONObject().put("direction", "up"))
            "swipe left" in q || "left swipe" in q || "baye swipe" in q ->
                ActionCommand("swipe", JSONObject().put("direction", "left"))
            "swipe right" in q || "right swipe" in q || "daye swipe" in q ->
                ActionCommand("swipe", JSONObject().put("direction", "right"))

            // Click commands
            q.startsWith("click ") ->
                ActionCommand("click_text", JSONObject().put("text", text.substring(6).trim()))
            q.endsWith(" par click") ->
                ActionCommand("click_text", JSONObject().put("text", text.substring(0, text.length - " par click".length).trim()))
            q.endsWith(" dabao") ->
                ActionCommand("click_text", JSONObject().put("text", text.substring(0, text.length - " dabao".length).trim()))

            // Type commands
            q.startsWith("type ") ->
                ActionCommand("type_text", JSONObject().put("text", text.substring(5).trim()))
            q.startsWith("likho ") ->
                ActionCommand("type_text", JSONObject().put("text", text.substring(6).trim()))

            // Find file
            q.startsWith("find file ") ->
                ActionCommand("find_file", JSONObject().put("query", text.substring("find file ".length).trim()))
            q.startsWith("search file ") ->
                ActionCommand("find_file", JSONObject().put("query", text.substring("search file ".length).trim()))
            q.startsWith("file dhundo ") ->
                ActionCommand("find_file", JSONObject().put("query", text.substring("file dhundo ".length).trim()))

            // Avoid intercepting compound multi-step commands ("youtube kholo aur search karo")
            " aur " in q || " phir " in q || " and " in q || " then " in q -> null

            // Dynamic open app
            q.startsWith("open ") -> {
                val app = text.substring(5).trim()
                if (app.isNotEmpty()) ActionCommand("open_app", JSONObject().put("app", app)) else null
            }
            q.endsWith(" kholo") -> {
                val app = text.substring(0, text.length - " kholo".length).trim()
                if (app.isNotEmpty()) ActionCommand("open_app", JSONObject().put("app", app)) else null
            }
            q.endsWith(" chalao") -> {
                val app = text.substring(0, text.length - " chalao".length).trim()
                if (app.isNotEmpty()) ActionCommand("open_app", JSONObject().put("app", app)) else null
            }

            else -> null
        }
    }

    fun parseJsonPlan(raw: String): ParsedPlan {
        val cleaned = raw
            .replace("```json", "")
            .replace("```", "")
            .trim()

        val result = mutableListOf<ActionCommand>()
        var planText = ""

        // 1. Try single JSON object first (supports {"plan":"...","actions":[...]})
        val objStart = cleaned.indexOf('{')
        val objEnd = cleaned.lastIndexOf('}')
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

        // 2. Try standalone JSON array
        val arrStart = cleaned.indexOf('[')
        val arrEnd = cleaned.lastIndexOf(']')
        if (arrStart >= 0 && arrEnd > arrStart) {
            try {
                val arr = JSONArray(cleaned.substring(arrStart, arrEnd + 1))
                for (i in 0 until arr.length()) {
                    val obj = arr.optJSONObject(i) ?: continue
                    val action = normalizeAction(obj.optString("action", obj.optString("tool", "")))
                    if (action.isNotEmpty()) result.add(ActionCommand(action, obj))
                }
            } catch (_: Exception) {
            }
        }

        return ParsedPlan(planText, result)
    }

    private fun normalizeAction(raw: String): String {
        return raw.trim().lowercase(Locale.ROOT).replace('-', '_').replace(' ', '_')
    }

    private fun buildLlamaPrompt(goal: String, step: Int, lastObservation: String): String {
        val invCtx = inventory.buildCompactPromptContext(goal)
        val screenCtx = JarvisAccessibilityService.instance?.getCompactScreenContext(220)
            ?: "Screen: accessibility off"

        return buildString {
            append("You are Jarvis offline Android agent. Reply ONLY with compact JSON action or short Hinglish reply.\n")
            append("Actions: open_app(app), click_text(text), type_text(text,submit), scroll(direction), global_action(name), torch(mode,duration_ms), volume(mode,level), set_alarm(hour,minute), set_timer(seconds), open_panel(panel), find_file(query), run_local_task(task), reply(text).\n")
            append(invCtx).append('\n')
            append(screenCtx).append('\n')
            if (lastObservation.isNotEmpty()) append("Last: ").append(lastObservation.take(120)).append('\n')
            append("Step:$step Goal:$goal\nJSON:")
        }
    }

    private fun sleepQuietly(ms: Long) {
        try {
            Thread.sleep(ms)
        } catch (_: InterruptedException) {
        }
    }
}
