/*
 * SPDX-FileCopyrightText: The LineageOS Project
 * SPDX-License-Identifier: Apache-2.0
 */

package org.lineageos.heartrate.overlay

import android.annotation.StringRes
import android.content.res.Resources
import org.lineageos.heartrate.overlay.HeartRateOverlayUiModel.Label
import org.lineageos.heartrate.overlay.HeartRateOverlayUiModel.Target

data class HeartRateOverlayUiModel(
    val target: Target,
    val title: Label,
    val message: Label? = null,
    /** Read out by accessibility services when it changes, unlike the title. */
    val announcement: List<Label> = listOfNotNull(title, message),
    /** Null leaves the wave as it is, or hidden if there wasn't one. */
    val pulse: PulseSample? = null,
) {
    sealed interface Target {
        data object Pulsing : Target

        data class Progress(val progress: Float) : Target

        data object Complete : Target

        data object Failed : Target
    }

    data class Label(@param:StringRes val resId: Int, val value: Int? = null) {
        fun resolve(resources: Resources): String =
            if (value == null) resources.getString(resId) else resources.getString(resId, value)
    }
}

/** Returns null if there is nothing to show. */
fun HeartRateOverlayState.toUiModel(): HeartRateOverlayUiModel? =
    when (this) {
        is HeartRateOverlayState.Hidden -> null
        is HeartRateOverlayState.Waiting ->
            if (lastError == null) {
                HeartRateOverlayUiModel(Target.Pulsing, Label(R.string.hint))
            } else {
                HeartRateOverlayUiModel(Target.Pulsing, lastError.toLabel(), Label(R.string.retry))
            }
        is HeartRateOverlayState.Measuring -> {
            val measuring = Label(R.string.measuring)
            val message = Label(R.string.keep_still)
            HeartRateOverlayUiModel(
                Target.Progress(progress),
                bpm?.let { Label(R.string.estimate, it) } ?: measuring,
                message,
                announcement = listOf(measuring, message),
                pulse = pulse,
            )
        }
        is HeartRateOverlayState.Done -> {
            val complete = Label(R.string.complete)
            if (bpm == null) {
                HeartRateOverlayUiModel(Target.Complete, complete)
            } else {
                HeartRateOverlayUiModel(Target.Complete, Label(R.string.result, bpm), complete)
            }
        }
        is HeartRateOverlayState.Error ->
            HeartRateOverlayUiModel(Target.Failed, error.toLabel(), Label(R.string.lift_and_retry))
    }

private fun HeartRateError.toLabel() =
    Label(
        when (this) {
            HeartRateError.FINGER_LIFTED -> R.string.error_finger_lifted
            HeartRateError.BAD_SIGNAL -> R.string.error_bad_signal
            HeartRateError.BUSY -> R.string.error_busy
            HeartRateError.FAILED -> R.string.error_failed
        }
    )
