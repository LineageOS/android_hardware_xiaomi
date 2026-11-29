/*
 * SPDX-FileCopyrightText: The LineageOS Project
 * SPDX-License-Identifier: Apache-2.0
 */

package org.lineageos.remotebuttons.settings

import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager
import org.lineageos.remotebuttons.SetupWizardActivity

/**
 * The paired Xiaomi remotes, and those of them that can be programmed with infrared codes; some
 * models only have Bluetooth. Keeps the matching TV Settings entries and setup wizard step enabled
 * while there is one: TV Settings hides an entry while its provider cannot be resolved, and the
 * setup wizards skip disabled steps.
 */
object RemoteRegistry {
    private const val PREFS = "remote_presence"
    private const val KEY_REMOTES = "remotes"
    private const val KEY_IR_REMOTES = "ir_remotes"

    // Shown for any Xiaomi remote
    private val INFO_COMPONENTS: List<Class<*>> = listOf(RemoteInfoSliceProvider::class.java)

    // Shown for Xiaomi remotes with infrared only
    private val IR_COMPONENTS: List<Class<*>> =
        listOf(IrSliceProvider::class.java, SetupWizardActivity::class.java)

    fun remotes(context: Context): Set<String> = get(context, KEY_REMOTES)

    fun irRemotes(context: Context): Set<String> = get(context, KEY_IR_REMOTES)

    fun add(context: Context, address: String, hasIr: Boolean) {
        val ir = irRemotes(context).let { if (hasIr) it + address else it - address }
        save(context, remotes(context) + address, ir)
    }

    /** Forgets the remotes not in [bonded]. */
    fun retain(context: Context, bonded: Collection<String>) {
        save(
            context,
            remotes(context).filter { it in bonded }.toSet(),
            irRemotes(context).filter { it in bonded }.toSet(),
        )
    }

    private fun save(context: Context, remotes: Set<String>, irRemotes: Set<String>) {
        prefs(context)
            .edit()
            .putStringSet(KEY_REMOTES, remotes)
            .putStringSet(KEY_IR_REMOTES, irRemotes)
            .apply()
        enable(context, INFO_COMPONENTS, remotes.isNotEmpty())
        enable(context, IR_COMPONENTS, irRemotes.isNotEmpty())
    }

    private fun enable(context: Context, components: List<Class<*>>, enabled: Boolean) {
        val state =
            if (enabled) {
                PackageManager.COMPONENT_ENABLED_STATE_ENABLED
            } else {
                PackageManager.COMPONENT_ENABLED_STATE_DISABLED
            }
        for (component in components) {
            context.packageManager.setComponentEnabledSetting(
                ComponentName(context, component),
                state,
                PackageManager.DONT_KILL_APP,
            )
        }
    }

    private fun get(context: Context, key: String): Set<String> =
        prefs(context).getStringSet(key, null).orEmpty()

    private fun prefs(context: Context) = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
}
