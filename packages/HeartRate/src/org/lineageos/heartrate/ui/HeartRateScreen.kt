/*
 * SPDX-FileCopyrightText: The LineageOS Project
 * SPDX-License-Identifier: Apache-2.0
 */

package org.lineageos.heartrate.ui

import android.text.format.DateUtils
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.CenterAlignedTopAppBar
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.keepScreenOn
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import org.lineageos.heartrate.HeartRateSession.Hint
import org.lineageos.heartrate.HeartRateSession.State
import org.lineageos.heartrate.HeartRateViewModel
import org.lineageos.heartrate.HeartRateViewModel.Error
import org.lineageos.heartrate.Measurement
import org.lineageos.heartrate.R

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HeartRateScreen(
    viewModel: HeartRateViewModel,
    onMeasure: () -> Unit,
    onSave: () -> Unit,
    onOpenSettings: () -> Unit,
    onOpenHealthConnect: () -> Unit,
    onOpenPrivacy: () -> Unit,
) {
    val session = viewModel.sessionState
    val measurement = viewModel.measurement.takeIf { session == null }
    val error = viewModel.error

    Scaffold(
        topBar = { CenterAlignedTopAppBar(title = { Text(stringResource(R.string.app_name)) }) },
        contentWindowInsets = WindowInsets.safeDrawing,
    ) { padding ->
        Box(
            modifier =
                Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(padding),
            contentAlignment = Alignment.TopCenter,
        ) {
            Column(
                modifier = Modifier.widthIn(max = 480.dp).fillMaxWidth().padding(24.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                if (!viewModel.hasSensor) {
                    Text(
                        text = stringResource(R.string.error_no_sensor),
                        style = MaterialTheme.typography.bodyLarge,
                        textAlign = TextAlign.Center,
                    )
                    return@Column
                }

                Reading((session as? State.Measuring)?.bpm ?: measurement?.bpm)
                measurement?.let { MeasuredAt(it) }
                Status(session, measurement, viewModel.saving, error)

                if (error == Error.MEASURE_PERMISSION || error == Error.SAVE_PERMISSION) {
                    TextButton(onClick = onOpenSettings) {
                        Text(stringResource(R.string.open_settings))
                    }
                }

                if (session != null) {
                    OutlinedButton(
                        onClick = viewModel::stop,
                        modifier = Modifier.fillMaxWidth().keepScreenOn(),
                    ) {
                        Text(stringResource(R.string.cancel))
                    }
                } else {
                    Button(
                        onClick = onMeasure,
                        modifier = Modifier.fillMaxWidth(),
                        enabled = !viewModel.saving,
                    ) {
                        Text(stringResource(R.string.measure))
                    }
                }

                if (measurement != null && !measurement.saved) {
                    FilledTonalButton(
                        onClick = onSave,
                        modifier = Modifier.fillMaxWidth(),
                        enabled = !viewModel.saving,
                    ) {
                        Text(stringResource(R.string.save))
                    }
                }

                Text(
                    text = stringResource(R.string.disclaimer),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    style = MaterialTheme.typography.bodySmall,
                    textAlign = TextAlign.Center,
                )

                if (session == null) {
                    TextButton(onClick = onOpenHealthConnect) {
                        Text(stringResource(R.string.open_health_connect))
                    }
                    TextButton(onClick = onOpenPrivacy) {
                        Text(stringResource(R.string.privacy_title))
                    }
                }
            }
        }
    }
}

@Composable
private fun Reading(bpm: Int?) {
    val description = bpm?.let { stringResource(R.string.bpm_description, it) }
    Column(
        modifier = Modifier.clearAndSetSemantics { description?.let { contentDescription = it } },
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(
            text = bpm?.toString() ?: "\u2013",
            color = MaterialTheme.colorScheme.primary,
            style = MaterialTheme.typography.displayLarge,
        )
        Text(
            text = stringResource(R.string.bpm_unit),
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            style = MaterialTheme.typography.titleMedium,
        )
    }
}

@Composable
private fun MeasuredAt(measurement: Measurement) {
    val time =
        DateUtils.formatDateTime(
            LocalContext.current,
            measurement.time.toEpochMilli(),
            DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_SHOW_TIME or DateUtils.FORMAT_ABBREV_ALL,
        )
    Text(
        text = stringResource(R.string.measured_at, time),
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        style = MaterialTheme.typography.bodyMedium,
    )
}

@Composable
private fun Status(session: State?, measurement: Measurement?, saving: Boolean, error: Error?) {
    val text =
        stringResource(
            when {
                session is State.Waiting ->
                    when (session.hint) {
                        Hint.NONE -> R.string.status_waiting
                        Hint.LIFTED -> R.string.status_lifted
                        Hint.UNCLEAR -> R.string.status_unclear
                    }
                session != null -> R.string.status_measuring
                error != null -> error.message
                saving -> R.string.status_saving
                measurement == null -> R.string.status_ready
                measurement.saved -> R.string.status_saved
                else -> R.string.status_done
            }
        )
    val description =
        if (session == null && error == null && !saving && measurement?.saved == false) {
            stringResource(R.string.status_done_description, measurement.bpm)
        } else {
            text
        }
    Text(
        text = text,
        modifier =
            Modifier.semantics {
                liveRegion = LiveRegionMode.Polite
                contentDescription = description
            },
        color =
            if (session == null && error != null) {
                MaterialTheme.colorScheme.error
            } else {
                MaterialTheme.colorScheme.onSurface
            },
        style = MaterialTheme.typography.bodyLarge,
        textAlign = TextAlign.Center,
    )
}

private val Error.message
    get() =
        when (this) {
            Error.SENSOR -> R.string.error_sensor
            Error.TIMEOUT -> R.string.error_timeout
            Error.MEASURE_PERMISSION -> R.string.error_measure_permission
            Error.SAVE_PERMISSION -> R.string.error_save_permission
            Error.SAVE -> R.string.error_save
            Error.NO_HEALTH_CONNECT -> R.string.error_no_health_connect
        }
