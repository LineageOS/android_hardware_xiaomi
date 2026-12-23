/*
 * SPDX-FileCopyrightText: The LineageOS Project
 * SPDX-License-Identifier: Apache-2.0
 */

package org.lineageos.keyhandler.xiaomi

import android.accessibilityservice.AccessibilityService
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityManager
import android.view.accessibility.AccessibilityNodeInfo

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
        val intent =
            Intent(ACTION_IME_VISIBLE).apply {
                setPackage("android")
                putExtra(EXTRA_VISIBLE, enable)
            }

        sendBroadcast(intent)
    }

    companion object {
        const val ACTION_IME_VISIBLE = "org.lineageos.keyhandler.xiaomi.ACTION_IME_VISIBLE"
        const val EXTRA_VISIBLE = "visible"

        private const val INSTALL_CHECK_INTERVAL_MS = 50L
        private const val MAX_INSTALL_CHECK_ATTEMPTS = 40 // 2 seconds max

        private val mainHandler = Handler(Looper.getMainLooper())
        private var pendingEnableRunnable: Runnable? = null

        fun toggleService(context: Context, enabled: Boolean) {
            val appContext = context.applicationContext ?: context
            val accessibilityManager = appContext.getSystemService(AccessibilityManager::class.java)
            val packageManager = appContext.packageManager

            val component =
                ComponentName(R::class.java.packageName, ImeWatcherService::class.java.name)

            // Cancel any in-flight enable from a rapid connect/disconnect
            pendingEnableRunnable?.let {
                mainHandler.removeCallbacks(it)
                pendingEnableRunnable = null
            }

            if (enabled) {
                packageManager.setComponentEnabledSetting(
                    component,
                    PackageManager.COMPONENT_ENABLED_STATE_ENABLED,
                    PackageManager.DONT_KILL_APP,
                )

                var attempts = 0
                val checkInstalled =
                    object : Runnable {
                        override fun run() {
                            if (accessibilityManager.isServiceInstalled(component)) {
                                pendingEnableRunnable = null
                                setServiceEnabledInSettings(appContext, component, true)
                            } else if (++attempts < MAX_INSTALL_CHECK_ATTEMPTS) {
                                mainHandler.postDelayed(this, INSTALL_CHECK_INTERVAL_MS)
                            } else {
                                pendingEnableRunnable = null
                            }
                        }
                    }

                pendingEnableRunnable = checkInstalled
                checkInstalled.run()
            } else {
                setServiceEnabledInSettings(appContext, component, false)
                packageManager.setComponentEnabledSetting(
                    component,
                    PackageManager.COMPONENT_ENABLED_STATE_DISABLED,
                    PackageManager.DONT_KILL_APP,
                )
            }
        }

        /** Check if a service is installed. */
        private fun AccessibilityManager.isServiceInstalled(component: ComponentName) =
            installedAccessibilityServiceList.any {
                it.componentName == component
            }

        private fun setServiceEnabledInSettings(
            context: Context,
            component: ComponentName,
            enabled: Boolean,
        ) {
            val contentResolver = context.contentResolver

            val serviceId = component.flattenToString()

            val current =
                Settings.Secure.getString(
                        contentResolver,
                        Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES,
                    )
                    .orEmpty()
            val services = current.split(':').filter { it.isNotBlank() }.toMutableSet()

            if (enabled) {
                if (services.add(serviceId)) {
                    Settings.Secure.putString(
                        contentResolver,
                        Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES,
                        services.joinToString(":"),
                    )
                }
                Settings.Secure.putInt(contentResolver, Settings.Secure.ACCESSIBILITY_ENABLED, 1)
            } else {
                if (services.remove(serviceId)) {
                    Settings.Secure.putString(
                        contentResolver,
                        Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES,
                        services.joinToString(":"),
                    )
                }
                if (services.isEmpty()) {
                    Settings.Secure.putInt(
                        contentResolver,
                        Settings.Secure.ACCESSIBILITY_ENABLED,
                        0,
                    )
                }
            }
        }
    }
}
