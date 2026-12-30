/*
 * SPDX-FileCopyrightText: The LineageOS Project
 * SPDX-License-Identifier: Apache-2.0
 */

package org.lineageos.heartrate.overlay

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.util.Log
import kotlinx.coroutines.awaitCancellation

/**
 * Controls the demo from a shell, for example with
 *
 * `adb shell am broadcast -a org.lineageos.heartrate.overlay.DEMO --ei bpm 60 --es error lift`
 *
 * The other options are `--ez no_bpm true`, `--ez no_pulse true` and `--ez no_finger true`, and
 * `--ez stop true` to stop it. The errors are lift, signal, busy and failed.
 */
class HeartRateDemoReceiver(private val context: Context, private val demo: HeartRateDemo) :
    BroadcastReceiver() {

    suspend fun run(): Nothing {
        context.registerReceiver(
            this,
            IntentFilter(ACTION),
            android.Manifest.permission.DUMP,
            null,
            Context.RECEIVER_EXPORTED,
        )
        try {
            awaitCancellation()
        } finally {
            context.unregisterReceiver(this)
        }
    }

    override fun onReceive(context: Context, intent: Intent) {
        if (intent.getBooleanExtra("stop", false)) {
            demo.stop()
            return
        }
        val error = intent.getStringExtra("error")
        if (error != null && error !in ERRORS) {
            Log.w(TAG, "Unknown error $error, use one of ${ERRORS.keys}")
            return
        }
        demo.play(
            HeartRateDemo.Script(
                bpm = intent.getIntExtra("bpm", DEFAULT_BPM).coerceIn(BPM_RANGE),
                error = ERRORS[error],
                hasBpm = !intent.getBooleanExtra("no_bpm", false),
                hasPulse = !intent.getBooleanExtra("no_pulse", false),
                neverTouched = intent.getBooleanExtra("no_finger", false),
            )
        )
    }

    private companion object {
        const val TAG = "HeartRateDemo"
        const val ACTION = "org.lineageos.heartrate.overlay.DEMO"
        const val DEFAULT_BPM = 72
        val BPM_RANGE = 30..220
        val ERRORS =
            mapOf(
                "lift" to HeartRateError.FINGER_LIFTED,
                "signal" to HeartRateError.BAD_SIGNAL,
                "busy" to HeartRateError.BUSY,
                "failed" to HeartRateError.FAILED,
            )
    }
}
