/*
 * SPDX-FileCopyrightText: The LineageOS Project
 * SPDX-License-Identifier: Apache-2.0
 */

package org.lineageos.heartrate.overlay

import android.content.ComponentCallbacks
import android.content.Context
import android.content.pm.ActivityInfo
import android.content.res.Configuration
import android.graphics.PixelFormat
import android.graphics.Rect
import android.view.ContextThemeWrapper
import android.view.LayoutInflater
import android.view.WindowManager
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/** Adds and removes the window of the overlay. */
class HeartRateOverlayWindow(
    private val hostContext: Context,
    private val pluginPackage: String,
    private val uiModel: Flow<HeartRateOverlayUiModel?>,
    private val sensorBounds: Flow<Rect?>,
    private val onDismiss: () -> Unit,
) {
    private val windowManager = hostContext.getSystemService(WindowManager::class.java)!!

    private val configuration: Flow<Configuration> = callbackFlow {
        val callbacks =
            object : ComponentCallbacks {
                override fun onConfigurationChanged(newConfig: Configuration) {
                    trySend(Configuration(newConfig))
                }

                @Deprecated("Deprecated in Java") override fun onLowMemory() {}
            }
        hostContext.registerComponentCallbacks(callbacks)
        trySend(Configuration(hostContext.resources.configuration))
        awaitClose { hostContext.unregisterComponentCallbacks(callbacks) }
    }
        .conflate()

    /** Shows the overlay whenever there is something to show. Never returns. */
    suspend fun run() {
        uiModel
            .map { it != null }
            .distinctUntilChanged()
            .collectLatest { isShowing ->
                if (isShowing) {
                    // Inflate the view again if its colors or sizes change
                    configuration
                        .distinctUntilChanged { old, new ->
                            old.diff(new) and RECREATE_CHANGES == 0
                        }
                        .collectLatest { show() }
                }
            }
    }

    private suspend fun show() {
        val view =
            LayoutInflater.from(createViewContext())
                .inflate(R.layout.heart_rate_overlay, null, false) as HeartRateOverlayView
        view.onDismiss = onDismiss
        // Nothing is shown while there is no sensor
        val bounds = sensorBounds.filterNotNull()
        view.sensorBounds = bounds.first()
        windowManager.addView(view, createLayoutParams())
        try {
            coroutineScope {
                launch { bounds.collect { view.sensorBounds = it } }
                launch { uiModel.filterNotNull().collect { view.render(it) } }
            }
        } finally {
            windowManager.removeView(view)
        }
    }

    // The context of the plugin keeps the system colors from when it was loaded
    private fun createViewContext(): Context {
        val appInfo = hostContext.packageManager.getApplicationInfo(pluginPackage, 0)
        return object :
            ContextThemeWrapper(
                hostContext.createApplicationContext(appInfo, 0),
                android.R.style.Theme_DeviceDefault_DayNight,
            ) {
            override fun getClassLoader() = HeartRateOverlayView::class.java.classLoader
        }
    }

    private fun createLayoutParams() =
        WindowManager.LayoutParams(
                WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.MATCH_PARENT,
                // Below the navigation bar, so that it can still be used to leave the app
                WindowManager.LayoutParams.TYPE_STATUS_BAR_SUB_PANEL,
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                    WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED or
                    // Holding the finger still doesn't count as user activity
                    WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON,
                PixelFormat.TRANSLUCENT,
            )
            .apply {
                title = "HeartRateOverlay"
                // Avoid announcing the window title
                accessibilityTitle = " "
                fitInsetsTypes = 0
                layoutInDisplayCutoutMode =
                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
                // The target has to stay at the sensor
                privateFlags =
                    privateFlags or
                        WindowManager.LayoutParams.PRIVATE_FLAG_EXCLUDE_FROM_SCREEN_MAGNIFICATION or
                        WindowManager.LayoutParams.PRIVATE_FLAG_TRUSTED_OVERLAY or
                        WindowManager.LayoutParams.SYSTEM_FLAG_SHOW_FOR_ALL_USERS
                // Has to be from the framework, as the system looks for others in SystemUI
                windowAnimations = android.R.style.Animation_Toast
            }

    private companion object {
        const val RECREATE_CHANGES =
            ActivityInfo.CONFIG_UI_MODE or
                ActivityInfo.CONFIG_FONT_SCALE or
                ActivityInfo.CONFIG_DENSITY or
                ActivityInfo.CONFIG_LOCALE or
                ActivityInfo.CONFIG_LAYOUT_DIRECTION or
                ActivityInfo.CONFIG_ASSETS_PATHS
    }
}
