/*
 * SPDX-FileCopyrightText: The LineageOS Project
 * SPDX-License-Identifier: Apache-2.0
 */

package org.lineageos.heartrate.overlay

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.SmallTest
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import org.junit.Test
import org.junit.runner.RunWith
import org.lineageos.heartrate.overlay.HeartRateOverlayState.Done
import org.lineageos.heartrate.overlay.HeartRateOverlayState.Hidden
import org.lineageos.heartrate.overlay.HeartRateOverlayState.Measuring
import org.lineageos.heartrate.overlay.HeartRateOverlayState.Waiting

@SmallTest
@RunWith(AndroidJUnit4::class)
class HeartRateDemoTest {
    @Test
    fun success_neverListensToSensor() = runOverlayTest {
        val states = mutableListOf<HeartRateOverlayState>()
        backgroundScope.launch { demo.overlayState.toList(states) }
        runCurrent()

        demo.play(HeartRateDemo.Script(bpm = 50))
        advanceTimeBy(60_000)

        assertThat(states.phases())
            .containsExactly(
                Hidden::class,
                Waiting::class,
                Measuring::class,
                Done::class,
                Hidden::class,
            )
            .inOrder()
        assertThat(states).contains(Done(50))
        assertThat(source.registrationCount).isEqualTo(0)
    }

    @Test
    fun earlyLift_thenSuccess() = runOverlayTest {
        val states = mutableListOf<HeartRateOverlayState>()
        backgroundScope.launch { demo.overlayState.toList(states) }
        runCurrent()

        demo.play(HeartRateDemo.Script(error = HeartRateError.FINGER_LIFTED))
        advanceTimeBy(60_000)

        assertThat(states).contains(Waiting(HeartRateError.FINGER_LIFTED))
        assertThat(states).contains(Done(72))
        assertThat(states.last()).isEqualTo(Hidden)
    }

    @Test
    fun auth_stopsIt() = runOverlayTest {
        demo.play(HeartRateDemo.Script())
        advanceTimeBy(1_000)
        assertThat(demo.overlayState.value).isEqualTo(Waiting())

        isForbidden.value = true
        runCurrent()

        assertThat(demo.overlayState.value).isEqualTo(Hidden)
    }

    private fun List<HeartRateOverlayState>.phases() =
        map { it::class }
            .fold(emptyList<Any>()) { phases, phase ->
                if (phases.lastOrNull() == phase) phases else phases + phase
            }
}
