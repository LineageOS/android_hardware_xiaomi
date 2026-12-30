/*
 * SPDX-FileCopyrightText: The LineageOS Project
 * SPDX-License-Identifier: Apache-2.0
 */

package org.lineageos.heartrate

import android.hardware.SensorManager
import kotlin.math.roundToInt

/** Turns the events of one heart rate sensor registration into a measurement state. */
class HeartRateSession(private val startNanos: Long) {

    sealed interface State {
        data class Waiting(val hint: Hint) : State

        data class Measuring(val bpm: Int?) : State

        data class Done(val bpm: Int) : State
    }

    enum class Hint {
        NONE,
        LIFTED,
        UNCLEAR,
    }

    var state: State = State.Waiting(Hint.NONE)
        private set

    private var lastEventNanos = startNanos

    fun onEvent(timestampNanos: Long, value: Float, accuracy: Int) {
        // If another app is using the sensor, its last event is replayed on registration
        if (timestampNanos < startNanos || state is State.Done) {
            return
        }
        lastEventNanos = timestampNanos

        val bpm = if (value.isNaN()) null else value.roundToInt().takeIf { it in VALID_BPM }
        state =
            when (accuracy) {
                SensorManager.SENSOR_STATUS_NO_CONTACT ->
                    when (val current = state) {
                        is State.Waiting -> current
                        else -> State.Waiting(Hint.LIFTED)
                    }

                SensorManager.SENSOR_STATUS_ACCURACY_LOW,
                SensorManager.SENSOR_STATUS_ACCURACY_MEDIUM -> State.Measuring(bpm)

                SensorManager.SENSOR_STATUS_ACCURACY_HIGH ->
                    bpm?.let { State.Done(it) } ?: State.Waiting(Hint.UNCLEAR)

                else -> State.Waiting(Hint.UNCLEAR)
            }
    }

    fun remainingMillis(nowNanos: Long): Long {
        val deadline = minOf(lastEventNanos + EVENT_TIMEOUT_NANOS, startNanos + TOTAL_TIMEOUT_NANOS)
        return ((deadline - nowNanos) / 1_000_000).coerceAtLeast(0)
    }

    companion object {
        /** The range Health Connect accepts. */
        private val VALID_BPM = 1..300

        private const val EVENT_TIMEOUT_NANOS = 45_000_000_000L
        private const val TOTAL_TIMEOUT_NANOS = 180_000_000_000L
    }
}
