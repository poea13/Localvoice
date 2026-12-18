package com.localvoice.ime.ime

import android.animation.ValueAnimator
import android.content.Context
import android.content.res.Configuration
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.SweepGradient
import android.graphics.Typeface
import android.util.AttributeSet
import android.util.TypedValue
import android.view.View
import android.view.animation.LinearInterpolator
import com.localvoice.ime.ui.MotionFeedback
import kotlin.math.min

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
    private var smoothedLevel = 0f
    private var phaseDeg = 0f
    private var labelText = "按住说话"
    private var lightTheme: Boolean =
        (context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) !=
            Configuration.UI_MODE_NIGHT_YES

    private val matrix = Matrix()
    private val arcRect = RectF()
    private val highlightRect = RectF()

    private val glowPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val ripplePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 2.2f * resources.displayMetrics.density
    }
    private val sphereBasePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }
    private val auroraPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }
    private val rimPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1.4f * resources.displayMetrics.density
    }
    private val highlightPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }
    private val spinnerPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeWidth = 3.0f * resources.displayMetrics.density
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
        setShadowLayer(6f, 0f, 2f, 0xAA000000.toInt())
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
                smoothedLevel = 0f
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
        targetLevel = level.coerceIn(0f, 1f)
        smoothedLevel = smoothedLevel * 0.45f + targetLevel * 0.55f
        invalidate()
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        startAnimator()
    }

    override fun onDetachedFromWindow() {
        animator?.cancel()
        animator = null
        super.onDetachedFromWindow()
    }

    private fun startAnimator() {
        if (animator != null || MotionFeedback.isReducedMotion(context)) return
        animator = ValueAnimator.ofFloat(0f, 360f).apply {
            duration = 5600L
            repeatCount = ValueAnimator.INFINITE
            interpolator = LinearInterpolator()
            addUpdateListener { anim ->
                val raw = anim.animatedValue as Float
                val speedMul = when (orbState) {
                    OrbState.IDLE -> 1f
                    OrbState.LISTENING -> 2.1f
                    OrbState.CANCELING -> 1.5f
                    OrbState.PROCESSING -> 3.4f
                }
                phaseDeg = (raw * speedMul) % 360f
                if (orbState == OrbState.LISTENING) {
                    smoothedLevel = smoothedLevel * 0.85f + targetLevel * 0.15f
                }
                invalidate()
            }
            start()
        }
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
                0xCC22D3EE.toInt(),
                0xCC6366F1.toInt(),
                0xCCE879F9.toInt(),
                0xCC38BDF8.toInt(),
                0xCC22D3EE.toInt()
            ),
            null
        )
        listeningSweep = SweepGradient(
            cx,
            cy,
            intArrayOf(
                0xEE22D3EE.toInt(),
                0xEE34D399.toInt(),
                0xEEE879F9.toInt(),
                0xEE6366F1.toInt(),
                0xEE22D3EE.toInt()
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
        val baseRadius = minDim * 0.34f
        val pulse = when (orbState) {
            OrbState.IDLE -> 1f + 0.025f * kotlin.math.sin(Math.toRadians(phaseDeg.toDouble())).toFloat()
            OrbState.LISTENING -> 1.03f + smoothedLevel * 0.14f
            OrbState.CANCELING -> 0.98f
            OrbState.PROCESSING -> 1.02f
        }
        val r = baseRadius * pulse

        // 1. Ambient outer glow
        val glowColor = when (orbState) {
            OrbState.IDLE -> if (lightTheme) 0x350284C7 else 0x456366F1
            OrbState.LISTENING -> if (lightTheme) 0x4D0284C7 else 0x6622D3EE
            OrbState.CANCELING -> 0x66FB7185
            OrbState.PROCESSING -> if (lightTheme) 0x48A855F7 else 0x55E879F9
        }
        val glowR = r * 1.55f
        glowPaint.shader = RadialGradient(
            cx,
            cy,
            glowR,
            intArrayOf(glowColor, if (lightTheme) 0x104F46E5 else 0x1822D3EE, Color.TRANSPARENT),
            floatArrayOf(0.25f, 0.65f, 1f),
            Shader.TileMode.CLAMP
        )
        canvas.drawCircle(cx, cy, glowR, glowPaint)

        // 2. Concentric ripples when listening
        if (orbState == OrbState.LISTENING) {
            val baseProgress = (phaseDeg % 120f) / 120f
            for (i in 0 until 3) {
                val p = (baseProgress + i * 0.33f) % 1f
                val rippleR = r + p * (minDim * 0.17f + smoothedLevel * minDim * 0.06f)
                val alpha = ((1f - p) * (0.45f + smoothedLevel * 0.35f) * 255).toInt().coerceIn(0, 220)
                ripplePaint.color = if (i % 2 == 0) {
                    if (lightTheme) Color.argb(alpha, 2, 132, 199) else Color.argb(alpha, 34, 211, 238)
                } else {
                    if (lightTheme) Color.argb(alpha, 168, 85, 247) else Color.argb(alpha, 232, 121, 249)
                }
                canvas.drawCircle(cx, cy, rippleR, ripplePaint)
            }
        }

        // 3. Obsidian or sapphire core + rotating aurora gradient
        val coreColors = if (lightTheme) {
            intArrayOf(0xFF38BDF8.toInt(), 0xFF2563EB.toInt(), 0xFF3730A3.toInt())
        } else {
            intArrayOf(0xFF1E2949.toInt(), 0xFF0A1022.toInt(), 0xFF050811.toInt())
        }
        sphereBasePaint.shader = RadialGradient(
            cx - r * 0.2f,
            cy - r * 0.2f,
            r * 1.15f,
            coreColors,
            floatArrayOf(0f, 0.65f, 1f),
            Shader.TileMode.CLAMP
        )
        canvas.drawCircle(cx, cy, r, sphereBasePaint)

        val sweep = when (orbState) {
            OrbState.CANCELING -> cancelSweep
            OrbState.LISTENING -> listeningSweep
            else -> idleSweep
        }
        if (sweep != null) {
            matrix.setRotate(phaseDeg, cx, cy)
            sweep.setLocalMatrix(matrix)
            auroraPaint.shader = sweep
            auroraPaint.alpha = when (orbState) {
                OrbState.IDLE -> if (lightTheme) 150 else 190
                OrbState.LISTENING -> 235
                OrbState.CANCELING -> 230
                OrbState.PROCESSING -> 215
            }
            canvas.drawCircle(cx, cy, r * 0.96f, auroraPaint)
        }

        // Inner veil so center text stays crisp
        val veilColors = if (lightTheme) {
            intArrayOf(0x661E3A8A, 0x331E1B4B, Color.TRANSPARENT)
        } else {
            intArrayOf(0x99070B16.toInt(), 0x550B1124.toInt(), Color.TRANSPARENT)
        }
        sphereBasePaint.shader = RadialGradient(
            cx,
            cy,
            r * 0.92f,
            veilColors,
            floatArrayOf(0f, 0.58f, 1f),
            Shader.TileMode.CLAMP
        )
        canvas.drawCircle(cx, cy, r * 0.92f, sphereBasePaint)

        // 4. Pearlescent glass specular highlight
        highlightRect.set(cx - r * 0.56f, cy - r * 0.84f, cx + r * 0.56f, cy - r * 0.12f)
        highlightPaint.shader = RadialGradient(
            cx,
            cy - r * 0.65f,
            r * 0.68f,
            intArrayOf(0x70FFFFFF, 0x18FFFFFF, Color.TRANSPARENT),
            floatArrayOf(0f, 0.55f, 1f),
            Shader.TileMode.CLAMP
        )
        canvas.drawOval(highlightRect, highlightPaint)

        // Specular rim border
        rimPaint.shader = sweep
        rimPaint.alpha = 210
        canvas.drawCircle(cx, cy, r, rimPaint)

        // 5. Processing orbit arc
        if (orbState == OrbState.PROCESSING) {
            val spinR = r * 1.15f
            arcRect.set(cx - spinR, cy - spinR, cx + spinR, cy + spinR)
            spinnerPaint.color = 0xFF22D3EE.toInt()
            canvas.drawArc(arcRect, phaseDeg * 2f, 110f, false, spinnerPaint)
            spinnerPaint.color = 0xFFE879F9.toInt()
            canvas.drawArc(arcRect, phaseDeg * 2f + 180f, 70f, false, spinnerPaint)
        }

        // 6. Center text
        val fm = textPaint.fontMetrics
        val textY = cy - (fm.ascent + fm.descent) / 2f
        canvas.drawText(labelText, cx, textY, textPaint)
    }
}
