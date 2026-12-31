package com.jarvis.assistant.ui.overlay

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.*
import android.util.AttributeSet
import android.view.View
import android.view.animation.LinearInterpolator
import com.jarvis.assistant.data.HudTheme

/**
 * Full-screen touch-through neon rainbow/aurora edge border around all 4 rounded screen edges,
 * matching the signature glowing screen border from the reference video.
 */
class EdgeGlowView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : View(context, attrs) {

    var theme: HudTheme = HudTheme.RAINBOW_EDGE
        set(value) {
            field = value
            invalidate()
        }

    private var angle = 0f
    private val animator = ValueAnimator.ofFloat(0f, 360f).apply {
        duration = 3200L
        repeatCount = ValueAnimator.INFINITE
        interpolator = LinearInterpolator()
        addUpdateListener {
            angle = it.animatedValue as Float
            invalidate()
        }
    }

    private val outerGlowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        maskFilter = BlurMaskFilter(34f, BlurMaskFilter.Blur.NORMAL)
    }

    private val innerStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
    }

    private val matrix = Matrix()
    private val rect = RectF()

    init {
        setLayerType(LAYER_TYPE_SOFTWARE, null)
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        if (!animator.isRunning) animator.start()
    }

    override fun onDetachedFromWindow() {
        animator.cancel()
        super.onDetachedFromWindow()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return

        val colors = if (theme == HudTheme.RAINBOW_EDGE) {
            intArrayOf(
                Color.parseColor("#FF2E93"), // Neon pink-red
                Color.parseColor("#FF8A00"), // Warm orange
                Color.parseColor("#00E5FF"), // Cyan
                Color.parseColor("#6366F1"), // Indigo
                Color.parseColor("#A855F7"), // Violet
                Color.parseColor("#FF2E93")
            )
        } else {
            val c1 = Color.parseColor(theme.primaryHex)
            val c2 = Color.parseColor(theme.secondaryHex)
            intArrayOf(c1, c2, c1, c2, c1)
        }

        val sweep = SweepGradient(w / 2f, h / 2f, colors, null)
        matrix.setRotate(angle, w / 2f, h / 2f)
        sweep.setLocalMatrix(matrix)

        val density = resources.displayMetrics.density
        val cornerRadius = 32f * density

        outerGlowPaint.shader = sweep
        outerGlowPaint.strokeWidth = 18f * density
        rect.set(2f * density, 2f * density, w - 2f * density, h - 2f * density)
        canvas.drawRoundRect(rect, cornerRadius, cornerRadius, outerGlowPaint)

        innerStrokePaint.shader = sweep
        innerStrokePaint.strokeWidth = 4.5f * density
        rect.set(1.5f * density, 1.5f * density, w - 1.5f * density, h - 1.5f * density)
        canvas.drawRoundRect(rect, cornerRadius, cornerRadius, innerStrokePaint)
    }
}
