package com.latesh.jarvis

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import android.os.Bundle
import android.speech.RecognizerIntent
import android.speech.tts.TextToSpeech
import android.view.Gravity
import android.view.inputmethod.InputMethodManager
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors

class MainActivity : Activity(), TextToSpeech.OnInitListener {
    private val worker = Executors.newSingleThreadExecutor()
    private lateinit var cache: LocalMemoryCache
    private lateinit var status: TextView
    private lateinit var input: EditText
    private lateinit var output: TextView
    private lateinit var send: Button
    private lateinit var micBtn: Button
    private var tts: TextToSpeech? = null
    private var ttsReady = false
    private val prefs by lazy { getSharedPreferences("jarvis_api_keys", MODE_PRIVATE) }
    private val bg = 0xFF10141D.toInt()
    private val panel = 0xFF202938.toInt()
    private val white = 0xFFF1F5F9.toInt()
    private val accent = 0xFF5EEAD4.toInt()
    private val voiceRequestCode = 1001

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        cache = LocalMemoryCache(this)
        tts = TextToSpeech(this, this)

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
            text = "JARVIS AI"
            textSize = 25f
            setTextColor(white)
        }
        val settings = Button(this).apply {
            text = "API Keys"
            setOnClickListener { showKeys() }
        }
        top.addView(title, LinearLayout.LayoutParams(0, -2, 1f))
        top.addView(settings)
        root.addView(top)

        status = TextView(this).apply {
            text = "● Ready (Voice + Local Actions)"
            setTextColor(accent)
            textSize = 14f
            setPadding(0, 12, 0, 12)
        }
        root.addView(status)

        val scroll = ScrollView(this)
        output = TextView(this).apply {
            text = "Namaste! Main Jarvis hoon. Mic dabakar boliye ya neeche sawal likhiye."
            textSize = 18f
            setTextColor(white)
            setPadding(20, 20, 20, 20)
            setBackgroundColor(panel)
            setTextIsSelectable(true)
        }
        scroll.addView(output)
        root.addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f))

        input = EditText(this).apply {
            hint = "Yahan sawal likhiye..."
            setTextColor(white)
            setHintTextColor(0xFF94A3B8.toInt())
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
            text = "Ask Jarvis"
            setOnClickListener { submit() }
        }
        btnRow.addView(micBtn, LinearLayout.LayoutParams(0, -2, 1f))
        btnRow.addView(send, LinearLayout.LayoutParams(0, -2, 1f))
        root.addView(btnRow)

        setContentView(root)
    }

    override fun onInit(initStatus: Int) {
        if (initStatus == TextToSpeech.SUCCESS) {
            val result = tts?.setLanguage(Locale("hi", "IN"))
            ttsReady = result != TextToSpeech.LANG_MISSING_DATA && result != TextToSpeech.LANG_NOT_SUPPORTED
        }
    }

    private fun speak(text: String) {
        if (ttsReady) {
            tts?.speak(text, TextToSpeech.QUEUE_FLUSH, null, "jarvis_reply")
        }
    }

    private fun startVoiceInput() {
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, "hi-IN")
            putExtra(RecognizerIntent.EXTRA_PROMPT, "Jarvis sun raha hai...")
        }
        try {
            startActivityForResult(intent, voiceRequestCode)
        } catch (_: Exception) {
            status.text = "● Voice input available nahi hai"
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

    private fun handleLocalCommand(question: String): String? {
        val q = question.lowercase(Locale.ROOT)
        return when {
            "time" in q || "samay" in q || "kitne baje" in q -> {
                val now = SimpleDateFormat("hh:mm a", Locale.getDefault()).format(Date())
                "Abhi samay $now hua hai."
            }
            "battery" in q -> {
                val bm = registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
                val level = bm?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
                if (level >= 0) "Phone ki battery abhi $level percent hai."
                else "Battery level read nahi ho paya."
            }
            "youtube kholo" in q || "open youtube" in q -> {
                openApp("com.google.android.youtube", "YouTube")
            }
            "whatsapp kholo" in q || "open whatsapp" in q -> {
                openApp("com.whatsapp", "WhatsApp")
            }
            else -> null
        }
    }

    private fun openApp(pkg: String, label: String): String {
        val launchIntent = packageManager.getLaunchIntentForPackage(pkg)
        return if (launchIntent != null) {
            startActivity(launchIntent)
            "$label khol raha hoon."
        } else {
            "$label is phone mein install nahi mila."
        }
    }

    private fun submit() {
        val question = input.text.toString().trim()
        if (question.isBlank()) {
            input.error = "Sawal likhiye"
            return
        }
        (getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager)
            .hideSoftInputFromWindow(input.windowToken, 0)

        // Step 1: Instant Local Command (Zero delay)
        val localReply = handleLocalCommand(question)
        if (localReply != null) {
            status.text = "● Local Action"
            status.setTextColor(accent)
            output.text = "Sawal: $question\n\n$localReply"
            speak(localReply)
            return
        }

        // Step 2: Cache + Cloud AI
        val keys = AiRouter.Keys(
            prefs.getString("groq", "").orEmpty(),
            prefs.getString("gemini", "").orEmpty(),
            prefs.getString("openrouter", "").orEmpty()
        )
        send.isEnabled = false
        micBtn.isEnabled = false
        input.isEnabled = false
        status.text = "● Checking Cache…"
        output.text = "Sawal: $question\n\nJarvis soch raha hai…"

        worker.execute {
            val result = try {
                val hit = cache.find(question)
                if (hit != null) AiRouter.Result(hit.answer, "Cache", true)
                else {
                    runOnUiThread { if (!isFinishing && !isDestroyed) status.text = "● Connecting AI…" }
                    val remote = AiRouter(keys).ask(question)
                    if (remote.success) try { cache.save(question, remote.text, remote.provider) } catch (_: Exception) { }
                    remote
                }
            } catch (_: Exception) {
                AiRouter.Result("Local memory ya request mein error aaya. Dobara try karein.", "Error", false)
            }
            runOnUiThread {
                if (!isFinishing && !isDestroyed) {
                    status.text = "● ${result.provider}"
                    status.setTextColor(if (result.success) accent else 0xFFFCA5A5.toInt())
                    output.text = "Sawal: $question\n\n${result.text}"
                    if (result.success) speak(result.text.take(280))
                    send.isEnabled = true
                    micBtn.isEnabled = true
                    input.isEnabled = true
                }
            }
        }
    }

    private fun showKeys() {
        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(40, 16, 40, 8)
        }
        fun field(hintText: String, key: String): EditText {
            val edit = EditText(this).apply {
                hint = hintText
                setSingleLine(true)
                inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD
                setText(prefs.getString(key, ""))
            }
            layout.addView(edit)
            return edit
        }
        val groq = field("Groq API Key", "groq")
        val gemini = field("Gemini API Key", "gemini")
        val open = field("OpenRouter API Key", "openrouter")
        AlertDialog.Builder(this)
            .setTitle("API Keys Settings")
            .setMessage("Khali field ka provider skip hoga. Keys sirf apne trusted APK par use karein.")
            .setView(layout)
            .setPositiveButton("Save") { _, _ ->
                prefs.edit()
                    .putString("groq", groq.text.toString().trim())
                    .putString("gemini", gemini.text.toString().trim())
                    .putString("openrouter", open.text.toString().trim())
                    .apply()
                status.text = "● Keys saved"
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    override fun onDestroy() {
        tts?.stop()
        tts?.shutdown()
        worker.shutdown()
        super.onDestroy()
    }
}
