// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.companion.drive

import android.content.Context
import android.widget.LinearLayout
import org.lemma.browser.approvals.DriveButtonKind
import org.lemma.browser.approvals.DriveFace
import org.lemma.browser.approvals.DriveIcon
import org.lemma.browser.approvals.DriveTone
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
             current: () -> Boolean, claim: () -> Boolean, keepLocal: (() -> Unit)? = null): LinearLayout =
        taskCard(context, cardTones(context)).apply {
            val tones = cardTones(context)
            heading("Ask Security?", tones, top = 0)
            fields(preview).forEach { (label, value) -> fact("$label · $value", tones) }
            fact("Ends · ${timeLeft(now(), preview.endsAt)}", tones)
            rule(tones)
            words("No names, files or screenshots included.", tones.good.ink, face = DriveFace.BOLD)
            if (preview.waiting && now() < preview.endsAt && current()) {
                val actions = actionList()
                var submitted = false
                fun run(action: () -> Unit) {
                    if (!submitted && current() && now() < preview.endsAt && claim()) {
                        submitted = true
                        actions.removeAllViews()
                        action()
                    }
                }
                actions.note("Screen lock required to send this case.", DriveTone(tones.sunken, tones.muted), DriveIcon.LOCK)
                val row = actions.actionRow()
                row.press("I'll review", tones, DriveButtonKind.OUTLINED) { run { host.handleCaseMyself(preview.ref) } }
                row.press("Send this case", tones, DriveButtonKind.PRIMARY, DriveIcon.LOCK) {
                    run {
                        val status = words("Waiting for host", tones.berry.ink, 16f, DriveFace.BOLD, 12)
                        host.releaseCase(preview.ref) { outcome ->
                            android.os.Handler(android.os.Looper.getMainLooper()).post {
                                if (isAttachedToWindow) status.text = if (outcome == DecisionOutcome.ACCEPTED)
                                    "Case released · No action authorized" else "Case not released"
                            }
                        }
                    }
                }
                actions.press("Keep review on this device", tones, DriveButtonKind.OUTLINED) { run { keepLocal?.invoke() ?: host.handleCaseMyself(preview.ref) } }
                actions.retireWhen { submitted || now() >= preview.endsAt || !current() }
            }
        }
}
