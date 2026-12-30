/*
 * SPDX-FileCopyrightText: The LineageOS Project
 * SPDX-License-Identifier: Apache-2.0
 */

package org.lineageos.heartrate.overlay

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.SmallTest
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.launch
import org.junit.Test
import org.junit.runner.RunWith
import org.lineageos.heartrate.overlay.HeartRateOverlayState.Done
import org.lineageos.heartrate.overlay.HeartRateOverlayState.Error
import org.lineageos.heartrate.overlay.HeartRateOverlayState.Hidden
import org.lineageos.heartrate.overlay.HeartRateOverlayState.Measuring
import org.lineageos.heartrate.overlay.HeartRateOverlayState.Waiting
import org.lineageos.heartrate.overlay.HeartRateProgress.State

@SmallTest
@RunWith(AndroidJUnit4::class)
class HeartRateSessionTest {
    private val OverlayTestScope.state
        get() = session.overlayState.value

    @Test
    fun idle_listensButShowsNothing() = runOverlayTest {
        start()

        assertThat(source.isRegistered).isTrue()
        assertThat(state).isEqualTo(Hidden)
    }

    @Test
    fun appOpBeforeWaiting_shows() = runOverlayTest {
        start()

        source.noteSensorUser(APP)
        runCurrent()
        source.send(State.WAITING)
        runCurrent()

        assertThat(state).isEqualTo(Waiting())
    }

    @Test
    fun appOpAfterWaiting_shows() = runOverlayTest {
        start()

        source.send(State.WAITING)
        advanceTimeBy(100)
        assertThat(state).isEqualTo(Hidden)
        assertThat(source.isRegistered).isTrue()

        source.noteSensorUser(APP)
        runCurrent()
        assertThat(state).isEqualTo(Waiting())

        advanceTimeBy(1_000)
        assertThat(state).isEqualTo(Waiting())
    }

    @Test
    fun noAppOp_isDismissedBeforeFingerCanBeDetected() = runOverlayTest {
        start()

        source.send(State.WAITING)
        advanceTimeBy(499)

        assertThat(source.canMeasure).isFalse()
        assertThat(state).isEqualTo(Hidden)
    }

    @Test
    fun backgroundApp_isDismissed() = runOverlayTest {
        start()

        source.noteSensorUser(BACKGROUND_APP)
        source.send(State.WAITING)
        advanceTimeBy(499)

        assertThat(source.canMeasure).isFalse()
        assertThat(state).isEqualTo(Hidden)
        // Ready for the next session
        assertThat(source.isRegistered).isTrue()
    }

    @Test
    fun backgroundAppStartsLongAfterVisibleApp_isDismissed() = runOverlayTest {
        startSession()
        source.send(State.IDLE)
        advanceTimeBy(60_000)

        source.noteSensorUser(BACKGROUND_APP)
        source.send(State.WAITING)
        advanceTimeBy(499)

        assertThat(source.canMeasure).isFalse()
        assertThat(state).isEqualTo(Hidden)
    }

    @Test
    fun appBecomesVisibleLate_shows() = runOverlayTest {
        start()
        source.setVisibleUids()

        source.noteSensorUser(APP)
        source.send(State.WAITING)
        advanceTimeBy(200)
        source.setVisibleUids(APP)
        runCurrent()

        assertThat(state).isEqualTo(Waiting())
    }

    @Test
    fun appLeavesScreen_isDismissed() = runOverlayTest {
        startSession()
        source.send(measuring(0.5f))
        runCurrent()

        source.setVisibleUids()
        runCurrent()

        assertThat(state).isEqualTo(Hidden)
        assertThat(source.canMeasure).isFalse()
    }

    @Test
    fun measurement_untilResult() = runOverlayTest {
        startSession()

        source.send(measuring(0.5f, bpm = null))
        runCurrent()
        assertThat(state).isEqualTo(Measuring(0.5f, null, null))
        source.send(measuring(0.7f, bpm = 60))
        runCurrent()
        assertThat(state).isEqualTo(Measuring(0.7f, 60, null))
        source.send(HeartRateProgress(State.DONE, 1f, bpm = 62))
        runCurrent()
        assertThat(state).isEqualTo(Done(62))

        advanceTimeBy(RESULT_DURATION_MS + 1)
        assertThat(state).isEqualTo(Hidden)
        assertThat(source.registrationCount).isEqualTo(1)
    }

    @Test
    fun resultWithoutBpm() = runOverlayTest {
        startSession()

        source.send(State.DONE)
        runCurrent()

        assertThat(state).isEqualTo(Done(null))
    }

    @Test
    fun idleRightAfterDone_resultStays() = runOverlayTest {
        startSession()

        source.send(HeartRateProgress(State.DONE, 1f, bpm = 62))
        source.send(State.IDLE)
        runCurrent()
        assertThat(state).isEqualTo(Done(62))

        advanceTimeBy(RESULT_DURATION_MS - 1)
        assertThat(state).isEqualTo(Done(62))
        advanceTimeBy(2)
        assertThat(state).isEqualTo(Hidden)
        assertThat(source.registrationCount).isEqualTo(1)
    }

    @Test
    fun newSessionWhileResultIsShown_replacesIt() = runOverlayTest {
        startSession()
        source.send(HeartRateProgress(State.DONE, 1f, bpm = 62))
        source.send(State.IDLE)
        advanceTimeBy(1_000)

        source.send(State.WAITING)
        source.noteSensorUser(APP)
        runCurrent()
        assertThat(state).isEqualTo(Waiting())

        // The end of the former result doesn't affect the new session
        advanceTimeBy(RESULT_DURATION_MS)
        assertThat(state).isEqualTo(Waiting())
        source.send(measuring(0.1f))
        runCurrent()
        assertThat(state).isEqualTo(Measuring(0.1f, null, null))
        assertThat(source.registrationCount).isEqualTo(1)
    }

    @Test
    fun replacedResult_isNotShownAgain() = runOverlayTest {
        startSession()
        source.send(HeartRateProgress(State.DONE, 1f, bpm = 62))
        source.send(State.IDLE)
        runCurrent()
        source.send(State.WAITING)
        runCurrent()
        assertThat(state).isEqualTo(Waiting())

        source.send(State.IDLE)
        runCurrent()

        assertThat(state).isEqualTo(Hidden)
    }

    @Test
    fun newSessionOfBackgroundAppWhileResultIsShown_isDismissed() = runOverlayTest {
        startSession()
        source.send(State.DONE)
        source.send(State.IDLE)
        advanceTimeBy(2_100)
        source.setVisibleUids(OTHER_APP)

        source.noteSensorUser(BACKGROUND_APP)
        source.send(State.WAITING)
        advanceTimeBy(499)

        assertThat(state).isEqualTo(Hidden)
        assertThat(source.canMeasure).isFalse()
    }

    @Test
    fun appLeavesScreenWhileResultIsShown_hidesIt() = runOverlayTest {
        startSession()
        source.send(State.DONE)
        source.send(State.IDLE)
        runCurrent()

        source.setVisibleUids()
        runCurrent()

        assertThat(state).isEqualTo(Hidden)
        assertThat(source.isRegistered).isTrue()
    }

    @Test
    fun authStartsWhileResultIsShown_hidesIt() = runOverlayTest {
        startSession()
        source.send(State.DONE)
        source.send(State.IDLE)
        runCurrent()

        isForbidden.value = true
        runCurrent()
        assertThat(state).isEqualTo(Hidden)
        assertThat(source.isRegistered).isFalse()

        isForbidden.value = false
        runCurrent()
        assertThat(state).isEqualTo(Hidden)
        assertThat(source.isRegistered).isTrue()
    }

    @Test
    fun authWhileDone_nextSessionWorks() = runOverlayTest {
        startSession()
        source.send(State.DONE)
        runCurrent()

        isForbidden.value = true
        runCurrent()
        assertThat(state).isEqualTo(Hidden)
        isForbidden.value = false
        runCurrent()
        assertThat(state).isEqualTo(Hidden)

        source.send(State.IDLE)
        source.noteSensorUser(APP)
        source.send(State.WAITING)
        runCurrent()
        assertThat(state).isEqualTo(Waiting())
    }

    @Test
    fun dismissedResult_isNotShownAgain() = runOverlayTest {
        startSession()
        source.send(State.DONE)
        runCurrent()

        session.dismiss()
        advanceTimeBy(1_000)

        assertThat(state).isEqualTo(Hidden)
        assertThat(source.registrationCount).isEqualTo(1)
    }

    @Test
    fun dismiss_reregistersOnce() = runOverlayTest {
        startSession()

        session.dismiss()
        runCurrent()

        assertThat(state).isEqualTo(Hidden)
        assertThat(source.isRegistered).isTrue()
        assertThat(source.canMeasure).isFalse()
        advanceTimeBy(60_000)
        assertThat(source.registrationCount).isEqualTo(2)
    }

    @Test
    fun staleEventsAfterDismissal_areIgnoredUntilIdle() = runOverlayTest {
        startSession()
        source.ignoresDismissal = true

        session.dismiss()
        runCurrent()
        source.send(measuring(0.4f))
        runCurrent()
        assertThat(state).isEqualTo(Hidden)

        source.ignoresDismissal = false
        source.send(State.IDLE)
        advanceTimeBy(1_000)
        assertThat(source.registrationCount).isEqualTo(2)

        source.noteSensorUser(APP)
        source.send(State.WAITING)
        runCurrent()
        assertThat(state).isEqualTo(Waiting())
    }

    @Test
    fun halIgnoresDismissal_isDismissedAgainBeforeFingerCanBeDetected() = runOverlayTest {
        startSession()
        source.ignoresDismissal = true
        session.dismiss()
        runCurrent()
        assertThat(source.canMeasure).isTrue()
        source.ignoresDismissal = false

        advanceTimeBy(499)
        assertThat(source.isRegistered).isFalse()

        advanceTimeBy(1_000)
        assertThat(source.isRegistered).isTrue()
        assertThat(source.canMeasure).isFalse()
        assertThat(state).isEqualTo(Hidden)
    }

    @Test
    fun dismissWhileHidden_doesNothing() = runOverlayTest {
        start()

        session.dismiss()
        runCurrent()

        assertThat(source.registrationCount).isEqualTo(1)
    }

    @Test
    fun sessionEndsWhileMeasuring_hides() = runOverlayTest {
        startSession()
        source.send(measuring(0.4f))
        runCurrent()

        source.send(State.IDLE)
        runCurrent()

        assertThat(state).isEqualTo(Hidden)
        assertThat(source.registrationCount).isEqualTo(1)
    }

    @Test
    fun noFinger_timesOut() = runOverlayTest {
        startSession()

        advanceTimeBy(29_000)
        assertThat(state).isEqualTo(Waiting())
        advanceTimeBy(1_001)

        assertThat(state).isEqualTo(Hidden)
        assertThat(source.canMeasure).isFalse()
    }

    @Test
    fun measuring_doesNotTimeOutLikeWaiting() = runOverlayTest {
        startSession()
        advanceTimeBy(29_000)

        source.send(measuring(0.1f))
        advanceTimeBy(20_000)

        assertThat(state).isEqualTo(Measuring(0.1f, null, null))
    }

    @Test
    fun earlyLift_reasonStaysUntilRetry() = runOverlayTest {
        startSession()
        source.send(measuring(0.4f))
        advanceTimeBy(29_000)

        // The finger is already gone, so the HAL doesn't stay in the error state
        source.send(State.ERROR, HeartRateError.FINGER_LIFTED)
        source.send(State.WAITING)
        runCurrent()
        assertThat(state).isEqualTo(Waiting(HeartRateError.FINGER_LIFTED))
        advanceTimeBy(29_000)
        assertThat(state).isEqualTo(Waiting(HeartRateError.FINGER_LIFTED))

        source.send(measuring(0.1f))
        runCurrent()
        assertThat(state).isEqualTo(Measuring(0.1f, null, null))
        assertThat(source.registrationCount).isEqualTo(1)
    }

    @Test
    fun error_untilFingerIsLifted() = runOverlayTest {
        startSession()

        source.send(State.ERROR, HeartRateError.BAD_SIGNAL)
        runCurrent()
        assertThat(state).isEqualTo(Error(HeartRateError.BAD_SIGNAL))
        source.send(State.WAITING)
        runCurrent()
        assertThat(state).isEqualTo(Waiting(HeartRateError.BAD_SIGNAL))
    }

    @Test
    fun noSensorLocation_isNotRegistered() = runOverlayTest {
        start()

        hasSensorBounds.value = false
        runCurrent()

        assertThat(source.isRegistered).isFalse()
    }

    @Test
    fun sessionStartedDuringAuth_isShownAfterIt() = runOverlayTest {
        start()
        isForbidden.value = true
        runCurrent()

        source.noteSensorUser(APP)
        source.send(State.WAITING)
        advanceTimeBy(10_000)
        assertThat(state).isEqualTo(Hidden)
        assertThat(source.isRegistered).isFalse()

        isForbidden.value = false
        runCurrent()
        assertThat(state).isEqualTo(Waiting())
    }

    @Test
    fun appRestartsSensorBehindKeyguard_isShownAfterUnlocking() = runOverlayTest {
        startSession()
        isForbidden.value = true
        advanceTimeBy(5_000)

        source.noteSensorUser(APP)
        source.send(State.WAITING)
        advanceTimeBy(500)
        isForbidden.value = false
        runCurrent()

        assertThat(state).isEqualTo(Waiting())
    }

    @Test
    fun forbiddenWhileMeasuring_dismisses() = runOverlayTest {
        startSession()
        source.send(measuring(0.4f))
        runCurrent()
        assertThat(state).isEqualTo(Measuring(0.4f, null, null))

        isForbidden.value = true
        runCurrent()
        assertThat(state).isEqualTo(Hidden)
        assertThat(source.isRegistered).isFalse()
        assertThat(source.halState.state).isEqualTo(State.IDLE)

        isForbidden.value = false
        runCurrent()
        assertThat(state).isEqualTo(Hidden)
        assertThat(source.isRegistered).isTrue()

        source.noteSensorUser(APP)
        source.send(State.WAITING)
        runCurrent()
        assertThat(state).isEqualTo(Waiting())
    }

    private suspend fun OverlayTestScope.start() {
        source.setVisibleUids(APP, OTHER_APP)
        backgroundScope.launch { session.run() }
        runCurrent()
        assertThat(source.isRegistered).isFalse()
        hasSensorBounds.value = true
        runCurrent()
    }

    private suspend fun OverlayTestScope.startSession() {
        start()
        source.noteSensorUser(APP)
        source.send(State.WAITING)
        runCurrent()
        assertThat(state).isEqualTo(Waiting())
    }

    private fun measuring(progress: Float, bpm: Int? = null) =
        HeartRateProgress(State.MEASURING, progress, bpm)

    private companion object {
        const val APP = 10_100
        const val OTHER_APP = 10_101
        const val BACKGROUND_APP = 10_102
        const val RESULT_DURATION_MS = HeartRateSession.RESULT_DURATION_MS
    }
}
