/*
 * SPDX-FileCopyrightText: The LineageOS Project
 * SPDX-License-Identifier: Apache-2.0
 */

package org.lineageos.heartrate.overlay

/** What the heart rate overlay shows. */
sealed interface HeartRateOverlayState {
    data object Hidden : HeartRateOverlayState

    /** Waiting for the finger. [lastError] is why the previous attempt failed, if there was one. */
    data class Waiting(val lastError: HeartRateError? = null) : HeartRateOverlayState

    data class Measuring(val progress: Float, val bpm: Int?, val pulse: PulseSample?) :
        HeartRateOverlayState

    data class Done(val bpm: Int?) : HeartRateOverlayState

    /** The attempt failed, but the finger is still on the sensor. */
    data class Error(val error: HeartRateError) : HeartRateOverlayState
}

fun HeartRateProgress.toOverlayState(previous: HeartRateOverlayState): HeartRateOverlayState =
    when (state) {
        HeartRateProgress.State.IDLE -> HeartRateOverlayState.Hidden
        HeartRateProgress.State.WAITING ->
            HeartRateOverlayState.Waiting(
                lastError =
                    when (previous) {
                        is HeartRateOverlayState.Error -> previous.error
                        is HeartRateOverlayState.Waiting -> previous.lastError
                        else -> null
                    }
            )
        HeartRateProgress.State.MEASURING -> HeartRateOverlayState.Measuring(progress, bpm, pulse)
        HeartRateProgress.State.DONE -> HeartRateOverlayState.Done(bpm)
        HeartRateProgress.State.ERROR -> HeartRateOverlayState.Error(error)
    }
