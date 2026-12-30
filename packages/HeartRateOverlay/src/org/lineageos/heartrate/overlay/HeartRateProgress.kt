/*
 * SPDX-FileCopyrightText: The LineageOS Project
 * SPDX-License-Identifier: Apache-2.0
 */

package org.lineageos.heartrate.overlay

import kotlin.math.roundToInt

/** One update of the heart rate progress sensor. */
data class HeartRateProgress(
    val state: State,
    /** From 0 to 1. */
    val progress: Float = 0f,
    /** Null if it isn't known yet or not supported. */
    val bpm: Int? = null,
    /** Null if not supported. */
    val pulse: PulseSample? = null,
    val error: HeartRateError = HeartRateError.FAILED,
) {
    // The order is the interface of the sensor
    enum class State {
        IDLE,
        WAITING,
        MEASURING,
        DONE,
        ERROR,
    }

    companion object {
        private const val VALUE_COUNT = 5

        /** Returns null if the sensor sent something this version doesn't know. */
        fun fromSensorValues(values: FloatArray, timestampMs: Long): HeartRateProgress? {
            if (values.size < VALUE_COUNT) {
                return null
            }
            val state = State.entries.getOrNull(values[0].toIntOrNull() ?: -1) ?: return null
            return HeartRateProgress(
                state = state,
                progress = if (values[1].isFinite()) (values[1] / 100f).coerceIn(0f, 1f) else 0f,
                bpm = values[2].toIntOrNull()?.takeIf { it > 0 },
                pulse = values[3].takeIf { it.isFinite() }?.let { PulseSample(timestampMs, it) },
                error = HeartRateError.fromReason(values[4].toIntOrNull()),
            )
        }

        private fun Float.toIntOrNull(): Int? = if (isFinite()) roundToInt() else null
    }
}

/** A point of the pulse wave. The value has no unit. */
data class PulseSample(val timeMs: Long, val value: Float)

enum class HeartRateError(private val reason: Int) {
    FINGER_LIFTED(1),
    BAD_SIGNAL(2),
    BUSY(3),
    FAILED(4);

    companion object {
        fun fromReason(reason: Int?): HeartRateError =
            entries.firstOrNull { it.reason == reason } ?: FAILED
    }
}
