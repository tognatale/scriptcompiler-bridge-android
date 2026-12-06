package com.scriptcompiler.bridge

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.util.AttributeSet
import android.view.View
import android.view.animation.LinearInterpolator
import kotlin.math.roundToInt

class BridgeMarkView(context: Context, attrs: AttributeSet?) : View(context, attrs) {
    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val path = Path()
    private var phase = 0f
    private val animator = ValueAnimator.ofFloat(0f, 1f).apply {
        duration = 3200
        repeatCount = ValueAnimator.INFINITE
        interpolator = LinearInterpolator()
        addUpdateListener {
            phase = it.animatedValue as Float
            invalidate()
        }
    }

    var color = Color.WHITE
        set(value) {
            field = value
            invalidate()
        }

    var laneColor = Color.BLACK
        set(value) {
            field = value
            invalidate()
        }

    var active = false
        set(value) {
            field = value
            sync()
        }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        sync()
    }

    override fun onDetachedFromWindow() {
        animator.cancel()
        super.onDetachedFromWindow()
    }

    private fun sync() {
        val run = active && isAttachedToWindow && ValueAnimator.areAnimatorsEnabled()
        if (run && !animator.isStarted) animator.start()
        if (!run) animator.cancel()
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        val u = height / 30f
        val w = width.toFloat()
        val deck = 23 * u
        val left = 25 * u
        val right = w - 25 * u
        val rise = 19 * u
        line.color = color

        line.strokeWidth = 4 * u
        line.strokeCap = Paint.Cap.BUTT
        line.strokeJoin = Paint.Join.MITER
        path.rewind()
        path.moveTo(21 * u, 7 * u)
        path.lineTo(5 * u, 15 * u)
        path.lineTo(21 * u, 23 * u)
        path.moveTo(w - 21 * u, 7 * u)
        path.lineTo(w - 5 * u, 15 * u)
        path.lineTo(w - 21 * u, 23 * u)
        canvas.drawPath(path, line)

        line.strokeWidth = 3 * u
        line.strokeCap = Paint.Cap.ROUND
        line.strokeJoin = Paint.Join.ROUND
        path.rewind()
        path.moveTo(left, deck)
        path.lineTo(right, deck)
        path.moveTo(left, deck)
        path.quadTo(w / 2, deck - 2 * rise, right, deck)
        canvas.drawPath(path, line)

        line.strokeWidth = 2 * u
        line.strokeCap = Paint.Cap.BUTT
        val hangers = ((right - left) / (9 * u)).roundToInt().coerceAtLeast(2)
        for (i in 1 until hangers) {
            val t = i / hangers.toFloat()
            val x = left + (right - left) * t
            canvas.drawLine(x, deck - 4 * rise * t * (1 - t), x, deck, line)
        }

        if (!active) return
        line.color = laneColor
        line.strokeWidth = 1.2f * u
        line.strokeCap = Paint.Cap.ROUND
        for (i in 0 until LIGHTS) {
            val t = (phase + i / LIGHTS.toFloat()) % 1f
            val x = left + (right - left - DASH * u) * t
            line.alpha = (255 * (6 * t * (1 - t)).coerceAtMost(1f)).toInt()
            canvas.drawLine(x, deck, x + DASH * u, deck, line)
        }
        line.alpha = 255
    }

    private companion object {
        const val LIGHTS = 4
        const val DASH = 7f
    }
}
