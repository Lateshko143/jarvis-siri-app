package com.latesh.jarvis

import android.Manifest
import android.animation.ObjectAnimator
import android.animation.PropertyValuesHolder
import android.animation.ValueAnimator
import android.app.Activity
import android.app.AlertDialog
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.provider.Settings
import android.speech.RecognizerIntent
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.animation.AccelerateDecelerateInterpolator
import android.view.inputmethod.InputMethodManager
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors

class MainActivity : Activity() {

    companion object {
        const val EXTRA_START_VOICE = "com.latesh.jarvis.EXTRA_START_VOICE"
        const val EXTRA_OPEN_TODAY = "com.latesh.jarvis.EXTRA_OPEN_TODAY"
    }

    private val worker = Executors.newSingleThreadExecutor()
    private lateinit var engine: JarvisAgentEngine
    private lateinit var voiceManager: JarvisVoiceManager

    private lateinit var chipRow: LinearLayout
    private lateinit var chatScroll: ScrollView
    private lateinit var chatList: LinearLayout
    private lateinit var inputEt: EditText
    private lateinit var sendBtn: Button
    private lateinit var micBtn: FrameLayout
    private lateinit var modeBtn: Button
    private lateinit var orbToggleBtn: Button
    private lateinit var subtitleTv: TextView

    private var micPulseAnimator: ObjectAnimator? = null
    private var busy = false

    private val voiceRequestCode = 1001
    private val audioPermRequestCode = 1002
    private val notifPermRequestCode = 1003
    private val btPermRequestCode = 1004
    private val locPermRequestCode = 1005

    // Dark obsidian theme palette
    private val colBg = 0xFF070B14.toInt()
    private val colSurface = 0xFF0F172A.toInt()
    private val colCard = 0xFF141E30.toInt()
    private val colBorder = 0xFF26354D.toInt()
    private val colWhite = 0xFFF1F5F9.toInt()
    private val colMuted = 0xFF94A3B8.toInt()
    private val colCyan = 0xFF5EEAD4.toInt()
    private val colIndigo = 0xFF818CF8.toInt()
    private val colGreen = 0xFF4ADE80.toInt()
    private val colRed = 0xFFFCA5A5.toInt()
    private val colAmber = 0xFFFCD34D.toInt()

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

    private fun roundRect(fill: Int, radiusDp: Float, strokeColor: Int = 0, strokeDp: Int = 0): GradientDrawable {
        return GradientDrawable().apply {
            setColor(fill)
            cornerRadius = radiusDp * resources.displayMetrics.density
            if (strokeDp > 0) setStroke(dp(strokeDp), strokeColor)
        }
    }

    private fun timeNow(): String = SimpleDateFormat("hh:mm a", Locale.getDefault()).format(Date())

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        engine = JarvisAgentEngine.get(this)
        JarvisTts.init(this)

        voiceManager = JarvisVoiceManager(
            context = this,
            onResult = { spoken ->
                runOnUiThread {
                    if (!isFinishing && !isDestroyed) {
                        inputEt.setText(spoken)
                        submit(fromVoice = true)
                    }
                }
            },
            onState = { listening, statusMsg ->
                runOnUiThread {
                    if (!isFinishing && !isDestroyed) {
                        subtitleTv.text = "● $statusMsg"
                        subtitleTv.setTextColor(if (listening) colGreen else colCyan)
                        startMicPulse(fast = listening)
                    }
                }
            }
        )

        buildModernChatUi()
        engine.inventory.loadFromDb()
        refreshStatusChips()

        val welcome = buildString {
            append("Namaste! Jarvis Pro v2.0 (Autonomous Life OS) ready hai.\n")
            append("• Strict Hybrid Brain: Short commands instant local; lambe sawal/live market/news/coding automatic Gemini Cloud (+ 8-turn history + Google Search).\n")
            append("• Two-Way Voice & Bluetooth: Mic dabao -> sunega -> bolega -> Barge-In interrupt -> 'BT' mode mein hands-free loop.\n")
            append("• Creator Suite: PDF/Resume generator, file summary, image prompt share, aur media hooks.\n")
            append("• Life OS & Safety: Long-term SQLite memory/tasks, Today Dashboard + Morning Briefing, Link Scanner, SOS, aur Safe Assisted Mode (UPI/OTP par pause).")
        }
        addJarvisBubble("Life OS v2.0", welcome, colCyan)

        runInventoryScan(silent = true)

        val savedPath = engine.getSavedModelPath()
        if (savedPath.isNotEmpty() && File(savedPath).exists() && !JarvisAgentEngine.modelLoaded) {
            loadModelAsync(savedPath)
        }

        handleIncomingIntent(intent)
    }

    override fun onNewIntent(intent: Intent?) {
        super.onNewIntent(intent)
        if (intent != null) {
            setIntent(intent)
            handleIncomingIntent(intent)
        }
    }

    private fun handleIncomingIntent(i: Intent?) {
        if (i?.getBooleanExtra(EXTRA_START_VOICE, false) == true) {
            i.removeExtra(EXTRA_START_VOICE)
            inputEt.postDelayed({ startVoiceInput() }, 180L)
        }
        if (i?.getBooleanExtra(EXTRA_OPEN_TODAY, false) == true) {
            i.removeExtra(EXTRA_OPEN_TODAY)
            inputEt.postDelayed({ showTodayDashboard() }, 180L)
        }
    }

    override fun onResume() {
        super.onResume()
        refreshStatusChips()
        updateHeaderButtons()
    }

    private fun modeLabel(): String = when (JarvisTts.getVoiceMode()) {
        JarvisTts.VoiceMode.NORMAL -> "Norm"
        JarvisTts.VoiceMode.LIVE_BT -> "BT"
        JarvisTts.VoiceMode.SILENT -> "Mute"
    }

    private fun buildModernChatUi() {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(colBg)
        }

        // 1. Header Bar
        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(12), dp(12), dp(10), dp(10))
            setBackgroundColor(colSurface)
        }

        val miniOrb = FrameLayout(this).apply {
            background = GradientDrawable(
                GradientDrawable.Orientation.TL_BR,
                intArrayOf(0xFF00E5FF.toInt(), 0xFF6366F1.toInt(), 0xFF0F172A.toInt())
            ).apply {
                shape = GradientDrawable.OVAL
                setStroke(dp(1), colCyan)
            }
        }
        miniOrb.addView(
            TextView(this).apply {
                text = "J"
                textSize = 15f
                setTextColor(0xFFFFFFFF.toInt())
                typeface = Typeface.DEFAULT_BOLD
                gravity = Gravity.CENTER
            },
            FrameLayout.LayoutParams(-1, -1)
        )

        val titleCol = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(8), 0, dp(4), 0)
        }
        titleCol.addView(TextView(this).apply {
            text = "JARVIS PRO v2"
            textSize = 15f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(colWhite)
        })
        subtitleTv = TextView(this).apply {
            text = "● Autonomous Life OS"
            textSize = 11f
            setTextColor(colCyan)
        }
        titleCol.addView(subtitleTv)

        val todayBtn = headerBtn("Today", colAmber) { showTodayDashboard() }
        orbToggleBtn = headerBtn("Orb", colIndigo) { toggleOverlayOrb() }
        modeBtn = headerBtn(modeLabel(), colCyan) { cycleVoiceMode() }
        val logBtn = headerBtn("Log", colMuted) { showDebugLogDialog() }
        val settingsBtn = headerBtn("⚙", colWhite) { showSettingsDialog() }

        header.addView(miniOrb, LinearLayout.LayoutParams(dp(34), dp(34)))
        header.addView(titleCol, LinearLayout.LayoutParams(0, -2, 1f))
        header.addView(todayBtn, LinearLayout.LayoutParams(dp(48), dp(30)).apply { marginEnd = dp(4) })
        header.addView(orbToggleBtn, LinearLayout.LayoutParams(dp(42), dp(30)).apply { marginEnd = dp(4) })
        header.addView(modeBtn, LinearLayout.LayoutParams(dp(44), dp(30)).apply { marginEnd = dp(4) })
        header.addView(logBtn, LinearLayout.LayoutParams(dp(36), dp(30)).apply { marginEnd = dp(4) })
        header.addView(settingsBtn, LinearLayout.LayoutParams(dp(34), dp(30)))
        root.addView(header)

        root.addView(View(this).apply { setBackgroundColor(colBorder) }, LinearLayout.LayoutParams(-1, dp(1)))

        // 2. Live Status Chips Bar (includes BT!)
        val chipScroll = HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            setBackgroundColor(colSurface)
            setPadding(dp(10), dp(7), dp(10), dp(7))
        }
        chipRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        chipScroll.addView(chipRow)
        root.addView(chipScroll)

        // 3. Chat History
        chatScroll = ScrollView(this).apply {
            isVerticalScrollBarEnabled = false
            setPadding(dp(12), dp(10), dp(12), dp(10))
            clipToPadding = false
        }
        chatList = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        chatScroll.addView(chatList)
        root.addView(chatScroll, LinearLayout.LayoutParams(-1, 0, 1f))

        // 4. Quick Action Pills
        val quickScroll = HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            setPadding(dp(10), dp(5), dp(10), dp(3))
        }
        val quickRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val quickActions = listOf(
            "Briefing" to { runQuickText("morning briefing") },
            "Today" to { showTodayDashboard() },
            "Tasks" to { runQuickText("tasks") },
            "Create PDF" to { showQuickPdfDialog() },
            "Check Link" to { showQuickLinkCheckDialog() },
            "SOS" to { runQuickText("sos") },
            "Torch 2s" to { runQuickText("torch 2 sec") },
            "Battery" to { runQuickText("battery") },
            "Scan" to { runInventoryScan(silent = false) }
        )
        for ((label, action) in quickActions) {
            val pill = TextView(this).apply {
                text = label
                textSize = 11.5f
                setTextColor(colWhite)
                setPadding(dp(11), dp(6), dp(11), dp(6))
                background = roundRect(0xFF162235.toInt(), 15f, colBorder, 1)
                setOnClickListener { action() }
            }
            quickRow.addView(pill, LinearLayout.LayoutParams(-2, -2).apply { marginEnd = dp(6) })
        }
        quickScroll.addView(quickRow)
        root.addView(quickScroll)

        // 5. Modern Bottom Composer Bar with Barge-In Pulsing Mic
        val composer = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(10), dp(8), dp(10), dp(12))
            setBackgroundColor(colSurface)
        }

        inputEt = EditText(this).apply {
            hint = "Bolo, pucho, ya JSON action…"
            textSize = 14f
            setTextColor(colWhite)
            setHintTextColor(0xFF64748B.toInt())
            maxLines = 4
            setPadding(dp(14), dp(10), dp(14), dp(10))
            background = roundRect(colCard, 22f, colBorder, 1)
        }

        micBtn = FrameLayout(this).apply {
            background = GradientDrawable(
                GradientDrawable.Orientation.TL_BR,
                intArrayOf(0xFF4F46E5.toInt(), 0xFF06B6D4.toInt())
            ).apply {
                shape = GradientDrawable.OVAL
                setStroke(dp(2), colCyan)
            }
            elevation = dp(6).toFloat()
            setOnClickListener { startVoiceInput() }
        }
        micBtn.addView(
            TextView(this).apply {
                text = "🎤"
                textSize = 18f
                gravity = Gravity.CENTER
            },
            FrameLayout.LayoutParams(-1, -1)
        )
        startMicPulse(fast = false)

        sendBtn = Button(this).apply {
            text = "➤"
            textSize = 16f
            setTextColor(0xFF070B14.toInt())
            background = roundRect(colCyan, 22f)
            setPadding(0, 0, 0, 0)
            setOnClickListener { submit(fromVoice = false) }
        }

        composer.addView(inputEt, LinearLayout.LayoutParams(0, -2, 1f))
        composer.addView(micBtn, LinearLayout.LayoutParams(dp(44), dp(44)).apply { marginStart = dp(8) })
        composer.addView(sendBtn, LinearLayout.LayoutParams(dp(46), dp(44)).apply { marginStart = dp(6) })
        root.addView(composer)

        setContentView(root)
    }

    private fun headerBtn(label: String, textColor: Int, onClick: () -> Unit): Button {
        return Button(this).apply {
            text = label
            textSize = 10.5f
            isAllCaps = false
            setTextColor(textColor)
            setPadding(dp(2), 0, dp(2), 0)
            background = roundRect(colCard, 11f, colBorder, 1)
            setOnClickListener { onClick() }
        }
    }

    private fun updateHeaderButtons() {
        modeBtn.text = modeLabel()
        modeBtn.setTextColor(
            when (JarvisTts.getVoiceMode()) {
                JarvisTts.VoiceMode.LIVE_BT -> colGreen
                JarvisTts.VoiceMode.SILENT -> colRed
                JarvisTts.VoiceMode.NORMAL -> colCyan
            }
        )
        orbToggleBtn.text = if (JarvisOverlayService.isRunning) "Orb●" else "Orb"
        orbToggleBtn.setTextColor(if (JarvisOverlayService.isRunning) colGreen else colIndigo)
    }

    private fun cycleVoiceMode() {
        val next = JarvisTts.cycleVoiceMode(this)
        updateHeaderButtons()
        if (next == JarvisTts.VoiceMode.LIVE_BT) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
                checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) != PackageManager.PERMISSION_GRANTED
            ) {
                requestPermissions(arrayOf(Manifest.permission.BLUETOOTH_CONNECT), btPermRequestCode)
            }
            val btOk = voiceManager.isBluetoothHeadsetConnected()
            if (btOk) voiceManager.enableBluetoothRouting(true)
            Toast.makeText(
                this,
                if (btOk) "Live Bluetooth Two-Way Voice ON!" else "Live Loop ON (Bluetooth earbuds connect karein).",
                Toast.LENGTH_SHORT
            ).show()
        } else {
            voiceManager.enableBluetoothRouting(false)
            Toast.makeText(
                this,
                if (next == JarvisTts.VoiceMode.SILENT) "Silent Mode ON" else "Normal Voice Mode ON",
                Toast.LENGTH_SHORT
            ).show()
        }
        refreshStatusChips()
    }

    private fun startMicPulse(fast: Boolean) {
        micPulseAnimator?.cancel()
        micPulseAnimator = ObjectAnimator.ofPropertyValuesHolder(
            micBtn,
            PropertyValuesHolder.ofFloat("scaleX", 1f, if (fast) 1.15f else 1.06f, 1f),
            PropertyValuesHolder.ofFloat("scaleY", 1f, if (fast) 1.15f else 1.06f, 1f),
            PropertyValuesHolder.ofFloat("alpha", 1f, if (fast) 0.78f else 0.90f, 1f)
        ).apply {
            duration = if (fast) 620L else 1700L
            repeatCount = ValueAnimator.INFINITE
            interpolator = AccelerateDecelerateInterpolator()
            start()
        }
    }

    private fun refreshStatusChips() {
        chipRow.removeAllViews()
        val summary = engine.inventory.getSummary()
        val accOn = JarvisAccessibilityService.isReady()
        val storageOn = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            Environment.isExternalStorageManager()
        } else {
            checkSelfPermission(Manifest.permission.READ_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED
        }
        val llmOn = JarvisAgentEngine.modelLoaded
        val cloudOn = engine.hasCloudBrain()
        val orbOn = JarvisOverlayService.isRunning
        val micOn = checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
        val btOn = voiceManager.isBluetoothHeadsetConnected()

        chipRow.addView(statusChip("Access", accOn) { engine.hardware.openSystemPanel("accessibility") })
        chipRow.addView(statusChip("Storage", storageOn) { engine.hardware.openSystemPanel("storage") })
        chipRow.addView(statusChip("LLM", llmOn) { showSettingsDialog() })
        chipRow.addView(statusChip("Cloud", cloudOn) { showSettingsDialog() })
        chipRow.addView(statusChip("Orb", orbOn) { toggleOverlayOrb() })
        chipRow.addView(statusChip("Mic", micOn) {
            requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), audioPermRequestCode)
        })
        chipRow.addView(statusChip("BT", btOn) {
            if (btOn) cycleVoiceMode() else engine.hardware.openSystemPanel("bluetooth")
        })
        chipRow.addView(infoChip("Apps ${summary.appCount} • Files ${summary.fileCount}") {
            runInventoryScan(silent = false)
        })
        updateHeaderButtons()
    }

    private fun statusChip(name: String, on: Boolean, onClick: () -> Unit): TextView {
        val dot = if (on) colGreen else colRed
        val border = if (on) 0xFF1E4D3B.toInt() else 0xFF4C2328.toInt()
        val bg = if (on) 0xFF0E231D.toInt() else 0xFF231316.toInt()
        return TextView(this).apply {
            text = "● $name"
            textSize = 11f
            setTextColor(dot)
            setPadding(dp(9), dp(4), dp(9), dp(4))
            background = roundRect(bg, 13f, border, 1)
            setOnClickListener { onClick() }
            layoutParams = LinearLayout.LayoutParams(-2, -2).apply { marginEnd = dp(5) }
        }
    }

    private fun infoChip(label: String, onClick: () -> Unit): TextView {
        return TextView(this).apply {
            text = "↻ $label"
            textSize = 11f
            setTextColor(colCyan)
            setPadding(dp(9), dp(4), dp(9), dp(4))
            background = roundRect(0xFF0D222B.toInt(), 13f, 0xFF1C4654.toInt(), 1)
            setOnClickListener { onClick() }
            layoutParams = LinearLayout.LayoutParams(-2, -2).apply { marginEnd = dp(5) }
        }
    }

    private fun runQuickText(cmd: String) {
        inputEt.setText(cmd)
        submit(fromVoice = false)
    }

    private fun addUserBubble(text: String) {
        val wrapper = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.END
            layoutParams = LinearLayout.LayoutParams(-1, -2).apply {
                bottomMargin = dp(10)
                leftMargin = dp(50)
            }
        }
        val bubble = TextView(this).apply {
            this.text = text
            textSize = 14f
            setTextColor(0xFFFFFFFF.toInt())
            setPadding(dp(14), dp(10), dp(14), dp(10))
            setTextIsSelectable(true)
            background = GradientDrawable(
                GradientDrawable.Orientation.TL_BR,
                intArrayOf(0xFF0E7490.toInt(), 0xFF1D4ED8.toInt())
            ).apply {
                cornerRadii = floatArrayOf(
                    dp(18).toFloat(), dp(18).toFloat(),
                    dp(18).toFloat(), dp(18).toFloat(),
                    dp(4).toFloat(), dp(4).toFloat(),
                    dp(18).toFloat(), dp(18).toFloat()
                )
            }
        }
        wrapper.addView(bubble)
        wrapper.addView(TextView(this).apply {
            this.text = "You • ${timeNow()}"
            textSize = 10f
            setTextColor(colMuted)
            setPadding(0, dp(3), dp(4), 0)
        })
        chatList.addView(wrapper)
        scrollToBottom()
    }

    private data class JarvisBubbleRef(val badgeTv: TextView, val bodyTv: TextView, val metaTv: TextView)

    private fun addJarvisBubble(badge: String, text: String, badgeColor: Int): JarvisBubbleRef {
        val wrapper = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.START
            layoutParams = LinearLayout.LayoutParams(-1, -2).apply {
                bottomMargin = dp(12)
                rightMargin = dp(36)
            }
        }
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14), dp(10), dp(14), dp(10))
            background = GradientDrawable().apply {
                setColor(colCard)
                setStroke(dp(1), colBorder)
                cornerRadii = floatArrayOf(
                    dp(18).toFloat(), dp(18).toFloat(),
                    dp(18).toFloat(), dp(18).toFloat(),
                    dp(18).toFloat(), dp(18).toFloat(),
                    dp(4).toFloat(), dp(4).toFloat()
                )
            }
        }
        val badgeTv = TextView(this).apply {
            this.text = badge.uppercase(Locale.ROOT)
            textSize = 10f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(badgeColor)
            setPadding(0, 0, 0, dp(4))
        }
        val bodyTv = TextView(this).apply {
            this.text = text
            textSize = 14f
            setTextColor(colWhite)
            setLineSpacing(dp(2).toFloat(), 1.05f)
            setTextIsSelectable(true)
            setOnLongClickListener {
                val cb = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                cb.setPrimaryClip(ClipData.newPlainText("Jarvis", this.text))
                Toast.makeText(this@MainActivity, "Copied!", Toast.LENGTH_SHORT).show()
                true
            }
        }
        card.addView(badgeTv)
        card.addView(bodyTv)
        val metaTv = TextView(this).apply {
            this.text = "Jarvis • ${timeNow()}"
            textSize = 10f
            setTextColor(colMuted)
            setPadding(dp(4), dp(3), 0, 0)
        }
        wrapper.addView(card)
        wrapper.addView(metaTv)
        chatList.addView(wrapper)
        scrollToBottom()
        return JarvisBubbleRef(badgeTv, bodyTv, metaTv)
    }

    private fun scrollToBottom() {
        chatScroll.post { chatScroll.fullScroll(ScrollView.FOCUS_DOWN) }
    }

    private fun setBusy(isBusy: Boolean, subtitleText: String) {
        busy = isBusy
        sendBtn.isEnabled = !isBusy
        inputEt.isEnabled = !isBusy
        subtitleTv.text = subtitleText
        subtitleTv.setTextColor(if (isBusy) colAmber else colCyan)
        startMicPulse(fast = isBusy)
    }

    private fun submit(fromVoice: Boolean) {
        // Barge-In: stop TTS immediately on any new input
        JarvisTts.stop()
        if (busy) return
        val text = inputEt.text.toString().trim()
        if (text.isEmpty()) {
            inputEt.error = "Command likhiye"
            return
        }
        inputEt.setText("")
        hideKeyboard()

        addUserBubble(text)
        val pending = addJarvisBubble("Thinking", "Soch raha hoon…", colAmber)
        setBusy(true, "● Smart Router active…")

        worker.execute {
            val outcome = engine.processCommand(text) { progress, lines ->
                runOnUiThread {
                    if (!isFinishing && !isDestroyed) {
                        subtitleTv.text = "● $progress"
                        pending.bodyTv.text = buildString {
                            append(progress)
                            if (lines.isNotEmpty()) append('\n').append(lines.joinToString("\n"))
                        }
                        scrollToBottom()
                    }
                }
            }
            handleOutcomeOnUi(outcome, pending, fromVoice)
        }
    }

    private fun handleOutcomeOnUi(
        outcome: JarvisAgentEngine.AgentOutcome,
        pending: JarvisBubbleRef,
        fromVoice: Boolean
    ) {
        runOnUiThread {
            if (isFinishing || isDestroyed) return@runOnUiThread

            val color = when {
                outcome.pendingConfirmation != null -> colAmber
                !outcome.ok -> colRed
                outcome.healed -> colAmber
                outcome.provider.contains("Gemini", ignoreCase = true) -> colIndigo
                else -> colCyan
            }
            pending.badgeTv.text = outcome.provider.uppercase(Locale.ROOT)
            pending.badgeTv.setTextColor(color)
            pending.bodyTv.text = outcome.body
            pending.metaTv.text = "Jarvis • ${outcome.provider} • ${timeNow()}"
            scrollToBottom()
            refreshStatusChips()
            setBusy(false, "● Autonomous Life OS")

            val conf = outcome.pendingConfirmation
            if (conf != null) {
                showSafeModeConfirmDialog(conf)
            }

            if (outcome.speakText.isNotBlank()) {
                val shouldLoop = fromVoice &&
                    JarvisTts.getVoiceMode() == JarvisTts.VoiceMode.LIVE_BT &&
                    conf == null
                JarvisTts.speak(this, outcome.speakText) {
                    if (shouldLoop) {
                        runOnUiThread {
                            if (!isFinishing && !isDestroyed && !busy) {
                                inputEt.postDelayed({ startVoiceInput() }, 350L)
                            }
                        }
                    }
                }
            }
        }
    }

    private fun showSafeModeConfirmDialog(pending: JarvisAgentEngine.PendingConfirmation) {
        AlertDialog.Builder(this)
            .setTitle("🛡 Safe Assisted Mode Paused")
            .setMessage(
                "Sensitive screen detected:\n${pending.reason}\n\n" +
                    "Pending action: ${pending.currentAction.action}\n${pending.currentAction.params}\n\n" +
                    "Kya aap is action ko allow karna chahte hain?"
            )
            .setPositiveButton("Confirm & Continue") { _, _ ->
                val bubble = addJarvisBubble("Safe Mode", "Confirmed — continuing action…", colAmber)
                setBusy(true, "● Resuming confirmed action…")
                worker.execute {
                    val out = engine.resumePendingConfirmation(pending, allowSensitive = true) { p, _ ->
                        runOnUiThread { subtitleTv.text = "● $p" }
                    }
                    handleOutcomeOnUi(out, bubble, fromVoice = false)
                }
            }
            .setNegativeButton("Cancel") { _, _ ->
                val bubble = addJarvisBubble("Safe Mode", "Action cancelled by user.", colMuted)
                bubble.metaTv.text = "Jarvis • Safe Mode • ${timeNow()}"
            }
            .setCancelable(false)
            .show()
    }

    private fun startVoiceInput() {
        // Barge-In: interrupt TTS immediately when user taps mic
        JarvisTts.stop()

        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), audioPermRequestCode)
            return
        }

        val useBt = JarvisTts.getVoiceMode() == JarvisTts.VoiceMode.LIVE_BT
        val startedStreaming = voiceManager.startListening(useBluetooth = useBt)
        if (!startedStreaming) {
            // Fallback to standard RecognizerIntent dialog
            startMicPulse(fast = true)
            val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                putExtra(RecognizerIntent.EXTRA_LANGUAGE, "hi-IN")
                putExtra(RecognizerIntent.EXTRA_PROMPT, "Jarvis sun raha hai…")
            }
            try {
                startActivityForResult(intent, voiceRequestCode)
            } catch (_: Exception) {
                startMicPulse(fast = false)
                addJarvisBubble("Voice Error", "Speech recognition available nahi hai.", colRed)
            }
        }
    }

    private fun showTodayDashboard() {
        val scroll = ScrollView(this)
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18), dp(14), dp(18), dp(10))
        }

        val now = SimpleDateFormat("EEEE, dd MMM yyyy • hh:mm a", Locale.getDefault()).format(Date())
        box.addView(TextView(this).apply {
            text = "☀ $now\n🔋 Battery: ${engine.getBatteryText()}\n💾 Storage: ${engine.getStorageText()}"
            textSize = 13f
            setPadding(0, 0, 0, dp(10))
        })

        val briefingBtn = Button(this).apply {
            text = "▶ Run Live Morning Briefing"
            isAllCaps = false
        }
        box.addView(briefingBtn)

        // Pending Tasks
        val tasks = engine.cache.listTasks(includeDone = false, limit = 15)
        box.addView(TextView(this).apply {
            text = "\nPending Tasks (${tasks.size})"
            typeface = Typeface.DEFAULT_BOLD
            textSize = 14f
        })
        if (tasks.isEmpty()) {
            box.addView(TextView(this).apply { text = "Koi pending task nahi hai." })
        } else {
            for (t in tasks) {
                val row = LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                }
                row.addView(TextView(this).apply {
                    text = "• ${t.title} (${t.dueText})"
                    textSize = 13f
                }, LinearLayout.LayoutParams(0, -2, 1f))
                row.addView(Button(this).apply {
                    text = "Done"
                    isAllCaps = false
                    setOnClickListener {
                        engine.cache.setTaskDone(t.id, true)
                        Toast.makeText(this@MainActivity, "Marked done!", Toast.LENGTH_SHORT).show()
                        text = "✓"
                        isEnabled = false
                    }
                })
                box.addView(row)
            }
        }

        val addTaskEt = EditText(this).apply { hint = "Naya task likho…" }
        val addTaskBtn = Button(this).apply {
            text = "+ Add Task"
            isAllCaps = false
            setOnClickListener {
                val title = addTaskEt.text.toString().trim()
                if (title.isNotEmpty()) {
                    engine.cache.addTask(title, "Today", "normal")
                    addTaskEt.setText("")
                    Toast.makeText(this@MainActivity, "Task added!", Toast.LENGTH_SHORT).show()
                }
            }
        }
        box.addView(addTaskEt)
        box.addView(addTaskBtn)

        // Saved Memory Notes
        val notes = engine.cache.getNotes("", limit = 8)
        box.addView(TextView(this).apply {
            text = "\nSaved Memory & Habits (${notes.size})"
            typeface = Typeface.DEFAULT_BOLD
            textSize = 14f
        })
        if (notes.isEmpty()) {
            box.addView(TextView(this).apply { text = "Koi note save nahi hai." })
        } else {
            for (n in notes) {
                box.addView(TextView(this).apply {
                    text = "• [${n.category}] ${n.keyName}: ${n.content}"
                    textSize = 12f
                    setPadding(0, dp(2), 0, dp(2))
                })
            }
        }

        scroll.addView(box)
        val dialog = AlertDialog.Builder(this)
            .setTitle("Today Dashboard • Life OS")
            .setView(scroll)
            .setPositiveButton("Close", null)
            .show()

        briefingBtn.setOnClickListener {
            dialog.dismiss()
            runQuickText("morning briefing")
        }
    }

    private fun showDebugLogDialog() {
        val logs = engine.debugLogs.toList()
        if (logs.isEmpty()) {
            AlertDialog.Builder(this)
                .setTitle("Action Debug Log")
                .setMessage("Abhi tak koi action execute nahi hua hai.")
                .setPositiveButton("OK", null)
                .show()
            return
        }

        val items = logs.take(20).map { e ->
            val icon = if (e.ok) "✅" else "❌"
            val trace = if (e.retryTrace.isNotBlank()) " [${e.retryTrace}]" else ""
            "$icon ${e.time} ${e.action}: ${e.detail.take(65)}$trace"
        }.toTypedArray()

        AlertDialog.Builder(this)
            .setTitle("Debug Log (Tap any step to Retry)")
            .setItems(items) { _, which ->
                val entry = logs[which]
                val bubble = addJarvisBubble("Retry", "Retrying ${entry.action}…", colAmber)
                setBusy(true, "● Retrying ${entry.action}…")
                worker.execute {
                    val out = engine.retryDebugEntry(entry)
                    handleOutcomeOnUi(out, bubble, fromVoice = false)
                }
            }
            .setPositiveButton("Close", null)
            .show()
    }

    private fun showQuickPdfDialog() {
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18), dp(12), dp(18), dp(4))
        }
        val titleEt = EditText(this).apply { hint = "PDF Title (e.g. My Resume)" }
        val bodyEt = EditText(this).apply {
            hint = "Content likho (headings ke liye ':' use karein)"
            minLines = 4
        }
        val shareCb = CheckBox(this).apply { text = "Share sheet open karo after save" }
        box.addView(titleEt)
        box.addView(bodyEt)
        box.addView(shareCb)

        AlertDialog.Builder(this)
            .setTitle("On-Phone PDF Creator")
            .setView(box)
            .setPositiveButton("Create PDF") { _, _ ->
                val title = titleEt.text.toString().trim().ifEmpty { "Jarvis Note" }
                val body = bodyEt.text.toString().trim().ifEmpty { "Generated by Jarvis Pro." }
                val share = shareCb.isChecked
                val bubble = addJarvisBubble("Creator", "PDF bana raha hoon…", colAmber)
                worker.execute {
                    val res = engine.creator.createPdf(title, body, title, share)
                    runOnUiThread {
                        bubble.badgeTv.text = "CREATOR SUITE"
                        bubble.badgeTv.setTextColor(if (res.ok) colGreen else colRed)
                        bubble.bodyTv.text = res.message
                        if (res.ok) JarvisTts.speak(this, "PDF ban gayi hai.")
                    }
                }
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun showQuickLinkCheckDialog() {
        val et = EditText(this).apply { hint = "Suspicious SMS/WhatsApp link paste karein" }
        AlertDialog.Builder(this)
            .setTitle("Security Watchdog • Link Scanner")
            .setView(et)
            .setPositiveButton("Scan Link") { _, _ ->
                val url = et.text.toString().trim()
                if (url.isNotEmpty()) runQuickText("check link $url")
            }
            .setNegativeButton("Audit Perms") { _, _ ->
                val bubble = addJarvisBubble("Security Audit", SecurityWatchdog.getPermissionOverview(this), colCyan)
                bubble.metaTv.text = "Jarvis • Watchdog • ${timeNow()}"
            }
            .show()
    }

    private fun toggleOverlayOrb() {
        if (JarvisOverlayService.isRunning) {
            JarvisOverlayService.stop(this)
            orbToggleBtn.postDelayed({ refreshStatusChips() }, 250L)
            Toast.makeText(this, "Floating Orb band kar diya.", Toast.LENGTH_SHORT).show()
            return
        }
        if (!Settings.canDrawOverlays(this)) {
            AlertDialog.Builder(this)
                .setTitle("Overlay Permission Required")
                .setMessage("Floating orb dikhane ke liye 'Display over other apps' permission ON karein.")
                .setPositiveButton("Open Settings") { _, _ -> engine.hardware.openSystemPanel("overlay") }
                .setNegativeButton("Cancel", null)
                .show()
            return
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), notifPermRequestCode)
        }
        JarvisOverlayService.start(this)
        orbToggleBtn.postDelayed({ refreshStatusChips() }, 350L)
        Toast.makeText(this, "Floating Orb ON!", Toast.LENGTH_SHORT).show()
    }

    private fun runInventoryScan(silent: Boolean) {
        if (!silent) subtitleTv.text = "● Scanning phone inventory…"
        worker.execute {
            val summary = try {
                engine.inventory.scanAll()
            } catch (e: Exception) {
                if (!silent) {
                    runOnUiThread {
                        if (!isFinishing && !isDestroyed) {
                            addJarvisBubble("Scan Error", "Scan failed: ${e.message}", colRed)
                            subtitleTv.text = "● Autonomous Life OS"
                        }
                    }
                }
                return@execute
            }
            runOnUiThread {
                if (!isFinishing && !isDestroyed) {
                    refreshStatusChips()
                    subtitleTv.text = "● Autonomous Life OS"
                    if (!silent) {
                        val tip = if (summary.storageReadable) "" else "\nTip: Poora /sdcard/ scan ke liye Storage chip ON karein."
                        addJarvisBubble("Inventory", "Scan complete! ${summary.appCount} apps aur ${summary.fileCount} files indexed.$tip", colGreen)
                        JarvisTts.speak(this, "Scan complete. ${summary.appCount} apps aur ${summary.fileCount} files mil gayi.")
                    }
                }
            }
        }
    }

    private fun loadModelAsync(path: String) {
        subtitleTv.text = "● Loading offline model…"
        worker.execute {
            val ok = engine.loadLocalModel(path)
            runOnUiThread {
                if (!isFinishing && !isDestroyed) {
                    refreshStatusChips()
                    subtitleTv.text = "● Autonomous Life OS"
                    addJarvisBubble(
                        if (ok) "Offline LLM" else "Model Error",
                        if (ok) "Offline .gguf model ready: $path" else "Model load fail (check path): $path",
                        if (ok) colGreen else colRed
                    )
                }
            }
        }
    }

    private fun showSettingsDialog() {
        val scroll = ScrollView(this)
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(14), dp(20), dp(8))
        }

        box.addView(TextView(this).apply {
            text = "1. Offline Local Brain (.gguf)"
            typeface = Typeface.DEFAULT_BOLD
            textSize = 14f
        })
        val modelEt = EditText(this).apply {
            hint = "/sdcard/Download/model.gguf"
            setSingleLine(true)
            setText(engine.getSavedModelPath())
        }
        box.addView(modelEt)

        val foundModels = engine.inventory.findGgufModels()
        if (foundModels.isNotEmpty()) {
            for (m in foundModels.take(3)) {
                box.addView(Button(this).apply {
                    text = m.name
                    isAllCaps = false
                    setOnClickListener { modelEt.setText(m.path) }
                })
            }
        }

        box.addView(TextView(this).apply {
            text = "\n2. Cloud Brain (Gemini + Live Web Search)"
            typeface = Typeface.DEFAULT_BOLD
            textSize = 14f
        })
        val geminiKeyEt = EditText(this).apply {
            hint = "Optional Gemini API Key"
            setSingleLine(true)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            setText(engine.getGeminiApiKey())
        }
        box.addView(geminiKeyEt)

        val geminiModelEt = EditText(this).apply {
            hint = AiRouter.DEFAULT_GEMINI_MODEL
            setSingleLine(true)
            setText(engine.getGeminiModel())
        }
        box.addView(geminiModelEt)

        val searchCb = CheckBox(this).apply {
            text = "Enable Google Search Grounding (live news/market/weather)"
            isChecked = engine.isGoogleSearchEnabled()
        }
        box.addView(searchCb)

        box.addView(TextView(this).apply {
            text = "\n3. Safety Watchdog & Emergency SOS"
            typeface = Typeface.DEFAULT_BOLD
            textSize = 14f
        })
        val sosEt = EditText(this).apply {
            hint = "Family Emergency Phone Number"
            inputType = InputType.TYPE_CLASS_PHONE
            setSingleLine(true)
            setText(engine.getEmergencyNumber())
        }
        box.addView(sosEt)

        val permRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        permRow.addView(Button(this).apply {
            text = "Access"
            isAllCaps = false
            setOnClickListener { engine.hardware.openSystemPanel("accessibility") }
        }, LinearLayout.LayoutParams(0, -2, 1f))
        permRow.addView(Button(this).apply {
            text = "Loc"
            isAllCaps = false
            setOnClickListener {
                requestPermissions(
                    arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION),
                    locPermRequestCode
                )
            }
        }, LinearLayout.LayoutParams(0, -2, 1f))
        permRow.addView(Button(this).apply {
            text = "BT"
            isAllCaps = false
            setOnClickListener {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    requestPermissions(arrayOf(Manifest.permission.BLUETOOTH_CONNECT), btPermRequestCode)
                } else {
                    engine.hardware.openSystemPanel("bluetooth")
                }
            }
        }, LinearLayout.LayoutParams(0, -2, 1f))
        box.addView(permRow)

        box.addView(Button(this).apply {
            text = "Clear Chat, History & Cache"
            isAllCaps = false
            setOnClickListener {
                chatList.removeAllViews()
                engine.clearHistory()
                engine.cache.clearMemory()
                addJarvisBubble("Cleared", "Chat, conversation history, aur cache clear ho gaye.", colCyan)
            }
        })

        scroll.addView(box)
        AlertDialog.Builder(this)
            .setTitle("Jarvis Pro v2.0 Settings")
            .setView(scroll)
            .setPositiveButton("Save") { _, _ ->
                val path = modelEt.text.toString().trim()
                engine.saveSettings(
                    modelPath = path,
                    geminiKey = geminiKeyEt.text.toString(),
                    geminiModel = geminiModelEt.text.toString(),
                    useGoogleSearch = searchCb.isChecked,
                    emergencyNumber = sosEt.text.toString()
                )
                refreshStatusChips()
                if (path.isNotEmpty() && !JarvisAgentEngine.modelLoaded) loadModelAsync(path)
                Toast.makeText(this, "Settings saved locally!", Toast.LENGTH_SHORT).show()
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun hideKeyboard() {
        try {
            (getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager)
                .hideSoftInputFromWindow(inputEt.windowToken, 0)
        } catch (_: Exception) {
        }
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        refreshStatusChips()
        if (requestCode == audioPermRequestCode && grantResults.isNotEmpty() && grantResults[0] == PackageManager.PERMISSION_GRANTED) {
            startVoiceInput()
        }
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        startMicPulse(fast = false)
        if (requestCode == voiceRequestCode && resultCode == RESULT_OK && data != null) {
            val spoken = data.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)?.firstOrNull().orEmpty().trim()
            if (spoken.isNotEmpty()) {
                inputEt.setText(spoken)
                submit(fromVoice = true)
            }
        }
    }

    override fun onDestroy() {
        micPulseAnimator?.cancel()
        voiceManager.release()
        worker.shutdown()
        super.onDestroy()
    }
}
