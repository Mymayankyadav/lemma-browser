// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.companion.drive

import android.content.Context
import org.lemma.browser.approvals.look.*
import org.lemma.browser.shell.R
import org.lemma.browser.shell.omnibox.BrowserChromePreferences
import android.os.Handler
import android.os.Looper
import android.view.View
import android.widget.LinearLayout
import org.lemma.browser.shell.chrome.V12Tokens
import org.lemma.browser.shell.chrome.v12Text
import org.lemma.browser.shell.profiles.TabProfileKind
import java.time.Instant
import java.util.Locale

/** A card receives a trusted typed request. Free-form messages never call this API. */
object DecisionCard {
    fun view(
        context: Context,
        request: DecisionRequest,
        host: DriveTaskHost,
        snapshot: () -> DriveTaskSnapshot? = { null },
        now: () -> Instant = Instant::now,
        presses: DecisionPresses = DecisionPresses(),
        receipt: DriveTaskEvent.Receipt? = null,
        reviewVersion: (() -> Unit)? = null,
        compareVersions: (() -> Unit)? = null,
        viewReceipt: (() -> Unit)? = null,
        useHere: (() -> Unit)? = null,
    ): LinearLayout = driveCard(context).apply {
        val tabNumber = request.tabRef.removePrefix("t")
        val profile = line("${request.profile.name.uppercase(Locale.ROOT)} / TAB $tabNumber", true)
        val palette = V12Tokens.palette(context)
        val modern = BrowserChromePreferences(context).lineLook
        if (modern) profile.lineAppearance(LineTypes.section,
            if (request.profile == TabProfileKind.PRIVATE) LineWords.alarmWords else LineWords.seaWords)
        else profile.v12Text(if (request.profile == TabProfileKind.PRIVATE) palette.info else palette.accentInk, 14f, 600)
        val title = when (request.effect) {
            DecisionEffect.EXPORT -> "Keep this file?"
            DecisionEffect.READ_ACCESS -> "Read your application?"
            else -> request.title
        }
        line(title, true)
        when (request.effect) {
            DecisionEffect.EXPORT -> ExportCard.details(this, request)
            DecisionEffect.READ_ACCESS -> ReadAccessCard.details(this, request)
            else -> {
                line("To · ${request.site}")
                request.file?.let { line("File · $it · version ${request.fileVersion}") }
                request.field?.let { line("Field · $it") }
                request.access?.let { line("Access · $it") }
                line(request.consequence)
            }
        }
        val countdown = line("Ends · ${timeLeft(now(), request.endsAt)}")
        val stateLine = line("")
        val actions = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL; isSaveFromParentEnabled = false }
        addView(actions)
        val main = Handler(Looper.getMainLooper())

        fun currentReceipt(live: DriveTaskSnapshot?): DriveTaskEvent.Receipt? {
            if (live == null) return null
            val all = live.events.filterIsInstance<DriveTaskEvent.Receipt>()
                .filter { it.ref == request.ref && it.revision == request.revision }
            if (all.size == 1 && DecisionBinding.receiptMatches(request, all.single())) return all.single()
            return receipt?.takeIf { it in live.events && all.isEmpty() && DecisionBinding.receiptMatches(request, it) }
        }
        fun presentation(): DecisionPresentation {
            val live = snapshot()
            return DecisionBinding.presentation(request, live, currentReceipt(live), presses.pressed(request), now())
        }
        var last: DecisionPresentation? = null
        var lastReplacement: DecisionRequest? = null
        fun actionLabel(): String = if (request.tier == DecisionTier.TAP_ONCE) "Allow" else when (request.effect) {
            DecisionEffect.EXPORT, DecisionEffect.SAVE -> "Unlock to save"
            DecisionEffect.READ_ACCESS -> "Unlock to allow"
            DecisionEffect.ADD -> "Unlock to add"
            DecisionEffect.SEND -> "Unlock to send"
        }
        fun decide(allow: Boolean) {
            if (!presses.claim(request, snapshot(), now())) return
            actions.removeAllViews()
            last = DecisionPresentation.AWAITING_RECEIPT
            stateLine.text = "Waiting for host"
            host.decide(request.ref, request.revision, allow) { outcome ->
                main.post {
                    if (isAttachedToWindow && snapshot() != null && presentation() == DecisionPresentation.AWAITING_RECEIPT) {
                        stateLine.text = when (outcome) {
                            DecisionOutcome.ACCEPTED -> if (allow) "Approved by you · Waiting for site confirmation" else "Denied"
                            DecisionOutcome.CHANGED -> "Changed"
                            DecisionOutcome.EXPIRED -> "Expired"
                            DecisionOutcome.REFUSED -> "Refused"
                            DecisionOutcome.UNAVAILABLE -> "No confirmation"
                        }
                    }
                }
            }
        }
        fun refresh() {
            countdown.text = "Ends · ${timeLeft(now(), request.endsAt)}"
            val next = presentation()
            val replacement = if (modern && next == DecisionPresentation.REPLACED)
                DecisionBinding.replacement(request, snapshot(), now()) else null
            if (next == last && replacement == lastReplacement) return
            last = next
            lastReplacement = replacement
            actions.removeAllViews()
            stateLine.text = when (next) {
                DecisionPresentation.WAITING -> "Waiting"
                DecisionPresentation.AWAITING_RECEIPT -> "Waiting for site confirmation"
                DecisionPresentation.CONFIRMED -> "Upload confirmed"
                DecisionPresentation.FAILED -> "Site reported failure"
                DecisionPresentation.UNCERTAIN -> "Outcome uncertain. Do not retry."
                DecisionPresentation.REPLACED -> "Replaced. No file was sent."
                DecisionPresentation.CANCELLED -> if (modern)
                    context.getString(R.string.line_task_cancelled, (snapshot()?.assistant ?: Assistant.OTHER).displayName(context))
                else "Request cancelled. No file was sent. Claude needs a new request to use this tab."
                DecisionPresentation.CHANGED -> "Changed"
                DecisionPresentation.EXPIRED -> "Expired"
                DecisionPresentation.DENIED -> "Denied"
            }
            when (next) {
                DecisionPresentation.WAITING -> {
                    actions.control(if (request.effect == DecisionEffect.EXPORT) "Cancel" else "Deny") { decide(false) }
                    actions.control(actionLabel()) { decide(true) }
                    if (request.effect == DecisionEffect.EXPORT && useHere != null) actions.control("Use here") {
                        if (presses.claim(request, snapshot(), now())) {
                            actions.removeAllViews()
                            useHere()
                            stateLine.text = "Keeping file temporary"
                        }
                    }
                    actions.control("Open in Inbox") {
                        if (presentation() == DecisionPresentation.WAITING) host.openInInbox(request.ref)
                    }
                }
                DecisionPresentation.CONFIRMED -> {
                    currentReceipt(snapshot())?.let { result ->
                        result.file?.let { actions.line("$it · version ${result.fileVersion}") }
                        actions.line(result.site)
                        actions.line("Approved by you")
                        if (viewReceipt != null) actions.control("View receipt") {
                            if (presentation() == DecisionPresentation.CONFIRMED) viewReceipt()
                        }
                    }
                }
                DecisionPresentation.REPLACED -> {
                    if (!modern) {
                        if (reviewVersion != null) actions.control("Review version ${request.replacementRevision ?: request.revision + 1}") {
                            if (presentation() == DecisionPresentation.REPLACED) reviewVersion()
                        }
                        if (compareVersions != null) actions.control("Compare versions") {
                            if (presentation() == DecisionPresentation.REPLACED) compareVersions()
                        }
                    } else if (replacement != null) {
                        fun stillCurrent() = DecisionBinding.replacement(request, snapshot(), now()) == replacement
                        if (reviewVersion != null) actions.control(context.getString(R.string.line_task_review_version, replacement.revision)) {
                            if (stillCurrent()) reviewVersion()
                        }
                        if (compareVersions != null) actions.control(context.getString(R.string.line_task_compare_versions)) {
                            if (stillCurrent()) compareVersions()
                        }
                    }
                }
                else -> Unit
            }
        }
        refresh()
        val tick = object : Runnable {
            override fun run() {
                if (!isAttachedToWindow) return
                refresh()
                postDelayed(this, 500)
            }
        }
        addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(v: View) { post(tick) }
            override fun onViewDetachedFromWindow(v: View) { removeCallbacks(tick) }
        })
    }
}
