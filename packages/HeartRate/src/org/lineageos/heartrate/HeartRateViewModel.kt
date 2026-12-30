/*
 * SPDX-FileCopyrightText: The LineageOS Project
 * SPDX-License-Identifier: Apache-2.0
 */

package org.lineageos.heartrate

import android.app.Application
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.Bundle
import android.os.SystemClock
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider.AndroidViewModelFactory.Companion.APPLICATION_KEY
import androidx.lifecycle.createSavedStateHandle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

class HeartRateViewModel(application: Application, private val savedState: SavedStateHandle) :
    ViewModel(), SensorEventListener {

    enum class Error {
        SENSOR,
        TIMEOUT,
        MEASURE_PERMISSION,
        SAVE_PERMISSION,
        SAVE,
        NO_HEALTH_CONNECT,
    }

    private val sensorManager = application.getSystemService(SensorManager::class.java)
    private val sensor: Sensor? = sensorManager.getDefaultSensor(Sensor.TYPE_HEART_RATE)
    private val writer = HealthConnectWriter(application)

    private var session: HeartRateSession? = null
    private var timeout: Job? = null

    val hasSensor = sensor != null

    /** Null while not measuring. */
    var sessionState by mutableStateOf<HeartRateSession.State?>(null)
        private set

    var measurement by
        mutableStateOf(savedState.get<Bundle>(KEY_MEASUREMENT)?.let(Measurement::fromBundle))
        private set

    var saving by mutableStateOf(false)
        private set

    var error by mutableStateOf<Error?>(null)
        private set

    fun start() {
        if (session != null) {
            return
        }
        error = null
        val newSession = HeartRateSession(SystemClock.elapsedRealtimeNanos())
        if (!sensorManager.registerListener(this, sensor, SensorManager.SENSOR_DELAY_NORMAL)) {
            sensorManager.unregisterListener(this)
            error = Error.SENSOR
            return
        }
        session = newSession
        sessionState = newSession.state
        restartTimeout(newSession)
    }

    fun stop() {
        sensorManager.unregisterListener(this)
        timeout?.cancel()
        timeout = null
        session = null
        sessionState = null
    }

    fun save() {
        val current = measurement ?: return
        if (saving || current.saved) {
            return
        }
        error = null
        saving = true
        writer.save(current) { result ->
            saving = false
            when (result) {
                HealthConnectWriter.Result.SAVED -> updateMeasurement(current.copy(saved = true))
                HealthConnectWriter.Result.UNAVAILABLE -> error = Error.NO_HEALTH_CONNECT
                HealthConnectWriter.Result.PERMISSION_DENIED -> error = Error.SAVE_PERMISSION
                HealthConnectWriter.Result.FAILED -> error = Error.SAVE
            }
        }
    }

    fun showError(newError: Error) {
        error = newError
    }

    fun clearError(oldError: Error) {
        if (error == oldError) {
            error = null
        }
    }

    override fun onSensorChanged(event: SensorEvent) {
        val session = session ?: return
        session.onEvent(event.timestamp, event.values[0], event.accuracy)

        val state = session.state
        if (state is HeartRateSession.State.Done) {
            stop()
            updateMeasurement(Measurement.now(state.bpm))
        } else {
            sessionState = state
            restartTimeout(session)
        }
    }

    override fun onAccuracyChanged(sensor: Sensor, accuracy: Int) {}

    override fun onCleared() = stop()

    private fun updateMeasurement(newMeasurement: Measurement) {
        measurement = newMeasurement
        savedState[KEY_MEASUREMENT] = newMeasurement.toBundle()
    }

    private fun restartTimeout(session: HeartRateSession) {
        timeout?.cancel()
        timeout =
            viewModelScope.launch {
                delay(session.remainingMillis(SystemClock.elapsedRealtimeNanos()))
                stop()
                error = Error.TIMEOUT
            }
    }

    companion object {
        private const val KEY_MEASUREMENT = "measurement"

        val Factory = viewModelFactory {
            initializer {
                HeartRateViewModel(checkNotNull(this[APPLICATION_KEY]), createSavedStateHandle())
            }
        }
    }
}
