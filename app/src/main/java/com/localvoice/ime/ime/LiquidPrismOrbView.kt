package com.localvoice.ime.ime

import android.animation.ValueAnimator
import android.content.Context
import android.content.res.Configuration
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.SweepGradient
import android.graphics.Typeface
import android.os.SystemClock
import android.util.AttributeSet
import android.util.TypedValue
import android.view.View
import android.view.animation.LinearInterpolator
import com.localvoice.ime.ui.MotionFeedback
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin

class LiquidPrismOrbView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    enum class OrbState {
        IDLE,
        LISTENING,
        CANCELING,
        PROCESSING
    }

    private var orbState = OrbState.IDLE
    private var targetLevel = 0f
    private var targetLow = 0f
    private var targetMid = 0f
    private var targetHigh = 0f

    private var smoothLevel = 0f
    private var smoothLow = 0f
    private var smoothMid = 0f
    private var smoothHigh = 0f
    private var listeningBlend = 0f

    private var phaseRad = 0f
    private var glowDeg = 0f
    private var lastTickMs = 0L

    private var labelText = "按住说话"
    private var lightTheme: Boolean =
        (context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) !=
            Configuration.UI_MODE_NIGHT_YES

    private val matrix = Matrix()
    private val arcRect = RectF()
    private val barRect = RectF()
    private val highlightRect = RectF()
    private val blobPath = Path()
    private val sparklePath = Path()
    private val blobPointsX = FloatArray(BLOB_SEGMENTS)
    private val blobPointsY = FloatArray(BLOB_SEGMENTS)

    private val glowPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val ripplePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 2.0f * resources.displayMetrics.density
    }
    private val sphereBasePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }
    private val cloudPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }
    private val auroraPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }
    private val rimPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1.6f * resources.displayMetrics.density
    }
    private val highlightPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }
    private val spinnerPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeWidth = 3.0f * resources.displayMetrics.density
    }
    private val barPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        setShadowLayer(8f, 0f, 0f, 0x8022D3EE.toInt())
    }
    private val sparklePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = 0xE6FFFFFF.toInt()
    }
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        textAlign = Paint.Align.CENTER
        typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        textSize = TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_SP,
            13f,
            resources.displayMetrics
        )
        setShadowLayer(6f, 0f, 2f, 0xB3000000.toInt())
    }
    private val compactTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xF2FFFFFF.toInt()
        textAlign = Paint.Align.CENTER
        typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        textSize = TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_SP,
            11.5f,
            resources.displayMetrics
        )
        setShadowLayer(5f, 0f, 1.5f, 0xB3000000.toInt())
    }

    private var idleSweep: SweepGradient? = null
    private var listeningSweep: SweepGradient? = null
    private var cancelSweep: SweepGradient? = null
    private var lastSize = 0
    private var animator: ValueAnimator? = null

    fun setState(state: OrbState) {
        if (orbState != state) {
            orbState = state
            if (state != OrbState.LISTENING) {
                targetLevel = 0f
                targetLow = 0f
                targetMid = 0f
                targetHigh = 0f
            }
            invalidate()
        }
    }

    fun setLightTheme(light: Boolean) {
        if (lightTheme != light) {
            lightTheme = light
            invalidate()
        }
    }

    fun setLabel(text: String) {
        if (labelText != text) {
            labelText = text
            invalidate()
        }
    }

    fun updateLevel(level: Float) {
        val clamped = level.coerceIn(0f, 1f)
        updateSpectrum(clamped * 0.9f, clamped, clamped * 0.85f, clamped)
    }

    fun updateSpectrum(low: Float, mid: Float, high: Float, level: Float) {
        targetLow = low.coerceIn(0f, 1f)
        targetMid = mid.coerceIn(0f, 1f)
        targetHigh = high.coerceIn(0f, 1f)
        targetLevel = level.coerceIn(0f, 1f)
        if (MotionFeedback.isReducedMotion(context)) {
            smoothLevel = smoothEnvelope(smoothLevel, targetLevel)
            smoothLow = smoothEnvelope(smoothLow, targetLow)
            smoothMid = smoothEnvelope(smoothMid, targetMid)
            smoothHigh = smoothEnvelope(smoothHigh, targetHigh)
            listeningBlend = if (orbState == OrbState.LISTENING) 1f else 0f
        }
        invalidate()
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        startAnimator()
    }

    override fun onDetachedFromWindow() {
        animator?.cancel()
        animator = null
        lastTickMs = 0L
        super.onDetachedFromWindow()
    }

    private fun startAnimator() {
        if (animator != null || MotionFeedback.isReducedMotion(context)) return
        lastTickMs = SystemClock.uptimeMillis()
        animator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 1000L
            repeatCount = ValueAnimator.INFINITE
            interpolator = LinearInterpolator()
            addUpdateListener {
                val now = SystemClock.uptimeMillis()
                val dt = if (lastTickMs == 0L) 0.016f else ((now - lastTickMs).coerceIn(1L, 64L)) / 1000f
                lastTickMs = now

                val radSpeed = when (orbState) {
                    OrbState.IDLE -> 1.15f
                    OrbState.LISTENING -> 2.15f + smoothLevel * 2.4f
                    OrbState.CANCELING -> 1.6f
                    OrbState.PROCESSING -> 3.6f
                }
                phaseRad += radSpeed * dt
                if (phaseRad > TWO_PI * 100f) {
                    phaseRad -= TWO_PI * 100f
                }

                val degSpeed = when (orbState) {
                    OrbState.IDLE -> 42f
                    OrbState.LISTENING -> 96f + smoothLevel * 120f
                    OrbState.CANCELING -> 68f
                    OrbState.PROCESSING -> 210f
                }
                glowDeg = (glowDeg + degSpeed * dt) % 360f

                smoothLevel = smoothEnvelope(smoothLevel, targetLevel)
                smoothLow = smoothEnvelope(smoothLow, targetLow)
                smoothMid = smoothEnvelope(smoothMid, targetMid)
                smoothHigh = smoothEnvelope(smoothHigh, targetHigh)

                val targetBlend = if (orbState == OrbState.LISTENING) 1f else 0f
                val blendStep = (dt * 6.5f).coerceIn(0f, 1f)
                listeningBlend += (targetBlend - listeningBlend) * blendStep

                invalidate()
            }
            start()
        }
    }

    private fun smoothEnvelope(current: Float, target: Float): Float {
        val alpha = if (target > current) 0.45f else 0.14f
        return current + (target - current) * alpha
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        val cx = w / 2f
        val cy = h / 2f
        lastSize = min(w, h)
        if (lastSize <= 0) return

        idleSweep = SweepGradient(
            cx,
            cy,
            intArrayOf(
                0xCC4285F4.toInt(),
                0xCC22D3EE.toInt(),
                0xCC8B5CF6.toInt(),
                0xCCE879F9.toInt(),
                0xCC4285F4.toInt()
            ),
            null
        )
        listeningSweep = SweepGradient(
            cx,
            cy,
            intArrayOf(
                0xFF22D3EE.toInt(),
                0xFF4285F4.toInt(),
                0xFF8B5CF6.toInt(),
                0xFFE879F9.toInt(),
                0xFF34D399.toInt(),
                0xFF22D3EE.toInt()
            ),
            null
        )
        cancelSweep = SweepGradient(
            cx,
            cy,
            intArrayOf(
                0xEEFBBF24.toInt(),
                0xEEFB7185.toInt(),
                0xEEF97316.toInt(),
                0xEEFBBF24.toInt()
            ),
            null
        )
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        val minDim = min(w, h)
        if (minDim <= 0f) return

        val cx = w / 2f
        val cy = h / 2f
        val baseRadius = minDim * 0.32f
        val idleBreath = 0.022f * sin(phaseRad * 0.9f)
        val voiceExpand = listeningBlend * (0.04f + smoothLevel * 0.11f)
        val stateAdjust = when (orbState) {
            OrbState.CANCELING -> -0.03f
            OrbState.PROCESSING -> 0.02f
            else -> 0f
        }
        val r = baseRadius * (1f + idleBreath + voiceExpand + stateAdjust)

        // 1. Ambient Gemini Live outer aurora glow
        val glowCore = when (orbState) {
            OrbState.IDLE -> if (lightTheme) 0x3D2563EB else 0x524285F4
            OrbState.LISTENING -> if (lightTheme) 0x582563EB else 0x7A22D3EE
            OrbState.CANCELING -> 0x6EFB7185
            OrbState.PROCESSING -> if (lightTheme) 0x558B5CF6 else 0x66A855F7
        }
        val glowMid = when (orbState) {
            OrbState.CANCELING -> 0x26F59E0B
            else -> if (lightTheme) 0x1A7C3AED else 0x288B5CF6
        }
        val glowR = r * (1.52f + listeningBlend * (0.08f + smoothLevel * 0.28f))
        glowPaint.shader = RadialGradient(
            cx,
            cy,
            glowR,
            intArrayOf(glowCore, glowMid, Color.TRANSPARENT),
            floatArrayOf(0.22f, 0.64f, 1f),
            Shader.TileMode.CLAMP
        )
        canvas.drawCircle(cx, cy, glowR, glowPaint)

        // 2. Voice-driven concentric ripple rings while listening
        if (orbState == OrbState.LISTENING || listeningBlend > 0.05f) {
            val rippleBase = (phaseRad / TWO_PI) % 1f
            for (i in 0 until 3) {
                val p = (rippleBase + i * 0.333f) % 1f
                val maxTravel = minDim * (0.14f + smoothLevel * 0.09f)
                val rippleR = r * 1.01f + p * maxTravel
                val rawAlpha = (1f - p) * (0.28f + smoothLevel * 0.52f) * listeningBlend
                val alpha = (rawAlpha * 255f).toInt().coerceIn(0, 220)
                if (alpha > 4) {
                    ripplePaint.color = when (i) {
                        0 -> if (lightTheme) Color.argb(alpha, 37, 99, 235) else Color.argb(alpha, 34, 211, 238)
                        1 -> if (lightTheme) Color.argb(alpha, 124, 58, 237) else Color.argb(alpha, 139, 92, 246)
                        else -> if (lightTheme) Color.argb(alpha, 14, 165, 233) else Color.argb(alpha, 66, 133, 244)
                    }
                    canvas.drawCircle(cx, cy, rippleR, ripplePaint)
                }
            }
        }

        // 3. Build 72-point harmonic fluid contour
        buildFluidBlobPath(cx, cy, r)

        // 4. Interior clipped Gemini Live aurora clouds + glass specular
        canvas.save()
        canvas.clipPath(blobPath)

        val coreColors = when {
            orbState == OrbState.CANCELING -> intArrayOf(0xFF3F1D2B.toInt(), 0xFF230E18.toInt(), 0xFF14070D.toInt())
            lightTheme -> intArrayOf(0xFF3B82F6.toInt(), 0xFF2563EB.toInt(), 0xFF312E81.toInt())
            else -> intArrayOf(0xFF172554.toInt(), 0xFF0A122B.toInt(), 0xFF040814.toInt())
        }
        sphereBasePaint.shader = RadialGradient(
            cx - r * 0.18f,
            cy - r * 0.22f,
            r * 1.25f,
            coreColors,
            floatArrayOf(0f, 0.62f, 1f),
            Shader.TileMode.CLAMP
        )
        canvas.drawPath(blobPath, sphereBasePaint)

        // Orbiting Gemini aurora clouds inside the blob
        val orbitRadius = r * (0.26f + listeningBlend * (0.06f + smoothLevel * 0.14f))
        val cloudSize = r * (0.90f + smoothLevel * 0.18f)
        if (orbState == OrbState.CANCELING) {
            drawAuroraCloud(
                canvas,
                cx + orbitRadius * cos(phaseRad * 1.1f),
                cy + orbitRadius * sin(phaseRad * 1.1f),
                cloudSize,
                0xCCFB7185.toInt()
            )
            drawAuroraCloud(
                canvas,
                cx + orbitRadius * cos(phaseRad * 1.1f + 2.4f),
                cy + orbitRadius * sin(phaseRad * 1.1f + 2.4f),
                cloudSize * 0.92f,
                0xBBF59E0B.toInt()
            )
        } else {
            drawAuroraCloud(
                canvas,
                cx + orbitRadius * cos(phaseRad * 1.0f),
                cy + orbitRadius * sin(phaseRad * 1.0f),
                cloudSize,
                if (lightTheme) 0xCC60A5FA.toInt() else 0xD04285F4.toInt()
            )
            drawAuroraCloud(
                canvas,
                cx + orbitRadius * cos(phaseRad * 1.0f + 2.094f),
                cy + orbitRadius * sin(phaseRad * 1.0f + 2.094f),
                cloudSize * (0.95f + smoothMid * 0.12f),
                if (lightTheme) 0xCC22D3EE.toInt() else 0xD822D3EE.toInt()
            )
            drawAuroraCloud(
                canvas,
                cx + orbitRadius * cos(phaseRad * 1.0f + 4.188f),
                cy + orbitRadius * sin(phaseRad * 1.0f + 4.188f),
                cloudSize * (0.92f + smoothHigh * 0.14f),
                if (lightTheme) 0xBBA855F7.toInt() else 0xCC8B5CF6.toInt()
            )
        }

        // Rotating sweep tint layer
        val sweep = when (orbState) {
            OrbState.CANCELING -> cancelSweep
            OrbState.LISTENING -> listeningSweep
            else -> idleSweep
        }
        if (sweep != null) {
            matrix.setRotate(glowDeg, cx, cy)
            sweep.setLocalMatrix(matrix)
            auroraPaint.shader = sweep
            auroraPaint.alpha = when (orbState) {
                OrbState.IDLE -> if (lightTheme) 95 else 135
                OrbState.LISTENING -> 175
                OrbState.CANCELING -> 165
                OrbState.PROCESSING -> 170
            }
            canvas.drawPath(blobPath, auroraPaint)
        }

        // Subtle center contrast veil so voice bars & labels stay crisp
        val veilColors = if (lightTheme) {
            intArrayOf(0x521E3A8A, 0x261E1B4B, Color.TRANSPARENT)
        } else {
            intArrayOf(0x88050918.toInt(), 0x440B132B, Color.TRANSPARENT)
        }
        sphereBasePaint.shader = RadialGradient(
            cx,
            cy,
            r * 0.96f,
            veilColors,
            floatArrayOf(0f, 0.56f, 1f),
            Shader.TileMode.CLAMP
        )
        canvas.drawPath(blobPath, sphereBasePaint)

        // Top pearlescent specular highlight
        highlightRect.set(cx - r * 0.58f, cy - r * 0.88f, cx + r * 0.58f, cy - r * 0.12f)
        highlightPaint.shader = RadialGradient(
            cx,
            cy - r * 0.68f,
            r * 0.72f,
            intArrayOf(0x66FFFFFF, 0x16FFFFFF, Color.TRANSPARENT),
            floatArrayOf(0f, 0.55f, 1f),
            Shader.TileMode.CLAMP
        )
        canvas.drawOval(highlightRect, highlightPaint)
        canvas.restore()

        // Luminous fluid rim border
        rimPaint.shader = sweep
        rimPaint.alpha = if (orbState == OrbState.LISTENING) 245 else 205
        canvas.drawPath(blobPath, rimPaint)

        // 5. Processing outer comet arcs
        if (orbState == OrbState.PROCESSING) {
            val spinR = r * 1.15f
            arcRect.set(cx - spinR, cy - spinR, cx + spinR, cy + spinR)
            spinnerPaint.color = 0xFF22D3EE.toInt()
            canvas.drawArc(arcRect, glowDeg * 1.8f, 115f, false, spinnerPaint)
            spinnerPaint.color = 0xFFE879F9.toInt()
            canvas.drawArc(arcRect, glowDeg * 1.8f + 180f, 80f, false, spinnerPaint)
        }

        // 6. Core state visual: Gemini Live equalizer bars / sparkle + crisp label
        when (orbState) {
            OrbState.LISTENING -> {
                drawLiveVoiceBars(canvas, cx, cy - r * 0.16f, r)
                drawCenteredText(canvas, labelText, cx, cy + r * 0.36f, compactTextPaint)
            }
            OrbState.PROCESSING -> {
                drawGeminiSparkle(canvas, cx, cy - r * 0.24f, r * 0.16f, glowDeg * 0.8f)
                drawCenteredText(canvas, labelText, cx, cy + r * 0.24f, textPaint)
            }
            OrbState.CANCELING -> {
                drawCenteredText(canvas, labelText, cx, cy, textPaint)
            }
            OrbState.IDLE -> {
                drawGeminiSparkle(
                    canvas,
                    cx,
                    cy - r * 0.26f,
                    r * (0.12f + 0.015f * sin(phaseRad * 1.3f)),
                    0f
                )
                drawCenteredText(canvas, labelText, cx, cy + r * 0.20f, textPaint)
            }
        }
    }

    private fun buildFluidBlobPath(cx: Float, cy: Float, baseRadius: Float) {
        val voiceAmp = listeningBlend * (0.015f + 0.085f * smoothLevel)
        val idleAmp = 0.014f
        for (i in 0 until BLOB_SEGMENTS) {
            val theta = (TWO_PI * i) / BLOB_SEGMENTS
            val h2 = (idleAmp + voiceAmp * (0.42f + 0.58f * smoothLow)) *
                sin(2f * theta + phaseRad * 1.35f)
            val h3 = (0.008f + voiceAmp * (0.35f + 0.65f * smoothMid)) *
                sin(3f * theta - phaseRad * 1.85f)
            val h4 = voiceAmp * (0.28f + 0.72f * smoothHigh) *
                sin(4f * theta + phaseRad * 2.45f)
            val rad = baseRadius * (1f + h2 + h3 + h4)
            blobPointsX[i] = cx + rad * cos(theta)
            blobPointsY[i] = cy + rad * sin(theta)
        }

        blobPath.reset()
        val firstMidX = (blobPointsX[BLOB_SEGMENTS - 1] + blobPointsX[0]) * 0.5f
        val firstMidY = (blobPointsY[BLOB_SEGMENTS - 1] + blobPointsY[0]) * 0.5f
        blobPath.moveTo(firstMidX, firstMidY)
        for (i in 0 until BLOB_SEGMENTS) {
            val next = (i + 1) % BLOB_SEGMENTS
            val midX = (blobPointsX[i] + blobPointsX[next]) * 0.5f
            val midY = (blobPointsY[i] + blobPointsY[next]) * 0.5f
            blobPath.quadTo(blobPointsX[i], blobPointsY[i], midX, midY)
        }
        blobPath.close()
    }

    private fun drawAuroraCloud(
        canvas: Canvas,
        x: Float,
        y: Float,
        radius: Float,
        color: Int
    ) {
        if (radius <= 0f) return
        cloudPaint.shader = RadialGradient(
            x,
            y,
            radius,
            intArrayOf(color, Color.TRANSPARENT),
            floatArrayOf(0f, 1f),
            Shader.TileMode.CLAMP
        )
        canvas.drawCircle(x, y, radius, cloudPaint)
    }

    private fun drawLiveVoiceBars(canvas: Canvas, cx: Float, centerY: Float, r: Float) {
        val bands = floatArrayOf(
            smoothLow,
            (smoothLow + smoothMid) * 0.5f,
            (smoothLevel * 0.6f + smoothMid * 0.4f),
            (smoothMid + smoothHigh) * 0.5f,
            smoothHigh
        )
        val barWidth = (r * 0.115f).coerceAtLeast(4f)
        val gap = r * 0.085f
        val totalW = bands.size * barWidth + (bands.size - 1) * gap
        val startX = cx - totalW * 0.5f
        val maxBarH = r * 0.54f
        val minBarH = barWidth * 1.15f
        val radius = barWidth * 0.5f

        for (i in bands.indices) {
            val envelope = 1f - kotlin.math.abs(i - 2) * 0.14f
            val microShimmer = 0.06f * (0.5f + 0.5f * sin(phaseRad * 3.1f + i * 0.9f))
            val energy = (bands[i] * envelope + microShimmer * (0.4f + smoothLevel * 0.6f)).coerceIn(0f, 1f)
            val barH = minBarH + (maxBarH - minBarH) * energy
            val left = startX + i * (barWidth + gap)
            val top = centerY - barH * 0.5f
            barRect.set(left, top, left + barWidth, top + barH)
            barPaint.color = when (i) {
                0 -> 0xF293C5FD.toInt()
                1 -> 0xFA67E8F9.toInt()
                2 -> 0xFFFFFFFF.toInt()
                3 -> 0xFAD8B4FE.toInt()
                else -> 0xF2C4B5FD.toInt()
            }
            canvas.drawRoundRect(barRect, radius, radius, barPaint)
        }
    }

    private fun drawGeminiSparkle(
        canvas: Canvas,
        cx: Float,
        cy: Float,
        radius: Float,
        rotationDeg: Float
    ) {
        if (radius <= 0f) return
        val inner = radius * 0.26f
        sparklePath.reset()
        sparklePath.moveTo(0f, -radius)
        sparklePath.quadTo(0f, -inner, radius, 0f)
        sparklePath.quadTo(inner, 0f, 0f, radius)
        sparklePath.quadTo(0f, inner, -radius, 0f)
        sparklePath.quadTo(-inner, 0f, 0f, -radius)
        sparklePath.close()

        canvas.save()
        canvas.translate(cx, cy)
        if (rotationDeg != 0f) {
            canvas.rotate(rotationDeg)
        }
        canvas.drawPath(sparklePath, sparklePaint)
        canvas.restore()
    }

    private fun drawCenteredText(
        canvas: Canvas,
        text: String,
        cx: Float,
        centerY: Float,
        paint: Paint
    ) {
        val fm = paint.fontMetrics
        val textY = centerY - (fm.ascent + fm.descent) * 0.5f
        canvas.drawText(text, cx, textY, paint)
    }

    companion object {
        private const val BLOB_SEGMENTS = 72
        private const val TWO_PI = (2.0 * PI).toFloat()
    }
}
