/*
 * SPDX-FileCopyrightText: The LineageOS Project
 * SPDX-License-Identifier: Apache-2.0
 */

package org.lineageos.remotebuttons.remote.xiaomi

import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.util.Log
import java.util.UUID
import org.lineageos.remotebuttons.remote.GattSession

/**
 * Publishes a Xiaomi remote's model and firmware version as its Bluetooth metadata, which TV
 * Settings shows on the device's page. The remotes report their firmware version as the Device
 * Information service's software revision, e.g. "d.7.0.9", while its firmware revision holds a
 * placeholder.
 */
@SuppressLint("MissingPermission")
object XiaomiRemoteInfo {
    private const val TAG = "XiaomiRemoteInfo"

    private val DEVICE_INFORMATION = UUID.fromString("0000180a-0000-1000-8000-00805f9b34fb")
    private val MODEL_NUMBER = UUID.fromString("00002a24-0000-1000-8000-00805f9b34fb")
    private val SOFTWARE_REVISION = UUID.fromString("00002a28-0000-1000-8000-00805f9b34fb")
    private val PNP_ID = UUID.fromString("00002a50-0000-1000-8000-00805f9b34fb")

    // Vendor ID in the remotes' PnP ID, and their names as a fallback
    private const val XIAOMI_VENDOR_ID = 0x2717
    private val XIAOMI_NAMES = setOf("Xiaomi RC", "MI RC")

    /**
     * Publishes the model and firmware version of [session]'s [device], if it is a Xiaomi remote.
     */
    suspend fun publish(session: GattSession, device: BluetoothDevice) {
        val xiaomi =
            vendorId(session)?.let { it == XIAOMI_VENDOR_ID } ?: (device.name in XIAOMI_NAMES)
        if (!xiaomi) return
        publish(session, device, MODEL_NUMBER, BluetoothDevice.METADATA_MODEL_NAME)
        publish(session, device, SOFTWARE_REVISION, BluetoothDevice.METADATA_SOFTWARE_VERSION)
    }

    private suspend fun publish(
        session: GattSession,
        device: BluetoothDevice,
        characteristic: UUID,
        key: Int,
    ) {
        val value = read(session, characteristic)?.toString(Charsets.UTF_8)?.trim('\u0000', ' ')
        if (value.isNullOrEmpty()) return
        if (!device.setMetadata(key, value.toByteArray())) {
            Log.w(TAG, "Cannot publish metadata $key of ${device.address}")
        }
    }

    private suspend fun vendorId(session: GattSession): Int? {
        // [source u8][vendor u16 LE][product u16 LE][version u16 LE]
        val pnp = read(session, PNP_ID) ?: return null
        if (pnp.size < 3) return null
        return (pnp[1].toInt() and 0xff) or ((pnp[2].toInt() and 0xff) shl 8)
    }

    private suspend fun read(session: GattSession, characteristic: UUID): ByteArray? {
        val c =
            session.service(DEVICE_INFORMATION)?.getCharacteristic(characteristic) ?: return null
        return runCatching { session.read(c) }
            .onFailure { Log.w(TAG, "Cannot read $characteristic", it) }
            .getOrNull()
    }
}
