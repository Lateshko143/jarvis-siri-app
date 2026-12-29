package com.latesh.jarvis

import android.animation.ObjectAnimator
import android.animation.PropertyValuesHolder
import android.animation.ValueAnimator
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.provider.Settings
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.view.animation.AccelerateDecelerateInterpolator
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import java.util.concurrent.Executors
import kotlin.math.abs

class JarvisOverlayService : Service() {

    companion object {
        const val ACTION_START = "com.latesh.jarvis.overlay.START"
        const val ACTION_STOP = "com.latesh.jarvis.overlay.STOP"
        private const val CHANNEL_ID = "jarvis_overlay_channel"
        private const val NOTIF_ID = 7001

        @Volatile
        var isRunning: Boolean = false
            private set

        fun start(context: Context) {
            val intent = Intent(context, JarvisOverlayService::class.java).apply {
                action = ACTION_START
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(intent)
            } else {
                context.startService(intent)
            }
        }

        fun stop(context: Context) {
            val intent = Intent(context, JarvisOverlayService::class.java).apply {
                action = ACTION_STOP
            }
            context.startService(intent)
        }
    }

    private lateinit var windowManager: WindowManager
    private lateinit var layoutParams: WindowManager.LayoutParams
    private lateinit var rootContainer: LinearLayout
    private lateinit var orbView: FrameLayout
    private lateinit var panelView: LinearLayout
    private lateinit var statusTv: TextView
    private lateinit var inputEt: EditText
    private lateinit var muteBtn: Button

    private val worker = Executors.newSingleThreadExecutor()
    private val mainHandler = Handler(Looper.getMainLooper())
    private var pulseAnimator: ObjectAnimator? = null
    private var isExpanded = false
    private var viewAttached = false

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        JarvisTts.init(this)
        windowManager = getSystemService(Context.WINDOW_SERVICE) as WindowManager
        startForegroundSafely()

        if (!Settings.canDrawOverlays(this)) {
            stopSelf()
            return
        }

        buildOverlayView()
        isRunning = true
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopSelf()
            return START_NOT_STICKY
        }
        return START_STICKY
    }

    private fun startForegroundSafely() {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "Jarvis Floating Orb",
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = "Shows the Jarvis floating assistant bubble over apps."
            }
            nm.createNotificationChannel(channel)
        }

        val openIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val stopIntent = PendingIntent.getService(
            this,
            1,
            Intent(this, JarvisOverlayService::class.java).apply { action = ACTION_STOP },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val builder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            Notification.Builder(this, CHANNEL_ID)
        } else {
            @Suppress("DEPRECATION")
            Notification.Builder(this)
        }

        val notification = builder
            .setContentTitle("Jarvis Pro Orb Active")
            .setContentText("Tap floating bubble to command Jarvis over any app.")
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setContentIntent(openIntent)
            .setOngoing(true)
            .addAction(
                Notification.Action.Builder(
                    null,
                    "Hide Orb",
                    stopIntent
                ).build()
            )
            .build()

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startForeground(NOTIF_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        } else {
            startForeground(NOTIF_ID, notification)
        }
    }

    private fun buildOverlayView() {
        val orbSize = dp(56)
        layoutParams = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = resources.displayMetrics.widthPixels - orbSize - dp(12)
            y = (resources.displayMetrics.heightPixels * 0.42f).toInt()
        }

        rootContainer = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.END
        }

        // Glowing floating orb bubble
        orbView = FrameLayout(this).apply {
            layoutParams = LinearLayout.LayoutParams(orbSize, orbSize)
            background = GradientDrawable(
                GradientDrawable.Orientation.TL_BR,
                intArrayOf(0xFF00E5FF.toInt(), 0xFF6366F1.toInt(), 0xFF0F172A.toInt())
            ).apply {
                shape = GradientDrawable.OVAL
                setStroke(dp(2), 0xFF5EEAD4.toInt())
            }
            elevation = dp(10).toFloat()
        }

        val orbGlyph = TextView(this).apply {
            text = "J"
            textSize = 22f
            setTextColor(0xFFFFFFFF.toInt())
            gravity = Gravity.CENTER
            paint.isFakeBoldText = true
        }
        orbView.addView(
            orbGlyph,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
        )

        pulseAnimator = ObjectAnimator.ofPropertyValuesHolder(
            orbView,
            PropertyValuesHolder.ofFloat("scaleX", 1f, 1.07f, 1f),
            PropertyValuesHolder.ofFloat("scaleY", 1f, 1.07f, 1f)
        ).apply {
            duration = 1800L
            repeatCount = ValueAnimator.INFINITE
            interpolator = AccelerateDecelerateInterpolator()
            start()
        }

        // Expandable quick command bar
        panelView = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
            setPadding(dp(12), dp(10), dp(12), dp(10))
            background = GradientDrawable().apply {
                setColor(0xEE0F172A.toInt())
                cornerRadius = dp(18).toFloat()
                setStroke(dp(1), 0xFF334155.toInt())
            }
            elevation = dp(12).toFloat()
        }

        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val titleTv = TextView(this).apply {
            text = "● JARVIS PRO"
            textSize = 12f
            setTextColor(0xFF5EEAD4.toInt())
            paint.isFakeBoldText = true
        }
        muteBtn = Button(this).apply {
            text = if (JarvisTts.isMuted()) "🔇" else "🔊"
            textSize = 12f
            setPadding(dp(6), 0, dp(6), 0)
            setTextColor(0xFFFFFFFF.toInt())
            background = pillBg(0xFF1E293B.toInt())
            setOnClickListener {
                val muted = JarvisTts.toggleMute(this@JarvisOverlayService)
                text = if (muted) "🔇" else "🔊"
            }
        }
        val openAppBtn = Button(this).apply {
            text = "App"
            textSize = 11f
            setPadding(dp(8), 0, dp(8), 0)
            setTextColor(0xFF00E5FF.toInt())
            background = pillBg(0xFF1E293B.toInt())
            setOnClickListener {
                setExpanded(false)
                val i = Intent(this@JarvisOverlayService, MainActivity::class.java).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                }
                startActivity(i)
            }
        }
        val closeBtn = Button(this).apply {
            text = "✕"
            textSize = 12f
            setPadding(dp(6), 0, dp(6), 0)
            setTextColor(0xFFFCA5A5.toInt())
            background = pillBg(0xFF1E293B.toInt())
            setOnClickListener { setExpanded(false) }
        }
        header.addView(titleTv, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        header.addView(muteBtn, LinearLayout.LayoutParams(dp(38), dp(28)).apply { marginStart = dp(4) })
        header.addView(openAppBtn, LinearLayout.LayoutParams(dp(48), dp(28)).apply { marginStart = dp(4) })
        header.addView(closeBtn, LinearLayout.LayoutParams(dp(34), dp(28)).apply { marginStart = dp(4) })
        panelView.addView(header)

        statusTv = TextView(this).apply {
            text = "Command likho ya mic dabao."
            textSize = 12f
            setTextColor(0xFFCBD5E1.toInt())
            maxLines = 4
            setPadding(0, dp(6), 0, dp(6))
        }
        panelView.addView(statusTv)

        val cmdRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        inputEt = EditText(this).apply {
            hint = "e.g. torch 2 sec, scroll down"
            textSize = 13f
            setTextColor(0xFFFFFFFF.toInt())
            setHintTextColor(0xFF64748B.toInt())
            setSingleLine(true)
            setPadding(dp(10), dp(6), dp(10), dp(6))
            background = pillBg(0xFF1E293B.toInt())
        }
        val micBtn = Button(this).apply {
            text = "🎤"
            textSize = 14f
            setPadding(0, 0, 0, 0)
            background = pillBg(0xFF312E81.toInt())
            setOnClickListener {
                setExpanded(false)
                val voiceIntent = Intent(this@JarvisOverlayService, MainActivity::class.java).apply {
                    putExtra(MainActivity.EXTRA_START_VOICE, true)
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                }
                startActivity(voiceIntent)
            }
        }
        val goBtn = Button(this).apply {
            text = "Go"
            textSize = 12f
            setTextColor(0xFF0F172A.toInt())
            background = pillBg(0xFF5EEAD4.toInt())
            setOnClickListener { runOverlayCommand() }
        }
        cmdRow.addView(inputEt, LinearLayout.LayoutParams(dp(168), dp(36)))
        cmdRow.addView(micBtn, LinearLayout.LayoutParams(dp(40), dp(36)).apply { marginStart = dp(6) })
        cmdRow.addView(goBtn, LinearLayout.LayoutParams(dp(48), dp(36)).apply { marginStart = dp(6) })
        panelView.addView(cmdRow)

        rootContainer.addView(
            panelView,
            LinearLayout.LayoutParams(dp(292), LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = dp(8)
            }
        )
        rootContainer.addView(orbView)

        attachDragListener()

        try {
            windowManager.addView(rootContainer, layoutParams)
            viewAttached = true
        } catch (_: Exception) {
            stopSelf()
        }
    }

    private fun pillBg(color: Int): GradientDrawable {
        return GradientDrawable().apply {
            setColor(color)
            cornerRadius = dp(12).toFloat()
        }
    }

    private fun attachDragListener() {
        var initialX = 0
        var initialY = 0
        var initialTouchX = 0f
        var initialTouchY = 0f
        var moved = false
        val threshold = dp(8)

        orbView.setOnTouchListener { _, event ->
            when (event.action) {
                MotionEvent.ACTION_DOWN -> {
                    initialX = layoutParams.x
                    initialY = layoutParams.y
                    initialTouchX = event.rawX
                    initialTouchY = event.rawY
                    moved = false
                    true
                }

                MotionEvent.ACTION_MOVE -> {
                    val dx = (event.rawX - initialTouchX).toInt()
                    val dy = (event.rawY - initialTouchY).toInt()
                    if (abs(dx) > threshold || abs(dy) > threshold) moved = true
                    if (!isExpanded && viewAttached) {
                        layoutParams.x = initialX + dx
                        layoutParams.y = initialY + dy
                        safeUpdateLayout()
                    }
                    true
                }

                MotionEvent.ACTION_UP -> {
                    if (!moved) {
                        setExpanded(!isExpanded)
                    } else if (!isExpanded) {
                        // Snap orb neatly to closest horizontal edge
                        val screenW = resources.displayMetrics.widthPixels
                        val orbW = dp(56)
                        layoutParams.x = if (layoutParams.x + orbW / 2 < screenW / 2) {
                            dp(8)
                        } else {
                            screenW - orbW - dp(8)
                        }
                        safeUpdateLayout()
                    }
                    true
                }

                else -> false
            }
        }
    }

    private fun setExpanded(expand: Boolean) {
        isExpanded = expand
        panelView.visibility = if (expand) View.VISIBLE else View.GONE
        muteBtn.text = if (JarvisTts.isMuted()) "🔇" else "🔊"

        if (expand) {
            layoutParams.flags = layoutParams.flags and WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE.inv()
            val screenW = resources.displayMetrics.widthPixels
            layoutParams.x = ((screenW - dp(304)) / 2).coerceAtLeast(dp(8))
        } else {
            layoutParams.flags = layoutParams.flags or WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
            val screenW = resources.displayMetrics.widthPixels
            layoutParams.x = screenW - dp(68)
        }
        safeUpdateLayout()
    }

    private fun safeUpdateLayout() {
        if (!viewAttached) return
        try {
            windowManager.updateViewLayout(rootContainer, layoutParams)
        } catch (_: Exception) {
        }
    }

    private fun runOverlayCommand() {
        val text = inputEt.text.toString().trim()
        if (text.isEmpty()) return
        inputEt.setText("")
        statusTv.text = "● Running: $text"

        // Collapse focus momentarily so accessibility actions target the underlying app!
        val wasExpanded = isExpanded
        if (wasExpanded) {
            setExpanded(false)
        }

        worker.execute {
            val engine = JarvisAgentEngine.get(this)
            // Small pause lets the target app regain active window focus after panel collapses
            try {
                Thread.sleep(220L)
            } catch (_: InterruptedException) {
            }

            val outcome = engine.processCommand(text) { progress, _ ->
                mainHandler.post { statusTv.text = "● $progress" }
            }
            mainHandler.post {
                val summary = outcome.body.lineSequence().take(3).joinToString(" | ").take(160)
                statusTv.text = "${if (outcome.ok) "✓" else "⚠"} [${outcome.provider}] $summary"
                if (outcome.speakText.isNotBlank()) {
                    JarvisTts.speak(this@JarvisOverlayService, outcome.speakText)
                }
            }
        }
    }

    override fun onDestroy() {
        isRunning = false
        pulseAnimator?.cancel()
        if (viewAttached) {
            try {
                windowManager.removeView(rootContainer)
            } catch (_: Exception) {
            }
            viewAttached = false
        }
        worker.shutdown()
        super.onDestroy()
    }
}
