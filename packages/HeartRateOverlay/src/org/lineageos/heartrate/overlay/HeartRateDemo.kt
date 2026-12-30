/*
 * SPDX-FileCopyrightText: The LineageOS Project
 * SPDX-License-Identifier: Apache-2.0
 */

package org.lineageos.heartrate.overlay

import kotlin.math.PI
import kotlin.math.exp
import kotlin.math.sin
import kotlin.random.Random
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import org.lineageos.heartrate.overlay.HeartRateProgress.State

/** Plays fake measurements to judge the look of the overlay. Never touches a sensor. */
class HeartRateDemo(
    private val scope: CoroutineScope,
    private val isForbidden: Flow<Boolean>,
    private val elapsedRealtime: () -> Long,
) {
    private val _overlayState =
        MutableStateFlow<HeartRateOverlayState>(HeartRateOverlayState.Hidden)
    val overlayState: StateFlow<HeartRateOverlayState> = _overlayState.asStateFlow()

    private var job: Job? = null

    data class Script(
        val bpm: Int = 72,
        /** Fails the first attempt with this. */
        val error: HeartRateError? = null,
        val hasBpm: Boolean = true,
        val hasPulse: Boolean = true,
        val neverTouched: Boolean = false,
    )

    fun play(script: Script) {
        stop()
        job =
            scope.launch {
                val player = launch {
                    perform(script)
                    stop()
                }
                isForbidden.first { it }
                player.cancel()
                stop()
            }
    }

    fun stop() {
        job?.cancel()
        job = null
        _overlayState.value = HeartRateOverlayState.Hidden
    }

    private suspend fun perform(script: Script) {
        emit(HeartRateProgress(State.WAITING))
        if (script.neverTouched) {
            delay(HeartRateSession.WAITING_TIMEOUT_MS)
            return
        }
        delay(TOUCH_DELAY_MS)

        if (script.error != null) {
            measure(script, until = FAILURE_PROGRESS)
            emit(HeartRateProgress(State.ERROR, error = script.error))
            if (script.error != HeartRateError.FINGER_LIFTED) {
                delay(LIFT_DELAY_MS)
            }
            emit(HeartRateProgress(State.WAITING))
            delay(TOUCH_DELAY_MS)
        }

        measure(script, until = 1f)
        emit(HeartRateProgress(State.DONE, 1f, script.bpm.takeIf { script.hasBpm }))
        delay(HeartRateSession.RESULT_DURATION_MS)
    }

    private suspend fun measure(script: Script, until: Float) {
        val startMs = elapsedRealtime()
        var beats = 0f
        var elapsedMs = 0L
        while (elapsedMs < MEASURING_DURATION_MS * until) {
            val elapsed = elapsedMs / 1000f
            // The rate varies a bit with the breathing
            beats += script.bpm / 60f * (1f + 0.05f * sin(1.6f * elapsed)) * INTERVAL_MS / 1000f
            val estimate = script.bpm + (3f * sin(elapsed / 2f)).toInt()
            emit(
                HeartRateProgress(
                    State.MEASURING,
                    progress = elapsedMs.toFloat() / MEASURING_DURATION_MS,
                    bpm = estimate.takeIf { script.hasBpm && elapsedMs >= ESTIMATE_DELAY_MS },
                    pulse =
                        PulseSample(startMs + elapsedMs, pulseAt(beats, elapsed)).takeIf {
                            script.hasPulse
                        },
                )
            )
            delay(INTERVAL_MS)
            elapsedMs += INTERVAL_MS
        }
    }

    private fun emit(progress: HeartRateProgress) {
        _overlayState.value = progress.toOverlayState(_overlayState.value)
    }

    /** A steep systolic peak, a smaller one after it, a drifting baseline and some noise. */
    private fun pulseAt(beats: Float, elapsed: Float): Float {
        fun peak(phase: Float, center: Float, width: Float): Float {
            val distance = (phase - center) / width
            return exp(-distance * distance)
        }
        val phase = beats % 1f
        val beat = peak(phase, 0.2f, 0.11f) + 0.4f * peak(phase, 0.52f, 0.13f)
        val baseline = 0.12f * sin(2f * PI.toFloat() * 0.25f * elapsed)
        val noise = 0.03f * (Random.nextFloat() - 0.5f)
        return 1_000f * (beat + baseline + noise)
    }

    private companion object {
        const val TOUCH_DELAY_MS = 3_000L
        const val LIFT_DELAY_MS = 2_500L
        const val MEASURING_DURATION_MS = 15_000L
        const val ESTIMATE_DELAY_MS = 5_000L
        const val INTERVAL_MS = 100L
        const val FAILURE_PROGRESS = 0.4f
    }
}
