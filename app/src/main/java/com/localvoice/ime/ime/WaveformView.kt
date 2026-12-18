package com.localvoice.ime.ime

import android.content.Context
import android.content.res.Configuration
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Shader
import android.util.AttributeSet
import android.view.View
import kotlin.math.sin

class WaveformView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    private val barCount = 28
    private val barHeights = FloatArray(barCount) { 0.14f }
    private var targetLevel = 0f
    private var active = false
    private var phase = 0f

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }
    private val rect = RectF()
    private var activeGradient: LinearGradient? = null
    private var idleGradient: LinearGradient? = null
    private var lightTheme: Boolean =
        (context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) !=
            Configuration.UI_MODE_NIGHT_YES

    fun setLightTheme(light: Boolean) {
        if (lightTheme != light) {
            lightTheme = light
            rebuildShaders(width)
            invalidate()
        }
    }

    fun setRecordingActive(isActive: Boolean) {
        active = isActive
        if (!isActive) {
            targetLevel = 0f
            for (i in 0 until barCount) {
                barHeights[i] = 0.14f
            }
        }
        invalidate()
    }

    fun updateLevel(level: Float) {
        targetLevel = level.coerceIn(0f, 1f)
        phase += 0.55f
        val mid = (barCount - 1) / 2f
        for (i in 0 until barCount) {
            val distNorm = kotlin.math.abs(i - mid) / mid
            val envelope = 1f - distNorm * 0.42f
            val wave = 0.45f + 0.55f * sin(phase + i * 0.42f)
            val desired = (0.14f + targetLevel * envelope * (0.35f + 0.65f * wave)).coerceIn(0.14f, 1.0f)
            barHeights[i] = barHeights[i] * 0.42f + desired * 0.58f
        }
        invalidate()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        rebuildShaders(w)
    }

    private fun rebuildShaders(w: Int) {
        if (w <= 0) return
        val activeColors = if (lightTheme) {
            intArrayOf(0xFF0284C7.toInt(), 0xFF4F46E5.toInt(), 0xFFA855F7.toInt())
        } else {
            intArrayOf(0xFF22D3EE.toInt(), 0xFF818CF8.toInt(), 0xFFE879F9.toInt())
        }
        val idleColors = if (lightTheme) {
            intArrayOf(0x550284C7, 0x664F46E5, 0x55A855F7)
        } else {
            intArrayOf(0x5522D3EE, 0x776366F1, 0x55E879F9)
        }
        activeGradient = LinearGradient(
            0f,
            0f,
            w.toFloat(),
            0f,
            activeColors,
            null,
            Shader.TileMode.CLAMP
        )
        idleGradient = LinearGradient(
            0f,
            0f,
            w.toFloat(),
            0f,
            idleColors,
            null,
            Shader.TileMode.CLAMP
        )
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return

        paint.shader = if (active) activeGradient else idleGradient

        val slotW = w / barCount
        val barW = (slotW * 0.44f).coerceAtLeast(3.5f)
        val radius = barW / 2f
        val centerY = h / 2f

        for (i in 0 until barCount) {
            val norm = if (active) barHeights[i] else 0.14f
            val barH = (h * norm).coerceAtLeast(barW)
            val left = i * slotW + (slotW - barW) / 2f
            val top = centerY - barH / 2f
            rect.set(left, top, left + barW, top + barH)
            canvas.drawRoundRect(rect, radius, radius, paint)
        }
    }
}
