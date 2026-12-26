package com.latesh.jarvis

import android.Manifest
import android.animation.ObjectAnimator
import android.animation.ValueAnimator
import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.content.pm.PackageManager
import android.hardware.camera2.CameraManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.provider.MediaStore
import android.provider.Settings
import android.speech.RecognizerIntent
import android.speech.tts.TextToSpeech
import android.view.View
import android.view.animation.AccelerateDecelerateInterpolator
import android.view.animation.LinearInterpolator
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.TextView
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.regex.Pattern
import kotlin.concurrent.thread

class MainActivity : Activity(), TextToSpeech.OnInitListener {
    private var isLocalModelLoaded = false
    private val localModelPath = "/storage/emulated/0/Download/JarvisModels/qwen2.5-coder-3b-instruct-q4_k_m.gguf"

    private lateinit var tvStatus: TextView
    private lateinit var tvReply: TextView
    private lateinit var etInput: EditText
    private lateinit var siriRing: View
    private lateinit var siriOrb: View
    private var tts: TextToSpeech? = null
    private val REQ_VOICE = 101
    private var isTorchOn = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        tvStatus = findViewById(R.id.tvStatus)
        tvReply = findViewById(R.id.tvReply)
        etInput = findViewById(R.id.etInput)
        siriRing = findViewById(R.id.siriRing)
        siriOrb = findViewById(R.id.siriOrb)
        val orbContainer = findViewById<FrameLayout>(R.id.orbContainer)
        val btnSend = findViewById<Button>(R.id.btnSend)
        val btnSettings = findViewById<TextView>(R.id.btnSettings)
        val rootOverlay = findViewById<FrameLayout>(R.id.rootOverlay)

        tts = TextToSpeech(this, this)
        startSiriAnimation()

        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            ActivityCompat.requestPermissions(this, arrayOf(Manifest.permission.RECORD_AUDIO), 200)
        }

        rootOverlay.setOnClickListener { finish() }

        orbContainer.setOnClickListener { startVoice() }

        btnSend.setOnClickListener {
            val q = etInput.text.toString().trim()
            if (q.isNotEmpty()) {
                etInput.text.clear()
                handleCommand(q)
            }
        }

        btnSettings.setOnClickListener { showSiriSettings() }
    }

    private fun startSiriAnimation() {
        ObjectAnimator.ofFloat(siriRing, "rotation", 0f, 360f).apply {
            duration = 2800
            repeatCount = ValueAnimator.INFINITE
            interpolator = LinearInterpolator()
            start()
        }
        ObjectAnimator.ofFloat(siriOrb, "scaleX", 0.92f, 1.12f).apply {
            duration = 1100
            repeatMode = ValueAnimator.REVERSE
            repeatCount = ValueAnimator.INFINITE
            interpolator = AccelerateDecelerateInterpolator()
            start()
        }
        ObjectAnimator.ofFloat(siriOrb, "scaleY", 0.92f, 1.12f).apply {
            duration = 1100
            repeatMode = ValueAnimator.REVERSE
            repeatCount = ValueAnimator.INFINITE
            interpolator = AccelerateDecelerateInterpolator()
            start()
        }
    }

    private fun showSiriSettings() {
        val options = arrayOf(
            "1. Enable Screen Read (Accessibility)",
            "2. Set as Default Assistant",
            "3. App Permissions (Mic / Overlay)",
            "4. System Settings"
        )
        AlertDialog.Builder(this)
            .setTitle("Jarvis Siri Settings")
            .setItems(options) { _, which ->
                when (which) {
                    0 -> startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
                    1 -> startActivity(Intent(Settings.ACTION_VOICE_INPUT_SETTINGS))
                    2 -> {
                        val intent = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS)
                        intent.data = Uri.parse("package:$packageName")
                        startActivity(intent)
                    }
                    3 -> startActivity(Intent(Settings.ACTION_SETTINGS))
                }
            }
            .setNegativeButton("Close", null)
            .show()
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
            respond("Voice input available nahi hai.")
        }
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == REQ_VOICE && resultCode == RESULT_OK) {
            val res = data?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)
            val text = res?.firstOrNull() ?: return
            handleCommand(text)
        }
    }

    private fun toggleTorch(on: Boolean): String {
        return try {
            val cam = getSystemService(CAMERA_SERVICE) as CameraManager
            val id = cam.cameraIdList[0]
            cam.setTorchMode(id, on)
            isTorchOn = on
            if (on) "Torch chalu kar di hai." else "Torch band kar di hai."
        } catch (e: Exception) {
            "Torch control fail ho gaya."
        }
    }

    private fun openApp(pkg: String, label: String): Boolean {
        val intent = packageManager.getLaunchIntentForPackage(pkg) ?: return false
        startActivity(intent)
        respond("$label khol raha hoon.")
        return true
    }

    private fun handleCommand(query: String) {
        val lower = query.lowercase(Locale.getDefault())
        tvStatus.text = "Aap: $query"

        when {
            lower.contains("kon ho") || lower.contains("kaun ho") || lower.contains("who are you") || lower.contains("tumhara naam") -> {
                respond("Main Jarvis hoon, aapka personal AI assistant.")
            }
            lower.contains("hello") || lower.contains("हेलो") || lower == "hi" || lower == "hey" || lower.contains("namaste") -> {
                respond("Hello! Main bilkul theek hoon, bataiye kya kaam hai?")
            }
            lower.contains("kaise ho") || lower.contains("कैसे हो") -> {
                respond("Main ekdum badhiya hoon! Aap kaise hain?")
            }
            lower.contains("time") || lower.contains("samay") || lower.contains("kitne baje") -> {
                val t = SimpleDateFormat("hh:mm a", Locale.getDefault()).format(Date())
                respond("Abhi samay $t hua hai.")
            }
            lower.contains("date") || lower.contains("tarikh") || lower.contains("aaj kya") -> {
                val d = SimpleDateFormat("dd MMMM yyyy", Locale.getDefault()).format(Date())
                respond("Aaj ki tarikh $d hai.")
            }
            lower.contains("torch on") || lower.contains("light jalao") || lower.contains("flashlight on") -> {
                respond(toggleTorch(true))
            }
            lower.contains("torch off") || lower.contains("light band") || lower.contains("flashlight off") -> {
                respond(toggleTorch(false))
            }
            lower.contains("screen") && (lower.contains("read") || lower.contains("padho") || lower.contains("kya hai")) -> {
                val scr = JarvisAccessibilityService.lastScreenText
                if (scr.isNotEmpty()) respond("Screen par likha hai: ${scr.take(250)}")
                else respond("Settings se Accessibility ON karein tab main screen padh paunga.")
            }
            lower.contains("youtube") -> {
                if (!openApp("com.google.android.youtube", "YouTube")) {
                    startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://www.youtube.com")))
                    respond("YouTube khol raha hoon.")
                }
            }
            lower.contains("whatsapp") -> {
                if (!openApp("com.whatsapp", "WhatsApp")) respond("WhatsApp phone mein nahi mila.")
            }
            lower.contains("chrome") -> {
                if (!openApp("com.android.chrome", "Chrome")) respond("Chrome nahi mila.")
            }
            lower.contains("camera") -> {
                startActivity(Intent(MediaStore.INTENT_ACTION_STILL_IMAGE_CAMERA))
                respond("Camera khol raha hoon.")
            }
            lower.contains("setting") -> {
                showSiriSettings()
                respond("Jarvis Settings khol di hai.")
            }
            else -> searchPhoneInternet(query)
        }
    }

    private fun searchPhoneInternet(query: String) {
        tvReply.text = "Searching internet..."
        thread {
            try {
                val encoded = URLEncoder.encode(query, "UTF-8")
                val url = URL("https://lite.duckduckgo.com/lite/?q=$encoded")
                val conn = (url.openConnection() as HttpURLConnection).apply {
                    requestMethod = "GET"
                    setRequestProperty("User-Agent", "Mozilla/5.0")
                    connectTimeout = 8000
                    readTimeout = 8000
                }
                val html = conn.inputStream.bufferedReader().readText()
                val m = Pattern.compile("result-snippet[^>]*>(.*?)</td>", Pattern.DOTALL).matcher(html)
                val reply = if (m.find()) {
                    m.group(1)?.replace(Regex("<.*?>"), "")?.replace(Regex("\\s+"), " ")?.trim() ?: ""
                } else ""

                runOnUiThread {
                    if (reply.isNotEmpty()) respond(reply.take(280))
                    else respond("Internet par seedha jawab nahi mila. Google kholoon?")
                }
            } catch (e: Exception) {
                runOnUiThread {
                    respond("Phone ka internet ON karein.")
                }
            }
        }
    }


    private fun loadOfflineModel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && !Environment.isExternalStorageManager()) {
            val intent = Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION)
            intent.data = Uri.parse("package:$packageName")
            startActivity(intent)
            respond("All Files Access ON karein, phir wapas Load Offline Model dabayein.")
            return
        }
        tvReply.text = "Offline 3B model load ho raha hai (10-20s)..."
        thread {
            val ok = try {
                LlamaEngine.loadModel(localModelPath)
            } catch (e: Throwable) {
                false
            }
            runOnUiThread {
                isLocalModelLoaded = ok
                if (ok) respond("Offline 3B model load ho gaya! Ab bina Termux ke baat karein.")
                else respond("Model load fail hua. Check karein ki qwen2.5 file Download/JarvisModels mein hai.")
            }
        }
    }

    private fun askLocalLlama(query: String) {
        tvReply.text = "Local AI soch raha hai..."
        thread {
            val prompt = "You are Jarvis, a helpful AI assistant for Latesh. Reply briefly in Hinglish/Hindi.\nUser: $query\nAssistant:"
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
        tvReply.text = text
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
