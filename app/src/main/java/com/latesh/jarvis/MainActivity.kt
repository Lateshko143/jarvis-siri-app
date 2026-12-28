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
import java.io.File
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
    private var modelLoaded = false
    private val prefs by lazy { getSharedPreferences("jarvis_local_cfg", MODE_PRIVATE) }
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
            text = "JARVIS OFFLINE"
            textSize = 23f
            setTextColor(white)
        }
        val modelBtn = Button(this).apply {
            text = "Model"
            setOnClickListener { showModelDialog() }
        }
        top.addView(title, LinearLayout.LayoutParams(0, -2, 1f))
        top.addView(modelBtn)
        root.addView(top)

        status = TextView(this).apply {
            text = "● Ready (Offline Phone Control)"
            setTextColor(accent)
            textSize = 14f
            setPadding(0, 12, 0, 12)
        }
        root.addView(status)

        val scroll = ScrollView(this)
        output = TextView(this).apply {
            text = "Namaste! Main Jarvis (100% Offline) hoon.\n• Phone control commands (home, back, scroll, youtube kholo, time, battery) turant kaam karenge.\n• Offline AI chat ke liye upar 'Model' button se .gguf file load karein."
            textSize = 17f
            setTextColor(white)
            setPadding(20, 20, 20, 20)
            setBackgroundColor(panel)
            setTextIsSelectable(true)
        }
        scroll.addView(output)
        root.addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f))

        input = EditText(this).apply {
            hint = "Command ya sawal likhiye..."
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

        val savedPath = prefs.getString("model_path", "").orEmpty()
        if (savedPath.isNotEmpty() && File(savedPath).exists()) {
            loadLocalModel(savedPath)
        }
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
            "youtube kholo" in q || "open youtube" in q -> openApp("com.google.android.youtube", "YouTube")
            "whatsapp kholo" in q || "open whatsapp" in q -> openApp("com.whatsapp", "WhatsApp")
            "instagram kholo" in q || "open instagram" in q -> openApp("com.instagram.android", "Instagram")
            "chrome kholo" in q || "open chrome" in q -> openApp("com.android.chrome", "Chrome")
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

        val localReply = handleLocalCommand(question)
        if (localReply != null) {
            status.text = "● Local Action"
            status.setTextColor(accent)
            output.text = "Sawal: $question\n\n$localReply"
            speak(localReply)
            return
        }

        send.isEnabled = false
        micBtn.isEnabled = false
        input.isEnabled = false
        status.text = "● Thinking Offline…"
        output.text = "Sawal: $question\n\nJarvis offline soch raha hai…"

        worker.execute {
            val replyText: String
            val provider: String
            val ok: Boolean

            val hit = try { cache.find(question) } catch (_: Exception) { null }
            if (hit != null) {
                replyText = hit.answer
                provider = "Local Cache"
                ok = true
            } else if (modelLoaded) {
                val raw = try {
                    LlamaEngine.generate("User: $question\nAssistant:")
                } catch (e: Exception) {
                    "Local Llama error: ${e.message}"
                }
                replyText = raw.trim().ifEmpty { "Model se khali jawab aaya." }
                provider = "Local Llama"
                ok = !replyText.startsWith("Local Llama error")
                if (ok) try { cache.save(question, replyText, provider) } catch (_: Exception) {}
            } else {
                replyText = "Offline model load nahi hua hai. Upar 'Model' button daba kar .gguf file ka path daalein (e.g. /sdcard/Download/llama.gguf)."
                provider = "No Model"
                ok = false
            }

            runOnUiThread {
                if (!isFinishing && !isDestroyed) {
                    status.text = "● $provider"
                    status.setTextColor(if (ok) accent else 0xFFFCA5A5.toInt())
                    output.text = "Sawal: $question\n\n$replyText"
                    if (ok) speak(replyText.take(280))
                    send.isEnabled = true
                    micBtn.isEnabled = true
                    input.isEnabled = true
                }
            }
        }
    }

    private fun showModelDialog() {
        val currentPath = prefs.getString("model_path", "/sdcard/Download/model.gguf").orEmpty()
        val edit = EditText(this).apply {
            hint = "/sdcard/Download/llama.gguf"
            setSingleLine(true)
            setText(currentPath)
        }
        AlertDialog.Builder(this)
            .setTitle("Offline GGUF Model Path")
            .setMessage("Apni .gguf model file ka poora path daalein (bina kisi API key ke chalega):")
            .setView(edit)
            .setPositiveButton("Load Model") { _, _ ->
                val path = edit.text.toString().trim()
                prefs.edit().putString("model_path", path).apply()
                loadLocalModel(path)
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun loadLocalModel(path: String) {
        status.text = "● Loading Model…"
        status.setTextColor(accent)
        worker.execute {
            val ok = try {
                if (File(path).exists()) LlamaEngine.loadModel(path) else false
            } catch (_: Exception) {
                false
            }
            modelLoaded = ok
            runOnUiThread {
                if (!isFinishing && !isDestroyed) {
                    if (ok) {
                        status.text = "● Offline Model Ready"
                        status.setTextColor(accent)
                    } else {
                        status.text = "● Model load failed (check path)"
                        status.setTextColor(0xFFFCA5A5.toInt())
                    }
                }
            }
        }
    }

    override fun onDestroy() {
        tts?.stop()
        tts?.shutdown()
        worker.shutdown()
        super.onDestroy()
    }
}
