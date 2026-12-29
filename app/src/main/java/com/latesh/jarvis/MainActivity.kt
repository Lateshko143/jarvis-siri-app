package com.latesh.jarvis

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.net.Uri
import android.os.BatteryManager
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.provider.Settings
import android.speech.RecognizerIntent
import android.speech.tts.TextToSpeech
import android.view.Gravity
import android.view.inputmethod.InputMethodManager
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors

class MainActivity : Activity(), TextToSpeech.OnInitListener {

    private data class ActionCommand(
        val action: String,
        val params: JSONObject
    )

    private data class ActionResult(
        val ok: Boolean,
        val message: String,
        val needsAccessibility: Boolean = false
    )

    private val worker = Executors.newSingleThreadExecutor()
    private lateinit var cache: LocalMemoryCache
    private lateinit var inventory: PhoneInventoryScanner

    private lateinit var status: TextView
    private lateinit var inventoryInfo: TextView
    private lateinit var input: EditText
    private lateinit var output: TextView
    private lateinit var outputScroll: ScrollView
    private lateinit var send: Button
    private lateinit var micBtn: Button
    private lateinit var scanBtn: Button
    private lateinit var permsBtn: Button
    private lateinit var modelBtn: Button

    private var tts: TextToSpeech? = null
    private var ttsReady = false
    @Volatile
    private var modelLoaded = false

    private val prefs by lazy { getSharedPreferences("jarvis_local_cfg", MODE_PRIVATE) }

    private val bg = 0xFF10141D.toInt()
    private val panel = 0xFF202938.toInt()
    private val white = 0xFFF1F5F9.toInt()
    private val muted = 0xFF94A3B8.toInt()
    private val accent = 0xFF5EEAD4.toInt()
    private val warn = 0xFFFCA5A5.toInt()

    private val voiceRequestCode = 1001
    private val audioPermRequestCode = 1002
    private val maxAutonomousSteps = 4

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        cache = LocalMemoryCache(this)
        inventory = PhoneInventoryScanner(this)
        tts = TextToSpeech(this, this)

        buildUi()

        // Load cached inventory immediately, then refresh in background
        val cachedSummary = inventory.loadFromDb()
        updateInventoryBanner(cachedSummary)
        runInventoryScan(silent = true)

        val savedPath = prefs.getString("model_path", "").orEmpty()
        if (savedPath.isNotEmpty() && File(savedPath).exists()) {
            loadLocalModel(savedPath)
        }
    }

    override fun onResume() {
        super.onResume()
        updateInventoryBanner(inventory.getSummary())
    }

    private fun buildUi() {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(24, 32, 24, 24)
            setBackgroundColor(bg)
        }

        val top = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val title = TextView(this).apply {
            text = "JARVIS AGENT"
            textSize = 20f
            setTextColor(white)
        }
        scanBtn = Button(this).apply {
            text = "Scan"
            setOnClickListener { runInventoryScan(silent = false) }
        }
        permsBtn = Button(this).apply {
            text = "Perms"
            setOnClickListener { showPermissionsDialog() }
        }
        modelBtn = Button(this).apply {
            text = "Model"
            setOnClickListener { showModelDialog() }
        }
        top.addView(title, LinearLayout.LayoutParams(0, -2, 1f))
        top.addView(scanBtn)
        top.addView(permsBtn)
        top.addView(modelBtn)
        root.addView(top)

        status = TextView(this).apply {
            text = "● Ready (Autonomous Offline Agent)"
            setTextColor(accent)
            textSize = 14f
            setPadding(0, 10, 0, 2)
        }
        root.addView(status)

        inventoryInfo = TextView(this).apply {
            text = "Inventory loading…"
            setTextColor(muted)
            textSize = 12f
            setPadding(0, 0, 0, 10)
        }
        root.addView(inventoryInfo)

        outputScroll = ScrollView(this)
        output = TextView(this).apply {
            text = buildString {
                append("Namaste! Main Jarvis (Autonomous Offline AI Agent) hoon.\n")
                append("• Direct commands: youtube kholo, back, home, recents, notifications, quick settings, screenshot, lock screen, scroll down/up, swipe left/right, click <text>, type <text>, read screen, find file <name>, battery, time, scan phone.\n")
                append("• JSON actions: open_app, click_text, type_text, scroll, global_action, find_file, run_local_task.\n")
                append("• Local .gguf model ke saath multi-step autonomous loop bhi chalega.")
            }
            textSize = 15f
            setTextColor(white)
            setPadding(20, 20, 20, 20)
            setBackgroundColor(panel)
            setTextIsSelectable(true)
        }
        outputScroll.addView(output)
        root.addView(outputScroll, LinearLayout.LayoutParams(-1, 0, 1f))

        input = EditText(this).apply {
            hint = "Command, JSON action, ya sawal likhiye..."
            setTextColor(white)
            setHintTextColor(muted)
            maxLines = 4
        }
        root.addView(input)

        val btnRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
        }
        micBtn = Button(this).apply {
            text = "🎤 Speak"
            setOnClickListener { startVoiceInput() }
        }
        send = Button(this).apply {
            text = "Run Jarvis"
            setOnClickListener { submit() }
        }
        btnRow.addView(micBtn, LinearLayout.LayoutParams(0, -2, 1f))
        btnRow.addView(send, LinearLayout.LayoutParams(0, -2, 1f))
        root.addView(btnRow)

        setContentView(root)
    }

    private fun updateInventoryBanner(summary: PhoneInventoryScanner.ScanSummary) {
        val accText = if (JarvisAccessibilityService.isReady()) "ON" else "OFF"
        val storageText = if (summary.storageReadable) "ON" else "OFF"
        val modelText = if (modelLoaded) "ON" else "OFF"
        inventoryInfo.text =
            "Apps: ${summary.appCount} | Files: ${summary.fileCount} | Access: $accText | Storage: $storageText | LLM: $modelText"
    }

    private fun runInventoryScan(silent: Boolean) {
        if (!silent) {
            setStatus("● Scanning phone inventory…", accent)
        }
        worker.execute {
            val summary = try {
                inventory.scanAll()
            } catch (e: Exception) {
                if (!silent) {
                    runOnUiThread {
                        if (!isFinishing && !isDestroyed) {
                            setStatus("● Scan error", warn)
                            output.text = "Inventory scan failed: ${e.message}"
                        }
                    }
                }
                return@execute
            }

            runOnUiThread {
                if (!isFinishing && !isDestroyed) {
                    updateInventoryBanner(summary)
                    if (!silent) {
                        val storageNote = if (summary.storageReadable) "" else
                            "\nTip: Poora /sdcard/ scan karne ke liye 'Perms' se All Files Access ON karein."
                        val msg = "Phone scan complete! ${summary.appCount} apps aur ${summary.fileCount} files/folders memory mein save ho gaye.$storageNote"
                        setStatus("● Inventory Updated", accent)
                        output.text = msg
                        speak("Scan complete. ${summary.appCount} apps aur ${summary.fileCount} files mil gayi.")
                    }
                }
            }
        }
    }

    override fun onInit(initStatus: Int) {
        if (initStatus == TextToSpeech.SUCCESS) {
            val result = tts?.setLanguage(Locale("hi", "IN"))
            ttsReady = result != TextToSpeech.LANG_MISSING_DATA &&
                result != TextToSpeech.LANG_NOT_SUPPORTED
        }
    }

    private fun speak(text: String) {
        if (ttsReady && text.isNotBlank()) {
            tts?.speak(text.take(280), TextToSpeech.QUEUE_FLUSH, null, "jarvis_reply")
        }
    }

    private fun setStatus(text: String, color: Int) {
        status.text = text
        status.setTextColor(color)
    }

    private fun startVoiceInput() {
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), audioPermRequestCode)
            return
        }
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, "hi-IN")
            putExtra(RecognizerIntent.EXTRA_PROMPT, "Jarvis sun raha hai...")
        }
        try {
            startActivityForResult(intent, voiceRequestCode)
        } catch (_: Exception) {
            setStatus("● Voice input available nahi hai", warn)
        }
    }

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == audioPermRequestCode &&
            grantResults.isNotEmpty() &&
            grantResults[0] == PackageManager.PERMISSION_GRANTED
        ) {
            startVoiceInput()
        } else if (requestCode == audioPermRequestCode) {
            setStatus("● Microphone permission required", warn)
        }
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == voiceRequestCode && resultCode == RESULT_OK && data != null) {
            val matches = data.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)
            val spokenText = matches?.firstOrNull().orEmpty().trim()
            if (spokenText.isNotEmpty()) {
                input.setText(spokenText)
                submit()
            }
        }
    }

    private fun submit() {
        val userText = input.text.toString().trim()
        if (userText.isBlank()) {
            input.error = "Command ya sawal likhiye"
            return
        }
        (getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager)
            .hideSoftInputFromWindow(input.windowToken, 0)

        setUiBusy(true)
        setStatus("● Executing…", accent)
        output.text = "Command: $userText\n\nProcessing…"

        worker.execute {
            runAutonomousPipeline(userText)
        }
    }

    private fun setUiBusy(busy: Boolean) {
        send.isEnabled = !busy
        micBtn.isEnabled = !busy
        scanBtn.isEnabled = !busy
        input.isEnabled = !busy
    }

    private fun runAutonomousPipeline(userInput: String) {
        // 1. Check if user directly passed structured JSON action(s)
        val directJsonActions = parseJsonActions(userInput)
        if (directJsonActions.isNotEmpty()) {
            executeActionBatch(userInput, directJsonActions, sourceLabel = "JSON Action")
            return
        }

        // 2. Check fast offline natural/Hinglish/English command parser
        val parsedLocal = parseDirectVoiceCommand(userInput)
        if (parsedLocal != null) {
            executeActionBatch(userInput, listOf(parsedLocal), sourceLabel = "Local Action")
            return
        }

        // 3. Check local Q&A cache
        val hit = try {
            cache.find(userInput)
        } catch (_: Exception) {
            null
        }
        if (hit != null) {
            finishUi(userInput, hit.answer, hit.provider, ok = true, speakText = hit.answer)
            return
        }

        // 4. Run autonomous LlamaEngine JSON action loop if offline model is loaded
        if (!modelLoaded) {
            val msg = buildString {
                append("Yeh direct local command match nahi hui aur offline .gguf model load nahi hua hai.\n")
                append("• Upar 'Model' button se .gguf file load karein.\n")
                append("• Ya direct JSON command try karein, jaise:\n")
                append("  {\"action\":\"open_app\",\"app\":\"youtube\"}\n")
                append("  {\"action\":\"global_action\",\"name\":\"screenshot\"}\n")
                append("  {\"action\":\"scroll\",\"direction\":\"down\"}")
            }
            finishUi(userInput, msg, "No Model", ok = false, speakText = null)
            return
        }

        val logLines = mutableListOf<String>()
        var lastObservation = ""
        var finalSpeak = ""
        var overallOk = true
        val executedHistory = mutableSetOf<String>()

        for (step in 1..maxAutonomousSteps) {
            val prompt = buildLlamaAgentPrompt(userInput, step, lastObservation)
            postLog(userInput, "Step $step/$maxAutonomousSteps: Soch raha hoon…", logLines)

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

            val actions = parseJsonActions(raw)
            if (actions.isEmpty()) {
                // Plain conversational answer from LlamaEngine
                logLines.add(raw)
                finalSpeak = raw
                try {
                    cache.save(userInput, raw, "Local Llama")
                } catch (_: Exception) {
                }
                break
            }

            var stopLoop = false
            for (cmd in actions) {
                if (cmd.action == "reply" || cmd.action == "done" || cmd.action == "speak") {
                    val replyMsg = cmd.params.optString("text",
                        cmd.params.optString("message", cmd.params.optString("reply", "Done.")))
                    logLines.add("Jarvis: $replyMsg")
                    finalSpeak = replyMsg
                    stopLoop = true
                    break
                }

                val sig = "${cmd.action}:${cmd.params}"
                if (!executedHistory.add(sig) && cmd.action != "scroll") {
                    logLines.add("Loop guard: repeated action skipped (${cmd.action})")
                    stopLoop = true
                    break
                }

                val result = executeSingleAction(cmd)
                logLines.add("Step $step [${cmd.action}]: ${result.message}")
                lastObservation = result.message
                finalSpeak = result.message
                postLog(userInput, "Running step $step…", logLines)

                if (!result.ok) {
                    overallOk = false
                    if (result.needsAccessibility) {
                        stopLoop = true
                        break
                    }
                } else {
                    val doneFlag = cmd.params.optBoolean("done", false)
                    if (doneFlag) {
                        stopLoop = true
                        break
                    }
                    // Allow target app/UI to settle before next autonomous step
                    sleepQuietly(if (cmd.action == "open_app") 750L else 420L)
                }
            }

            if (stopLoop) break
        }

        val combined = logLines.joinToString("\n").ifBlank { "Koi action execute nahi hua." }
        finishUi(userInput, combined, "Autonomous Loop", ok = overallOk, speakText = finalSpeak)
    }

    private fun executeActionBatch(userInput: String, actions: List<ActionCommand>, sourceLabel: String) {
        val logLines = mutableListOf<String>()
        var overallOk = true
        var lastSpeak = ""

        for ((idx, cmd) in actions.withIndex()) {
            val result = executeSingleAction(cmd)
            logLines.add(
                if (actions.size > 1) "${idx + 1}. [${cmd.action}] ${result.message}"
                else result.message
            )
            lastSpeak = result.message
            if (!result.ok) {
                overallOk = false
                if (result.needsAccessibility) break
            } else if (idx < actions.lastIndex) {
                sleepQuietly(if (cmd.action == "open_app") 700L else 400L)
            }
        }

        finishUi(
            userInput = userInput,
            body = logLines.joinToString("\n"),
            statusLabel = sourceLabel,
            ok = overallOk,
            speakText = lastSpeak
        )
    }

    private fun executeSingleAction(cmd: ActionCommand): ActionResult {
        val p = cmd.params
        return when (cmd.action) {
            "open_app" -> {
                val target = p.optString("app",
                    p.optString("name", p.optString("package", p.optString("target", "")))).trim()
                if (target.isEmpty()) return ActionResult(false, "App ka naam missing hai.")
                openAppSmart(target)
            }

            "click_text" -> {
                val text = p.optString("text", p.optString("target", p.optString("label", ""))).trim()
                if (text.isEmpty()) return ActionResult(false, "Click karne ke liye text missing hai.")
                val service = JarvisAccessibilityService.instance
                    ?: return ActionResult(
                        false,
                        "Accessibility Service OFF hai. 'Perms' button se ON karein.",
                        needsAccessibility = true
                    )
                val ok = service.clickByText(text)
                if (ok) ActionResult(true, "'$text' par click kar diya.")
                else ActionResult(false, "Screen par '$text' nahi mila.")
            }

            "type_text" -> {
                val text = p.optString("text", p.optString("value", "")).trim()
                val field = p.optString("field", p.optString("hint", "")).ifBlank { null }
                val submit = p.optBoolean("submit", false)
                if (text.isEmpty()) return ActionResult(false, "Type karne ke liye text missing hai.")
                val service = JarvisAccessibilityService.instance
                    ?: return ActionResult(
                        false,
                        "Accessibility Service OFF hai. 'Perms' button se ON karein.",
                        needsAccessibility = true
                    )
                val ok = service.typeText(text, field, submit)
                if (ok) ActionResult(true, "'$text' type kar diya${if (submit) " aur submit kiya." else "."}")
                else ActionResult(false, "Input box nahi mila ya text type nahi ho paya.")
            }

            "scroll", "swipe" -> {
                val dir = p.optString("direction", p.optString("dir", p.optString("target", "down")))
                val service = JarvisAccessibilityService.instance
                    ?: return ActionResult(
                        false,
                        "Accessibility Service OFF hai. 'Perms' button se ON karein.",
                        needsAccessibility = true
                    )
                val ok = if (cmd.action == "swipe") service.swipe(dir) else service.scroll(dir)
                if (ok) ActionResult(true, "$dir direction mein ${cmd.action} kar diya.")
                else ActionResult(false, "$dir direction mein ${cmd.action} fail hua.")
            }

            "global_action" -> {
                val name = p.optString("name",
                    p.optString("action_name", p.optString("target", p.optString("command", "")))).trim()
                if (name.isEmpty()) return ActionResult(false, "Global action name missing hai.")
                val service = JarvisAccessibilityService.instance
                    ?: return ActionResult(
                        false,
                        "Accessibility Service OFF hai. 'Perms' button se ON karein.",
                        needsAccessibility = true
                    )
                val ok = service.performGlobalActionByName(name)
                if (ok) ActionResult(true, "Global action '$name' execute ho gaya.")
                else ActionResult(false, "Global action '$name' support nahi hua ya fail hua.")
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
            packageManager.getLaunchIntentForPackage(pkg)
        } catch (_: Exception) {
            null
        } ?: return ActionResult(false, "'$query' app phone mein install nahi mila.")

        launchIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        return try {
            startActivity(launchIntent)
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
                val bm = registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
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
                runOnUiThread {
                    if (!isFinishing && !isDestroyed) updateInventoryBanner(s)
                }
                ActionResult(true, "Scan complete: ${s.appCount} apps aur ${s.fileCount} files indexed.")
            }

            "read_screen", "screen" -> {
                val service = JarvisAccessibilityService.instance
                    ?: return ActionResult(
                        false,
                        "Accessibility Service OFF hai. 'Perms' se ON karein.",
                        needsAccessibility = true
                    )
                val summary = service.readUiTreeSummary(maxItems = 25)
                ActionResult(true, "Screen (${JarvisAccessibilityService.lastPackageName}):\n$summary")
            }

            "list_apps" -> {
                val apps = inventory.cachedApps
                if (apps.isEmpty()) {
                    inventory.scanApps()
                }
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

            "open_accessibility" -> {
                openIntentSafely(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
                ActionResult(true, "Accessibility settings khol raha hoon.")
            }

            "open_storage" -> {
                openStorageSettings()
                ActionResult(true, "Storage permission settings khol raha hoon.")
            }

            "open_overlay" -> {
                openOverlaySettings()
                ActionResult(true, "Overlay permission settings khol raha hoon.")
            }

            else -> ActionResult(false, "Unknown local task: $task")
        }
    }

    private fun parseDirectVoiceCommand(raw: String): ActionCommand? {
        val text = raw.trim()
        val q = text.lowercase(Locale.ROOT)

        return when {
            // Local tasks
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
            q.startsWith("click ") -> {
                val target = text.substring(6).trim()
                ActionCommand("click_text", JSONObject().put("text", target))
            }
            q.endsWith(" par click") -> {
                val target = text.substring(0, text.length - " par click".length).trim()
                ActionCommand("click_text", JSONObject().put("text", target))
            }
            q.endsWith(" dabao") -> {
                val target = text.substring(0, text.length - " dabao".length).trim()
                ActionCommand("click_text", JSONObject().put("text", target))
            }

            // Type commands
            q.startsWith("type ") -> {
                val value = text.substring(5).trim()
                ActionCommand("type_text", JSONObject().put("text", value))
            }
            q.startsWith("likho ") -> {
                val value = text.substring(6).trim()
                ActionCommand("type_text", JSONObject().put("text", value))
            }

            // Find file commands
            q.startsWith("find file ") -> {
                val query = text.substring("find file ".length).trim()
                ActionCommand("find_file", JSONObject().put("query", query))
            }
            q.startsWith("search file ") -> {
                val query = text.substring("search file ".length).trim()
                ActionCommand("find_file", JSONObject().put("query", query))
            }
            q.startsWith("file dhundo ") -> {
                val query = text.substring("file dhundo ".length).trim()
                ActionCommand("find_file", JSONObject().put("query", query))
            }

            // Dynamic Open App commands (works with ALL scanned apps!)
            q.startsWith("open ") -> {
                val appName = text.substring(5).trim()
                if (appName.isNotEmpty()) ActionCommand("open_app", JSONObject().put("app", appName))
                else null
            }
            q.endsWith(" kholo") -> {
                val appName = text.substring(0, text.length - " kholo".length).trim()
                if (appName.isNotEmpty()) ActionCommand("open_app", JSONObject().put("app", appName))
                else null
            }
            q.endsWith(" chalao") -> {
                val appName = text.substring(0, text.length - " chalao".length).trim()
                if (appName.isNotEmpty()) ActionCommand("open_app", JSONObject().put("app", appName))
                else null
            }

            else -> null
        }
    }

    private fun parseJsonActions(raw: String): List<ActionCommand> {
        val cleaned = raw
            .replace("```json", "")
            .replace("```", "")
            .trim()

        val result = mutableListOf<ActionCommand>()

        // 1. Try JSON array first
        val arrStart = cleaned.indexOf('[')
        val arrEnd = cleaned.lastIndexOf(']')
        if (arrStart >= 0 && arrEnd > arrStart) {
            try {
                val arr = JSONArray(cleaned.substring(arrStart, arrEnd + 1))
                for (i in 0 until arr.length()) {
                    val obj = arr.optJSONObject(i) ?: continue
                    val action = normalizeActionName(obj.optString("action", obj.optString("tool", "")))
                    if (action.isNotEmpty()) {
                        result.add(ActionCommand(action, obj))
                    }
                }
                if (result.isNotEmpty()) return result
            } catch (_: Exception) {
            }
        }

        // 2. Try single JSON object
        val objStart = cleaned.indexOf('{')
        val objEnd = cleaned.lastIndexOf('}')
        if (objStart >= 0 && objEnd > objStart) {
            try {
                val obj = JSONObject(cleaned.substring(objStart, objEnd + 1))
                val nestedArr = obj.optJSONArray("actions")
                if (nestedArr != null) {
                    for (i in 0 until nestedArr.length()) {
                        val item = nestedArr.optJSONObject(i) ?: continue
                        val action = normalizeActionName(item.optString("action", item.optString("tool", "")))
                        if (action.isNotEmpty()) {
                            result.add(ActionCommand(action, item))
                        }
                    }
                    if (result.isNotEmpty()) return result
                }

                val action = normalizeActionName(obj.optString("action", obj.optString("tool", "")))
                if (action.isNotEmpty()) {
                    result.add(ActionCommand(action, obj))
                }
            } catch (_: Exception) {
            }
        }

        return result
    }

    private fun normalizeActionName(raw: String): String {
        return raw.trim().lowercase(Locale.ROOT).replace('-', '_').replace(' ', '_')
    }

    private fun buildLlamaAgentPrompt(goal: String, step: Int, lastObservation: String): String {
        val invCtx = inventory.buildCompactPromptContext(goal)
        val screenCtx = JarvisAccessibilityService.instance?.getCompactScreenContext(240)
            ?: "Screen: accessibility off"

        return buildString {
            append("You are Jarvis offline Android agent. Reply ONLY with compact JSON action or short Hinglish answer.\n")
            append("Actions: ")
            append("{\"action\":\"open_app\",\"app\":\"name\"}, ")
            append("{\"action\":\"click_text\",\"text\":\"btn\"}, ")
            append("{\"action\":\"type_text\",\"text\":\"val\",\"submit\":true}, ")
            append("{\"action\":\"scroll\",\"direction\":\"down\"}, ")
            append("{\"action\":\"global_action\",\"name\":\"home|back|recents|notifications|quick_settings|lock_screen|screenshot\"}, ")
            append("{\"action\":\"find_file\",\"query\":\"name\"}, ")
            append("{\"action\":\"run_local_task\",\"task\":\"time|date|battery|scan_phone|read_screen\"}, ")
            append("{\"action\":\"reply\",\"text\":\"msg\"}.\n")
            append(invCtx).append('\n')
            append(screenCtx).append('\n')
            if (lastObservation.isNotEmpty()) {
                append("LastResult: ").append(lastObservation.take(140)).append('\n')
            }
            append("Step:$step Goal:$goal\nJSON:")
        }
    }

    private fun postLog(userInput: String, statusText: String, logLines: List<String>) {
        val preview = logLines.joinToString("\n")
        runOnUiThread {
            if (!isFinishing && !isDestroyed) {
                setStatus("● $statusText", accent)
                output.text = "Command: $userInput\n\n$preview"
                outputScroll.post { outputScroll.fullScroll(ScrollView.FOCUS_DOWN) }
            }
        }
    }

    private fun finishUi(
        userInput: String,
        body: String,
        statusLabel: String,
        ok: Boolean,
        speakText: String?
    ) {
        runOnUiThread {
            if (!isFinishing && !isDestroyed) {
                setStatus("● $statusLabel", if (ok) accent else warn)
                output.text = "Command: $userInput\n\n$body"
                updateInventoryBanner(inventory.getSummary())
                if (ok && !speakText.isNullOrBlank()) {
                    speak(speakText)
                }
                setUiBusy(false)
            }
        }
    }

    private fun showPermissionsDialog() {
        val accOn = JarvisAccessibilityService.isReady()
        val storageOn = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            Environment.isExternalStorageManager()
        } else {
            checkSelfPermission(Manifest.permission.READ_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED
        }
        val overlayOn = Settings.canDrawOverlays(this)
        val audioOn = checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

        val items = arrayOf(
            "Accessibility Service: ${if (accOn) "ON" else "OFF (Tap to enable)"}",
            "All Files Access (/sdcard/): ${if (storageOn) "ON" else "OFF (Tap to enable)"}",
            "Overlay Permission: ${if (overlayOn) "ON" else "OFF (Tap to enable)"}",
            "Microphone (RECORD_AUDIO): ${if (audioOn) "ON" else "OFF (Tap to grant)"}"
        )

        AlertDialog.Builder(this)
            .setTitle("Jarvis Permissions")
            .setItems(items) { _, which ->
                when (which) {
                    0 -> openIntentSafely(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
                    1 -> openStorageSettings()
                    2 -> openOverlaySettings()
                    3 -> requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), audioPermRequestCode)
                }
            }
            .setPositiveButton("Close", null)
            .show()
    }

    private fun openStorageSettings() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val pkgIntent = Intent(
                Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
                Uri.parse("package:$packageName")
            )
            if (!openIntentSafely(pkgIntent)) {
                openIntentSafely(Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION))
            }
        } else {
            val appIntent = Intent(
                Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                Uri.parse("package:$packageName")
            )
            openIntentSafely(appIntent)
        }
    }

    private fun openOverlaySettings() {
        val intent = Intent(
            Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
            Uri.parse("package:$packageName")
        )
        openIntentSafely(intent)
    }

    private fun openIntentSafely(intent: Intent): Boolean {
        return try {
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            startActivity(intent)
            true
        } catch (_: Exception) {
            false
        }
    }

    private fun showModelDialog() {
        val currentPath = prefs.getString("model_path", "/sdcard/Download/model.gguf").orEmpty()
        val foundModels = inventory.findGgufModels()

        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(32, 16, 32, 8)
        }

        val edit = EditText(this).apply {
            hint = "/sdcard/Download/llama.gguf"
            setSingleLine(true)
            setText(currentPath)
        }
        container.addView(edit)

        if (foundModels.isNotEmpty()) {
            val hintTv = TextView(this).apply {
                text = "Found .gguf models (tap to select):"
                textSize = 12f
                setPadding(0, 14, 0, 6)
            }
            container.addView(hintTv)

            for (m in foundModels.take(4)) {
                val b = Button(this).apply {
                    text = m.name
                    setOnClickListener { edit.setText(m.path) }
                }
                container.addView(b)
            }
        }

        AlertDialog.Builder(this)
            .setTitle("Offline GGUF Model Path")
            .setMessage("Apni .gguf model file ka path daalein ya neeche se choose karein:")
            .setView(container)
            .setPositiveButton("Load Model") { _, _ ->
                val path = edit.text.toString().trim()
                prefs.edit().putString("model_path", path).apply()
                loadLocalModel(path)
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun loadLocalModel(path: String) {
        setStatus("● Loading Model…", accent)
        worker.execute {
            val ok = try {
                if (File(path).exists()) LlamaEngine.loadModel(path) else false
            } catch (_: Exception) {
                false
            }
            modelLoaded = ok
            runOnUiThread {
                if (!isFinishing && !isDestroyed) {
                    updateInventoryBanner(inventory.getSummary())
                    if (ok) {
                        setStatus("● Offline Model Ready", accent)
                    } else {
                        setStatus("● Model load failed (check path)", warn)
                    }
                }
            }
        }
    }

    private fun sleepQuietly(ms: Long) {
        try {
            Thread.sleep(ms)
        } catch (_: InterruptedException) {
        }
    }

    override fun onDestroy() {
        tts?.stop()
        tts?.shutdown()
        worker.shutdown()
        super.onDestroy()
    }
}
