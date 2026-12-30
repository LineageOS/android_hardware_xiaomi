/*
 * SPDX-FileCopyrightText: The LineageOS Project
 * SPDX-License-Identifier: Apache-2.0
 */

package org.lineageos.heartrate.overlay

import android.app.ActivityManager
import android.app.ActivityManager.PROCESS_STATE_TOP
import android.app.ActivityManager.UID_OBSERVER_GONE
import android.app.ActivityManager.UID_OBSERVER_PROCSTATE
import android.app.AppOpsManager
import android.app.UidObserver
import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.Handler
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map

interface HeartRateSource {
    /**
     * Updates of the progress sensor, which is only registered while this is collected.
     *
     * The HAL doesn't light up the fingerprint sensor unless this is collected, and ends a running
     * measurement when it no longer is.
     */
    val progress: Flow<HeartRateProgress>

    /** Emits the UID of an app each time it receives a heart rate event. */
    val sensorUsers: Flow<Int>

    /** Whether the app has an activity on the screen. */
    fun isUidVisible(uid: Int): Flow<Boolean>
}

class SystemHeartRateSource(private val context: Context, private val mainHandler: Handler) :
    HeartRateSource {
    private val activityManager = ActivityManager.getService()
    private val appOpsManager = context.getSystemService(AppOpsManager::class.java)!!
    private val sensorManager = context.getSystemService(SensorManager::class.java)!!

    private val sensor: Sensor? =
        sensorManager.getSensorList(Sensor.TYPE_ALL).firstOrNull {
            it.stringType == PROGRESS_SENSOR_TYPE
        }

    /** Whether this device has a heart rate progress sensor. */
    val isSupported: Boolean
        get() = sensor != null

    // Not conflated, as short states like an early lift would get lost
    override val progress: Flow<HeartRateProgress> =
        callbackFlow {
                val listener =
                    object : SensorEventListener {
                        override fun onSensorChanged(event: SensorEvent) {
                            HeartRateProgress.fromSensorValues(
                                    event.values,
                                    TimeUnit.NANOSECONDS.toMillis(event.timestamp),
                                )
                                ?.let { trySend(it) }
                        }

                        override fun onAccuracyChanged(sensor: Sensor, accuracy: Int) {}
                    }
                sensorManager.registerListener(
                    listener,
                    sensor,
                    SensorManager.SENSOR_DELAY_GAME,
                    mainHandler,
                )
                awaitClose { sensorManager.unregisterListener(listener) }
            }
            .flowOn(Dispatchers.Default)

    // SensorService notes the op for every event it delivers, whether or not the bpm is known
    override val sensorUsers: Flow<Int> =
        callbackFlow {
                val listener =
                    AppOpsManager.OnOpNotedListener { _, uid, _, _, _, result ->
                        if (result == AppOpsManager.MODE_ALLOWED) {
                            trySend(uid)
                        }
                    }
                appOpsManager.startWatchingNoted(HEART_RATE_OPS, listener)
                awaitClose { appOpsManager.stopWatchingNoted(listener) }
            }
            .flowOn(Dispatchers.Default)

    // The importance of a UID isn't enough, as it also covers services that are bound by the app on
    // the screen
    override fun isUidVisible(uid: Int): Flow<Boolean> =
        callbackFlow {
                val observer =
                    object : UidObserver() {
                        override fun onUidStateChanged(
                            uid: Int,
                            procState: Int,
                            procStateSeq: Long,
                            capability: Int,
                        ) {
                            trySend(Unit)
                        }

                        override fun onUidGone(uid: Int, disabled: Boolean) {
                            trySend(Unit)
                        }
                    }
                activityManager.registerUidObserverForUids(
                    observer,
                    UID_OBSERVER_PROCSTATE or UID_OBSERVER_GONE,
                    PROCESS_STATE_TOP,
                    context.opPackageName,
                    intArrayOf(uid),
                )
                trySend(Unit)
                awaitClose { activityManager.unregisterUidObserver(observer) }
            }
            .conflate()
            .map {
                activityManager.getUidProcessState(uid, context.opPackageName) == PROCESS_STATE_TOP
            }
            .distinctUntilChanged()
            .flowOn(Dispatchers.Default)

    private companion object {
        const val PROGRESS_SENSOR_TYPE = "org.lineageos.sensor.heart_rate_progress"
        val HEART_RATE_OPS =
            arrayOf(AppOpsManager.OPSTR_READ_HEART_RATE, AppOpsManager.OPSTR_BODY_SENSORS)
    }
}
