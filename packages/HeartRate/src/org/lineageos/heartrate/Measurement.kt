/*
 * SPDX-FileCopyrightText: The LineageOS Project
 * SPDX-License-Identifier: Apache-2.0
 */

package org.lineageos.heartrate

import android.os.Bundle
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset
import java.util.UUID

/** A final result. [id] is the client record ID, so Health Connect stores it only once. */
data class Measurement(
    val bpm: Int,
    val time: Instant,
    val zoneOffset: ZoneOffset,
    val id: String,
    val saved: Boolean = false,
) {
    fun toBundle() =
        Bundle().apply {
            putInt(KEY_BPM, bpm)
            putLong(KEY_TIME, time.toEpochMilli())
            putInt(KEY_ZONE_OFFSET, zoneOffset.totalSeconds)
            putString(KEY_ID, id)
            putBoolean(KEY_SAVED, saved)
        }

    companion object {
        private const val KEY_BPM = "bpm"
        private const val KEY_TIME = "time"
        private const val KEY_ZONE_OFFSET = "zone_offset"
        private const val KEY_ID = "id"
        private const val KEY_SAVED = "saved"

        fun now(bpm: Int): Measurement {
            val time = Instant.ofEpochMilli(System.currentTimeMillis())
            return Measurement(
                bpm = bpm,
                time = time,
                zoneOffset = ZoneId.systemDefault().rules.getOffset(time),
                id = UUID.randomUUID().toString(),
            )
        }

        fun fromBundle(bundle: Bundle) =
            Measurement(
                bpm = bundle.getInt(KEY_BPM),
                time = Instant.ofEpochMilli(bundle.getLong(KEY_TIME)),
                zoneOffset = ZoneOffset.ofTotalSeconds(bundle.getInt(KEY_ZONE_OFFSET)),
                id = bundle.getString(KEY_ID)!!,
                saved = bundle.getBoolean(KEY_SAVED),
            )
    }
}
