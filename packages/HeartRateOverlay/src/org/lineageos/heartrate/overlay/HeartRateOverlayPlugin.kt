/*
 * SPDX-FileCopyrightText: The LineageOS Project
 * SPDX-License-Identifier: Apache-2.0
 */

package org.lineageos.heartrate.overlay

import android.content.Context
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.view.View
import com.android.systemui.plugins.OverlayPlugin
import com.android.systemui.plugins.PluginDependency
import com.android.systemui.plugins.annotations.Requirements
import com.android.systemui.plugins.annotations.Requires
import com.android.systemui.plugins.statusbar.StatusBarStateController
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.android.asCoroutineDispatcher
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/** Shows where to hold the finger while an app measures the heart rate. Runs in SystemUI. */
@Requirements(
    Requires(target = OverlayPlugin::class, version = OverlayPlugin.VERSION),
    Requires(target = StatusBarStateController::class, version = StatusBarStateController.VERSION),
)
class HeartRateOverlayPlugin : OverlayPlugin {
    private val mainHandler = Handler(Looper.getMainLooper())
    private val scope: CoroutineScope =
        CoroutineScope(
            SupervisorJob() +
                mainHandler.asCoroutineDispatcher().immediate +
                CoroutineExceptionHandler { _, e -> stop(e) }
        )

    override fun onCreate(hostContext: Context, pluginContext: Context) {
        try {
            start(hostContext, pluginContext.packageName)
        } catch (e: RuntimeException) {
            stop(e)
        }
    }

    override fun onDestroy() {
        scope.cancel()
    }

    override fun setup(statusBar: View?, navBar: View?) {}

    private fun start(context: Context, pluginPackage: String) {
        val source = SystemHeartRateSource(context, mainHandler)
        if (!source.isSupported) {
            Log.w(TAG, "No heart rate progress sensor")
            return
        }
        val fingerprintSensor =
            FingerprintSensorState(
                context,
                mainHandler,
                PluginDependency.get(this, StatusBarStateController::class.java),
            )
        val session =
            HeartRateSession(
                source,
                fingerprintSensor.isForbidden,
                fingerprintSensor.sensorBounds.map { it != null }.distinctUntilChanged(),
                SystemClock::elapsedRealtime,
            )
        val demo = HeartRateDemo(scope, fingerprintSensor.isForbidden, SystemClock::elapsedRealtime)
        val window =
            HeartRateOverlayWindow(
                context,
                pluginPackage,
                combine(session.overlayState, demo.overlayState) { state, demoState ->
                        if (state != HeartRateOverlayState.Hidden) state else demoState
                    }
                    .map { it.toUiModel() }
                    .distinctUntilChanged(),
                fingerprintSensor.sensorBounds,
                onDismiss = {
                    session.dismiss()
                    demo.stop()
                },
            )

        scope.launch { window.run() }
        scope.launch { session.run() }
        if (Build.IS_DEBUGGABLE) {
            scope.launch { HeartRateDemoReceiver(context, demo).run() }
        }
    }

    // Not worth a crash of SystemUI. This also releases the progress sensor, so the HAL can't light
    // up the fingerprint sensor anymore.
    private fun stop(e: Throwable) {
        Log.wtf(TAG, "Failed, no longer showing the overlay", e)
        scope.cancel()
    }

    private companion object {
        const val TAG = "HeartRateOverlay"
    }
}
