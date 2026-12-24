package com.omalexy.companion

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.Shader
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.View
import androidx.core.graphics.ColorUtils
import kotlin.math.abs

class TouchpadView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : View(context, attrs) {

    var onMove: ((Float, Float) -> Unit)? = null
    var onScroll: ((Float, Float) -> Unit)? = null
    var onClick: ((String) -> Unit)? = null
    var sensitivity: Float = 1.4f

    private var accentColor: Int = Color.parseColor("#FFD60A")
    private var surfaceTop: Int = Color.parseColor("#24FFFFFF")
    private var surfaceBottom: Int = Color.parseColor("#0CFFFFFF")

    private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#38FFFFFF")
        style = Paint.Style.STROKE
        strokeWidth = 2.5f
    }
    private val hintPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#99A1A1AA")
        textSize = 34f
        textAlign = Paint.Align.CENTER
    }
    private val glowPaint = Paint(Paint.ANTI_ALIAS_FLAG)

    private var lastX = 0f
    private var lastY = 0f
    private var touchX = -1f
    private var touchY = -1f
    private var touching = false
    private var downTimeMs = 0L
    private var totalMove = 0f
    private var maxPointers = 0

    private var glowShaderAccent = 0
    private var glowShaderDirty = true
    private val glowMatrix = Matrix()

    fun applyPalette(p: ResolvedPalette) {
        if (accentColor == p.accent
            && surfaceTop == p.surfaceHigh
            && surfaceBottom == p.surface
            && borderPaint.color == p.outline
            && hintPaint.color == p.textSecondary
        ) {
            return
        }
        accentColor = p.accent
        surfaceTop = p.surfaceHigh
        surfaceBottom = p.surface
        borderPaint.color = p.outline
        hintPaint.color = p.textSecondary
        if (height > 0) {
            bgPaint.shader = LinearGradient(0f, 0f, 0f, height.toFloat(), surfaceTop, surfaceBottom, Shader.TileMode.CLAMP)
        }
        glowShaderDirty = true
        invalidate()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        bgPaint.shader = LinearGradient(
            0f, 0f, 0f, h.toFloat(),
            surfaceTop,
            surfaceBottom,
            Shader.TileMode.CLAMP
        )
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val r = 48f
        canvas.drawRoundRect(3f, 3f, width - 3f, height - 3f, r, r, bgPaint)
        canvas.drawRoundRect(3f, 3f, width - 3f, height - 3f, r, r, borderPaint)

        if (touching && touchX >= 0f) {
            var shader = glowPaint.shader
            if (shader == null || glowShaderDirty || glowShaderAccent != accentColor) {
                shader = RadialGradient(
                    0f, 0f, 150f,
                    ColorUtils.setAlphaComponent(accentColor, 85),
                    Color.TRANSPARENT,
                    Shader.TileMode.CLAMP
                )
                glowPaint.shader = shader
                glowShaderAccent = accentColor
                glowShaderDirty = false
            }
            glowMatrix.setTranslate(touchX, touchY)
            shader.setLocalMatrix(glowMatrix)
            canvas.drawCircle(touchX, touchY, 150f, glowPaint)
        }

        canvas.drawText("1-finger move/tap · 2-finger scroll/right-click", width / 2f, height / 2f, hintPaint)
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        parent?.requestDisallowInterceptTouchEvent(true)
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                lastX = event.x
                lastY = event.y
                touchX = event.x
                touchY = event.y
                touching = true
                downTimeMs = System.currentTimeMillis()
                totalMove = 0f
                maxPointers = 1
                invalidate()
            }
            MotionEvent.ACTION_POINTER_DOWN -> {
                maxPointers = maxOf(maxPointers, event.pointerCount)
                lastX = event.x
                lastY = event.y
            }
            MotionEvent.ACTION_MOVE -> {
                val dx = event.x - lastX
                val dy = event.y - lastY
                lastX = event.x
                lastY = event.y
                touchX = event.x
                touchY = event.y
                totalMove += abs(dx) + abs(dy)
                if (event.pointerCount >= 2) {
                    onScroll?.invoke(dx * 0.45f, -dy * 0.65f)
                } else {
                    onMove?.invoke(dx * sensitivity, dy * sensitivity)
                }
                invalidate()
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                touching = false
                val elapsed = System.currentTimeMillis() - downTimeMs
                if (event.actionMasked == MotionEvent.ACTION_UP && elapsed < 220 && totalMove < 18f) {
                    onClick?.invoke(if (maxPointers >= 2) "right" else "left")
                }
                invalidate()
            }
        }
        return true
    }
}
