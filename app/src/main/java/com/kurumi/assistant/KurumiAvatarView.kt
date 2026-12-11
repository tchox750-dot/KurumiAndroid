package com.kurumi.assistant

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.view.View
import android.view.animation.LinearInterpolator
import kotlin.math.PI
import kotlin.math.sin

/**
 * Lightweight, fully-drawn Kurumi chibi avatar for the floating overlay.
 * It uses Android Canvas only: no image assets, network calls, or animation library.
 */
class KurumiAvatarView(context: Context) : View(context) {
    private val density = resources.displayMetrics.density
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private var phase = 0f
    private var listening = false
    private var speaking = false
    private var voiceLevel = 0f
    private var animator: ValueAnimator? = null

    init {
        isClickable = true
        isFocusable = true
        contentDescription = "Kurumi, avatar flutuante"
    }

    fun setListening(active: Boolean) {
        setVoiceState(listening = active, speaking = speaking, level = voiceLevel)
    }

    fun setVoiceState(listening: Boolean, speaking: Boolean, level: Float) {
        val changed = this.listening != listening ||
            this.speaking != speaking ||
            kotlin.math.abs(this.voiceLevel - level.coerceIn(0f, 1f)) > 0.025f
        if (!changed) return
        this.listening = listening
        this.speaking = speaking
        this.voiceLevel = level.coerceIn(0f, 1f)
        invalidate()
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        if (animator == null) {
            animator = ValueAnimator.ofFloat(0f, (2f * PI).toFloat()).apply {
                duration = 3600L
                repeatCount = ValueAnimator.INFINITE
                interpolator = LinearInterpolator()
                addUpdateListener {
                    phase = it.animatedValue as Float
                    invalidate()
                }
                start()
            }
        }
    }

    override fun onDetachedFromWindow() {
        animator?.cancel()
        animator = null
        super.onDetachedFromWindow()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val side = minOf(width, height).toFloat()
        if (side <= 0f) return
        val save = canvas.save()
        canvas.translate((width - side) / 2f, (height - side) / 2f)
        canvas.scale(side / 100f, side / 100f)
        val bob = sin(phase).toFloat() * 1.5f
        canvas.translate(0f, bob)

        // The aura changes character with Kurumi's current voice state.
        paint.style = Paint.Style.FILL
        val auraColor = when {
            speaking -> Color.argb(82, 255, 104, 151)
            listening -> Color.argb(72, 117, 213, 235)
            else -> Color.rgb(35, 25, 58)
        }
        paint.color = auraColor
        val pulse = if (listening || speaking) sin(phase * 2f) * (1.5f + voiceLevel * 3f) else 0f
        canvas.drawCircle(50f, 50f, 48f + pulse, paint)

        // Twin tails behind the head.
        paint.color = Color.rgb(30, 22, 35)
        paint.style = Paint.Style.FILL
        val leftTail = Path().apply {
            moveTo(28f, 29f); cubicTo(9f, 24f, 9f, 59f, 22f, 76f)
            cubicTo(31f, 69f, 32f, 49f, 28f, 29f); close()
        }
        val rightTail = Path().apply {
            moveTo(72f, 29f); cubicTo(91f, 24f, 91f, 59f, 78f, 76f)
            cubicTo(69f, 69f, 68f, 49f, 72f, 29f); close()
        }
        canvas.drawPath(leftTail, paint)
        canvas.drawPath(rightTail, paint)

        // Small crimson ribbons.
        paint.color = Color.rgb(157, 30, 53)
        canvas.drawOval(RectF(12f, 33f, 28f, 43f), paint)
        canvas.drawOval(RectF(72f, 33f, 88f, 43f), paint)
        val ribbonLine = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.rgb(235, 92, 111); strokeWidth = 2f; style = Paint.Style.STROKE
        }
        canvas.drawLine(20f, 36f, 15f, 27f, ribbonLine)
        canvas.drawLine(80f, 36f, 85f, 27f, ribbonLine)

        // Shoulders and dark gothic outfit.
        paint.color = Color.rgb(24, 22, 35)
        canvas.drawOval(RectF(24f, 72f, 76f, 108f), paint)
        paint.color = Color.rgb(180, 39, 62)
        val collar = Path().apply {
            moveTo(40f, 73f); lineTo(50f, 88f); lineTo(60f, 73f); close()
        }
        canvas.drawPath(collar, paint)
        paint.color = Color.rgb(236, 218, 226)
        canvas.drawCircle(50f, 88f, 2f, paint)

        // Neck and face.
        paint.color = Color.rgb(248, 211, 204)
        canvas.drawRoundRect(RectF(44f, 65f, 56f, 80f), 5f, 5f, paint)
        canvas.drawOval(RectF(27f, 15f, 73f, 73f), paint)

        // Long dark hair cap and side locks.
        paint.color = Color.rgb(27, 20, 34)
        val hairCap = Path().apply {
            moveTo(26f, 45f); cubicTo(17f, 11f, 33f, 5f, 50f, 7f)
            cubicTo(76f, 5f, 84f, 27f, 73f, 48f)
            lineTo(69f, 31f); cubicTo(58f, 39f, 42f, 39f, 31f, 30f); close()
        }
        canvas.drawPath(hairCap, paint)
        canvas.drawRoundRect(RectF(25f, 34f, 34f, 72f), 5f, 5f, paint)
        canvas.drawRoundRect(RectF(66f, 34f, 75f, 72f), 5f, 5f, paint)

        // Fringe with separated locks.
        paint.color = Color.rgb(35, 25, 43)
        val fringe = Path().apply {
            moveTo(27f, 31f); cubicTo(34f, 17f, 45f, 18f, 50f, 27f)
            cubicTo(56f, 15f, 68f, 19f, 74f, 32f)
            lineTo(66f, 39f); lineTo(60f, 31f); lineTo(53f, 40f)
            lineTo(46f, 31f); lineTo(39f, 40f); lineTo(33f, 34f); close()
        }
        canvas.drawPath(fringe, paint)

        // Eyes blink once during each idle animation cycle.
        val blink = if (phase > 5.72f) ((phase - 5.72f) / 0.45f).coerceIn(0f, 1f) else 0f
        val eyeHeight = 8f * (1f - blink * 0.94f)
        drawEye(canvas, 40f, 48f, eyeHeight)
        drawEye(canvas, 60f, 48f, eyeHeight)

        // Blush and a mouth that moves while Text-to-Speech is speaking.
        paint.style = Paint.Style.FILL
        paint.color = Color.argb(75, 226, 93, 119)
        canvas.drawOval(RectF(30f, 55f, 41f, 60f), paint)
        canvas.drawOval(RectF(59f, 55f, 70f, 60f), paint)

        if (speaking) {
            val syllablePulse = (sin(phase * 10f) * 0.5f + 0.5f)
            val mouthHeight = 2.2f + syllablePulse * (2.5f + voiceLevel * 7f)
            paint.color = Color.rgb(72, 20, 43)
            canvas.drawOval(RectF(46.5f, 60f, 53.5f, 60f + mouthHeight), paint)
            paint.color = Color.rgb(230, 116, 142)
            canvas.drawOval(RectF(48.5f, 61f, 51.5f, 61f + mouthHeight * 0.38f), paint)
        } else {
            paint.color = Color.rgb(145, 58, 77)
            paint.style = Paint.Style.STROKE
            paint.strokeWidth = 1.5f
            val smile = Path().apply {
                moveTo(46f, 62f); quadTo(50f, 66f, 54f, 62f)
            }
            canvas.drawPath(smile, paint)
            paint.style = Paint.Style.FILL
        }

        // State jewel: cyan while listening, rose while speaking.
        if (listening || speaking) {
            paint.color = if (speaking) Color.rgb(255, 105, 145) else Color.rgb(117, 224, 245)
            canvas.drawCircle(50f, 9f, 3.2f + sin(phase * 2f) * 0.7f, paint)
        }
        canvas.restoreToCount(save)
    }

    private fun drawEye(canvas: Canvas, x: Float, y: Float, eyeHeight: Float) {
        paint.style = Paint.Style.FILL
        paint.color = Color.WHITE
        canvas.drawOval(RectF(x - 5.2f, y - eyeHeight / 2f, x + 5.2f, y + eyeHeight / 2f), paint)
        if (eyeHeight > 2f) {
            paint.color = Color.rgb(157, 26, 58)
            canvas.drawOval(RectF(x - 3.2f, y - eyeHeight / 2f, x + 3.2f, y + eyeHeight / 2f), paint)
            paint.color = Color.rgb(43, 20, 36)
            canvas.drawCircle(x, y, 2.1f, paint)
            paint.color = Color.WHITE
            canvas.drawCircle(x - 1.2f, y - 2f, 1.2f, paint)
        } else {
            paint.color = Color.rgb(55, 35, 48)
            paint.strokeWidth = 1.8f
            paint.style = Paint.Style.STROKE
            canvas.drawLine(x - 5f, y, x + 5f, y, paint)
            paint.style = Paint.Style.FILL
        }
    }
}
