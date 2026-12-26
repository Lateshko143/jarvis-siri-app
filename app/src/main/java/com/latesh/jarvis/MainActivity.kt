package com.latesh.jarvis

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.provider.Settings
import android.speech.RecognizerIntent
import android.speech.tts.TextToSpeech
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.TextView
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import org.json.JSONArray
import org.json.JSONObject
import java.io.OutputStreamWriter
import java.net.HttpURLConnection
import java.net.URL
import java.util.Locale
import kotlin.concurrent.thread

class MainActivity : Activity(), TextToSpeech.OnInitListener {

    private lateinit var tvStatus: TextView
    private lateinit var tvReply: TextView
    private lateinit var etInput: EditText
    private var tts: TextToSpeech? = null
    private val REQ_VOICE = 101

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        tvStatus = findViewById(R.id.tvStatus)
        tvReply = findViewById(R.id.tvReply)
        etInput = findViewById(R.id.etInput)
        val btnSend = findViewById<Button>(R.id.btnSend)
        val btnMic = findViewById<Button>(R.id.btnMic)
        val btnScreenPerm = findViewById<Button>(R.id.btnScreenPerm)
        val rootOverlay = findViewById<FrameLayout>(R.id.rootOverlay)

        tts = TextToSpeech(this, this)

        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            ActivityCompat.requestPermissions(this, arrayOf(Manifest.permission.RECORD_AUDIO), 200)
        }

        rootOverlay.setOnClickListener { finish() }

        btnSend.setOnClickListener {
            val q = etInput.text.toString().trim()
            if (q.isNotEmpty()) {
                etInput.text.clear()
                askJarvis(q)
            }
        }

        btnMic.setOnClickListener { startVoice() }

        btnScreenPerm.setOnClickListener {
            startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
        }
    }

    private fun startVoice() {
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, "hi-IN")
            putExtra(RecognizerIntent.EXTRA_PROMPT, "Bolo, Jarvis sun raha hai...")
        }
        try {
            startActivityForResult(intent, REQ_VOICE)
        } catch (e: Exception) {
            tvReply.text = "Voice input available nahi hai."
        }
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == REQ_VOICE && resultCode == RESULT_OK) {
            val res = data?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)
            val text = res?.firstOrNull() ?: return
            askJarvis(text)
        }
    }

    private fun askJarvis(query: String) {
        tvStatus.text = "Thinking..."
        tvReply.text = "Aap: $query"

        val lower = query.lowercase(Locale.getDefault())
        if (lower.contains("screen") && (lower.contains("read") || lower.contains("padho") || lower.contains("kya hai"))) {
            val scr = JarvisAccessibilityService.lastScreenText
            val msg = if (scr.isNotEmpty()) "Screen text:\n${scr.take(300)}" else "Accessibility permission ON nahi hai ya screen khali hai."
            tvStatus.text = "Screen Read"
            tvReply.text = msg
            speak(msg)
            return
        }

        thread {
            try {
                val url = URL("http://127.0.0.1:8080/v1/chat/completions")
                val conn = (url.openConnection() as HttpURLConnection).apply {
                    requestMethod = "POST"
                    setRequestProperty("Content-Type", "application/json")
                    connectTimeout = 5000
                    readTimeout = 60000
                    doOutput = true
                }

                val sysMsg = "You are Jarvis, a fast Siri-style Android assistant. Answer briefly in Hinglish."
                val ctx = if (lower.contains("screen")) "\nScreen context: ${JarvisAccessibilityService.lastScreenText.take(400)}" else ""
                val messages = JSONArray().apply {
                    put(JSONObject().put("role", "system").put("content", sysMsg))
                    put(JSONObject().put("role", "user").put("content", "$query$ctx"))
                }
                val body = JSONObject().apply {
                    put("messages", messages)
                    put("temperature", 0.3)
                    put("max_tokens", 120)
                }

                OutputStreamWriter(conn.outputStream).use { it.write(body.toString()) }
                val response = conn.inputStream.bufferedReader().readText()
                val reply = JSONObject(response)
                    .getJSONArray("choices")
                    .getJSONObject(0)
                    .getJSONObject("message")
                    .getString("content")
                    .trim()

                runOnUiThread {
                    tvStatus.text = "Jarvis"
                    tvReply.text = reply
                    speak(reply)
                }
            } catch (e: Exception) {
                runOnUiThread {
                    tvStatus.text = "Offline"
                    tvReply.text = "Termux me 'ai' server chalu karein (127.0.0.1:8080)."
                }
            }
        }
    }

    private fun speak(text: String) {
        tts?.speak(text, TextToSpeech.QUEUE_FLUSH, null, "jarvis_tts")
    }

    override fun onInit(status: Int) {
        if (status == TextToSpeech.SUCCESS) {
            tts?.language = Locale("hi", "IN")
        }
    }

    override fun onDestroy() {
        tts?.shutdown()
        super.onDestroy()
    }
}
