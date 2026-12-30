/*
 * SPDX-FileCopyrightText: The LineageOS Project
 * SPDX-License-Identifier: Apache-2.0
 */

package org.lineageos.heartrate.overlay

import android.app.KeyguardManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Rect
import android.hardware.biometrics.AuthenticationStateListener
import android.hardware.biometrics.BiometricManager
import android.hardware.biometrics.BiometricSourceType
import android.hardware.biometrics.events.AuthenticationAcquiredInfo
import android.hardware.biometrics.events.AuthenticationErrorInfo
import android.hardware.biometrics.events.AuthenticationFailedInfo
import android.hardware.biometrics.events.AuthenticationHelpInfo
import android.hardware.biometrics.events.AuthenticationStartedInfo
import android.hardware.biometrics.events.AuthenticationStoppedInfo
import android.hardware.biometrics.events.AuthenticationSucceededInfo
import android.hardware.display.DisplayManager
import android.hardware.fingerprint.FingerprintManager
import android.hardware.fingerprint.FingerprintSensorPropertiesInternal
import android.hardware.fingerprint.IFingerprintAuthenticatorsRegisteredCallback
import android.os.Handler
import android.os.PowerManager
import android.util.DisplayUtils
import android.util.RotationUtils
import android.view.Display
import android.view.DisplayInfo
import com.android.systemui.plugins.statusbar.StatusBarStateController
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.distinctUntilChanged

/** Where the fingerprint sensor is, and what else it's needed for. */
class FingerprintSensorState(
    private val context: Context,
    private val mainHandler: Handler,
    private val statusBarStateController: StatusBarStateController,
) {
    private val biometricManager = context.getSystemService(BiometricManager::class.java)!!
    private val displayManager = context.getSystemService(DisplayManager::class.java)!!
    private val fingerprintManager = context.getSystemService(FingerprintManager::class.java)
    private val keyguardManager = context.getSystemService(KeyguardManager::class.java)!!
    private val powerManager = context.getSystemService(PowerManager::class.java)!!

    private val isKeyguardLocked: Flow<Boolean> =
        callbackFlow {
                val listener = KeyguardManager.KeyguardLockedStateListener { trySend(it) }
                keyguardManager.addKeyguardLockedStateListener(context.mainExecutor, listener)
                trySend(keyguardManager.isKeyguardLocked)
                awaitClose { keyguardManager.removeKeyguardLockedStateListener(listener) }
            }
            .conflate()

    // Changes earlier than the state of the window manager when the device gets locked
    private val isLockscreenOrDozing: Flow<Boolean> =
        callbackFlow {
                fun update() {
                    trySend(
                        statusBarStateController.state != STATE_SHADE ||
                            statusBarStateController.isDozing
                    )
                }
                val listener =
                    object : StatusBarStateController.StateListener {
                        override fun onStateChanged(newState: Int) = update()

                        override fun onDozingChanged(isDozing: Boolean) = update()
                    }
                statusBarStateController.addCallback(listener)
                update()
                awaitClose { statusBarStateController.removeCallback(listener) }
            }
            .conflate()

    private val isInteractive: Flow<Boolean> =
        callbackFlow {
                val receiver =
                    object : BroadcastReceiver() {
                        override fun onReceive(context: Context, intent: Intent) {
                            trySend(powerManager.isInteractive)
                        }
                    }
                val filter = IntentFilter(Intent.ACTION_SCREEN_ON)
                filter.addAction(Intent.ACTION_SCREEN_OFF)
                context.registerReceiver(receiver, filter, Context.RECEIVER_NOT_EXPORTED)
                trySend(powerManager.isInteractive)
                awaitClose { context.unregisterReceiver(receiver) }
            }
            .conflate()

    private val isFingerprintInUse: Flow<Boolean> =
        callbackFlow {
                val listener =
                    object : AuthenticationStateListener.Stub() {
                        override fun onAuthenticationStarted(authInfo: AuthenticationStartedInfo) {
                            if (authInfo.biometricSourceType == BiometricSourceType.FINGERPRINT) {
                                trySend(true)
                            }
                        }

                        override fun onAuthenticationStopped(authInfo: AuthenticationStoppedInfo) {
                            if (authInfo.biometricSourceType == BiometricSourceType.FINGERPRINT) {
                                trySend(false)
                            }
                        }

                        override fun onAuthenticationAcquired(info: AuthenticationAcquiredInfo) {}

                        override fun onAuthenticationError(info: AuthenticationErrorInfo) {}

                        override fun onAuthenticationFailed(info: AuthenticationFailedInfo) {}

                        override fun onAuthenticationHelp(info: AuthenticationHelpInfo) {}

                        override fun onAuthenticationSucceeded(info: AuthenticationSucceededInfo) {}
                    }
                trySend(false)
                biometricManager.registerAuthenticationStateListener(listener)
                awaitClose { biometricManager.unregisterAuthenticationStateListener(listener) }
            }
            .conflate()

    /** Whether the user is, or may be, about to use the fingerprint sensor for something else. */
    val isForbidden: Flow<Boolean> =
        combine(isKeyguardLocked, isLockscreenOrDozing, isInteractive, isFingerprintInUse) {
                isKeyguardLocked,
                isLockscreenOrDozing,
                isInteractive,
                isFingerprintInUse ->
                isKeyguardLocked || isLockscreenOrDozing || !isInteractive || isFingerprintInUse
            }
            .distinctUntilChanged()

    private val sensorProperties: Flow<FingerprintSensorPropertiesInternal?> = callbackFlow {
        trySend(null)
        fingerprintManager?.addAuthenticatorsRegisteredCallback(
            object : IFingerprintAuthenticatorsRegisteredCallback.Stub() {
                override fun onAllAuthenticatorsRegistered(
                    sensors: List<FingerprintSensorPropertiesInternal>
                ) {
                    trySend(sensors.firstOrNull { it.isAnyUdfpsType })
                }
            }
        )
        awaitClose {}
    }

    private val displayInfo: Flow<DisplayInfo> =
        callbackFlow {
                val display = displayManager.getDisplay(Display.DEFAULT_DISPLAY)
                fun update() {
                    DisplayInfo().let { if (display.getDisplayInfo(it)) trySend(it) }
                }
                val listener =
                    object : DisplayManager.DisplayListener {
                        override fun onDisplayChanged(displayId: Int) {
                            if (displayId == Display.DEFAULT_DISPLAY) {
                                update()
                            }
                        }

                        override fun onDisplayAdded(displayId: Int) {}

                        override fun onDisplayRemoved(displayId: Int) {}
                    }
                displayManager.registerDisplayListener(listener, mainHandler)
                update()
                awaitClose { displayManager.unregisterDisplayListener(listener) }
            }
            .conflate()

    /**
     * The sensor in the current rotation and resolution, or null if there is none under the
     * display.
     */
    val sensorBounds: Flow<Rect?> =
        combine(sensorProperties, displayInfo) { sensor, display -> sensor?.boundsOn(display) }
            .distinctUntilChanged()

    private fun FingerprintSensorPropertiesInternal.boundsOn(display: DisplayInfo): Rect? {
        val bounds = location.rect
        if (bounds.isEmpty) {
            return null
        }
        // The location is in pixels of the highest resolution
        val mode = DisplayUtils.getMaximumResolutionDisplayMode(display.supportedModes)
        if (mode != null) {
            val scale =
                DisplayUtils.getPhysicalPixelDisplaySizeRatio(
                    mode.physicalWidth,
                    mode.physicalHeight,
                    display.naturalWidth,
                    display.naturalHeight,
                )
            if (scale.isFinite()) {
                bounds.scale(scale)
            }
        }
        RotationUtils.rotateBounds(
            bounds,
            display.naturalWidth,
            display.naturalHeight,
            display.rotation,
        )
        return bounds
    }

    private companion object {
        /** StatusBarState.SHADE, any other state is the lockscreen. */
        const val STATE_SHADE = 0
    }
}
