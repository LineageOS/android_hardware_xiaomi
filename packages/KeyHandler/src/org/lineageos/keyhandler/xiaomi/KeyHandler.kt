/*
 * SPDX-FileCopyrightText: The LineageOS Project
 * SPDX-License-Identifier: Apache-2.0
 */

package org.lineageos.keyhandler.xiaomi

import android.Manifest
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.hardware.input.InputManager
import android.os.UserHandle
import android.view.InputDevice
import android.view.KeyEvent
import com.android.internal.os.DeviceKeyHandler

/** KeyHandler implementation. */
class KeyHandler(private val context: Context) : DeviceKeyHandler {
    // System services
    private val inputManager by lazy { context.getSystemService(InputManager::class.java) }

    // IME visibility state
    @Volatile private var imeVisible = false

    // Xiaomi Pad Keyboard state
    private var isXiaomiPadKeyboardConnected: Boolean? = null
    private var wasEscapeOverridden = false

    // ImeWatcherService broadcast receiver
    private val broadcastReceiver =
        object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                when (intent.action) {
                    ImeWatcherService.ACTION_IME_VISIBLE -> {
                        imeVisible = intent.getBooleanExtra(ImeWatcherService.EXTRA_VISIBLE, false)
                    }
                }
            }
        }

    // Input device listener
    private val inputDeviceListener =
        object : InputManager.InputDeviceListener {
            override fun onInputDeviceAdded(deviceId: Int) = onInputDevicesUpdated()

            override fun onInputDeviceChanged(deviceId: Int) = onInputDevicesUpdated()

            override fun onInputDeviceRemoved(deviceId: Int) = onInputDevicesUpdated()
        }

    init {
        context.registerReceiverAsUser(
            broadcastReceiver,
            UserHandle.ALL,
            IntentFilter(ImeWatcherService.ACTION_IME_VISIBLE),
            Manifest.permission.WRITE_SECURE_SETTINGS,
            null,
            Context.RECEIVER_EXPORTED,
        )

        inputManager.registerInputDeviceListener(inputDeviceListener, null)
        onInputDevicesUpdated()
    }

    override fun handleKeyEvent(event: KeyEvent): KeyEvent? =
        when {
            event.device?.matchesId(xiaomiPadKeyboardDeviceIds) == true ->
                handleXiaomiPadKeyboardKeyEvent(event)

            else -> event
        }

    private fun handleXiaomiPadKeyboardKeyEvent(event: KeyEvent): KeyEvent? {
        if (!imeVisible && !wasEscapeOverridden) {
            return event
        }

        if (event.keyCode != KeyEvent.KEYCODE_ESCAPE) {
            return event
        }

        return when (event.action) {
            KeyEvent.ACTION_DOWN ->
                when (imeVisible) {
                    true -> {
                        wasEscapeOverridden = true

                        inputManager.injectInputEvent(
                            event.withKeyCode(KeyEvent.KEYCODE_GRAVE),
                            InputManager.INJECT_INPUT_EVENT_MODE_ASYNC,
                        )

                        null
                    }

                    false -> event
                }

            KeyEvent.ACTION_UP ->
                when (wasEscapeOverridden) {
                    true -> {
                        wasEscapeOverridden = false

                        inputManager.injectInputEvent(
                            event.withKeyCode(KeyEvent.KEYCODE_GRAVE),
                            InputManager.INJECT_INPUT_EVENT_MODE_ASYNC,
                        )

                        null
                    }

                    false -> event
                }

            else -> event
        }
    }

    private fun onInputDevicesUpdated() {
        var shouldUpdateImeWatcherServiceState = false

        var isXiaomiPadKeyboardConnected = false

        for (deviceId in inputManager.inputDeviceIds) {
            val inputDevice = inputManager.getInputDevice(deviceId) ?: continue

            when {
                inputDevice.matchesId(xiaomiPadKeyboardDeviceIds) -> {
                    isXiaomiPadKeyboardConnected = true
                }
            }
        }

        if (isXiaomiPadKeyboardConnected != this.isXiaomiPadKeyboardConnected) {
            this.isXiaomiPadKeyboardConnected = isXiaomiPadKeyboardConnected
            shouldUpdateImeWatcherServiceState = true
        }

        if (shouldUpdateImeWatcherServiceState) {
            updateImeWatcherServiceState()
        }
    }

    private fun updateImeWatcherServiceState() {
        val enabled = isXiaomiPadKeyboardConnected == true

        ImeWatcherService.toggleService(context, enabled)

        if (!enabled) {
            imeVisible = false
        }
    }

    private fun InputDevice.matchesId(vidToPid: Map<Int, Set<Int>>) =
        vidToPid[vendorId]?.contains(productId) == true

    private fun KeyEvent.withKeyCode(keyCode: Int) =
        KeyEvent(
            downTime,
            eventTime,
            action,
            keyCode,
            repeatCount,
            metaState,
            deviceId,
            scanCode,
            flags,
            source,
        )

    companion object {
        /** Vendor ID to product IDs. */
        private val xiaomiPadKeyboardDeviceIds =
            mapOf(
                0x3206 to
                    setOf( // Hongkong Nano IC Technologies Co., Limited
                        0x3FFC // Xiaomi Pad Keyboard
                    )
            )
    }
}
