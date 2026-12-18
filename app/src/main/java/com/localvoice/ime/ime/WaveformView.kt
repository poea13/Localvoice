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
import kotlin.math.abs
import kotlin.math.sin

class WaveformView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    private val barCount = 28
    private val barHeights = FloatArray(barCount) { 0.14f }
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
            for (i in 0 until barCount) {
                barHeights[i] = 0.14f
            }
        }
        invalidate()
    }

    fun updateLevel(level: Float) {
        val clamped = level.coerceIn(0f, 1f)
        updateSpectrum(clamped * 0.9f, clamped, clamped * 0.85f, clamped)
    }

    fun updateSpectrum(low: Float, mid: Float, high: Float, level: Float) {
        val cLow = low.coerceIn(0f, 1f)
        val cMid = mid.coerceIn(0f, 1f)
        val cHigh = high.coerceIn(0f, 1f)
        val cLevel = level.coerceIn(0f, 1f)

        phase += 0.48f + cLevel * 0.35f
        val midIdx = (barCount - 1) / 2f
        for (i in 0 until barCount) {
            val distNorm = abs(i - midIdx) / midIdx // 0 at center, 1 at edge
            val bandEnergy = when {
                distNorm < 0.35f -> cLow * 0.55f + cMid * 0.45f
                distNorm < 0.72f -> cMid * 0.6f + cHigh * 0.25f + cLevel * 0.15f
                else -> cHigh * 0.7f + cMid * 0.3f
            }
            val envelope = 1f - distNorm * 0.36f
            val symWave = 0.5f + 0.5f * sin(phase + abs(i - midIdx) * 0.52f)
            val desired = (0.14f + (bandEnergy * 0.82f + cLevel * 0.18f) * envelope * (0.45f + 0.55f * symWave))
                .coerceIn(0.14f, 1.0f)
            val alpha = if (desired > barHeights[i]) 0.55f else 0.22f
            barHeights[i] = barHeights[i] + (desired - barHeights[i]) * alpha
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
            intArrayOf(
                0xFF2563EB.toInt(),
                0xFF0284C7.toInt(),
                0xFF7C3AED.toInt(),
                0xFFA855F7.toInt()
            )
        } else {
            intArrayOf(
                0xFF4285F4.toInt(),
                0xFF22D3EE.toInt(),
                0xFF8B5CF6.toInt(),
                0xFFE879F9.toInt()
            )
        }
        val idleColors = if (lightTheme) {
            intArrayOf(0x552563EB, 0x660284C7, 0x557C3AED)
        } else {
            intArrayOf(0x554285F4, 0x7722D3EE, 0x558B5CF6)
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
