package com.latesh.jarvis

import android.app.Activity
import android.app.AlertDialog
import android.os.Bundle
import android.view.Gravity
import android.view.inputmethod.InputMethodManager
import android.content.Context
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import java.util.concurrent.Executors

class MainActivity : Activity() {
    private val worker = Executors.newSingleThreadExecutor()
    private lateinit var cache: LocalMemoryCache
    private lateinit var status: TextView
    private lateinit var input: EditText
    private lateinit var output: TextView
    private lateinit var send: Button
    private val prefs by lazy { getSharedPreferences("jarvis_api_keys", MODE_PRIVATE) }
    private val bg = 0xFF10141D.toInt()
    private val panel = 0xFF202938.toInt()
    private val white = 0xFFF1F5F9.toInt()
    private val accent = 0xFF5EEAD4.toInt()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        cache = LocalMemoryCache(this)
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(24, 32, 24, 24); setBackgroundColor(bg) }
        val top = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        val title = TextView(this).apply { text = "JARVIS AI"; textSize = 25f; setTextColor(white) }
        val settings = Button(this).apply { text = "API Keys Settings"; setOnClickListener { showKeys() } }
        top.addView(title, LinearLayout.LayoutParams(0, -2, 1f)); top.addView(settings)
        root.addView(top)
        status = TextView(this).apply { text = "● Ready"; setTextColor(accent); textSize = 15f; setPadding(0, 16, 0, 16) }
        root.addView(status)
        val scroll = ScrollView(this)
        output = TextView(this).apply { text = "Namaste! Main Jarvis hoon. Aap apna sawal pooch sakte hain."; textSize = 18f; setTextColor(white); setPadding(20, 20, 20, 20); setBackgroundColor(panel); setTextIsSelectable(true) }
        scroll.addView(output)
        root.addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f))
        input = EditText(this).apply { hint = "Yahan sawal likhiye..."; setTextColor(white); setHintTextColor(0xFF94A3B8.toInt()); maxLines = 4 }
        root.addView(input)
        send = Button(this).apply { text = "Ask Jarvis"; setOnClickListener { submit() } }
        root.addView(send, LinearLayout.LayoutParams(-1, -2))
        setContentView(root)
    }

    private fun submit() {
        val question = input.text.toString().trim()
        if (question.isBlank()) { input.error = "Sawal likhiye"; return }
        val keys = AiRouter.Keys(prefs.getString("groq", "").orEmpty(), prefs.getString("gemini", "").orEmpty(), prefs.getString("openrouter", "").orEmpty())
        send.isEnabled = false; input.isEnabled = false; status.text = "● Checking Cache…"
        output.text = "Sawal: $question\n\nJarvis soch raha hai…"
        (getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager).hideSoftInputFromWindow(input.windowToken, 0)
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
            } catch (_: Exception) { AiRouter.Result("Local memory ya request mein error aaya. Dobara try karein.", "Error", false) }
            runOnUiThread {
                if (!isFinishing && !isDestroyed) {
                    status.text = "● ${result.provider}"
                    status.setTextColor(if (result.success) accent else 0xFFFCA5A5.toInt())
                    output.text = "Sawal: $question\n\n${result.text}"
                    send.isEnabled = true; input.isEnabled = true
                }
            }
        }
    }

    private fun showKeys() {
        val layout = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(40, 16, 40, 8) }
        fun field(hintText: String, key: String): EditText {
            val edit = EditText(this).apply { hint = hintText; setSingleLine(true); inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD; setText(prefs.getString(key, "")) }
            layout.addView(edit); return edit
        }
        val groq = field("Groq API Key", "groq")
        val gemini = field("Gemini API Key", "gemini")
        val open = field("OpenRouter API Key", "openrouter")
        AlertDialog.Builder(this).setTitle("API Keys Settings").setMessage("Khali field ka provider skip hoga. Keys sirf apne trusted APK par use karein.").setView(layout)
            .setPositiveButton("Save") { _, _ ->
                prefs.edit().putString("groq", groq.text.toString().trim()).putString("gemini", gemini.text.toString().trim()).putString("openrouter", open.text.toString().trim()).apply()
                status.text = "● Keys saved"
            }.setNegativeButton("Cancel", null).show()
    }

    override fun onDestroy() {
        super.onDestroy()
        worker.shutdown()
        // Do not close SQLite while an in-flight request may still write to it.
    }
}
