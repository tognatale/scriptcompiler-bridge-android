package com.scriptcompiler.bridge

import android.animation.ArgbEvaluator
import android.animation.ValueAnimator
import android.content.Context
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Paint
import android.graphics.RectF
import android.util.AttributeSet
import android.view.View
import android.view.animation.LinearInterpolator
import kotlin.math.cos
import kotlin.math.sin

class BridgeMarkView(context: Context, attrs: AttributeSet?) : View(context, attrs) {
    private val heel = BitmapFactory.decodeResource(resources, R.drawable.heel)
    private val heelBox = RectF(0f, 0f, HEEL_WIDTH, ART_HEIGHT)
    private val art = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val light = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE }
    private val saturation = ColorMatrix()
    private val blend = ArgbEvaluator()
    private var phase = 0f
    private val animator = ValueAnimator.ofFloat(0f, 1f).apply {
        duration = 2600
        repeatCount = ValueAnimator.INFINITE
        interpolator = LinearInterpolator()
        addUpdateListener {
            phase = it.animatedValue as Float
            invalidate()
        }
    }

    var progress = 1f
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
        val scale = minOf(height / ART_HEIGHT, width / ART_WIDTH)
        val mix = progress.coerceIn(0f, 1f)
        val angle = Math.toRadians((1 - progress) * LIFT_DEGREES.toDouble())
        val across = cos(angle).toFloat()
        val up = sin(angle).toFloat()
        saturation.setSaturation(mix)
        art.colorFilter = ColorMatrixColorFilter(saturation)
        art.alpha = (255 * (0.5f + 0.5f * mix)).toInt()

        canvas.save()
        canvas.translate((width - ART_WIDTH * scale) / 2, (height - ART_HEIGHT * scale) / 2)
        canvas.scale(scale, scale)
        for (side in 0..1) {
            canvas.save()
            if (side == 1) canvas.scale(-1f, 1f, ART_WIDTH / 2, 0f)
            line.color = blend.evaluate(mix, OFF_DECK, DECK) as Int
            line.strokeWidth = DECK_WIDTH
            line.strokeCap = Paint.Cap.BUTT
            canvas.drawLine(HINGE_X, DECK_Y, HINGE_X + SPAN * across, DECK_Y - SPAN * up, line)
            canvas.drawBitmap(heel, null, heelBox, art)
            line.color = blend.evaluate(mix, OFF_CABLE, Color.WHITE) as Int
            line.strokeWidth = CABLE_WIDTH
            line.strokeCap = Paint.Cap.ROUND
            for (reach in CABLES) {
                canvas.drawLine(
                    CABLE_X, CABLE_Y,
                    HINGE_X + reach * across - DECK_WIDTH / 2 * up,
                    DECK_Y - reach * up - DECK_WIDTH / 2 * across,
                    line
                )
            }
            canvas.restore()
        }
        if (active && progress > 0.98f) {
            val from = HINGE_X + 14
            val to = ART_WIDTH - HINGE_X - 14
            for (i in 0 until LIGHTS) {
                val t = (phase + i / LIGHTS.toFloat()) % 1f
                light.alpha = (255 * (8 * t * (1 - t)).coerceAtMost(1f)).toInt()
                canvas.drawCircle(from + (to - from) * t, DECK_Y, LIGHT_RADIUS, light)
            }
        }
        canvas.restore()
    }

    private companion object {
        const val ART_WIDTH = 692f
        const val ART_HEIGHT = 349f
        const val HEEL_WIDTH = 293f
        const val HINGE_X = 150f
        const val DECK_Y = 226f
        const val SPAN = 196f
        const val DECK_WIDTH = 22f
        const val CABLE_X = 66f
        const val CABLE_Y = 9f
        const val CABLE_WIDTH = 3f
        val CABLES = floatArrayOf(26f, 74f, 135f)
        const val LIFT_DEGREES = 32f
        const val LIGHTS = 3
        const val LIGHT_RADIUS = 5f
        val DECK = Color.rgb(245, 125, 159)
        val OFF_DECK = Color.rgb(94, 103, 114)
        val OFF_CABLE = Color.rgb(124, 133, 144)
    }
}
