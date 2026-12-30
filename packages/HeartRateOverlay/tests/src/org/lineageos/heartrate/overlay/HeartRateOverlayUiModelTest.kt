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
import org.lineageos.heartrate.overlay.HeartRateOverlayUiModel.Label
import org.lineageos.heartrate.overlay.HeartRateOverlayUiModel.Target

@SmallTest
@RunWith(AndroidJUnit4::class)
class HeartRateOverlayUiModelTest {
    @Test
    fun hidden() {
        assertThat(HeartRateOverlayState.Hidden.toUiModel()).isNull()
    }

    @Test
    fun waiting() {
        val model = HeartRateOverlayState.Waiting().toUiModel()

        assertThat(model).isEqualTo(HeartRateOverlayUiModel(Target.Pulsing, Label(R.string.hint)))
    }

    @Test
    fun measuring_announcementDoesNotChangeWithTheValues() {
        val pulse = PulseSample(5L, 2f)
        val first = HeartRateOverlayState.Measuring(0.1f, null, null).toUiModel()
        val second = HeartRateOverlayState.Measuring(0.4f, 50, pulse).toUiModel()

        assertThat(first?.target).isEqualTo(Target.Progress(0.1f))
        assertThat(first?.title).isEqualTo(Label(R.string.measuring))
        assertThat(first?.pulse).isNull()
        assertThat(second?.target).isEqualTo(Target.Progress(0.4f))
        assertThat(second?.title).isEqualTo(Label(R.string.estimate, 50))
        assertThat(second?.pulse).isEqualTo(pulse)
        assertThat(second?.announcement).isEqualTo(first?.announcement)
    }

    @Test
    fun done() {
        val model = HeartRateOverlayState.Done(72).toUiModel()

        assertThat(model?.target).isEqualTo(Target.Complete)
        assertThat(model?.title).isEqualTo(Label(R.string.result, 72))
        assertThat(model?.message).isEqualTo(Label(R.string.complete))
    }

    @Test
    fun done_withoutBpm() {
        val model = HeartRateOverlayState.Done(null).toUiModel()

        assertThat(model?.title).isEqualTo(Label(R.string.complete))
        assertThat(model?.message).isNull()
    }

    @Test
    fun error_thenRetry() {
        val error = HeartRateOverlayState.Error(HeartRateError.BAD_SIGNAL).toUiModel()
        val retry = HeartRateOverlayState.Waiting(HeartRateError.BAD_SIGNAL).toUiModel()

        assertThat(error?.target).isEqualTo(Target.Failed)
        assertThat(error?.title).isEqualTo(Label(R.string.error_bad_signal))
        assertThat(error?.message).isEqualTo(Label(R.string.lift_and_retry))
        assertThat(retry?.target).isEqualTo(Target.Pulsing)
        assertThat(retry?.title).isEqualTo(Label(R.string.error_bad_signal))
        assertThat(retry?.message).isEqualTo(Label(R.string.retry))
    }
}
