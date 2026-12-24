// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.companion.drive

import android.content.Context
import android.widget.LinearLayout
import java.time.Instant

/** The preview cannot receive names, URLs, files, screenshots, or free text from a case. */
object SecurityPreview {
    fun fields(preview: SecurityCasePreview): List<Pair<String, String>> = listOf(
        "Goal" to preview.goal.label,
        "Operation" to preview.operation.label,
        "Observation" to preview.observations.distinct().joinToString { it.label }.ifBlank { "None reported" },
        "Destination" to preview.destination.label,
    )

    fun view(context: Context, preview: SecurityCasePreview, host: DriveTaskHost, now: () -> Instant,
             current: () -> Boolean, claim: () -> Boolean, keepLocal: (() -> Unit)? = null,
             takeOver: (() -> Unit)? = null, drop: (() -> Unit)? = null): LinearLayout =
        driveCard(context).apply {
            line("Ask Security?", true)
            fields(preview).forEach { (label, value) -> line("$label · $value") }
            line("No names, files or screenshots included.")
            line("Ends · ${timeLeft(now(), preview.endsAt)}")
            if (preview.waiting && now() < preview.endsAt && current()) {
                val actions = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
                addView(actions)
                var submitted = false
                fun run(action: () -> Unit) {
                    if (!submitted && current() && now() < preview.endsAt && claim()) {
                        submitted = true
                        actions.removeAllViews()
                        action()
                    }
                }
                actions.control("I'll review") { run { host.handleCaseMyself(preview.ref) } }
                actions.line("Screen lock required to send this case.")
                actions.control("Send this case") {
                    run {
                        val status = line("Waiting for host")
                        host.releaseCase(preview.ref) { outcome ->
                            android.os.Handler(android.os.Looper.getMainLooper()).post {
                                if (isAttachedToWindow) status.text = if (outcome == DecisionOutcome.ACCEPTED)
                                    "Case released · No action authorized" else "Case not released"
                            }
                        }
                    }
                }
                actions.control("Keep review on this device") { run { keepLocal?.invoke() ?: host.handleCaseMyself(preview.ref) } }
                if (org.lemma.browser.shell.omnibox.BrowserChromePreferences(context).lineLook) {
                    if (takeOver != null) actions.control("Take over") { run(takeOver) }
                    if (drop != null) actions.control("Drop this step") { run(drop) }
                }
                actions.retireWhen { submitted || now() >= preview.endsAt || !current() }
            }
        }
}
