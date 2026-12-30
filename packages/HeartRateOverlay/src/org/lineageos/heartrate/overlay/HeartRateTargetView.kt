/*
 * SPDX-FileCopyrightText: The LineageOS Project
 * SPDX-License-Identifier: Apache-2.0
 */

package org.lineageos.heartrate.overlay

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.util.AttributeSet
import android.view.View
import android.view.animation.LinearInterpolator
import com.android.internal.R as InternalR
import org.lineageos.heartrate.overlay.HeartRateOverlayUiModel.Target

/**
 * The ring around the fingerprint sensor. Nothing is drawn on the sensor itself, as the panel
 * lights it up during the measurement.
 */
class HeartRateTargetView(context: Context, attrs: AttributeSet?) : View(context, attrs) {
    private val ringGap = resources.getDimension(R.dimen.ring_gap)
    private val ringWidth = resources.getDimension(R.dimen.ring_width)
    private val haloWidth = resources.getDimension(R.dimen.halo_width)

    private val ringColor = context.getColor(InternalR.color.materialColorPrimaryFixedDim)
    private val trackColor = context.getColor(R.color.ring_track)
    private val errorColor = context.getColor(InternalR.color.materialColorErrorContainer)

    private val paint =
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
        }

    /** How far the view extends around the sensor. */
    val extent: Int = (ringGap + ringWidth + haloWidth).toInt()

    private var target: Target = Target.Pulsing
    private var shownProgress = 0f
    private var progressAnimator: ValueAnimator? = null

    private var pulsePhase = 0f
    private val pulseAnimator =
        ValueAnimator.ofFloat(0f, 1f).apply {
            duration = PULSE_DURATION_MS
            repeatCount = ValueAnimator.INFINITE
            addUpdateListener {
                pulsePhase = it.animatedValue as Float
                invalidate()
            }
        }

    fun setTarget(target: Target) {
        if (this.target == target) {
            return
        }
        this.target = target
        when (target) {
            is Target.Progress -> animateProgress(target.progress)
            Target.Complete -> animateProgress(1f)
            Target.Pulsing,
            Target.Failed -> {
                progressAnimator?.cancel()
                shownProgress = 0f
            }
        }
        updatePulse()
        invalidate()
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        updatePulse()
    }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        progressAnimator?.cancel()
        pulseAnimator.cancel()
    }

    override fun onDraw(canvas: Canvas) {
        val centerX = width / 2f
        val centerY = height / 2f
        val radius = width / 2f - haloWidth - ringWidth / 2f

        when (target) {
            Target.Pulsing -> {
                val width = haloWidth * pulsePhase
                paint.color = ringColor
                paint.alpha = (HALO_ALPHA * (1f - pulsePhase)).toInt()
                paint.strokeWidth = width
                canvas.drawCircle(centerX, centerY, radius + (ringWidth + width) / 2f, paint)
                paint.color = ringColor
                paint.strokeWidth = ringWidth
                canvas.drawCircle(centerX, centerY, radius, paint)
            }
            Target.Failed -> {
                paint.color = errorColor
                paint.strokeWidth = ringWidth
                canvas.drawCircle(centerX, centerY, radius, paint)
            }
            is Target.Progress,
            Target.Complete -> {
                paint.strokeWidth = ringWidth
                paint.color = trackColor
                canvas.drawCircle(centerX, centerY, radius, paint)
                paint.color = ringColor
                canvas.drawArc(
                    centerX - radius,
                    centerY - radius,
                    centerX + radius,
                    centerY + radius,
                    -90f,
                    360f * shownProgress,
                    false,
                    paint,
                )
            }
        }
    }

    private fun animateProgress(progress: Float) {
        progressAnimator?.cancel()
        progressAnimator =
            ValueAnimator.ofFloat(shownProgress, progress).apply {
                duration = PROGRESS_DURATION_MS
                interpolator = LinearInterpolator()
                addUpdateListener {
                    shownProgress = it.animatedValue as Float
                    invalidate()
                }
                start()
            }
    }

    private fun updatePulse() {
        val isPulsing =
            isAttachedToWindow && target == Target.Pulsing && ValueAnimator.areAnimatorsEnabled()
        if (!isPulsing) {
            pulseAnimator.cancel()
            pulsePhase = STILL_PULSE_PHASE
        } else if (!pulseAnimator.isStarted) {
            pulseAnimator.start()
        }
    }

    private companion object {
        const val PULSE_DURATION_MS = 1_600L
        /** Longer than the time between two updates, so that the ring never stops. */
        const val PROGRESS_DURATION_MS = 200L
        const val HALO_ALPHA = 140
        const val STILL_PULSE_PHASE = 0.5f
    }
}
