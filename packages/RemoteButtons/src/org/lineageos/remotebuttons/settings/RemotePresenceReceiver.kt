/*
 * SPDX-FileCopyrightText: The LineageOS Project
 * SPDX-License-Identifier: Apache-2.0
 */

package org.lineageos.remotebuttons.settings

import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.lineageos.remotebuttons.remote.GattSession
import org.lineageos.remotebuttons.remote.xiaomi.XiaomiRemoteInfo
import org.lineageos.remotebuttons.remote.xiaomi.XiaomiRemoteProgrammer

/**
 * Keeps [RemoteRegistry] up to date: a Bluetooth LE device is checked for the infrared service the
 * first time it connects, and remembered until it is unpaired. A Xiaomi remote's firmware version
 * is published then too, see [XiaomiRemoteInfo].
 *
 * Bond state changes are not delivered to manifest receivers, but unpairing first disconnects the
 * device, so remembered devices that are no longer bonded are dropped shortly after a disconnect.
 */
@SuppressLint("MissingPermission")
class RemotePresenceReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        val appContext = context.applicationContext
        val device =
            intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE, BluetoothDevice::class.java)
        when (intent.action) {
            BluetoothDevice.ACTION_ACL_CONNECTED -> {
                if (device == null || device.type == BluetoothDevice.DEVICE_TYPE_CLASSIC) return
                if (device.address in RemoteRegistry.devices(appContext)) return
                val pending = goAsync()
                CoroutineScope(Dispatchers.IO).launch {
                    try {
                        check(appContext, device)
                    } finally {
                        pending.finish()
                    }
                }
            }

            BluetoothDevice.ACTION_ACL_DISCONNECTED -> {
                if (device == null || device.address !in RemoteRegistry.devices(appContext)) return
                val pending = goAsync()
                CoroutineScope(Dispatchers.IO).launch {
                    try {
                        // The bond is removed just after the link goes down.
                        delay(UNPAIR_DELAY_MS)
                        forgetUnpaired(appContext)
                    } finally {
                        pending.finish()
                    }
                }
            }

            // Also catches remotes unpaired while this receiver could not hear about it.
            Intent.ACTION_BOOT_COMPLETED -> forgetUnpaired(appContext)
        }
    }

    private suspend fun check(context: Context, device: BluetoothDevice) {
        runCatching {
                GattSession.open(context, device).use { session ->
                    RemoteRegistry.add(
                        context,
                        device.address,
                        XiaomiRemoteProgrammer.supports(session),
                    )
                    XiaomiRemoteInfo.publish(session, device)
                }
            }
            .onFailure { Log.w(TAG, "Cannot check ${device.address}", it) }
    }

    private fun forgetUnpaired(context: Context) {
        val bonded =
            context
                .getSystemService(BluetoothManager::class.java)
                .adapter
                ?.bondedDevices
                ?.map { it.address }
                .orEmpty()
        RemoteRegistry.retain(context, bonded)
    }

    private companion object {
        const val TAG = "RemotePresence"
        const val UNPAIR_DELAY_MS = 3_000L
    }
}
