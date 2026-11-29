/*
 * SPDX-FileCopyrightText: The LineageOS Project
 * SPDX-License-Identifier: Apache-2.0
 */

package org.lineageos.remotebuttons.fragments

import android.os.Bundle
import androidx.leanback.widget.GuidanceStylist
import androidx.leanback.widget.GuidedAction
import org.lineageos.remotebuttons.R

/** First screen of the setup wizard step: set up the remote buttons now, or skip. */
class SetupPromptFragment : RemoteButtonsGuidedStepFragment() {

    override fun onCreateGuidance(savedInstanceState: Bundle?) =
        GuidanceStylist.Guidance(
            getString(R.string.setup_prompt_title),
            getString(R.string.setup_prompt_description),
            null,
            requireContext().getDrawable(R.drawable.ic_remote),
        )

    override fun onCreateActions(actions: MutableList<GuidedAction>, savedInstanceState: Bundle?) {
        actions += action(ACTION_SET_UP, R.string.setup_prompt_set_up)
        actions += action(ACTION_SKIP, R.string.setup_prompt_skip)
    }

    private fun action(id: Long, title: Int) =
        GuidedAction.Builder(requireContext()).id(id).title(title).build()

    override fun onGuidedActionClicked(action: GuidedAction) {
        when (action.id) {
            ACTION_SET_UP -> add(parentFragmentManager, NoticeFragment())
            ACTION_SKIP -> requireActivity().finish()
        }
    }

    private companion object {
        const val ACTION_SET_UP = 1L
        const val ACTION_SKIP = 2L
    }
}
