/*
 * SPDX-FileCopyrightText: The LineageOS Project
 * SPDX-License-Identifier: Apache-2.0
 */

package org.lineageos.heartrate

import android.content.Context
import android.health.connect.HealthConnectException
import android.health.connect.HealthConnectManager
import android.health.connect.InsertRecordsResponse
import android.health.connect.datatypes.Device
import android.health.connect.datatypes.HeartRateRecord
import android.health.connect.datatypes.Metadata
import android.os.Build
import android.os.OutcomeReceiver
import android.util.Log

class HealthConnectWriter(private val context: Context) {

    enum class Result {
        SAVED,
        UNAVAILABLE,
        PERMISSION_DENIED,
        FAILED,
    }

    /** Saves [measurement] and reports the result on the main thread. */
    fun save(measurement: Measurement, onResult: (Result) -> Unit) {
        val manager = context.getSystemService(HealthConnectManager::class.java)
        if (manager == null) {
            onResult(Result.UNAVAILABLE)
            return
        }

        try {
            manager.insertRecords(
                listOf(measurement.toRecord()),
                context.mainExecutor,
                object : OutcomeReceiver<InsertRecordsResponse, HealthConnectException> {
                    override fun onResult(result: InsertRecordsResponse) = onResult(Result.SAVED)

                    override fun onError(error: HealthConnectException) = onResult(fail(error))
                },
            )
        } catch (e: RuntimeException) {
            onResult(fail(e))
        }
    }

    private fun fail(error: RuntimeException): Result {
        Log.e(TAG, "Failed to save the measurement", error)
        val denied =
            error is SecurityException ||
                (error as? HealthConnectException)?.errorCode ==
                    HealthConnectException.ERROR_SECURITY
        return if (denied) Result.PERMISSION_DENIED else Result.FAILED
    }

    private fun Measurement.toRecord(): HeartRateRecord {
        val metadata =
            Metadata.Builder()
                .setClientRecordId(id)
                .setRecordingMethod(Metadata.RECORDING_METHOD_ACTIVELY_RECORDED)
                .setDevice(
                    Device.Builder()
                        .setManufacturer(Build.MANUFACTURER)
                        .setModel(Build.MODEL)
                        .setType(Device.DEVICE_TYPE_PHONE)
                        .build()
                )
                .build()
        val sample = HeartRateRecord.HeartRateSample(bpm.toLong(), time)
        return HeartRateRecord.Builder(metadata, time, time, listOf(sample))
            .setStartZoneOffset(zoneOffset)
            .setEndZoneOffset(zoneOffset)
            .build()
    }

    companion object {
        private const val TAG = "HealthConnectWriter"
    }
}
