package com.omarlexy.companion

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.View
import kotlin.math.abs

class TouchpadView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : View(context, attrs) {

    var onMove: ((Float, Float) -> Unit)? = null
    var onScroll: ((Float, Float) -> Unit)? = null
    var onClick: ((String) -> Unit)? = null

    private val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#333338")
        style = Paint.Style.STROKE
        strokeWidth = 3f
    }
    private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#18181B")
        style = Paint.Style.FILL
    }
    private val hintPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#71717A")
        textSize = 36f
        textAlign = Paint.Align.CENTER
    }

    private var lastX = 0f
    private var lastY = 0f
    private var downTimeMs = 0L
    private var totalMove = 0f
    private var maxPointers = 0

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        canvas.drawRoundRect(2f, 2f, width - 2f, height - 2f, 28f, 28f, bgPaint)
        canvas.drawRoundRect(2f, 2f, width - 2f, height - 2f, 28f, 28f, borderPaint)
        canvas.drawText("1-finger move/tap · 2-finger scroll/right-click", width / 2f, height / 2f, hintPaint)
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        parent?.requestDisallowInterceptTouchEvent(true)
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                lastX = event.x
                lastY = event.y
                downTimeMs = System.currentTimeMillis()
                totalMove = 0f
                maxPointers = 1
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
                totalMove += abs(dx) + abs(dy)
                if (event.pointerCount >= 2) {
                    onScroll?.invoke(dx * 0.4f, -dy * 0.6f)
                } else {
                    onMove?.invoke(dx * 1.4f, dy * 1.4f)
                }
            }
            MotionEvent.ACTION_UP -> {
                val elapsed = System.currentTimeMillis() - downTimeMs
                if (elapsed < 220 && totalMove < 18f) {
                    onClick?.invoke(if (maxPointers >= 2) "right" else "left")
                }
            }
        }
        return true
    }
}
