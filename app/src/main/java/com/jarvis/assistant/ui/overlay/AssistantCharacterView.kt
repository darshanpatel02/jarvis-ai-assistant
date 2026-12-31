package com.jarvis.assistant.ui.overlay

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.*
import android.net.Uri
import android.util.AttributeSet
import android.view.View
import android.view.animation.LinearInterpolator
import com.jarvis.assistant.R
import com.jarvis.assistant.data.CharacterStyle
import com.jarvis.assistant.data.HudTheme
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin

class AssistantCharacterView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : View(context, attrs) {

    enum class State { IDLE, LISTENING, THINKING, SPEAKING, CONFIRMING }
    enum class ActionProp { NONE, HEADPHONES, LAPTOP, CAMERA, CLOCK, WHATSAPP, DONE }

    var style: CharacterStyle = CharacterStyle.CHIBI_BUDDY
        set(value) {
            if (field != value) {
                field = value
                cachedBitmap = null
                invalidate()
            }
        }

    var hudTheme: HudTheme = HudTheme.RAINBOW_EDGE
        set(value) {
            field = value
            invalidate()
        }

    var customAvatarUri: String = ""
        set(value) {
            if (field != value) {
                field = value
                cachedBitmap = null
                invalidate()
            }
        }

    var bubbleMode: Boolean = false
        set(value) {
            field = value
            invalidate()
        }

    var state: State = State.IDLE
        set(value) {
            field = value
            invalidate()
        }

    var actionProp: ActionProp = ActionProp.NONE
        set(value) {
            field = value
            invalidate()
        }

    private var phase = 0f
    private var audioLevel = 0.35f
    private var cachedBitmap: Bitmap? = null

    private val animator = ValueAnimator.ofFloat(0f, 360f).apply {
        duration = 2800L
        repeatCount = ValueAnimator.INFINITE
        interpolator = LinearInterpolator()
        addUpdateListener {
            phase = it.animatedValue as Float
            invalidate()
        }
    }

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val bitmapPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        this.style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }
    private val clipPath = Path()

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        if (!animator.isRunning) animator.start()
    }

    override fun onDetachedFromWindow() {
        animator.cancel()
        super.onDetachedFromWindow()
    }

    fun setAudioLevel(level: Float) {
        audioLevel = level.coerceIn(0.15f, 1.0f)
    }

    private fun ensureBitmap(): Bitmap? {
        cachedBitmap?.let { return it }
        val bmp = if (style == CharacterStyle.CUSTOM && customAvatarUri.isNotBlank()) {
            runCatching {
                context.contentResolver.openInputStream(Uri.parse(customAvatarUri))?.use { stream ->
                    BitmapFactory.decodeStream(stream)
                }
            }.getOrNull()
        } else {
            val resId = when (style) {
                CharacterStyle.CHIBI_BUDDY -> R.drawable.char_chibi_buddy
                CharacterStyle.ANIME_GIRL -> R.drawable.char_anime_girl
                CharacterStyle.ANIME_BOY -> R.drawable.char_anime_boy
                CharacterStyle.CYBER_PET -> R.drawable.char_cyber_pet
                CharacterStyle.JARVIS -> R.drawable.char_jarvis_core
                CharacterStyle.ULTRON -> R.drawable.char_ultron_core
                CharacterStyle.CUSTOM -> R.drawable.char_chibi_buddy
            }
            BitmapFactory.decodeResource(resources, resId)
        }
        cachedBitmap = bmp
        return bmp
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val cx = width / 2f
        val cy = height / 2f
        val r = minOf(width, height) * 0.40f

        val primaryColor = Color.parseColor(hudTheme.primaryHex)
        val secondaryColor = Color.parseColor(hudTheme.secondaryHex)
        val activeScale = when (state) {
            State.SPEAKING -> 1f + 0.05f * sin(Math.toRadians((phase * 6).toDouble())).toFloat() * audioLevel
            State.LISTENING -> 1f + 0.04f * sin(Math.toRadians((phase * 4).toDouble())).toFloat() * audioLevel
            else -> 1f + 0.02f * sin(Math.toRadians((phase * 2).toDouble())).toFloat()
        }
        val hoverY = sin(Math.toRadians((phase * 2).toDouble())).toFloat() * (r * 0.055f)

        // Subtle aura glow
        paint.style = Paint.Style.FILL
        paint.shader = RadialGradient(
            cx, cy, r * 1.18f * activeScale,
            intArrayOf(
                Color.argb(120, Color.red(primaryColor), Color.green(primaryColor), Color.blue(primaryColor)),
                Color.TRANSPARENT
            ),
            null,
            Shader.TileMode.CLAMP
        )
        canvas.drawCircle(cx, cy, r * 1.18f * activeScale, paint)
        paint.shader = null

        // Rotating cyber ring when active (or Jarvis/Ultron)
        if (state != State.IDLE || style == CharacterStyle.JARVIS) {
            strokePaint.shader = SweepGradient(cx, cy, intArrayOf(primaryColor, secondaryColor, primaryColor), null)
            strokePaint.strokeWidth = r * 0.055f
            val ringRect = RectF(cx - r * 0.94f, cy - r * 0.94f, cx + r * 0.94f, cy + r * 0.94f)
            canvas.drawArc(ringRect, phase, 135f, false, strokePaint)
            canvas.drawArc(ringRect, phase + 180f, 135f, false, strokePaint)
            strokePaint.shader = null
        }

        // Character Sprite
        val bmp = ensureBitmap()
        if (bmp != null) {
            canvas.save()
            val drawRadius = r * 0.88f * activeScale
            val tilt = if (state == State.SPEAKING || state == State.THINKING) {
                sin(Math.toRadians((phase * 3).toDouble())).toFloat() * 3.0f
            } else 0f
            canvas.translate(cx, cy + hoverY)
            canvas.rotate(tilt)
            if (style == CharacterStyle.CUSTOM) {
                clipPath.reset()
                clipPath.addCircle(0f, 0f, drawRadius * 0.92f, Path.Direction.CW)
                canvas.clipPath(clipPath)
            }
            val dst = RectF(-drawRadius, -drawRadius, drawRadius, drawRadius)
            canvas.drawBitmap(bmp, null, dst, bitmapPaint)
            canvas.restore()
        }

        // Contextual Video-Style Action Props
        val propToDraw = when {
            actionProp != ActionProp.NONE -> actionProp
            state == State.LISTENING -> ActionProp.HEADPHONES
            state == State.THINKING -> ActionProp.LAPTOP
            else -> ActionProp.NONE
        }
        drawPropOverlay(canvas, cx, cy + hoverY, r, propToDraw)
    }

    private fun drawPropOverlay(canvas: Canvas, cx: Float, cy: Float, r: Float, prop: ActionProp) {
        when (prop) {
            ActionProp.HEADPHONES -> {
                // Red headphones around ears & top headband (just like reference video!)
                strokePaint.shader = null
                strokePaint.color = Color.parseColor("#EF4444")
                strokePaint.strokeWidth = r * 0.10f
                val band = RectF(cx - r * 0.72f, cy - r * 0.72f, cx + r * 0.72f, cy + r * 0.45f)
                canvas.drawArc(band, 195f, 150f, false, strokePaint)

                paint.style = Paint.Style.FILL
                paint.color = Color.parseColor("#EF4444")
                canvas.drawRoundRect(cx - r * 0.84f, cy - r * 0.18f, cx - r * 0.62f, cy + r * 0.24f, 10f, 10f, paint)
                canvas.drawRoundRect(cx + r * 0.62f, cy - r * 0.18f, cx + r * 0.84f, cy + r * 0.24f, 10f, 10f, paint)
                paint.color = Color.parseColor("#FCA5A5")
                canvas.drawCircle(cx - r * 0.73f, cy + r * 0.03f, r * 0.06f, paint)
                canvas.drawCircle(cx + r * 0.73f, cy + r * 0.03f, r * 0.06f, paint)
            }

            ActionProp.LAPTOP -> {
                // Cute glowing blue laptop in front of character while browsing/typing
                val ly = cy + r * 0.48f
                paint.style = Paint.Style.FILL
                paint.color = Color.parseColor("#38BDF8")
                canvas.drawRoundRect(cx - r * 0.42f, ly - r * 0.30f, cx + r * 0.42f, ly + r * 0.16f, 10f, 10f, paint)
                paint.color = Color.parseColor("#0EA5E9")
                canvas.drawRoundRect(cx - r * 0.50f, ly + r * 0.14f, cx + r * 0.50f, ly + r * 0.25f, 6f, 6f, paint)
                // Glowing screen symbol
                paint.color = Color.WHITE
                val glow = 0.7f + 0.3f * abs(sin(Math.toRadians((phase * 4).toDouble()))).toFloat()
                paint.alpha = (glow * 255).toInt()
                canvas.drawCircle(cx, ly - r * 0.07f, r * 0.09f, paint)
                paint.alpha = 255
            }

            ActionProp.CAMERA -> {
                // Cute camera badge when reading screen / capturing
                val bx = cx + r * 0.38f
                val by = cy + r * 0.42f
                paint.style = Paint.Style.FILL
                paint.color = Color.parseColor("#1E293B")
                canvas.drawRoundRect(bx - r * 0.28f, by - r * 0.20f, bx + r * 0.28f, by + r * 0.20f, 10f, 10f, paint)
                paint.color = Color.parseColor("#00E5FF")
                canvas.drawCircle(bx, by, r * 0.11f, paint)
                paint.color = Color.WHITE
                canvas.drawCircle(bx - r * 0.03f, by - r * 0.03f, r * 0.04f, paint)
            }

            ActionProp.CLOCK -> {
                // Loading / waiting clock badge
                val bx = cx + r * 0.42f
                val by = cy + r * 0.42f
                paint.style = Paint.Style.FILL
                paint.color = Color.parseColor("#F59E0B")
                canvas.drawCircle(bx, by, r * 0.23f, paint)
                paint.color = Color.WHITE
                canvas.drawCircle(bx, by, r * 0.17f, paint)
                strokePaint.color = Color.parseColor("#1E293B")
                strokePaint.strokeWidth = 4f
                val a = Math.toRadians((phase * 4).toDouble())
                canvas.drawLine(bx, by, bx + cos(a).toFloat() * r * 0.12f, by + sin(a).toFloat() * r * 0.12f, strokePaint)
            }

            ActionProp.WHATSAPP -> {
                // Green chat bubble prop for WhatsApp sending
                val bx = cx
                val by = cy + r * 0.46f
                paint.style = Paint.Style.FILL
                paint.color = Color.parseColor("#22C55E")
                canvas.drawRoundRect(bx - r * 0.34f, by - r * 0.22f, bx + r * 0.34f, by + r * 0.20f, 14f, 14f, paint)
                paint.color = Color.WHITE
                for (i in -1..1) {
                    canvas.drawCircle(bx + i * r * 0.13f, by - r * 0.01f, r * 0.045f, paint)
                }
            }

            ActionProp.DONE -> {
                // Bright green checkmark badge
                val bx = cx + r * 0.45f
                val by = cy - r * 0.45f
                paint.style = Paint.Style.FILL
                paint.color = Color.parseColor("#22C55E")
                canvas.drawCircle(bx, by, r * 0.20f, paint)
                strokePaint.color = Color.WHITE
                strokePaint.strokeWidth = 5f
                canvas.drawLine(bx - r * 0.09f, by, bx - r * 0.02f, by + r * 0.08f, strokePaint)
                canvas.drawLine(bx - r * 0.02f, by + r * 0.08f, bx + r * 0.10f, by - r * 0.07f, strokePaint)
            }

            ActionProp.NONE -> {}
        }
    }
}
