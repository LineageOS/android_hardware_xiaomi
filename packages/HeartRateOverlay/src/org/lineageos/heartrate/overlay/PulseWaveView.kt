/*
 * SPDX-FileCopyrightText: The LineageOS Project
 * SPDX-License-Identifier: Apache-2.0
 */

package org.lineageos.heartrate.overlay

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Shader
import android.os.SystemClock
import android.util.AttributeSet
import android.view.View
import com.android.internal.R as InternalR
import com.android.internal.graphics.ColorUtils
import kotlin.math.exp

/** Scrolls the last seconds of the pulse wave through the view, scaled to its height. */
class PulseWaveView(context: Context, attrs: AttributeSet?) : View(context, attrs) {
    private val color = context.getColor(InternalR.color.materialColorPrimary)
    private val lineWidth = resources.getDimension(R.dimen.wave_line_width)
    private val path = Path()
    private val paint =
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
            strokeWidth = lineWidth
        }

    private val samples = ArrayDeque<PulseSample>()
    /** From the time of the samples to the time they are drawn at. */
    private var timeOffsetMs = 0L
    private var lastDrawTimeMs = 0L
    private var low = 0f
    private var high = 0f

    fun add(sample: PulseSample) {
        val last = samples.lastOrNull()
        if (last == null) {
            timeOffsetMs = SystemClock.uptimeMillis() - sample.timeMs + DELAY_MS
            low = sample.value
            high = sample.value
        } else if (sample.timeMs <= last.timeMs) {
            return
        }
        samples.addLast(sample)
        while (samples.first().timeMs < sample.timeMs - WINDOW_MS - DELAY_MS) {
            samples.removeFirst()
        }
        postInvalidateOnAnimation()
    }

    fun clear() {
        samples.clear()
        invalidate()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        paint.shader =
            LinearGradient(
                0f,
                0f,
                w * FADE_WIDTH,
                0f,
                ColorUtils.setAlphaComponent(color, 0),
                color,
                Shader.TileMode.CLAMP,
            )
    }

    override fun onDraw(canvas: Canvas) {
        val last = samples.lastOrNull() ?: return
        val isAnimated = ValueAnimator.areAnimatorsEnabled()
        val now = SystemClock.uptimeMillis()
        val endMs = if (isAnimated) (now - timeOffsetMs).coerceAtMost(last.timeMs) else last.timeMs
        updateRange(if (isAnimated) now - lastDrawTimeMs else Long.MAX_VALUE)
        lastDrawTimeMs = now

        path.rewind()
        var previousX = 0f
        var previousY = 0f
        samples.forEachIndexed { i, sample ->
            val x = width * (1f - (endMs - sample.timeMs) / WINDOW_MS.toFloat())
            val y = yOf(sample.value)
            if (i == 0) {
                path.moveTo(x, y)
            } else {
                val middle = (previousX + x) / 2f
                path.cubicTo(middle, previousY, middle, y, x, y)
            }
            previousX = x
            previousY = y
        }

        canvas.save()
        canvas.clipRect(0, 0, width, height)
        canvas.drawPath(path, paint)
        canvas.restore()

        if (isAnimated && endMs < last.timeMs) {
            postInvalidateOnAnimation()
        }
    }

    private fun yOf(value: Float): Float {
        val range = high - low
        val level = if (range > 0f) ((value - low) / range).coerceIn(0f, 1f) else 0.5f
        return lineWidth + (1f - level) * (height - 2 * lineWidth)
    }

    /** Follows the range of the visible samples smoothly, so that the wave doesn't jump. */
    private fun updateRange(elapsedMs: Long) {
        val weight = 1f - exp(-elapsedMs.toFloat() / RANGE_SMOOTHING_MS)
        low += (samples.minOf { it.value } - low) * weight
        high += (samples.maxOf { it.value } - high) * weight
    }

    private companion object {
        const val WINDOW_MS = 5_000L
        /** Lets each new sample scroll in from the edge, even if it's a bit late. */
        const val DELAY_MS = 200L
        const val RANGE_SMOOTHING_MS = 250f
        const val FADE_WIDTH = 0.3f
    }
}
