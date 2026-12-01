/*
 * SPDX-FileCopyrightText: The LineageOS Project
 * SPDX-License-Identifier: Apache-2.0
 */

package org.lineageos.remotebuttons

import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothClass
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.hardware.input.InputManager
import android.os.ParcelUuid
import android.provider.Settings
import android.util.Log
import android.view.InputDevice
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Opens TV Settings' pairing screen when nothing can control the box anymore, e.g. after its only
 * remote was unpaired or Bluetooth was turned off: Some boxes, like the Xiaomi TV Box S 2nd Gen,
 * have only one USB port, which can operate either in host mode (for USB peripherals such as a
 * keyboard) or device mode (for ADB), but not both simultaneously. Therefore, USB peripherals
 * cannot be used while ADB is active. Without pre-authorized ADB access, there is no way to regain
 * control without a working remote.
 *
 * Checked shortly after boot and after a Bluetooth device disconnects (unpairing first disconnects
 * it, and so does turning Bluetooth off), once setup is complete: the screen is opened when no
 * paired Bluetooth input device is left and no keyboard or D-pad is plugged in. It turns Bluetooth
 * back on itself.
 */
@SuppressLint("MissingPermission")
class PairingPromptReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        val appContext = context.applicationContext
        val boot =
            when (intent.action) {
                Intent.ACTION_BOOT_COMPLETED -> true
                BluetoothDevice.ACTION_ACL_DISCONNECTED -> false
                else -> return
            }
        val pending = goAsync()
        CoroutineScope(Dispatchers.Default).launch {
            try {
                if (boot) {
                    // Bluetooth may still be turning on.
                    withTimeoutOrNull(BOOT_WAIT_MS) {
                        while (adapter(appContext)?.isEnabled != true) delay(POLL_MS)
                    }
                }
                // Lets a remote being re-paired replace its old bond first.
                delay(CHECK_DELAY_MS)
                if (!canBeControlled(appContext)) prompt(appContext)
            } finally {
                pending.finish()
            }
        }
    }

    private fun canBeControlled(context: Context): Boolean {
        if (Settings.Secure.getInt(context.contentResolver, TV_USER_SETUP_COMPLETE, 0) == 0) {
            // The setup wizard pairs a remote itself.
            return true
        }
        val adapter = adapter(context)
        val hasRemote =
            adapter?.isEnabled == true && adapter.bondedDevices.orEmpty().any(::isInputDevice)
        return hasRemote || hasWiredInputDevice(context)
    }

    private fun isInputDevice(device: BluetoothDevice): Boolean =
        device.uuids.orEmpty().any { it == HID || it == HOGP } ||
            device.bluetoothClass?.majorDeviceClass == BluetoothClass.Device.Major.PERIPHERAL

    // E.g. a USB keyboard, mouse or gamepad. The box's infrared receiver is not external.
    private fun hasWiredInputDevice(context: Context): Boolean {
        val inputManager = context.getSystemService(InputManager::class.java)
        return inputManager.inputDeviceIds.any { id ->
            val device = inputManager.getInputDevice(id) ?: return@any false
            device.isExternal &&
                !device.isVirtual &&
                !isGoogleVirtualRemote(device) &&
                (device.supportsSource(InputDevice.SOURCE_DPAD) ||
                    device.supportsSource(InputDevice.SOURCE_MOUSE) ||
                    device.keyboardType == InputDevice.KEYBOARD_TYPE_ALPHABETIC)
        }
    }

    // Created by Google's TV remote service for the phone app remote, whether or not a phone is
    // connected, and marked as external by its idc file.
    private fun isGoogleVirtualRemote(device: InputDevice): Boolean =
        device.vendorId == GOOGLE_VENDOR_ID && device.productId == VIRTUAL_REMOTE_PRODUCT_ID

    private fun prompt(context: Context) {
        Log.i(TAG, "No remote left, opening the pairing screen")
        val intent =
            Intent(ACTION_CONNECT_INPUT)
                .putExtra(EXTRA_NO_INPUT_MODE, true)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        runCatching { context.startActivity(intent) }
            .onFailure { Log.w(TAG, "Cannot open the pairing screen", it) }
    }

    private fun adapter(context: Context): BluetoothAdapter? =
        context.getSystemService(BluetoothManager::class.java).adapter

    private companion object {
        const val TAG = "PairingPrompt"

        // TV Settings' pairing screen, as used by the setup wizard. Pairs the first remote found
        // on its own, as nothing can select it.
        const val ACTION_CONNECT_INPUT = "com.google.android.intent.action.CONNECT_INPUT"
        const val EXTRA_NO_INPUT_MODE = "no_input_mode"

        // Settings.Secure.TV_USER_SETUP_COMPLETE, hidden
        const val TV_USER_SETUP_COMPLETE = "tv_user_setup_complete"

        val HID: ParcelUuid = ParcelUuid.fromString("00001124-0000-1000-8000-00805f9b34fb")
        val HOGP: ParcelUuid = ParcelUuid.fromString("00001812-0000-1000-8000-00805f9b34fb")

        const val GOOGLE_VENDOR_ID = 0x18d1
        const val VIRTUAL_REMOTE_PRODUCT_ID = 0x0100

        const val BOOT_WAIT_MS = 20_000L
        const val POLL_MS = 1_000L
        const val CHECK_DELAY_MS = 5_000L
    }
}
