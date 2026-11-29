/*
 * SPDX-FileCopyrightText: The LineageOS Project
 * SPDX-License-Identifier: Apache-2.0
 */

package org.lineageos.remotebuttons.settings

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothManager
import android.content.Context
import android.net.Uri
import android.os.SystemClock
import android.util.Log
import androidx.slice.Slice
import androidx.slice.SliceProvider
import com.android.tv.twopanelsettings.slices.builders.PreferenceSliceBuilder
import com.android.tv.twopanelsettings.slices.builders.PreferenceSliceBuilder.RowBuilder
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import org.lineageos.remotebuttons.R
import org.lineageos.remotebuttons.remote.GattSession
import org.lineageos.remotebuttons.remote.RemoteInfo

/**
 * The "Remote control settings" page of TV Settings > Remotes & Accessories: the remote's model,
 * firmware version and battery level.
 *
 * TV Settings shows the entry when its `bluetooth_official_remote_entry_slice_uri` string points at
 * this provider (set with a resource overlay in the device tree), and hides it while the provider is
 * disabled, see [RemoteRegistry]. The values are read over Bluetooth in the background and
 * the slice is refreshed once they are in, so binding never waits for the remote.
 */
@SuppressLint("MissingPermission")
class RemoteInfoSliceProvider : SliceProvider(Manifest.permission.WRITE_SECURE_SETTINGS) {

    private sealed interface State {
        data object Reading : State

        data object Unavailable : State

        data class Read(val address: String, val info: RemoteInfo) : State
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    @Volatile private var state: State = State.Reading
    @Volatile private var refreshing = false
    @Volatile private var lastRefresh = 0L

    override fun onCreateSliceProvider() = true

    override fun onBindSlice(sliceUri: Uri): Slice? {
        val context = context ?: return null
        if (sliceUri.path != PATH_MAIN) return null
        refreshIfStale(context, sliceUri)
        return mainSlice(context, sliceUri, state)
    }

    private fun refreshIfStale(context: Context, sliceUri: Uri) {
        val now = SystemClock.elapsedRealtime()
        if (refreshing || (lastRefresh != 0L && now - lastRefresh < MAX_AGE_MS)) return
        refreshing = true
        scope.launch {
            state =
                runCatching { read(context) }
                    .onFailure { Log.w(TAG, "Cannot read the remote", it) }
                    .getOrNull() ?: State.Unavailable
            lastRefresh = SystemClock.elapsedRealtime()
            refreshing = false
            context.contentResolver.notifyChange(sliceUri, null)
        }
    }

    /** Reads the first paired Xiaomi remote, with or without infrared. */
    private suspend fun read(context: Context): State? {
        val remotes = RemoteRegistry.remotes(context)
        val device =
            context
                .getSystemService(BluetoothManager::class.java)
                .adapter
                ?.bondedDevices
                ?.firstOrNull { it.address in remotes } ?: return null
        return GattSession.open(context, device).use {
            State.Read(device.address, RemoteInfo.read(it))
        }
    }

    private fun mainSlice(context: Context, sliceUri: Uri, state: State): Slice {
        val builder =
            PreferenceSliceBuilder(context, sliceUri)
                .addScreenTitle(RowBuilder().setTitle(context.getString(R.string.remote_title)))
        fun info(key: String, title: Int, value: String) =
            builder.addPreference(
                RowBuilder()
                    .setKey(key)
                    .setTitle(context.getString(title))
                    .setSubtitle(value)
                    .setSelectable(false)
            )

        when (state) {
            State.Reading ->
                builder.addPreference(
                    RowBuilder()
                        .setKey(KEY_STATUS)
                        .setTitle(context.getString(R.string.remote_reading))
                        .setSelectable(false)
                )

            State.Unavailable ->
                builder.addPreference(
                    RowBuilder()
                        .setKey(KEY_STATUS)
                        .setTitle(context.getString(R.string.remote_unavailable))
                        .setSubtitle(context.getString(R.string.remote_unavailable_summary))
                        .setSelectable(false)
                )

            is State.Read -> {
                val unknown = context.getString(R.string.remote_unknown)
                info(KEY_MODEL, R.string.remote_model, state.info.model ?: unknown)
                info(KEY_FIRMWARE, R.string.remote_firmware, state.info.firmware ?: unknown)
                info(
                    KEY_BATTERY,
                    R.string.remote_battery,
                    state.info.battery?.let { context.getString(R.string.remote_battery_level, it) }
                        ?: unknown,
                )
                info(KEY_ADDRESS, R.string.remote_address, state.address)
            }
        }
        return builder.build()
    }

    private companion object {
        const val TAG = "RemoteInfoSlice"
        const val PATH_MAIN = "/remote"
        const val MAX_AGE_MS = 60_000L

        const val KEY_STATUS = "status"
        const val KEY_MODEL = "model"
        const val KEY_FIRMWARE = "firmware"
        const val KEY_BATTERY = "battery"
        const val KEY_ADDRESS = "address"
    }
}
