/*
 * SPDX-FileCopyrightText: The LineageOS Project
 * SPDX-License-Identifier: Apache-2.0
 */

package org.lineageos.heartrate

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import org.lineageos.heartrate.ui.HeartRateTheme
import org.lineageos.heartrate.ui.PrivacyScreen

/** Explains the use of health permissions. Also opened by Health Connect. */
class PrivacyActivity : ComponentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)

        setContent { HeartRateTheme { PrivacyScreen(onBack = ::finish) } }
    }
}
