package com.latesh.jarvis

import android.content.Context
import android.content.Intent
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.media.AudioManager
import android.net.Uri
import android.os.Build
import android.provider.AlarmClock
import android.provider.Settings
import java.util.Locale
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit

class HardwareController(private val context: Context) {

    data class ControlResult(
        val ok: Boolean,
        val message: String
    )

    companion object {
        @Volatile
        private var torchOn = false
        private val timerScheduler = Executors.newSingleThreadScheduledExecutor()

        @Volatile
        private var pendingTorchOff: ScheduledFuture<*>? = null
    }

    private fun findFlashCameraId(cm: CameraManager): String? {
        return try {
            cm.cameraIdList.firstOrNull { id ->
                val chars = cm.getCameraCharacteristics(id)
                val hasFlash = chars.get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true
                val facing = chars.get(CameraCharacteristics.LENS_FACING)
                hasFlash && facing == CameraCharacteristics.LENS_FACING_BACK
            } ?: cm.cameraIdList.firstOrNull { id ->
                cm.getCameraCharacteristics(id).get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true
            }
        } catch (_: Exception) {
            null
        }
    }

    fun setTorch(mode: String, durationMs: Long = 0L): ControlResult {
        val cm = context.getSystemService(Context.CAMERA_SERVICE) as? CameraManager
            ?: return ControlResult(false, "CameraManager available nahi hai.")
        val camId = findFlashCameraId(cm)
            ?: return ControlResult(false, "Is phone par flashlight hardware nahi mila.")

        val normalized = mode.trim().lowercase(Locale.ROOT)
        val turnOn = when (normalized) {
            "on", "enable", "start", "chalu", "jalao" -> true
            "off", "disable", "stop", "band", "bujhao" -> false
            "toggle", "switch", "" -> !torchOn
            else -> if (durationMs > 0L) true else !torchOn
        }

        // Cancel any previous auto-off timer
        pendingTorchOff?.cancel(false)
        pendingTorchOff = null

        return try {
            cm.setTorchMode(camId, turnOn)
            torchOn = turnOn

            if (turnOn && durationMs > 0L) {
                val safeMs = durationMs.coerceIn(300L, 600_000L)
                pendingTorchOff = timerScheduler.schedule({
                    try {
                        cm.setTorchMode(camId, false)
                        torchOn = false
                    } catch (_: Exception) {
                    }
                }, safeMs, TimeUnit.MILLISECONDS)
                val secs = String.format(Locale.US, "%.1f", safeMs / 1000.0).removeSuffix(".0")
                ControlResult(true, "Torch $secs second ke liye ON kar di hai (phir auto OFF ho jayegi).")
            } else {
                ControlResult(true, if (turnOn) "Torch ON kar di hai." else "Torch OFF kar di hai.")
            }
        } catch (e: Exception) {
            ControlResult(false, "Torch control fail hua: ${e.message}")
        }
    }

    fun controlVolume(
        action: String,
        levelPercent: Int? = null,
        streamName: String = "music"
    ): ControlResult {
        val am = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
            ?: return ControlResult(false, "AudioManager available nahi hai.")

        val stream = when (streamName.trim().lowercase(Locale.ROOT)) {
            "ring", "ringer", "call" -> AudioManager.STREAM_RING
            "alarm" -> AudioManager.STREAM_ALARM
            "notification", "notif" -> AudioManager.STREAM_NOTIFICATION
            else -> AudioManager.STREAM_MUSIC
        }

        val maxVol = am.getStreamMaxVolume(stream).coerceAtLeast(1)
        val currentVol = am.getStreamVolume(stream)
        val act = action.trim().lowercase(Locale.ROOT)

        return try {
            when {
                levelPercent != null && (act == "set" || act.isEmpty() || act == "level") -> {
                    val clampedPct = levelPercent.coerceIn(0, 100)
                    val target = ((clampedPct * maxVol) + 50) / 100
                    am.setStreamVolume(stream, target.coerceIn(0, maxVol), AudioManager.FLAG_SHOW_UI)
                    ControlResult(true, "$streamName volume $clampedPct% set kar diya.")
                }

                act in setOf("up", "increase", "badhao", "high", "louder") -> {
                    val step = (maxVol / 7).coerceAtLeast(1)
                    val target = (currentVol + step).coerceAtMost(maxVol)
                    am.setStreamVolume(stream, target, AudioManager.FLAG_SHOW_UI)
                    val pct = (target * 100) / maxVol
                    ControlResult(true, "$streamName volume badha kar $pct% kar diya.")
                }

                act in setOf("down", "decrease", "kam", "low", "quieter") -> {
                    val step = (maxVol / 7).coerceAtLeast(1)
                    val target = (currentVol - step).coerceAtLeast(0)
                    am.setStreamVolume(stream, target, AudioManager.FLAG_SHOW_UI)
                    val pct = (target * 100) / maxVol
                    ControlResult(true, "$streamName volume kam karke $pct% kar diya.")
                }

                act in setOf("mute", "silent", "zero", "band") -> {
                    am.setStreamVolume(stream, 0, AudioManager.FLAG_SHOW_UI)
                    ControlResult(true, "$streamName volume mute kar diya.")
                }

                act in setOf("unmute", "normal") -> {
                    val target = ((maxVol * 50) + 50) / 100
                    am.setStreamVolume(stream, target.coerceAtLeast(1), AudioManager.FLAG_SHOW_UI)
                    ControlResult(true, "$streamName volume unmute kar diya (50%).")
                }

                act in setOf("max", "full", "maximum") -> {
                    am.setStreamVolume(stream, maxVol, AudioManager.FLAG_SHOW_UI)
                    ControlResult(true, "$streamName volume MAX (100%) kar diya.")
                }

                levelPercent != null -> {
                    val clampedPct = levelPercent.coerceIn(0, 100)
                    val target = ((clampedPct * maxVol) + 50) / 100
                    am.setStreamVolume(stream, target.coerceIn(0, maxVol), AudioManager.FLAG_SHOW_UI)
                    ControlResult(true, "$streamName volume $clampedPct% set kar diya.")
                }

                else -> {
                    val pct = (currentVol * 100) / maxVol
                    ControlResult(true, "Current $streamName volume $pct% hai.")
                }
            }
        } catch (e: SecurityException) {
            ControlResult(false, "Volume change permission (DND/policy) blocked: ${e.message}")
        } catch (e: Exception) {
            ControlResult(false, "Volume control fail hua: ${e.message}")
        }
    }

    fun setAlarm(hour: Int, minute: Int, label: String = "Jarvis Alarm"): ControlResult {
        if (hour !in 0..23 || minute !in 0..59) {
            return ControlResult(false, "Invalid alarm time: $hour:$minute (0-23 hr, 0-59 min).")
        }
        val intent = Intent(AlarmClock.ACTION_SET_ALARM).apply {
            putExtra(AlarmClock.EXTRA_HOUR, hour)
            putExtra(AlarmClock.EXTRA_MINUTES, minute)
            putExtra(AlarmClock.EXTRA_MESSAGE, label.ifBlank { "Jarvis Alarm" })
            putExtra(AlarmClock.EXTRA_SKIP_UI, true)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        return if (launchIntent(intent)) {
            val formatted = String.format(Locale.US, "%02d:%02d", hour, minute)
            ControlResult(true, "Alarm set kar diya: $formatted ($label).")
        } else {
            ControlResult(false, "Alarm app nahi mila ya intent fail hua.")
        }
    }

    fun setTimer(seconds: Int, label: String = "Jarvis Timer"): ControlResult {
        if (seconds <= 0) {
            return ControlResult(false, "Timer duration 0 se zyada honi chahiye.")
        }
        val intent = Intent(AlarmClock.ACTION_SET_TIMER).apply {
            putExtra(AlarmClock.EXTRA_LENGTH, seconds)
            putExtra(AlarmClock.EXTRA_MESSAGE, label.ifBlank { "Jarvis Timer" })
            putExtra(AlarmClock.EXTRA_SKIP_UI, true)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        return if (launchIntent(intent)) {
            val display = if (seconds >= 60 && seconds % 60 == 0) {
                "${seconds / 60} min"
            } else {
                "$seconds sec"
            }
            ControlResult(true, "Timer set kar diya: $display ($label).")
        } else {
            ControlResult(false, "Timer app nahi mila ya intent fail hua.")
        }
    }

    fun openDialer(number: String): ControlResult {
        val cleaned = number.filter { it.isDigit() || it == '+' || it == '*' || it == '#' }
        if (cleaned.isEmpty()) {
            return ControlResult(false, "Phone number missing ya invalid hai.")
        }
        val intent = Intent(Intent.ACTION_DIAL, Uri.parse("tel:$cleaned")).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        return if (launchIntent(intent)) {
            ControlResult(true, "Dialer khol diya number $cleaned ke saath.")
        } else {
            ControlResult(false, "Phone dialer open nahi ho paya.")
        }
    }

    fun composeSms(number: String, body: String): ControlResult {
        val cleaned = number.filter { it.isDigit() || it == '+' }
        val uri = if (cleaned.isNotEmpty()) Uri.parse("smsto:$cleaned") else Uri.parse("smsto:")
        val intent = Intent(Intent.ACTION_SENDTO, uri).apply {
            if (body.isNotBlank()) putExtra("sms_body", body)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        return if (launchIntent(intent)) {
            ControlResult(true, "SMS screen khol di hai${if (cleaned.isNotEmpty()) " ($cleaned)" else ""}.")
        } else {
            ControlResult(false, "SMS app open nahi ho paya.")
        }
    }

    fun openSystemPanel(panel: String): ControlResult {
        val key = panel.trim().lowercase(Locale.ROOT).replace('-', '_').replace(' ', '_')
        val intent: Intent = when (key) {
            "wifi", "wi_fi" -> {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    Intent(Settings.Panel.ACTION_WIFI)
                } else {
                    Intent(Settings.ACTION_WIFI_SETTINGS)
                }
            }

            "internet", "mobile_data", "data", "network" -> {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    Intent(Settings.Panel.ACTION_INTERNET_CONNECTIVITY)
                } else {
                    Intent(Settings.ACTION_WIRELESS_SETTINGS)
                }
            }

            "bluetooth", "bt" -> Intent(Settings.ACTION_BLUETOOTH_SETTINGS)

            "display", "brightness", "screen" -> Intent(Settings.ACTION_DISPLAY_SETTINGS)

            "volume", "sound", "audio" -> {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    Intent(Settings.Panel.ACTION_VOLUME)
                } else {
                    Intent(Settings.ACTION_SOUND_SETTINGS)
                }
            }

            "battery", "power" -> Intent(Intent.ACTION_POWER_USAGE_SUMMARY)

            "accessibility", "access" -> Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)

            "storage", "files" -> {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    Intent(
                        Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
                        Uri.parse("package:${context.packageName}")
                    )
                } else {
                    Intent(
                        Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                        Uri.parse("package:${context.packageName}")
                    )
                }
            }

            "overlay", "draw_over" -> Intent(
                Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                Uri.parse("package:${context.packageName}")
            )

            "settings", "setting" -> Intent(Settings.ACTION_SETTINGS)

            else -> Intent(Settings.ACTION_SETTINGS)
        }

        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        val launched = launchIntent(intent) ||
            (key == "storage" && launchIntent(Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            })) ||
            launchIntent(Intent(Settings.ACTION_SETTINGS).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            })

        return if (launched) {
            ControlResult(true, "'$key' panel/settings khol diya hai.")
        } else {
            ControlResult(false, "'$key' settings open nahi ho paya.")
        }
    }

    private fun launchIntent(intent: Intent): Boolean {
        return try {
            context.startActivity(intent)
            true
        } catch (_: Exception) {
            false
        }
    }
}
