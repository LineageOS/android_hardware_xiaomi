/*
 * SPDX-FileCopyrightText: The LineageOS Project
 * SPDX-License-Identifier: Apache-2.0
 */

package org.lineageos.remotebuttons.remote

import android.util.Log
import java.util.UUID

/**
 * What a remote reports about itself through the standard Device Information and Battery services.
 * Any value the remote does not expose is null.
 */
data class RemoteInfo(val model: String?, val firmware: String?, val battery: Int?) {

    companion object {
        private const val TAG = "RemoteInfo"

        private val DEVICE_INFORMATION = uuid16(0x180a)
        private val MODEL_NUMBER = uuid16(0x2a24)
        // Xiaomi remotes put their firmware version here, e.g. "d.7.0.9", while the firmware
        // revision characteristic holds a placeholder.
        private val SOFTWARE_REVISION = uuid16(0x2a28)
        private val PNP_ID = uuid16(0x2a50)
        private val BATTERY = uuid16(0x180f)
        private val BATTERY_LEVEL = uuid16(0x2a19)

        /** Reads what [session]'s remote exposes. Nothing is written to it. */
        suspend fun read(session: GattSession): RemoteInfo {
            fun ByteArray.text() = toString(Charsets.UTF_8).trim('\u0000', ' ').ifEmpty { null }

            return RemoteInfo(
                model = value(session, DEVICE_INFORMATION, MODEL_NUMBER)?.text(),
                firmware = value(session, DEVICE_INFORMATION, SOFTWARE_REVISION)?.text(),
                battery =
                    value(session, BATTERY, BATTERY_LEVEL)?.firstOrNull()?.toInt()?.and(0xff),
            )
        }

        /** The vendor ID from [session]'s remote's PnP ID, or null if it has none. */
        suspend fun vendorId(session: GattSession): Int? {
            // [source u8][vendor u16 LE][product u16 LE][version u16 LE]
            val pnp = value(session, DEVICE_INFORMATION, PNP_ID) ?: return null
            if (pnp.size < 3) return null
            return (pnp[1].toInt() and 0xff) or ((pnp[2].toInt() and 0xff) shl 8)
        }

        private suspend fun value(
            session: GattSession,
            service: UUID,
            characteristic: UUID,
        ): ByteArray? {
            val c = session.service(service)?.getCharacteristic(characteristic) ?: return null
            return runCatching { session.read(c) }
                .onFailure { Log.w(TAG, "Cannot read $characteristic", it) }
                .getOrNull()
        }

        private fun uuid16(id: Int): UUID =
            UUID.fromString("%08x-0000-1000-8000-00805f9b34fb".format(id))
    }
}
