/*
 * SPDX-FileCopyrightText: The LineageOS Project
 * SPDX-License-Identifier: Apache-2.0
 */

package org.lineageos.heartrate.overlay

import kotlinx.coroutines.channels.SendChannel
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import org.lineageos.heartrate.overlay.HeartRateProgress.State

/** Behaves like the HAL: its session is dismissed if the progress sensor is unregistered. */
class FakeHeartRateSource : HeartRateSource {
    private var listener: SendChannel<HeartRateProgress>? = null
    private val _sensorUsers = MutableSharedFlow<Int>(extraBufferCapacity = 16)
    private val visibleUids = MutableStateFlow<Set<Int>>(emptySet())

    var halState = HeartRateProgress(State.IDLE)
        private set

    /** Set to simulate a HAL that keeps its session, or already started another one. */
    var ignoresDismissal = false

    var registrationCount = 0
        private set

    val isRegistered: Boolean
        get() = listener != null

    /** Whether the light could be turned on by touching the sensor. */
    val canMeasure: Boolean
        get() = isRegistered && halState.state !in setOf(State.IDLE, State.DONE)

    override val progress: Flow<HeartRateProgress> = callbackFlow {
        check(listener == null) { "Registered twice" }
        listener = channel
        registrationCount++
        trySend(halState)
        awaitClose {
            listener = null
            if (halState.state != State.DONE && !ignoresDismissal) {
                halState = HeartRateProgress(State.IDLE)
            }
        }
    }

    override val sensorUsers: Flow<Int> = _sensorUsers

    override fun isUidVisible(uid: Int): Flow<Boolean> =
        visibleUids.map { uid in it }.distinctUntilChanged()

    fun send(progress: HeartRateProgress) {
        halState = progress
        listener?.trySend(progress)
    }

    fun send(state: State, error: HeartRateError = HeartRateError.FAILED) =
        send(HeartRateProgress(state, error = error))

    fun noteSensorUser(uid: Int) {
        _sensorUsers.tryEmit(uid)
    }

    fun setVisibleUids(vararg uids: Int) {
        visibleUids.value = uids.toSet()
    }
}
