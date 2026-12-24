// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.features

import android.Manifest.permission.ACCESS_COARSE_LOCATION
import android.Manifest.permission.ACCESS_FINE_LOCATION
import android.app.Activity
import android.content.pm.PackageManager.PERMISSION_GRANTED
import android.widget.LinearLayout
import org.lemma.browser.approvals.look.*
import org.lemma.browser.shell.R
import org.lemma.browser.shell.settings.BrowserOrigin
import org.lemma.browser.shell.siteinfo.SiteAnswer

internal fun Activity.approximateLocationOnly() =
    checkSelfPermission(ACCESS_COARSE_LOCATION) == PERMISSION_GRANTED &&
        checkSelfPermission(ACCESS_FINE_LOCATION) != PERMISSION_GRANTED

internal fun askSite(
    activity: Activity,
    owner: OwnerInteraction,
    origin: BrowserOrigin,
    title: Int,
    valid: () -> Boolean,
    answer: (SiteAnswer?) -> Unit,
) {
    LineQuestions.ask(activity, owner, { answer(null) }) { request ->
        if (!valid()) return@ask null
        val place = title == R.string.line_location_question
        val approximate = place && activity.approximateLocationOnly()
        val body = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            addView(activity.lineWords(activity.getString(R.string.line_request_site, origin.value), LineTypes.read))
            if (place) addView(activity.lineWords(activity.getText(
                if (approximate) R.string.line_os_approximate else R.string.line_exact_place
            ), LineTypes.read))
        }
        fun choice(label: Int, style: LineButtons.Style, decision: SiteAnswer) {
            val button = LineButtons.button(activity, activity.getText(label), style) {
                request.finish {
                    val accurate = !approximate || activity.approximateLocationOnly()
                    answer(decision.takeIf { valid() && accurate })
                }
            }
            body.addView(button, LinearLayout.LayoutParams(-1, -2).apply { topMargin = activity.lineDp(12) })
        }
        choice(R.string.line_permission_once, LineButtons.Style.MAIN, SiteAnswer.ONCE)
        choice(R.string.line_permission_open, LineButtons.Style.FIELD, SiteAnswer.OPEN)
        choice(R.string.line_permission_never, LineButtons.Style.SECOND, SiteAnswer.NEVER)
        LineSheet(activity, activity.getString(title), body)
    }
}
