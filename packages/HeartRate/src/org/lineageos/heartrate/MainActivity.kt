/*
 * SPDX-FileCopyrightText: The LineageOS Project
 * SPDX-License-Identifier: Apache-2.0
 */

package org.lineageos.heartrate

import android.content.ActivityNotFoundException
import android.content.Intent
import android.content.pm.PackageManager.PERMISSION_GRANTED
import android.health.connect.HealthPermissions
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import org.lineageos.heartrate.HeartRateViewModel.Error
import org.lineageos.heartrate.ui.HeartRateScreen
import org.lineageos.heartrate.ui.HeartRateTheme

class MainActivity : ComponentActivity() {

    private val viewModel: HeartRateViewModel by viewModels { HeartRateViewModel.Factory }

    private val measurePermission =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            if (granted) viewModel.start() else viewModel.showError(Error.MEASURE_PERMISSION)
        }

    private val savePermission =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            if (granted) viewModel.save() else viewModel.showError(Error.SAVE_PERMISSION)
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)

        setContent {
            HeartRateTheme {
                HeartRateScreen(
                    viewModel = viewModel,
                    onMeasure = { measurePermission.launch(HealthPermissions.READ_HEART_RATE) },
                    onSave = { savePermission.launch(HealthPermissions.WRITE_HEART_RATE) },
                    onOpenSettings = ::openSettings,
                    onOpenHealthConnect = ::openHealthConnect,
                    onOpenPrivacy = { startActivity(Intent(this, PrivacyActivity::class.java)) },
                )
            }
        }
    }

    override fun onStart() {
        super.onStart()
        if (isGranted(HealthPermissions.READ_HEART_RATE)) {
            viewModel.clearError(Error.MEASURE_PERMISSION)
        }
        if (isGranted(HealthPermissions.WRITE_HEART_RATE)) {
            viewModel.clearError(Error.SAVE_PERMISSION)
        }
    }

    override fun onStop() {
        super.onStop()
        if (!isChangingConfigurations) {
            viewModel.stop()
        }
    }

    private fun isGranted(permission: String) =
        checkSelfPermission(permission) == PERMISSION_GRANTED

    private fun openSettings() {
        startActivity(
            Intent(
                Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                Uri.fromParts("package", packageName, null),
            )
        )
    }

    private fun openHealthConnect() {
        try {
            startActivity(Intent(ACTION_HEALTH_HOME_SETTINGS))
        } catch (_: ActivityNotFoundException) {
            viewModel.showError(Error.NO_HEALTH_CONNECT)
        }
    }

    companion object {
        /** Not in the public SDK, but androidx.health.connect uses it too. */
        private const val ACTION_HEALTH_HOME_SETTINGS =
            "android.health.connect.action.HEALTH_HOME_SETTINGS"
    }
}
