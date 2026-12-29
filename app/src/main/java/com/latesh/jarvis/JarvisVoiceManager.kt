package com.latesh.jarvis

import android.content.Context
import android.content.Intent
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer

class JarvisVoiceManager(
    context: Context,
    private val onResult: (String) -> Unit,
    private val onState: (listening: Boolean, statusMsg: String) -> Unit
) {

    private val appCtx = context.applicationContext
    private val audioManager = appCtx.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    private val mainHandler = Handler(Looper.getMainLooper())
    private var recognizer: SpeechRecognizer? = null

    @Volatile
    var isListening: Boolean = false
        private set

    @Volatile
    var btScoActive: Boolean = false
        private set

    fun isBluetoothHeadsetConnected(): Boolean {
        return try {
            val devices = audioManager.getDevices(AudioManager.GET_DEVICES_INPUTS or AudioManager.GET_DEVICES_OUTPUTS)
            devices.any { dev ->
                dev.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO ||
                    dev.type == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP ||
                    (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && dev.type == AudioDeviceInfo.TYPE_BLE_HEADSET)
            }
        } catch (_: Exception) {
            false
        }
    }

    fun enableBluetoothRouting(enable: Boolean): Boolean {
        return try {
            if (enable) {
                audioManager.mode = AudioManager.MODE_IN_COMMUNICATION
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    val btDevice = audioManager.availableCommunicationDevices.firstOrNull { dev ->
                        dev.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO ||
                            dev.type == AudioDeviceInfo.TYPE_BLE_HEADSET
                    }
                    if (btDevice != null) {
                        val ok = audioManager.setCommunicationDevice(btDevice)
                        btScoActive = ok
                        return ok
                    }
                } else {
                    @Suppress("DEPRECATION")
                    audioManager.startBluetoothSco()
                    @Suppress("DEPRECATION")
                    audioManager.isBluetoothScoOn = true
                    btScoActive = true
                    return true
                }
                false
            } else {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    audioManager.clearCommunicationDevice()
                } else {
                    @Suppress("DEPRECATION")
                    audioManager.isBluetoothScoOn = false
                    @Suppress("DEPRECATION")
                    audioManager.stopBluetoothSco()
                }
                audioManager.mode = AudioManager.MODE_NORMAL
                btScoActive = false
                true
            }
        } catch (_: Exception) {
            btScoActive = false
            false
        }
    }

    fun startListening(useBluetooth: Boolean): Boolean {
        // Barge-In: immediately stop Jarvis TTS when user starts talking!
        JarvisTts.stop()

        if (!SpeechRecognizer.isRecognitionAvailable(appCtx)) {
            return false
        }

        mainHandler.post {
            if (useBluetooth && isBluetoothHeadsetConnected()) {
                enableBluetoothRouting(true)
            }
            stopInternal()
            try {
                val sr = SpeechRecognizer.createSpeechRecognizer(appCtx)
                recognizer = sr
                sr.setRecognitionListener(object : RecognitionListener {
                    override fun onReadyForSpeech(params: Bundle?) {
                        isListening = true
                        onState(true, if (btScoActive) "Listening (BT)…" else "Listening…")
                    }

                    override fun onBeginningOfSpeech() {
                        // Extra barge-in guard
                        JarvisTts.stop()
                    }

                    override fun onRmsChanged(rmsdB: Float) {}
                    override fun onBufferReceived(buffer: ByteArray?) {}

                    override fun onEndOfSpeech() {
                        onState(false, "Processing voice…")
                    }

                    override fun onError(error: Int) {
                        isListening = false
                        val msg = when (error) {
                            SpeechRecognizer.ERROR_NO_MATCH -> "Voice samajh nahi aayi."
                            SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> "Voice timeout."
                            SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> "Mic permission chahiye."
                            else -> "Voice error ($error)"
                        }
                        onState(false, msg)
                    }

                    override fun onResults(results: Bundle?) {
                        isListening = false
                        val matches = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                        val text = matches?.firstOrNull().orEmpty().trim()
                        onState(false, if (text.isNotEmpty()) "Heard: $text" else "No speech")
                        if (text.isNotEmpty()) onResult(text)
                    }

                    override fun onPartialResults(partialResults: Bundle?) {}
                    override fun onEvent(eventType: Int, params: Bundle?) {}
                })

                val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                    putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                    putExtra(RecognizerIntent.EXTRA_LANGUAGE, "hi-IN")
                    putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, false)
                    putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
                }
                sr.startListening(intent)
            } catch (_: Exception) {
                isListening = false
                onState(false, "SpeechRecognizer start failed")
            }
        }
        return true
    }

    fun stopListening() {
        mainHandler.post { stopInternal() }
    }

    private fun stopInternal() {
        isListening = false
        try {
            recognizer?.stopListening()
            recognizer?.cancel()
            recognizer?.destroy()
        } catch (_: Exception) {
        }
        recognizer = null
    }

    fun release() {
        stopInternal()
        if (btScoActive) {
            enableBluetoothRouting(false)
        }
    }
}
