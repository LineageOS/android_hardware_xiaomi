/*
 * SPDX-FileCopyrightText: The LineageOS Project
 * SPDX-License-Identifier: Apache-2.0
 */

package org.lineageos.keyhandler.device

import android.accessibilityservice.AccessibilityService
import android.content.Intent
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import java.io.File

/**
 * Accessibility service that watches for IME visibility changes and broadcasts them using intents.
 */
class ImeWatcherService : AccessibilityService() {
    private var lastImeVisibleState: Boolean? = null

    override fun onServiceConnected() {
        updateImeVisibleState()
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        updateImeVisibleState()
    }

    override fun onInterrupt() {
        // No-op
    }

    override fun onDestroy() {
        sendImeVisibleState(false)

        super.onDestroy()
    }

    private fun updateImeVisibleState() {
        val focusedNode = findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
        val isImeVisible = focusedNode?.isEditable == true
        if (isImeVisible != lastImeVisibleState) {
            lastImeVisibleState = isImeVisible
            sendImeVisibleState(isImeVisible)
        }
    }

    private fun sendImeVisibleState(enable: Boolean) {
        val intent = Intent(ACTION_IME_VISIBLE).apply {
            setPackage("android")
            putExtra(EXTRA_VISIBLE, enable)
        }

        sendBroadcast(intent)
    }

    companion object {
        const val ACTION_IME_VISIBLE = "org.lineageos.keyhandler.device.ACTION_IME_VISIBLE"
        const val EXTRA_VISIBLE = "visible"
    }
}
