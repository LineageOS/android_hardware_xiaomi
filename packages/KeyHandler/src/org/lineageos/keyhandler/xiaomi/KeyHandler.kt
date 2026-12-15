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
import android.os.SystemClock
import android.os.UserHandle
import android.view.InputDevice
import android.view.KeyCharacterMap
import android.view.KeyEvent
import android.view.ViewConfiguration
import com.android.internal.os.DeviceKeyHandler
import kotlinx.coroutines.Job
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/** KeyHandler implementation. */
class KeyHandler(private val context: Context) : DeviceKeyHandler {
    private data class ResolvedKey(val keyCode: Int, val metaState: Int)

    // System services
    private val inputManager by lazy { context.getSystemService(InputManager::class.java) }

    // Coroutine scope
    private val coroutineScope = MainScope()

    // IME visibility state
    @Volatile private var imeVisible = false

    // Xiaomi Pad Keyboard state
    private var isXiaomiPadKeyboardConnected: Boolean? = null
    private var overriddenEscapeKey: ResolvedKey? = null
    private val repeatLock = Any()
    private var repeatJob: Job? = null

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
        if (event.keyCode != KeyEvent.KEYCODE_ESCAPE) {
            // Stop the repeat job if the user presses any other key while the escape key is being
            // repeated
            if (event.action == KeyEvent.ACTION_DOWN) {
                synchronized(repeatLock) {
                    repeatJob?.cancel()
                    repeatJob = null
                }
            }

            return event
        }

        return when (event.action) {
            KeyEvent.ACTION_DOWN ->
                when (imeVisible) {
                    true -> {
                        val resolved = event.resolveVirtualKeyForLocation(KeyEvent.KEYCODE_GRAVE)

                        synchronized(repeatLock) {
                            overriddenEscapeKey = resolved

                            val graveKeyEvent =
                                event.copy(
                                    keyCode = resolved.keyCode,
                                    metaState = resolved.metaState,
                                    deviceId = KeyCharacterMap.VIRTUAL_KEYBOARD,
                                    scanCode = 0,
                                )

                            inputManager.injectInputEvent(
                                graveKeyEvent,
                                InputManager.INJECT_INPUT_EVENT_MODE_ASYNC,
                            )

                            repeatJob?.cancel()
                            repeatJob =
                                coroutineScope.launch {
                                    var repeatCount = event.repeatCount

                                    delay(ViewConfiguration.getKeyRepeatTimeout().toLong())

                                    while (isActive) {
                                        synchronized(repeatLock) {
                                            val key = overriddenEscapeKey ?: return@launch

                                            inputManager.injectInputEvent(
                                                graveKeyEvent.copy(
                                                    eventTime = SystemClock.uptimeMillis(),
                                                    keyCode = key.keyCode,
                                                    repeatCount = ++repeatCount,
                                                    metaState = key.metaState,
                                                    deviceId = KeyCharacterMap.VIRTUAL_KEYBOARD,
                                                    scanCode = 0,
                                                ),
                                                InputManager.INJECT_INPUT_EVENT_MODE_ASYNC,
                                            )
                                        }

                                        delay(ViewConfiguration.getKeyRepeatDelay().toLong())
                                    }
                                }
                        }

                        null
                    }

                    false -> event
                }

            KeyEvent.ACTION_UP -> {
                val resolved =
                    synchronized(repeatLock) {
                        overriddenEscapeKey?.also {
                            repeatJob?.cancel()
                            repeatJob = null
                            overriddenEscapeKey = null
                        }
                    } ?: return event

                inputManager.injectInputEvent(
                    event.copy(
                        keyCode = resolved.keyCode,
                        metaState = resolved.metaState,
                        deviceId = KeyCharacterMap.VIRTUAL_KEYBOARD,
                        scanCode = 0,
                    ),
                    InputManager.INJECT_INPUT_EVENT_MODE_ASYNC,
                )

                null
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

            // Stop the repeat job if the keyboard is disconnected while the escape key is being
            // repeated
            synchronized(repeatLock) {
                repeatJob?.cancel()
                repeatJob = null
                overriddenEscapeKey = null
            }
        }
    }

    private fun InputDevice.matchesId(vidToPid: Map<Int, Set<Int>>) =
        vidToPid[vendorId]?.contains(productId) == true

    private fun KeyEvent.resolveVirtualKeyForLocation(locationKeyCode: Int) =
        device
            ?.keyCharacterMap
            ?.get(locationKeyCode, metaState)
            ?.takeIf { it != 0 && (it and KeyCharacterMap.COMBINING_ACCENT) == 0 }
            ?.let { character ->
                val virtualKcm = KeyCharacterMap.load(KeyCharacterMap.VIRTUAL_KEYBOARD)

                virtualKcm
                    .getEvents(charArrayOf(character.toChar()))
                    ?.firstOrNull {
                        it.action == KeyEvent.ACTION_DOWN && !KeyEvent.isModifierKey(it.keyCode)
                    }
                    ?.let { event ->
                        ResolvedKey(keyCode = event.keyCode, metaState = event.metaState)
                    }
            } ?: ResolvedKey(keyCode = locationKeyCode, metaState = metaState)

    private fun KeyEvent.copy(
        downTime: Long = this.downTime,
        eventTime: Long = this.eventTime,
        action: Int = this.action,
        keyCode: Int = this.keyCode,
        repeatCount: Int = this.repeatCount,
        metaState: Int = this.metaState,
        deviceId: Int = this.deviceId,
        scanCode: Int = this.scanCode,
        flags: Int = this.flags,
        source: Int = this.source,
    ) =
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
