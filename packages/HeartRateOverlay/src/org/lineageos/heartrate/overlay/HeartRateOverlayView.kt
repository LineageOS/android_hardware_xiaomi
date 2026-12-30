/*
 * SPDX-FileCopyrightText: The LineageOS Project
 * SPDX-License-Identifier: Apache-2.0
 */

package org.lineageos.heartrate.overlay

import android.content.Context
import android.graphics.Rect
import android.util.AttributeSet
import android.view.GestureDetector
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.widget.TextView
import android.window.OnBackInvokedCallback
import android.window.OnBackInvokedDispatcher
import kotlin.math.hypot
import org.lineageos.heartrate.overlay.HeartRateOverlayUiModel.Target

/**
 * Fills the display, with the target at the fingerprint sensor and the card far enough from it to
 * not be covered by the hand.
 */
class HeartRateOverlayView(context: Context, attrs: AttributeSet?) : ViewGroup(context, attrs) {
    private val cardClearance = resources.getDimensionPixelSize(R.dimen.card_clearance)
    private val cardMargin = resources.getDimensionPixelSize(R.dimen.card_margin)
    private val cardMaxWidth = resources.getDimensionPixelSize(R.dimen.card_max_width)
    private val fallbackRadius = resources.getDimensionPixelSize(R.dimen.fallback_radius)

    private lateinit var targetView: HeartRateTargetView
    private lateinit var card: View
    private lateinit var title: TextView
    private lateinit var message: TextView
    private lateinit var wave: PulseWaveView
    private lateinit var cancelButton: View

    private val insets = Rect()
    private val sensor = Rect()
    private val cardArea = Rect()
    private var model: HeartRateOverlayUiModel? = null

    var onDismiss: () -> Unit = {}

    /** Null places the target where the sensor usually is. */
    var sensorBounds: Rect? = null
        set(value) {
            field = value
            requestLayout()
        }

    private val backCallback = OnBackInvokedCallback { onDismiss() }

    // A second pointer cancels the tap, so the palm next to the finger doesn't dismiss the overlay
    private val gestureDetector =
        GestureDetector(
            context,
            object : GestureDetector.SimpleOnGestureListener() {
                override fun onDown(e: MotionEvent) = true

                override fun onSingleTapUp(e: MotionEvent): Boolean {
                    if (!isOnTarget(e.x, e.y)) {
                        onDismiss()
                    }
                    return true
                }
            },
        )

    override fun onFinishInflate() {
        super.onFinishInflate()
        targetView = requireViewById(R.id.heart_rate_target)
        card = requireViewById(R.id.heart_rate_card)
        title = requireViewById(R.id.heart_rate_title)
        message = requireViewById(R.id.heart_rate_message)
        wave = requireViewById(R.id.heart_rate_wave)
        cancelButton = requireViewById(R.id.heart_rate_cancel)
        cancelButton.setOnClickListener { onDismiss() }
    }

    fun render(model: HeartRateOverlayUiModel) {
        val previous = this.model
        this.model = model

        targetView.setTarget(model.target)
        title.text = model.title.resolve(resources)
        message.text = model.message?.resolve(resources)
        message.visibility = if (model.message != null) VISIBLE else GONE
        cancelButton.visibility = if (model.target == Target.Complete) INVISIBLE else VISIBLE

        if (model.pulse != null) {
            wave.visibility = VISIBLE
            wave.add(model.pulse)
        } else if (model.target == Target.Pulsing || model.target == Target.Failed) {
            wave.visibility = GONE
            wave.clear()
        }

        if (model.announcement != previous?.announcement) {
            accessibilityPaneTitle = model.announcement.joinToString(". ") { it.resolve(resources) }
        }
        if (model.target == Target.Complete && previous?.target != Target.Complete) {
            performHapticFeedback(HapticFeedbackConstants.CONFIRM)
        }
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        findOnBackInvokedDispatcher()
            ?.registerOnBackInvokedCallback(OnBackInvokedDispatcher.PRIORITY_DEFAULT, backCallback)
    }

    override fun onDetachedFromWindow() {
        findOnBackInvokedDispatcher()?.unregisterOnBackInvokedCallback(backCallback)
        super.onDetachedFromWindow()
    }

    override fun onApplyWindowInsets(windowInsets: WindowInsets): WindowInsets {
        val bars =
            windowInsets.getInsets(
                WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout()
            )
        insets.set(bars.left, bars.top, bars.right, bars.bottom)
        requestLayout()
        return WindowInsets.CONSUMED
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        gestureDetector.onTouchEvent(event)
        return true
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val width = MeasureSpec.getSize(widthMeasureSpec)
        val height = MeasureSpec.getSize(heightMeasureSpec)
        setMeasuredDimension(width, height)
        updateAreas(width, height)

        val targetSize =
            MeasureSpec.makeMeasureSpec(sensor.width() + 2 * targetView.extent, MeasureSpec.EXACTLY)
        targetView.measure(targetSize, targetSize)
        card.measure(
            MeasureSpec.makeMeasureSpec(
                cardArea.width().coerceIn(0, cardMaxWidth),
                MeasureSpec.EXACTLY,
            ),
            MeasureSpec.makeMeasureSpec(cardArea.height().coerceAtLeast(0), MeasureSpec.AT_MOST),
        )
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        targetView.layoutCenteredAt(sensor)
        card.layoutCenteredAt(cardArea)
    }

    private fun View.layoutCenteredAt(rect: Rect) {
        val left = rect.centerX() - measuredWidth / 2
        val top = rect.centerY() - measuredHeight / 2
        layout(left, top, left + measuredWidth, top + measuredHeight)
    }

    private fun updateAreas(width: Int, height: Int) {
        val bounds = sensorBounds
        if (bounds != null) {
            sensor.set(bounds)
        } else {
            val centerX = width / 2
            val centerY = (height * FALLBACK_POSITION).toInt()
            sensor.set(
                centerX - fallbackRadius,
                centerY - fallbackRadius,
                centerX + fallbackRadius,
                centerY + fallbackRadius,
            )
        }

        cardArea.set(insets.left, insets.top, width - insets.right, height - insets.bottom)
        if (height >= width) {
            if (sensor.centerY() > height / 2) {
                cardArea.bottom = minOf(cardArea.bottom, sensor.top - cardClearance)
            } else {
                cardArea.top = maxOf(cardArea.top, sensor.bottom + cardClearance)
            }
        } else {
            if (sensor.centerX() > width / 2) {
                cardArea.right = minOf(cardArea.right, sensor.left - cardClearance)
            } else {
                cardArea.left = maxOf(cardArea.left, sensor.right + cardClearance)
            }
        }
        cardArea.inset(cardMargin, cardMargin)
    }

    private fun isOnTarget(x: Float, y: Float): Boolean =
        hypot(x - sensor.exactCenterX(), y - sensor.exactCenterY()) <= targetView.width / 2f

    private companion object {
        const val FALLBACK_POSITION = 0.86f
    }
}
