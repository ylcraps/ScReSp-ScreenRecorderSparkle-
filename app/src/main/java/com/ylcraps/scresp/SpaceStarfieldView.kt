/*
 * ScReSp — Author: ylcraps
 */
package com.ylcraps.scresp

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.Shader
import android.util.AttributeSet
import android.view.View
import kotlin.math.sin
import kotlin.random.Random

class SpaceStarfieldView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : View(context, attrs) {
    private data class Star(
        val x: Float,
        val y: Float,
        val radius: Float,
        val phase: Float,
        val speed: Float,
        val drift: Float,
        val color: Int
    )

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val random = Random(7319)
    private val stars = List(105) {
        Star(
            random.nextFloat(),
            random.nextFloat(),
            0.6f + random.nextFloat() * 1.8f,
            random.nextFloat() * 6.28f,
            0.35f + random.nextFloat() * 0.8f,
            (random.nextFloat() - 0.5f) * 0.0015f,
            if (it % 5 == 0) 0xFF85DFFF.toInt() else 0xFFE9EDFF.toInt()
        )
    }
    private var startedAt = System.currentTimeMillis()
    private var lightMode = false

    fun setLightMode(enabled: Boolean) {
        lightMode = enabled
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return

        canvas.drawColor(if (lightMode) 0xFFEEF2FF.toInt() else 0xFF060913.toInt())
        val time = (System.currentTimeMillis() - startedAt) / 1000f
        paint.shader = RadialGradient(
            w * 0.18f, h * 0.22f, w * 0.72f,
            if (lightMode) intArrayOf(0x4478AFFF, 0x0078AFFF)
            else intArrayOf(0x335B3FB7, 0x005B3FB7),
            null, Shader.TileMode.CLAMP
        )
        canvas.drawRect(0f, 0f, w, h, paint)
        paint.shader = RadialGradient(
            w * 0.9f, h * 0.78f, w * 0.64f,
            if (lightMode) intArrayOf(0x33A5D8F2, 0x00A5D8F2)
            else intArrayOf(0x223C70A8, 0x003C70A8),
            null, Shader.TileMode.CLAMP
        )
        canvas.drawRect(0f, 0f, w, h, paint)
        paint.shader = null

        stars.forEach { star ->
            val x = ((star.x + time * star.drift + 1f) % 1f) * w
            val alpha = (95f + 150f * (0.5f + 0.5f * sin(time * star.speed + star.phase)))
                .toInt().coerceIn(55, 245)
            paint.color = when {
                lightMode && star.color == 0xFF85DFFF.toInt() -> 0xFFD49D43.toInt()
                lightMode -> 0xFF57749B.toInt()
                else -> star.color
            }
            paint.alpha = alpha
            canvas.drawCircle(x, star.y * h, star.radius, paint)
        }
        paint.alpha = 255
        if (isAttachedToWindow) postInvalidateDelayed(48L)
    }
}
