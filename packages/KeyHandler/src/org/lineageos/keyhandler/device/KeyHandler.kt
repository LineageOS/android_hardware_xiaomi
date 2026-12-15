/*
 * SPDX-FileCopyrightText: The LineageOS Project
 * SPDX-License-Identifier: Apache-2.0
 */

package org.lineageos.keyhandler.device

import android.Manifest
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.hardware.input.InputManager
import android.os.UserHandle
import android.view.KeyEvent
import com.android.internal.os.DeviceKeyHandler

/**
 * KeyHandler implementation.
 */
class KeyHandler(private val context: Context) : DeviceKeyHandler {
    // System services
    private val inputManager by lazy { context.getSystemService(InputManager::class.java) }

    // Current state
    private var imeVisible = false
    private var wasOverridden = false

    // Accessibility service broadcast receiver
    private val broadcastReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            when (intent.action) {
                ImeWatcherService.ACTION_IME_VISIBLE -> {
                    imeVisible = intent.getBooleanExtra(ImeWatcherService.EXTRA_VISIBLE, false)
                }
            }
        }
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
    }

    override fun handleKeyEvent(event: KeyEvent): KeyEvent? = when {
        xiaomiPadKeyboardDeviceIds[event.device.vendorId]?.contains(
            event.device.productId
        ) == true -> handleXiaomiPadKeyboardKeyEvent(event)

        else -> event
    }

    private fun handleXiaomiPadKeyboardKeyEvent(event: KeyEvent): KeyEvent? {
        if (!imeVisible && !wasOverridden) {
            return event
        }

        if (event.keyCode != KeyEvent.KEYCODE_ESCAPE) {
            return event
        }

        return when (event.action) {
            KeyEvent.ACTION_DOWN -> when (imeVisible) {
                true -> {
                    wasOverridden = true

                    inputManager.injectInputEvent(
                        event.withKeyCode(KeyEvent.KEYCODE_GRAVE),
                        InputManager.INJECT_INPUT_EVENT_MODE_WAIT_FOR_RESULT,
                    )

                    null
                }

                false -> event
            }

            KeyEvent.ACTION_UP -> when (wasOverridden) {
                true -> {
                    wasOverridden = false

                    inputManager.injectInputEvent(
                        event.withKeyCode(KeyEvent.KEYCODE_GRAVE),
                        InputManager.INJECT_INPUT_EVENT_MODE_WAIT_FOR_RESULT,
                    )

                    null
                }

                false -> event
            }

            else -> event
        }
    }

    private fun KeyEvent.withKeyCode(keyCode: Int) = KeyEvent(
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
        /**
         * Vendor ID to product IDs.
         */
        private val xiaomiPadKeyboardDeviceIds = mapOf(
            0x3206 to setOf( // Hongkong Nano IC Technologies Co., Limited
                0x3FFC, // Xiaomi Pad Keyboard
            ),
        )
    }
}
