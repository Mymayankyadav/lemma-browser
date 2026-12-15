// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.approvals

import android.content.Context
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import org.lemma.browser.agent.tabs.DriveTabProfile

/** B52: native owner-only sheets; their callbacks come from the kit host, never a page or Claude. */
object PersonalDriveNotice {
    fun switchSheet(context: Context, from: DriveTabProfile, pendingRequest: Boolean,
                    stay: () -> Unit, switch: () -> Unit): LinearLayout = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        isSaveFromParentEnabled = false
        val to = if (from == DriveTabProfile.PERSONAL) "Private" else "Personal"
        addView(TextView(context).apply { text = "Switch this Drive tab to $to?" })
        addView(TextView(context).apply {
            text = "The current page closes. A fresh blank page opens in the same tab. " +
                "Switching profiles does not give Claude permission to read or act."
        })
        if (pendingRequest) addView(TextView(context).apply { text = "Cancel the pending upload request." })
        var decided = false
        fun choose(action: () -> Unit) {
            if (decided) return
            decided = true
            action()
        }
        addView(Button(context).apply {
            text = "Stay"
            isAllCaps = false
            setOnClickListener { choose(stay) }
        })
        addView(Button(context).apply {
            text = "Switch"
            isAllCaps = false
            setOnClickListener { choose(switch) }
        })
    }

    fun readAccess(context: Context, site: String, stay: () -> Unit,
                   unlock: (() -> Unit)?): LinearLayout = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        isSaveFromParentEnabled = false
        addView(TextView(context).apply { text = "Allow read access first" })
        addView(TextView(context).apply { text = "Site · $site" })
        addView(TextView(context).apply { text = "Read only" })
        addView(TextView(context).apply { text = "After 15 minutes or Stop" })
        addView(TextView(context).apply {
            text = "Uses your Personal profile. Editing, uploads and submission are excluded."
        })
        addView(TextView(context).apply { text = "Screen lock required" })
        addView(Button(context).apply {
            text = "Not now"
            isAllCaps = false
            setOnClickListener { stay() }
        })
        addView(Button(context).apply {
            text = "Unlock to allow read"
            isAllCaps = false
            isEnabled = unlock != null
            setOnClickListener { unlock?.invoke() }
        })
    }
}
