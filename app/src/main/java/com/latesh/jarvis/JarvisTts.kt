package com.latesh.jarvis

import android.content.Context
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import java.util.Locale

object JarvisTts : TextToSpeech.OnInitListener {
    enum class VoiceMode { NORMAL, LIVE_BT, SILENT }

    private const val PREFS = "jarvis_local_cfg"
    private const val KEY_MUTED = "tts_muted"
    private const val KEY_VOICE_MODE = "voice_mode"

    @Volatile
    private var tts: TextToSpeech? = null

    @Volatile
    private var ready = false

    @Volatile
    private var muted = false

    @Volatile
    private var voiceMode = VoiceMode.NORMAL

    @Volatile
    private var speaking = false

    @Volatile
    private var onSpeechDoneCallback: (() -> Unit)? = null

    fun init(context: Context) {
        val appCtx = context.applicationContext
        val prefs = appCtx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        muted = prefs.getBoolean(KEY_MUTED, false)
        voiceMode = try {
            VoiceMode.valueOf(prefs.getString(KEY_VOICE_MODE, VoiceMode.NORMAL.name) ?: VoiceMode.NORMAL.name)
        } catch (_: Exception) {
            VoiceMode.NORMAL
        }
        if (voiceMode == VoiceMode.SILENT) muted = true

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
            engine.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                override fun onStart(utteranceId: String?) {
                    speaking = true
                }

                override fun onDone(utteranceId: String?) {
                    speaking = false
                    val cb = onSpeechDoneCallback
                    onSpeechDoneCallback = null
                    cb?.invoke()
                }

                @Deprecated("Deprecated in Java")
                override fun onError(utteranceId: String?) {
                    speaking = false
                    onSpeechDoneCallback = null
                }

                override fun onStop(utteranceId: String?, interrupted: Boolean) {
                    speaking = false
                    onSpeechDoneCallback = null
                }
            })
        } catch (_: Exception) {
        }
        ready = picked
    }

    fun isMuted(): Boolean = muted || voiceMode == VoiceMode.SILENT

    fun isSpeaking(): Boolean = speaking

    fun getVoiceMode(): VoiceMode = voiceMode

    fun setVoiceMode(context: Context, mode: VoiceMode) {
        voiceMode = mode
        muted = (mode == VoiceMode.SILENT)
        context.applicationContext
            .getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_VOICE_MODE, mode.name)
            .putBoolean(KEY_MUTED, muted)
            .apply()
        if (muted) stop()
    }

    fun cycleVoiceMode(context: Context): VoiceMode {
        val next = when (voiceMode) {
            VoiceMode.NORMAL -> VoiceMode.LIVE_BT
            VoiceMode.LIVE_BT -> VoiceMode.SILENT
            VoiceMode.SILENT -> VoiceMode.NORMAL
        }
        setVoiceMode(context, next)
        return next
    }

    fun setMuted(context: Context, value: Boolean) {
        muted = value
        if (value && voiceMode != VoiceMode.SILENT) {
            voiceMode = VoiceMode.SILENT
        } else if (!value && voiceMode == VoiceMode.SILENT) {
            voiceMode = VoiceMode.NORMAL
        }
        context.applicationContext
            .getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(KEY_MUTED, value)
            .putString(KEY_VOICE_MODE, voiceMode.name)
            .apply()
        if (value) stop()
    }

    fun toggleMute(context: Context): Boolean {
        val next = !isMuted()
        setMuted(context, next)
        return next
    }

    fun speak(
        context: Context,
        text: String,
        force: Boolean = false,
        onDone: (() -> Unit)? = null
    ) {
        init(context)
        if (!force && isMuted()) {
            onDone?.invoke()
            return
        }
        val clean = sanitizeForSpeech(text)
        if (clean.isEmpty() || !ready) {
            onDone?.invoke()
            return
        }
        onSpeechDoneCallback = onDone
        try {
            speaking = true
            tts?.speak(clean.take(360), TextToSpeech.QUEUE_FLUSH, null, "jarvis_tts_${System.currentTimeMillis()}")
        } catch (_: Exception) {
            speaking = false
            onSpeechDoneCallback = null
            onDone?.invoke()
        }
    }

    fun stop() {
        speaking = false
        onSpeechDoneCallback = null
        try {
            tts?.stop()
        } catch (_: Exception) {
        }
    }

    private fun sanitizeForSpeech(raw: String): String {
        return raw
            .replace(Regex("```[\\s\\S]*?```"), "code block")
            .replace(Regex("https?://\\S+"), "link")
            .replace(Regex("[\\{\\}\\[\\]\"]+"), " ")
            .replace(Regex("\\s+"), " ")
            .trim()
    }
}
