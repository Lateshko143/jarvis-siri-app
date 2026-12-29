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
    }

    private val worker = Executors.newSingleThreadExecutor()
    private lateinit var engine: JarvisAgentEngine

    private lateinit var chipRow: LinearLayout
    private lateinit var chatScroll: ScrollView
    private lateinit var chatList: LinearLayout
    private lateinit var inputEt: EditText
    private lateinit var sendBtn: Button
    private lateinit var micBtn: FrameLayout
    private lateinit var micGlyph: TextView
    private lateinit var muteBtn: Button
    private lateinit var orbToggleBtn: Button
    private lateinit var subtitleTv: TextView

    private var micPulseAnimator: ObjectAnimator? = null
    private var busy = false

    private val voiceRequestCode = 1001
    private val audioPermRequestCode = 1002
    private val notifPermRequestCode = 1003

    // Dark theme palette
    private val colBg = 0xFF080D18.toInt()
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

    private fun roundRect(
        fillColor: Int,
        radiusDp: Float,
        strokeColor: Int = 0,
        strokeDp: Int = 0
    ): GradientDrawable {
        return GradientDrawable().apply {
            setColor(fillColor)
            cornerRadius = radiusDp * resources.displayMetrics.density
            if (strokeDp > 0) setStroke(dp(strokeDp), strokeColor)
        }
    }

    private fun timeNow(): String = SimpleDateFormat("hh:mm a", Locale.getDefault()).format(Date())

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        engine = JarvisAgentEngine.get(this)
        JarvisTts.init(this)

        buildModernChatUi()

        // Load cached inventory immediately, then refresh in background
        engine.inventory.loadFromDb()
        refreshStatusChips()

        val welcome = buildString {
            append("Namaste! Main Jarvis Pro (Autonomous Hybrid Agent) hoon.\n")
            append("• Hardware: torch 2 sec, volume 50%, mute, alarm 7:30, timer 5 min, call/sms, wifi/bluetooth panel.\n")
            append("• Screen Agent: youtube kholo, click <text>, type <text>, scroll down/up, screenshot, read screen.\n")
            append("• Hybrid Brain: Offline .gguf model + optional Gemini Cloud fallback (Settings icon dabao).\n")
            append("• Floating Orb: Upar 'Orb' dabakar kisi bhi app ke upar se Jarvis chalayein!")
        }
        addJarvisBubble("Ready", welcome, colCyan)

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
    }

    override fun onResume() {
        super.onResume()
        refreshStatusChips()
        updateHeaderButtons()
    }

    private fun buildModernChatUi() {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(colBg)
        }

        // 1. Modern Header Bar
        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(14), dp(14), dp(12), dp(12))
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
                textSize = 16f
                setTextColor(0xFFFFFFFF.toInt())
                typeface = Typeface.DEFAULT_BOLD
                gravity = Gravity.CENTER
            },
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
        )

        val titleCol = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(10), 0, dp(6), 0)
        }
        val titleTv = TextView(this).apply {
            text = "JARVIS PRO"
            textSize = 17f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(colWhite)
            letterSpacing = 0.05f
        }
        subtitleTv = TextView(this).apply {
            text = "● Autonomous Hybrid Agent"
            textSize = 11f
            setTextColor(colCyan)
        }
        titleCol.addView(titleTv)
        titleCol.addView(subtitleTv)

        orbToggleBtn = headerButton("Orb", colIndigo) { toggleOverlayOrb() }
        muteBtn = headerButton(if (JarvisTts.isMuted()) "🔇" else "🔊", colCyan) {
            val muted = JarvisTts.toggleMute(this)
            muteBtn.text = if (muted) "🔇" else "🔊"
            Toast.makeText(this, if (muted) "Voice replies muted" else "Voice replies ON", Toast.LENGTH_SHORT).show()
        }
        val settingsBtn = headerButton("⚙", colWhite) { showSettingsDialog() }

        header.addView(miniOrb, LinearLayout.LayoutParams(dp(36), dp(36)))
        header.addView(titleCol, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        header.addView(orbToggleBtn, LinearLayout.LayoutParams(dp(50), dp(32)).apply { marginEnd = dp(5) })
        header.addView(muteBtn, LinearLayout.LayoutParams(dp(38), dp(32)).apply { marginEnd = dp(5) })
        header.addView(settingsBtn, LinearLayout.LayoutParams(dp(38), dp(32)))
        root.addView(header)

        // Subtle divider
        root.addView(View(this).apply { setBackgroundColor(colBorder) }, LinearLayout.LayoutParams(-1, dp(1)))

        // 2. Live Status Chips Bar (horizontal scroll)
        val chipScroll = HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            setBackgroundColor(colSurface)
            setPadding(dp(10), dp(8), dp(10), dp(8))
        }
        chipRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        chipScroll.addView(chipRow)
        root.addView(chipScroll)

        // 3. Scrollable Modern Chat History
        chatScroll = ScrollView(this).apply {
            isVerticalScrollBarEnabled = false
            setPadding(dp(12), dp(10), dp(12), dp(10))
            clipToPadding = false
        }
        chatList = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
        }
        chatScroll.addView(chatList)
        root.addView(chatScroll, LinearLayout.LayoutParams(-1, 0, 1f))

        // 4. Quick Action Pills Row
        val quickScroll = HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            setPadding(dp(10), dp(6), dp(10), dp(4))
        }
        val quickRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
        }
        val quickActions = listOf(
            "Torch 2s" to "torch ko 2 second ke liye on karke off kar do",
            "Battery" to "battery",
            "Screen" to "read screen",
            "Shot" to "screenshot",
            "Wi-Fi" to "wifi panel",
            "Scan" to "scan phone",
            "Vol 50%" to "volume 50%"
        )
        for ((label, cmd) in quickActions) {
            val pill = TextView(this).apply {
                text = label
                textSize = 12f
                setTextColor(colWhite)
                setPadding(dp(12), dp(6), dp(12), dp(6))
                background = roundRect(0xFF162235.toInt(), 16f, colBorder, 1)
                setOnClickListener {
                    inputEt.setText(cmd)
                    submit()
                }
            }
            quickRow.addView(
                pill,
                LinearLayout.LayoutParams(-2, -2).apply { marginEnd = dp(6) }
            )
        }
        quickScroll.addView(quickRow)
        root.addView(quickScroll)

        // 5. Modern Bottom Composer with Pulsing Mic Orb
        val composer = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(10), dp(8), dp(10), dp(12))
            setBackgroundColor(colSurface)
        }

        inputEt = EditText(this).apply {
            hint = "Command, sawal, ya JSON action…"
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
        micGlyph = TextView(this).apply {
            text = "🎤"
            textSize = 18f
            gravity = Gravity.CENTER
        }
        micBtn.addView(
            micGlyph,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
        )
        startMicPulse(fast = false)

        sendBtn = Button(this).apply {
            text = "➤"
            textSize = 16f
            setTextColor(0xFF080D18.toInt())
            background = roundRect(colCyan, 22f)
            setPadding(0, 0, 0, 0)
            setOnClickListener { submit() }
        }

        composer.addView(inputEt, LinearLayout.LayoutParams(0, -2, 1f))
        composer.addView(micBtn, LinearLayout.LayoutParams(dp(44), dp(44)).apply { marginStart = dp(8) })
        composer.addView(sendBtn, LinearLayout.LayoutParams(dp(46), dp(44)).apply { marginStart = dp(6) })
        root.addView(composer)

        setContentView(root)
    }

    private fun headerButton(label: String, textColor: Int, onClick: () -> Unit): Button {
        return Button(this).apply {
            text = label
            textSize = 11f
            isAllCaps = false
            setTextColor(textColor)
            setPadding(dp(4), 0, dp(4), 0)
            background = roundRect(colCard, 12f, colBorder, 1)
            setOnClickListener { onClick() }
        }
    }

    private fun updateHeaderButtons() {
        muteBtn.text = if (JarvisTts.isMuted()) "🔇" else "🔊"
        orbToggleBtn.text = if (JarvisOverlayService.isRunning) "Orb●" else "Orb"
        orbToggleBtn.setTextColor(if (JarvisOverlayService.isRunning) colGreen else colIndigo)
    }

    private fun startMicPulse(fast: Boolean) {
        micPulseAnimator?.cancel()
        micPulseAnimator = ObjectAnimator.ofPropertyValuesHolder(
            micBtn,
            PropertyValuesHolder.ofFloat("scaleX", 1f, if (fast) 1.14f else 1.06f, 1f),
            PropertyValuesHolder.ofFloat("scaleY", 1f, if (fast) 1.14f else 1.06f, 1f),
            PropertyValuesHolder.ofFloat("alpha", 1f, if (fast) 0.78f else 0.90f, 1f)
        ).apply {
            duration = if (fast) 650L else 1700L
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

        chipRow.addView(statusChip("Access", accOn) { engine.hardware.openSystemPanel("accessibility") })
        chipRow.addView(statusChip("Storage", storageOn) { engine.hardware.openSystemPanel("storage") })
        chipRow.addView(statusChip("LLM", llmOn) { showSettingsDialog() })
        chipRow.addView(statusChip("Cloud", cloudOn) { showSettingsDialog() })
        chipRow.addView(statusChip("Orb", orbOn) { toggleOverlayOrb() })
        chipRow.addView(statusChip("Mic", micOn) {
            requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), audioPermRequestCode)
        })
        chipRow.addView(
            infoChip("Apps ${summary.appCount} • Files ${summary.fileCount}") {
                runInventoryScan(silent = false)
            }
        )
        updateHeaderButtons()
    }

    private fun statusChip(name: String, on: Boolean, onClick: () -> Unit): TextView {
        val dotColor = if (on) colGreen else colRed
        val border = if (on) 0xFF1E4D3B.toInt() else 0xFF4C2328.toInt()
        val bg = if (on) 0xFF0E231D.toInt() else 0xFF231316.toInt()
        return TextView(this).apply {
            text = "● $name"
            textSize = 11f
            setTextColor(dotColor)
            setPadding(dp(10), dp(5), dp(10), dp(5))
            background = roundRect(bg, 14f, border, 1)
            setOnClickListener { onClick() }
            layoutParams = LinearLayout.LayoutParams(-2, -2).apply { marginEnd = dp(6) }
        }
    }

    private fun infoChip(label: String, onClick: () -> Unit): TextView {
        return TextView(this).apply {
            text = "↻ $label"
            textSize = 11f
            setTextColor(colCyan)
            setPadding(dp(10), dp(5), dp(10), dp(5))
            background = roundRect(0xFF0D222B.toInt(), 14f, 0xFF1C4654.toInt(), 1)
            setOnClickListener { onClick() }
            layoutParams = LinearLayout.LayoutParams(-2, -2).apply { marginEnd = dp(6) }
        }
    }

    private fun addUserBubble(text: String) {
        val wrapper = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.END
            layoutParams = LinearLayout.LayoutParams(-1, -2).apply {
                bottomMargin = dp(10)
                leftMargin = dp(52)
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

        val meta = TextView(this).apply {
            this.text = "You • ${timeNow()}"
            textSize = 10f
            setTextColor(colMuted)
            setPadding(0, dp(3), dp(4), 0)
        }

        wrapper.addView(bubble)
        wrapper.addView(meta)
        chatList.addView(wrapper)
        scrollToBottom()
    }

    private data class JarvisBubbleRef(
        val badgeTv: TextView,
        val bodyTv: TextView,
        val metaTv: TextView
    )

    private fun addJarvisBubble(badge: String, text: String, badgeColor: Int): JarvisBubbleRef {
        val wrapper = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.START
            layoutParams = LinearLayout.LayoutParams(-1, -2).apply {
                bottomMargin = dp(12)
                rightMargin = dp(40)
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
                Toast.makeText(this@MainActivity, "Copied to clipboard", Toast.LENGTH_SHORT).show()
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

    private fun submit() {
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
        setBusy(true, "● Executing agent loop…")

        worker.execute {
            val outcome = engine.processCommand(text) { progress, lines ->
                runOnUiThread {
                    if (!isFinishing && !isDestroyed) {
                        subtitleTv.text = "● $progress"
                        val display = buildString {
                            append(progress)
                            if (lines.isNotEmpty()) {
                                append('\n')
                                append(lines.joinToString("\n"))
                            }
                        }
                        pending.bodyTv.text = display
                        scrollToBottom()
                    }
                }
            }

            runOnUiThread {
                if (!isFinishing && !isDestroyed) {
                    val color = when {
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
                    setBusy(false, "● Autonomous Hybrid Agent")

                    if (outcome.speakText.isNotBlank()) {
                        JarvisTts.speak(this, outcome.speakText)
                    }
                }
            }
        }
    }

    private fun hideKeyboard() {
        try {
            val imm = getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
            imm.hideSoftInputFromWindow(inputEt.windowToken, 0)
        } catch (_: Exception) {
        }
    }

    private fun startVoiceInput() {
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), audioPermRequestCode)
            return
        }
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
            addJarvisBubble("Voice Error", "Speech recognition is phone par available nahi hai.", colRed)
        }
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
                .setMessage("YouTube/WhatsApp/Chrome ke upar floating orb dikhane ke liye 'Display over other apps' permission ON karein.")
                .setPositiveButton("Open Settings") { _, _ ->
                    engine.hardware.openSystemPanel("overlay")
                }
                .setNegativeButton("Cancel", null)
                .show()
            return
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), notifPermRequestCode)
        }

        try {
            JarvisOverlayService.start(this)
            orbToggleBtn.postDelayed({ refreshStatusChips() }, 350L)
            Toast.makeText(this, "Floating Orb ON! Screen ke side mein dekho.", Toast.LENGTH_SHORT).show()
        } catch (e: Exception) {
            addJarvisBubble("Orb Error", "Floating orb start nahi hua: ${e.message}", colRed)
        }
    }

    private fun runInventoryScan(silent: Boolean) {
        if (!silent) {
            subtitleTv.text = "● Scanning phone inventory…"
        }
        worker.execute {
            val summary = try {
                engine.inventory.scanAll()
            } catch (e: Exception) {
                if (!silent) {
                    runOnUiThread {
                        if (!isFinishing && !isDestroyed) {
                            addJarvisBubble("Scan Error", "Inventory scan failed: ${e.message}", colRed)
                            subtitleTv.text = "● Autonomous Hybrid Agent"
                        }
                    }
                }
                return@execute
            }

            runOnUiThread {
                if (!isFinishing && !isDestroyed) {
                    refreshStatusChips()
                    subtitleTv.text = "● Autonomous Hybrid Agent"
                    if (!silent) {
                        val tip = if (summary.storageReadable) "" else
                            "\nTip: Poora /sdcard/ index karne ke liye Storage chip ON karein."
                        val msg = "Phone scan complete! ${summary.appCount} apps aur ${summary.fileCount} files/folders memory mein save ho gaye.$tip"
                        addJarvisBubble("Inventory", msg, colGreen)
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
                    subtitleTv.text = "● Autonomous Hybrid Agent"
                    addJarvisBubble(
                        if (ok) "Offline LLM" else "Model Error",
                        if (ok) "Offline .gguf model load ho gaya: $path"
                        else "Model load fail hua (path check karein): $path",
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

        // Offline Model section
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
            box.addView(TextView(this).apply {
                text = "Auto-detected .gguf files (tap to fill):"
                textSize = 11f
                setPadding(0, dp(4), 0, dp(4))
            })
            for (m in foundModels.take(4)) {
                box.addView(Button(this).apply {
                    text = m.name
                    isAllCaps = false
                    setOnClickListener { modelEt.setText(m.path) }
                })
            }
        }

        // Optional Cloud Gemini fallback section
        box.addView(TextView(this).apply {
            text = "\n2. Optional Cloud Brain (Gemini Fallback)"
            typeface = Typeface.DEFAULT_BOLD
            textSize = 14f
        })
        box.addView(TextView(this).apply {
            text = "Heavy coding/planning ya offline model fail hone par automatic fallback. Key sirf phone mein local save hoti hai (empty chhod sakte ho)."
            textSize = 11f
            setPadding(0, dp(2), 0, dp(6))
        })
        val geminiKeyEt = EditText(this).apply {
            hint = "Optional Gemini API Key (paste here)"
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

        // Permissions quick row
        box.addView(TextView(this).apply {
            text = "\n3. Permissions & Actions"
            typeface = Typeface.DEFAULT_BOLD
            textSize = 14f
        })
        val permsRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
        }
        permsRow.addView(Button(this).apply {
            text = "Access"
            isAllCaps = false
            setOnClickListener { engine.hardware.openSystemPanel("accessibility") }
        }, LinearLayout.LayoutParams(0, -2, 1f))
        permsRow.addView(Button(this).apply {
            text = "Storage"
            isAllCaps = false
            setOnClickListener { engine.hardware.openSystemPanel("storage") }
        }, LinearLayout.LayoutParams(0, -2, 1f))
        permsRow.addView(Button(this).apply {
            text = "Overlay"
            isAllCaps = false
            setOnClickListener { engine.hardware.openSystemPanel("overlay") }
        }, LinearLayout.LayoutParams(0, -2, 1f))
        box.addView(permsRow)

        val clearChatBtn = Button(this).apply {
            text = "Clear Chat & Cache"
            isAllCaps = false
            setOnClickListener {
                chatList.removeAllViews()
                engine.cache.clearMemory()
                addJarvisBubble("Cleared", "Chat history aur local Q&A cache clear ho gaya.", colCyan)
            }
        }
        box.addView(clearChatBtn)

        scroll.addView(box)

        AlertDialog.Builder(this)
            .setTitle("Jarvis Pro Settings & Hybrid Brain")
            .setView(scroll)
            .setPositiveButton("Save & Load") { _, _ ->
                val path = modelEt.text.toString().trim()
                val key = geminiKeyEt.text.toString().trim()
                val modelName = geminiModelEt.text.toString().trim().ifBlank { AiRouter.DEFAULT_GEMINI_MODEL }
                engine.saveSettings(path, key, modelName)
                refreshStatusChips()
                if (path.isNotEmpty()) {
                    loadModelAsync(path)
                }
                Toast.makeText(this, "Settings saved locally!", Toast.LENGTH_SHORT).show()
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        refreshStatusChips()
        if (requestCode == audioPermRequestCode &&
            grantResults.isNotEmpty() &&
            grantResults[0] == PackageManager.PERMISSION_GRANTED
        ) {
            startVoiceInput()
        } else if (requestCode == audioPermRequestCode) {
            Toast.makeText(this, "Mic permission denied.", Toast.LENGTH_SHORT).show()
        }
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        startMicPulse(fast = false)
        if (requestCode == voiceRequestCode && resultCode == RESULT_OK && data != null) {
            val matches = data.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)
            val spoken = matches?.firstOrNull().orEmpty().trim()
            if (spoken.isNotEmpty()) {
                inputEt.setText(spoken)
                submit()
            }
        }
    }

    override fun onDestroy() {
        micPulseAnimator?.cancel()
        worker.shutdown()
        super.onDestroy()
    }
}
