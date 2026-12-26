package com.latesh.jarvis

import android.Manifest
import android.animation.ValueAnimator
import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.*
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.provider.Settings
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.speech.tts.TextToSpeech
import android.view.Gravity
import android.view.View
import android.view.animation.LinearInterpolator
import android.widget.*
import java.util.Locale
import kotlin.concurrent.thread
import kotlin.math.cos
import kotlin.math.sin

class JarvisOrbView(context: Context) : View(context) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private var angle = 0f
    private var pulse = 1f
    var themeMode = 0 // 0 = Arc Reactor Cyan, 1 = Siri Rainbow, 2 = Matrix Green
    var stateMode = 0 // 0 = Idle, 1 = Listening, 2 = Thinking, 3 = Speaking

    private val animator = ValueAnimator.ofFloat(0f, 360f).apply {
        duration = 4000
        repeatCount = ValueAnimator.INFINITE
        interpolator = LinearInterpolator()
        addUpdateListener {
            angle = it.animatedValue as Float
            pulse = 1f + 0.08f * sin(Math.toRadians((angle * if (stateMode > 0) 4 else 2).toDouble())).toFloat()
            invalidate()
        }
        start()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val cx = width / 2f
        val cy = height / 2f
        val baseR = (minOf(width, height) / 2f) * 0.65f * pulse

        val colors = when (themeMode) {
            1 -> intArrayOf(Color.parseColor("#FF2D95"), Color.parseColor("#00E5FF"), Color.parseColor("#8A2BE2"), Color.parseColor("#FFD600"))
            2 -> intArrayOf(Color.parseColor("#00FF66"), Color.parseColor("#008F11"), Color.parseColor("#66FF99"), Color.parseColor("#00FF66"))
            else -> intArrayOf(Color.parseColor("#00E5FF"), Color.parseColor("#0077FF"), Color.parseColor("#00FFFF"), Color.parseColor("#0055AA"))
        }

        val glowColor = when (stateMode) {
            1 -> Color.parseColor("#00FFAA")
            2 -> Color.parseColor("#FFAA00")
            3 -> colors[0]
            else -> colors[0]
        }

        // Outer soft glow
        val shader = RadialGradient(
            cx, cy, baseR * 1.4f,
            intArrayOf(Color.argb(120, Color.red(glowColor), Color.green(glowColor), Color.blue(glowColor)), Color.TRANSPARENT),
            null, Shader.TileMode.CLAMP
        )
        paint.style = Paint.Style.FILL
        paint.shader = shader
        canvas.drawCircle(cx, cy, baseR * 1.4f, paint)
        paint.shader = null

        // Rotating 3D-style HUD rings
        paint.style = Paint.Style.STROKE
        for (i in 0 until 3) {
            val r = baseR * (0.75f + i * 0.16f)
            paint.strokeWidth = (6 - i).toFloat()
            paint.color = colors[i % colors.size]
            val start = angle * (if (i % 2 == 0) 1f else -1.5f) + i * 45f
            val rect = RectF(cx - r, cy - r, cx + r, cy + r)
            canvas.drawArc(rect, start, 210f, false, paint)
        }

        // Orbiting energy dots
        paint.style = Paint.Style.FILL
        for (i in 0 until 6) {
            val a = Math.toRadians((angle * 1.5f + i * 60f).toDouble())
            val dx = cx + (baseR * 1.1f * cos(a)).toFloat()
            val dy = cy + (baseR * 1.1f * sin(a)).toFloat()
            paint.color = colors[i % colors.size]
            canvas.drawCircle(dx, dy, 6f, paint)
        }

        // Inner core
        paint.color = Color.argb(220, Color.red(glowColor), Color.green(glowColor), Color.blue(glowColor))
        canvas.drawCircle(cx, cy, baseR * 0.42f, paint)
        paint.color = Color.WHITE
        canvas.drawCircle(cx, cy, baseR * 0.18f, paint)
    }

    override fun onDetachedFromWindow() {
        animator.cancel()
        super.onDetachedFromWindow()
    }
}

class MainActivity : Activity(), TextToSpeech.OnInitListener {
    private var isLocalModelLoaded = false
    private val localModelPath = "/storage/emulated/0/Download/JarvisModels/qwen2.5-coder-3b-instruct-q4_k_m.gguf"

    private lateinit var orbView: JarvisOrbView
    private lateinit var tvStatus: TextView
    private lateinit var tvReply: TextView
    private lateinit var etInput: EditText
    private var tts: TextToSpeech? = null
    private var speechRecognizer: SpeechRecognizer? = null

    private val themeNames = arrayOf("Arc Reactor (Cyan)", "Siri Glow (Rainbow)", "Matrix HUD (Green)")

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        tts = TextToSpeech(this, this)
        buildUI()
        checkRuntimePermissions()
    }

    private fun buildUI() {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.parseColor("#05080F"))
            setPadding(36, 48, 36, 36)
        }

        // Top Bar
        val topBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val title = TextView(this).apply {
            text = "J.A.R.V.I.S  COMMAND"
            setTextColor(Color.parseColor("#00E5FF"))
            textSize = 18f
            typeface = Typeface.DEFAULT_BOLD
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        val btnTheme = makeChip("Theme", "#112233", "#00E5FF") {
            orbView.themeMode = (orbView.themeMode + 1) % 3
            tvStatus.text = "Theme: ${themeNames[orbView.themeMode]}"
        }
        val btnPerms = makeChip("Controls", "#112233", "#00FFAA") { showControlHub() }
        topBar.addView(title)
        topBar.addView(btnTheme)
        topBar.addView(Space(this).apply { minimumWidth = 14 })
        topBar.addView(btnPerms)
        root.addView(topBar)

        // Status
        tvStatus = TextView(this).apply {
            text = "SYSTEM ONLINE • TAP ORB OR MIC"
            setTextColor(Color.parseColor("#88AACC"))
            textSize = 12f
            gravity = Gravity.CENTER
            setPadding(0, 18, 0, 8)
        }
        root.addView(tvStatus)

        // 3D Orb
        orbView = JarvisOrbView(this).apply {
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 460)
            setOnClickListener { startListening() }
        }
        root.addView(orbView)

        // Quick Action Row
        val quickRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            setPadding(0, 12, 0, 16)
        }
        quickRow.addView(makeChip("Load 3B Model", "#0D2B22", "#00FFAA") { loadOfflineModel() })
        quickRow.addView(Space(this).apply { minimumWidth = 16 })
        quickRow.addView(makeChip("Mic Speak", "#1A2244", "#00E5FF") { startListening() })
        quickRow.addView(Space(this).apply { minimumWidth = 16 })
        quickRow.addView(makeChip("Permissions", "#2B1B1B", "#FFAA00") { showControlHub() })
        root.addView(quickRow)

        // Reply Box (Scrollable)
        val scroll = ScrollView(this).apply {
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f)
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#0B1220"))
                cornerRadius = 28f
                setStroke(2, Color.parseColor("#1D3B55"))
            }
            setPadding(28, 24, 28, 24)
        }
        tvReply = TextView(this).apply {
            text = "Welcome, Latesh. Main Jarvis hoon. Upar 'Load 3B Model' dabakar apna offline AI chalu karein, ya seedha Mic/Text se baat karein."
            setTextColor(Color.parseColor("#E6F4FF"))
            textSize = 15f
            setLineSpacing(6f, 1.15f)
        }
        scroll.addView(tvReply)
        root.addView(scroll)

        // Input Row
        val inputRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, 20, 0, 0)
        }
        etInput = EditText(this).apply {
            hint = "Jarvis se kuch bhi puchein..."
            setHintTextColor(Color.parseColor("#557799"))
            setTextColor(Color.WHITE)
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#0E1729"))
                cornerRadius = 24f
                setStroke(2, Color.parseColor("#1F4060"))
            }
            setPadding(28, 22, 28, 22)
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        val btnSend = makeChip("SEND", "#0066CC", "#FFFFFF") {
            val q = etInput.text.toString().trim()
            if (q.isNotEmpty()) {
                etInput.setText("")
                processQuery(q)
            }
        }
        inputRow.addView(etInput)
        inputRow.addView(Space(this).apply { minimumWidth = 14 })
        inputRow.addView(btnSend)
        root.addView(inputRow)

        setContentView(root)
    }

    private fun makeChip(label: String, bgHex: String, textHex: String, onClick: () -> Unit): TextView {
        return TextView(this).apply {
            text = label
            setTextColor(Color.parseColor(textHex))
            textSize = 12f
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            setPadding(28, 18, 28, 18)
            background = GradientDrawable().apply {
                setColor(Color.parseColor(bgHex))
                cornerRadius = 32f
                setStroke(2, Color.parseColor(textHex))
            }
            setOnClickListener { onClick() }
        }
    }

    private fun showControlHub() {
        val items = arrayOf(
            "1. Load Offline 3B Model (Qwen2.5)",
            "2. All Files Access (Storage Permission)",
            "3. Display Over Other Apps (Overlay)",
            "4. Accessibility / Screen Read",
            "5. Set as Default Assistant",
            "6. Microphone Permission / App Info",
            "7. Switch Theme (${themeNames[(orbView.themeMode + 1) % 3]})",
            "8. Phone System Settings"
        )
        AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
            .setTitle("JARVIS CONTROL & PERMISSION HUB")
            .setItems(items) { _, which ->
                when (which) {
                    0 -> loadOfflineModel()
                    1 -> {
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                            startActivity(Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, Uri.parse("package:$packageName")))
                        } else {
                            respond("Aapke Android version par yeh permission zaroori nahi hai.")
                        }
                    }
                    2 -> startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")))
                    3 -> startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
                    4 -> startActivity(Intent(Settings.ACTION_VOICE_INPUT_SETTINGS))
                    5 -> startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName")))
                    6 -> {
                        orbView.themeMode = (orbView.themeMode + 1) % 3
                        tvStatus.text = "Theme: ${themeNames[orbView.themeMode]}"
                    }
                    7 -> startActivity(Intent(Settings.ACTION_SETTINGS))
                }
            }
            .show()
    }

    private fun checkRuntimePermissions() {
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), 101)
        }
    }

    private fun loadOfflineModel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && !Environment.isExternalStorageManager()) {
            startActivity(Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, Uri.parse("package:$packageName")))
            respond("Pehle 'All Files Access' ON karein, phir wapas aakar 'Load 3B Model' dabayein.")
            return
        }
        orbView.stateMode = 2
        tvStatus.text = "LOADING 3B MODEL..."
        tvReply.text = "Offline 3B model load ho raha hai (10–20 seconds)... kripya intezaar karein."
        thread {
            val ok = try {
                LlamaEngine.loadModel(localModelPath)
            } catch (e: Throwable) {
                false
            }
            runOnUiThread {
                isLocalModelLoaded = ok
                orbView.stateMode = 0
                if (ok) {
                    tvStatus.text = "OFFLINE 3B MODEL READY"
                    respond("Offline 3B model load ho gaya! Ab aap bina Termux ke direct mujhse baat kar sakte hain.")
                } else {
                    tvStatus.text = "MODEL LOAD FAILED"
                    respond("Model load fail hua. Check karein ki qwen2.5-coder-3b-instruct-q4_k_m.gguf file Download/JarvisModels folder mein hai.")
                }
            }
        }
    }

    private fun startListening() {
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), 101)
            return
        }
        orbView.stateMode = 1
        tvStatus.text = "LISTENING..."
        if (speechRecognizer == null) {
            speechRecognizer = SpeechRecognizer.createSpeechRecognizer(this)
            speechRecognizer?.setRecognitionListener(object : RecognitionListener {
                override fun onReadyForSpeech(params: Bundle?) {}
                override fun onBeginningOfSpeech() {}
                override fun onRmsChanged(rmsdB: Float) {}
                override fun onBufferReceived(buffer: ByteArray?) {}
                override fun onEndOfSpeech() { orbView.stateMode = 2 }
                override fun onError(error: Int) {
                    orbView.stateMode = 0
                    tvStatus.text = "SYSTEM ONLINE • TAP ORB OR MIC"
                }
                override fun onResults(results: Bundle?) {
                    val text = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()
                    if (!text.isNullOrEmpty()) processQuery(text)
                    else orbView.stateMode = 0
                }
                override fun onPartialResults(partialResults: Bundle?) {}
                override fun onEvent(eventType: Int, params: Bundle?) {}
            })
        }
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, "hi-IN")
        }
        speechRecognizer?.startListening(intent)
    }

    private fun processQuery(query: String) {
        if (!isLocalModelLoaded) {
            respond("Aapne kaha: \"$query\"\n\nAsli AI jawab ke liye upar 'Load 3B Model' button dabayein.")
            return
        }
        orbView.stateMode = 2
        tvStatus.text = "THINKING..."
        tvReply.text = "Local 3B AI soch raha hai..."
        thread {
            val prompt = "You are Jarvis, a smart AI assistant for Latesh. Reply briefly and clearly in Hindi/Hinglish.\nUser: $query\nAssistant:"
            val reply = try {
                LlamaEngine.generate(prompt).trim()
            } catch (e: Throwable) {
                "Local engine error."
            }
            runOnUiThread {
                respond(if (reply.isNotEmpty()) reply else "Koi jawab nahi mila.")
            }
        }
    }

    private fun respond(text: String) {
        orbView.stateMode = 3
        tvStatus.text = if (isLocalModelLoaded) "OFFLINE 3B ACTIVE" else "SYSTEM ONLINE"
        tvReply.text = text
        tts?.speak(text, TextToSpeech.QUEUE_FLUSH, null, "jarvis_tts")
        orbView.postDelayed({ orbView.stateMode = 0 }, 2500)
    }

    override fun onInit(status: Int) {
        if (status == TextToSpeech.SUCCESS) {
            tts?.language = Locale("hi", "IN")
        }
    }

    override fun onDestroy() {
        tts?.shutdown()
        speechRecognizer?.destroy()
        super.onDestroy()
    }
}
