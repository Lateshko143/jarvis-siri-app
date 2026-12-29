package com.latesh.jarvis

import android.content.Context
import android.speech.tts.TextToSpeech
import java.util.Locale

object JarvisTts : TextToSpeech.OnInitListener {
    private const val PREFS = "jarvis_local_cfg"
    private const val KEY_MUTED = "tts_muted"

    @Volatile
    private var tts: TextToSpeech? = null

    @Volatile
    private var ready = false

    @Volatile
    private var muted = false

    fun init(context: Context) {
        val appCtx = context.applicationContext
        val prefs = appCtx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        muted = prefs.getBoolean(KEY_MUTED, false)

        if (tts == null) {
            synchronized(this) {
                if (tts == null) {
                    tts = try {
                        TextToSpeech(appCtx, this)
                    } catch (_: Exception) {
                        null
                    }
                }
            }
        }
    }

    override fun onInit(status: Int) {
        val engine = tts ?: return
        if (status != TextToSpeech.SUCCESS) {
            ready = false
            return
        }

        val candidates = listOf(
            Locale("hi", "IN"),
            Locale("en", "IN"),
            Locale.US,
            Locale.getDefault()
        )
        var picked = false
        for (loc in candidates) {
            val res = try {
                engine.setLanguage(loc)
            } catch (_: Exception) {
                TextToSpeech.LANG_NOT_SUPPORTED
            }
            if (res != TextToSpeech.LANG_MISSING_DATA && res != TextToSpeech.LANG_NOT_SUPPORTED) {
                picked = true
                break
            }
        }
        try {
            engine.setSpeechRate(1.03f)
            engine.setPitch(1.0f)
        } catch (_: Exception) {
        }
        ready = picked
    }

    fun isMuted(): Boolean = muted

    fun setMuted(context: Context, value: Boolean) {
        muted = value
        context.applicationContext
            .getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(KEY_MUTED, value)
            .apply()
        if (value) stop()
    }

    fun toggleMute(context: Context): Boolean {
        val next = !muted
        setMuted(context, next)
        return next
    }

    fun speak(context: Context, text: String, force: Boolean = false) {
        init(context)
        if (!force && muted) return
        val clean = sanitizeForSpeech(text)
        if (clean.isEmpty() || !ready) return
        try {
            tts?.speak(clean.take(320), TextToSpeech.QUEUE_FLUSH, null, "jarvis_tts_${System.currentTimeMillis()}")
        } catch (_: Exception) {
        }
    }

    fun stop() {
        try {
            tts?.stop()
        } catch (_: Exception) {
        }
    }

    private fun sanitizeForSpeech(raw: String): String {
        return raw
            .replace(Regex("```[\\s\\S]*?```"), "code block")
            .replace(Regex("[\\{\\}\\[\\]\"]+"), " ")
            .replace(Regex("\\s+"), " ")
            .trim()
    }
}
