/*
 * SPDX-FileCopyrightText: The LineageOS Project
 * SPDX-License-Identifier: Apache-2.0
 */

package org.lineageos.heartrate.overlay

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.SmallTest
import com.google.common.truth.Truth.assertThat
import org.junit.Test
import org.junit.runner.RunWith
import org.lineageos.heartrate.overlay.HeartRateProgress.State

@SmallTest
@RunWith(AndroidJUnit4::class)
class HeartRateProgressTest {
    @Test
    fun measuring() {
        assertThat(parse(2f, 40f, 71.6f, -12.5f, 0f))
            .isEqualTo(HeartRateProgress(State.MEASURING, 0.4f, 72, PulseSample(TIME_MS, -12.5f)))
    }

    @Test
    fun measuring_missingValuesAreNull() {
        assertThat(parse(2f, Float.NaN, Float.NaN, Float.NaN, Float.NaN))
            .isEqualTo(HeartRateProgress(State.MEASURING))
    }

    @Test
    fun zeroBpm_isNull() {
        assertThat(parse(1f, 0f, 0f, Float.NaN, 0f)?.bpm).isNull()
    }

    @Test
    fun progress_isLimited() {
        assertThat(parse(2f, 130f, Float.NaN, Float.NaN, 0f)?.progress).isEqualTo(1f)
        assertThat(parse(2f, -5f, Float.NaN, Float.NaN, 0f)?.progress).isEqualTo(0f)
    }

    @Test
    fun errorReasons() {
        fun error(reason: Float) = parse(4f, 0f, Float.NaN, Float.NaN, reason)?.error

        assertThat(error(1f)).isEqualTo(HeartRateError.FINGER_LIFTED)
        assertThat(error(2f)).isEqualTo(HeartRateError.BAD_SIGNAL)
        assertThat(error(3f)).isEqualTo(HeartRateError.BUSY)
        assertThat(error(4f)).isEqualTo(HeartRateError.FAILED)
        assertThat(error(9f)).isEqualTo(HeartRateError.FAILED)
        assertThat(error(Float.NaN)).isEqualTo(HeartRateError.FAILED)
    }

    @Test
    fun unknownState_isIgnored() {
        assertThat(parse(5f, 0f, 0f, 0f, 0f)).isNull()
        assertThat(parse(-1f, 0f, 0f, 0f, 0f)).isNull()
        assertThat(parse(Float.NaN, 0f, 0f, 0f, 0f)).isNull()
        assertThat(parse(1f, 0f)).isNull()
    }

    private fun parse(vararg values: Float) = HeartRateProgress.fromSensorValues(values, TIME_MS)

    private companion object {
        const val TIME_MS = 1234L
    }
}
