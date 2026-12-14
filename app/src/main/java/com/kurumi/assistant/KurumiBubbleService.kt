package com.kurumi.assistant

import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.IBinder
import android.provider.Settings
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.TextView
/**
 * Small draggable Kurumi bubble displayed above other apps.
 * The microphone service is prepared from MainActivity while it is visible;
 * tapping the bubble resumes the already-prepared foreground service.
 */
class KurumiBubbleService : Service() {

    private lateinit var windowManager: WindowManager
    private lateinit var windowParams: WindowManager.LayoutParams
    private var root: LinearLayout? = null
    private var panel: LinearLayout? = null
    private var statusText: TextView? = null
    private var bubbleView: KurumiAvatarView? = null
    private var listening = false
    private var speaking = false
    private var voiceLevel = 0f
    private var viewAdded = false

    private val statusReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            when (intent?.action) {
                WakeWordService.ACTION_STATUS -> {
                    listening = intent.getBooleanExtra(WakeWordService.EXTRA_LISTENING, false)
                    voiceLevel = intent.getFloatExtra(WakeWordService.EXTRA_VOICE_LEVEL, 0f)
                    renderStatus()
                }
                ACTION_SPEECH_STATE -> {
                    speaking = intent.getBooleanExtra(EXTRA_SPEAKING, false)
                    renderStatus()
                }
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        if (!Settings.canDrawOverlays(this)) {
            stopSelf()
            return
        }
        windowManager = getSystemService(WINDOW_SERVICE) as WindowManager
        val filter = IntentFilter(WakeWordService.ACTION_STATUS).apply {
            addAction(ACTION_SPEECH_STATE)
        }
        if (Build.VERSION.SDK_INT >= 33) {
            registerReceiver(statusReceiver, filter, RECEIVER_NOT_EXPORTED)
        } else {
            @Suppress("DEPRECATION")
            registerReceiver(statusReceiver, filter)
        }
        createBubble()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (root == null && Settings.canDrawOverlays(this)) createBubble()
        return START_NOT_STICKY
    }

    private fun createBubble() {
        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.END
        }
        root = container

        panel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14), dp(12), dp(14), dp(12))
            background = rounded(Color.rgb(24, 22, 39), dp(20), Color.rgb(117, 91, 210), dp(1))
            visibility = View.GONE
        }

        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val title = TextView(this).apply {
            text = "KURUMI"
            setTextColor(Color.rgb(220, 211, 255))
            textSize = 15f
            typeface = android.graphics.Typeface.DEFAULT_BOLD
        }
        header.addView(title, LinearLayout.LayoutParams(0, dp(30), 1f))
        header.addView(actionText("×", Color.rgb(255, 255, 255)) {
            panel?.visibility = View.GONE
        }, LinearLayout.LayoutParams(dp(34), dp(30)))
        panel?.addView(header)

        statusText = TextView(this).apply {
            text = "Widget pronto. Toque em ouvir."
            setTextColor(Color.rgb(194, 190, 211))
            textSize = 12f
            setPadding(0, dp(4), 0, dp(12))
        }
        panel?.addView(statusText)

        panel?.addView(actionText("▶   Começar a ouvir", Color.WHITE) {
            sendVoiceAction(WakeWordService.ACTION_RESUME_LISTENING)
            statusText?.text = "Ativando a escuta…"
        }, matchWrap())
        panel?.addView(actionText("Ⅱ   Pular fala", Color.rgb(255, 210, 150)) {
            sendBroadcast(Intent(ACTION_SKIP_SPEECH).setPackage(packageName))
        }, matchWrap().apply { topMargin = dp(7) })
        panel?.addView(actionText("■   Parar escuta", Color.WHITE) {
            sendVoiceAction(WakeWordService.ACTION_PAUSE_LISTENING)
            listening = false
            renderStatus()
        }, matchWrap().apply { topMargin = dp(7) })
        panel?.addView(actionText("Abrir Kurumi", Color.rgb(207, 198, 255)) {
            val open = Intent(this, MainActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            }
            startActivity(open)
        }, matchWrap().apply { topMargin = dp(7) })
        panel?.addView(actionText("Fechar widget", Color.rgb(255, 170, 190)) {
            sendVoiceAction(WakeWordService.ACTION_STOP)
            stopSelf()
        }, matchWrap().apply { topMargin = dp(7) })

        container.addView(panel, LinearLayout.LayoutParams(dp(224), LinearLayout.LayoutParams.WRAP_CONTENT))

        val bubble = KurumiAvatarView(this).apply {
            elevation = dp(8).toFloat()
            contentDescription = "Chamar Kurumi e abrir os controles de voz"
            setOnClickListener {
                val wasExpanded = panel?.visibility == View.VISIBLE
                panel?.visibility = if (wasExpanded && listening) View.GONE else View.VISIBLE
                if (!listening) {
                    sendVoiceAction(WakeWordService.ACTION_RESUME_LISTENING)
                    statusText?.text = "Ativando a escuta…"
                }
            }
        }
        bubbleView = bubble
        container.addView(
            bubble,
            LinearLayout.LayoutParams(dp(58), dp(58)).apply {
                topMargin = dp(8)
                gravity = Gravity.END
            },
        )
        enableDragging(bubble)

        windowParams = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O)
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
            else
                @Suppress("DEPRECATION") WindowManager.LayoutParams.TYPE_PHONE,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.END
            x = dp(14)
            y = dp(160)
        }

        try {
            windowManager.addView(container, windowParams)
            viewAdded = true
            publishWidgetState(true)
        } catch (_: Exception) {
            viewAdded = false
            stopSelf()
        }
        renderStatus()
    }

    private fun enableDragging(view: View) {
        var startX = 0f
        var startY = 0f
        var initialX = 0
        var initialY = 0
        var moved = false
        view.setOnTouchListener { _, event ->
            when (event.action) {
                MotionEvent.ACTION_DOWN -> {
                    startX = event.rawX
                    startY = event.rawY
                    initialX = windowParams.x
                    initialY = windowParams.y
                    moved = false
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val deltaX = event.rawX - startX
                    val deltaY = event.rawY - startY
                    if (kotlin.math.abs(deltaX) > dp(5) || kotlin.math.abs(deltaY) > dp(5)) moved = true
                    if (moved) {
                        windowParams.x = (initialX - deltaX.toInt()).coerceAtLeast(0)
                        windowParams.y = (initialY + deltaY.toInt()).coerceAtLeast(dp(24))
                        try {
                            windowManager.updateViewLayout(root, windowParams)
                        } catch (_: Exception) { }
                    }
                    true
                }
                MotionEvent.ACTION_UP -> {
                    if (!moved) view.performClick()
                    true
                }
                MotionEvent.ACTION_CANCEL -> true
                else -> false
            }
        }
    }

    private fun sendVoiceAction(action: String) {
        try {
            startService(Intent(this, WakeWordService::class.java).setAction(action))
        } catch (_: Exception) {
            statusText?.text = "Abra a Kurumi para reativar a escuta."
        }
    }

    private fun renderStatus() {
        statusText?.text = when {
            speaking -> "● Kurumi está falando…"
            listening -> "● Escuta ativa — estou ouvindo."
            else -> "○ Escuta pausada — toque em começar."
        }
        bubbleView?.setVoiceState(listening, speaking, voiceLevel)
        bubbleView?.contentDescription = when {
            speaking -> "Kurumi está respondendo."
            listening -> "Kurumi está ouvindo. Toque para abrir os controles."
            else -> "Chamar Kurumi. Toque para começar a ouvir."
        }
    }

    private fun publishWidgetState(visible: Boolean) {
        sendBroadcast(
            Intent(ACTION_WIDGET_STATUS)
                .setPackage(packageName)
                .putExtra(EXTRA_WIDGET_VISIBLE, visible),
        )
    }

    private fun actionText(textValue: String, textColor: Int, click: () -> Unit): TextView {
        return TextView(this).apply {
            text = textValue
            textSize = 13f
            gravity = Gravity.CENTER_VERTICAL
            setTextColor(textColor)
            setPadding(dp(10), dp(10), dp(10), dp(10))
            background = rounded(Color.rgb(43, 38, 64), dp(12), Color.rgb(77, 66, 112), dp(1))
            isClickable = true
            isFocusable = true
            setOnClickListener { click() }
        }
    }

    private fun rounded(color: Int, radius: Int, strokeColor: Int, strokeWidth: Int): GradientDrawable {
        return GradientDrawable().apply {
            setColor(color)
            cornerRadius = radius.toFloat()
            setStroke(strokeWidth, strokeColor)
        }
    }

    private fun matchWrap(): LinearLayout.LayoutParams =
        LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    override fun onDestroy() {
        try {
            unregisterReceiver(statusReceiver)
        } catch (_: IllegalArgumentException) { }
        if (viewAdded) {
            try {
                windowManager.removeView(root)
            } catch (_: Exception) { }
        }
        if (viewAdded) publishWidgetState(false)
        viewAdded = false
        root = null
        panel = null
        statusText = null
        bubbleView = null
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    companion object {
        const val ACTION_WIDGET_STATUS = "com.kurumi.assistant.action.WIDGET_STATUS"
        const val EXTRA_WIDGET_VISIBLE = "widget_visible"
        const val ACTION_SPEECH_STATE = "com.kurumi.assistant.action.SPEECH_STATE"
        const val EXTRA_SPEAKING = "speaking"
        const val ACTION_SKIP_SPEECH = "com.kurumi.assistant.action.SKIP_SPEECH"
    }
}
