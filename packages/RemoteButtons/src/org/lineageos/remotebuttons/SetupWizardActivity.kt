/*
 * SPDX-FileCopyrightText: The LineageOS Project
 * SPDX-License-Identifier: Apache-2.0
 */

package org.lineageos.remotebuttons

import android.os.Bundle
import androidx.activity.addCallback
import androidx.fragment.app.FragmentActivity
import androidx.leanback.app.GuidedStepSupportFragment
import org.lineageos.remotebuttons.fragments.SetupPromptFragment
import org.lineageos.remotebuttons.repository.SetupRepository
import org.lineageos.remotebuttons.settings.RemoteRegistry

/**
 * The remote buttons step of the setup wizard: Google's (a partner hook run near the end of setup)
 * or LineageOS' (its device specific step). Disabled by [RemoteRegistry] while no Xiaomi remote
 * with infrared is paired, so the wizards skip it then.
 *
 * Finishing or skipping moves the wizard on; going back from the first screen returns to the
 * previous wizard step.
 */
class SetupWizardActivity : FragmentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setResult(RESULT_OK)
        if (RemoteRegistry.irRemotes(this).isEmpty() || SetupRepository(this).configured != null) {
            // No remote checked yet, or already set up, e.g. restored: nothing to ask.
            finish()
            return
        }
        if (savedInstanceState == null) {
            GuidedStepSupportFragment.addAsRoot(this, SetupPromptFragment(), android.R.id.content)
        }
        onBackPressedDispatcher.addCallback(this) {
            if (supportFragmentManager.backStackEntryCount > 0) {
                supportFragmentManager.popBackStack()
            } else {
                setResult(RESULT_CANCELED)
                finish()
            }
        }
    }
}
