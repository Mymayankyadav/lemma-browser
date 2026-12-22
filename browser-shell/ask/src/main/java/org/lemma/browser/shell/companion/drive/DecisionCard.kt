// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.companion.drive

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.view.View
import android.widget.LinearLayout
import org.lemma.browser.approvals.DriveButtonKind
import org.lemma.browser.approvals.DriveFace
import org.lemma.browser.approvals.DriveFactView
import org.lemma.browser.approvals.DriveIcon
import org.lemma.browser.approvals.DriveRow
import org.lemma.browser.approvals.driveBelow
import org.lemma.browser.approvals.driveCardShape
import org.lemma.browser.approvals.driveText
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
    ): LinearLayout = taskCard(context, cardTones(context)).apply {
        val tones = cardTones(context)
        val private = request.profile == TabProfileKind.PRIVATE
        val tabNumber = request.tabRef.removePrefix("t")
        val header = DriveRow(context, DriveRow.Kind.SPREAD, 12).apply { isSaveFromParentEnabled = false }
        addView(header, context.driveBelow(0))
        val profile = header.words("${request.profile.name.uppercase(Locale.ROOT)} / TAB $tabNumber", tones.text)
        val title = when (request.effect) {
            DecisionEffect.EXPORT -> "Keep this file?"
            DecisionEffect.READ_ACCESS -> "Read your application?"
            else -> request.title
        }
        heading(title, tones)
        when (request.effect) {
            DecisionEffect.EXPORT -> ExportCard.details(this, request)
            DecisionEffect.READ_ACCESS -> ReadAccessCard.details(this, request)
            else -> {
                fact("To · ${request.site}", tones)
                request.file?.let { fact("File · $it · version ${request.fileVersion}", tones) }
                request.field?.let { fact("Field · $it", tones) }
                request.access?.let { fact("Access · $it", tones) }
                words(request.consequence, tones.muted)
            }
        }
        val countdown = DriveFactView(context, tones, valueOnly = true).apply {
            text = "Ends · ${timeLeft(now(), request.endsAt)}"
            isSaveEnabled = false
            driveText(tones.muted, 14.5f)
        }.also(header::addView)
        val stateLine = words("", tones.muted, 14f)
        val actions = actionList()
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
        /** The card's colours follow what is known: a request, a receipt, or something that no longer applies. */
        fun draw(next: DecisionPresentation) {
            val asks = next == DecisionPresentation.WAITING || next == DecisionPresentation.AWAITING_RECEIPT
            val confirmed = next == DecisionPresentation.CONFIRMED
            val ink = if (confirmed) tones.receipt.ink else if (!asks) tones.muted else if (private) tones.violet.ink else tones.berry.ink
            if (confirmed) driveCardShape(tones.receipt.fill, tones.receipt.line)
            else if (!asks) driveCardShape(tones.sand, tones.hairline)
            else if (private) driveCardShape(tones.violet.fill, tones.violet.line, strong = true)
            else driveCardShape(tones.card, tones.berry.line, strong = true)
            profile.caption(when {
                confirmed -> DriveIcon.CHECK
                request.tier == DecisionTier.SCREEN_LOCK -> DriveIcon.LOCK
                private -> DriveIcon.PRIVATE
                else -> DriveIcon.PERSONAL
            }, ink)
            when (next) {
                DecisionPresentation.CONFIRMED -> stateLine.driveText(tones.receipt.ink, 20.5f, DriveFace.BOLD)
                DecisionPresentation.WAITING -> stateLine.driveText(tones.muted, 14f)
                DecisionPresentation.FAILED -> stateLine.driveText(tones.danger, 16f, DriveFace.BOLD)
                else -> stateLine.driveText(if (asks) ink else tones.text, 16f, DriveFace.BOLD)
            }
            // The result leads a finished card; a waiting one leads with what is asked.
            val place = if (asks) indexOfChild(actions) - 1 else 1
            if (indexOfChild(stateLine) != place) {
                removeView(stateLine)
                addView(stateLine, place, context.driveBelow(if (asks) 6 else 8))
            }
        }
        var last: DecisionPresentation? = null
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
            draw(DecisionPresentation.AWAITING_RECEIPT)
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
            if (next == last) return
            last = next
            actions.removeAllViews()
            draw(next)
            stateLine.text = when (next) {
                DecisionPresentation.WAITING -> "Waiting"
                DecisionPresentation.AWAITING_RECEIPT -> "Waiting for site confirmation"
                DecisionPresentation.CONFIRMED -> "Upload confirmed"
                DecisionPresentation.FAILED -> "Site reported failure"
                DecisionPresentation.UNCERTAIN -> "Outcome uncertain. Do not retry."
                DecisionPresentation.REPLACED -> "Replaced. No file was sent."
                DecisionPresentation.CANCELLED -> "Request cancelled. No file was sent. Claude needs a new request to use this tab."
                DecisionPresentation.CHANGED -> "Changed"
                DecisionPresentation.EXPIRED -> "Expired"
                DecisionPresentation.DENIED -> "Denied"
            }
            when (next) {
                DecisionPresentation.WAITING -> {
                    val row = actions.actionRow()
                    row.press(if (request.effect == DecisionEffect.EXPORT) "Cancel" else "Deny", tones, DriveButtonKind.OUTLINED) { decide(false) }
                    row.press(actionLabel(), tones, DriveButtonKind.PRIMARY,
                        DriveIcon.LOCK.takeIf { request.tier == DecisionTier.SCREEN_LOCK }) { decide(true) }
                    if (request.effect == DecisionEffect.EXPORT && useHere != null) actions.press("Use here", tones, DriveButtonKind.OUTLINED) {
                        if (presses.claim(request, snapshot(), now())) {
                            actions.removeAllViews()
                            useHere()
                            stateLine.text = "Keeping file temporary"
                        }
                    }
                    actions.press("Open in Inbox", tones, DriveButtonKind.QUIET) {
                        if (presentation() == DecisionPresentation.WAITING) host.openInInbox(request.ref)
                    }
                }
                DecisionPresentation.CONFIRMED -> {
                    currentReceipt(snapshot())?.let { result ->
                        actions.rule(tones)
                        result.file?.let { actions.words("$it · version ${result.fileVersion}", tones.text) }
                        actions.words(result.site, tones.text, top = 2)
                        actions.words("Approved by you", tones.receipt.ink, face = DriveFace.BOLD)
                        if (viewReceipt != null) actions.press("View receipt", tones, DriveButtonKind.OUTLINED) {
                            if (presentation() == DecisionPresentation.CONFIRMED) viewReceipt()
                        }
                    }
                }
                DecisionPresentation.REPLACED -> {
                    if (reviewVersion != null) actions.press("Review version ${request.replacementRevision ?: request.revision + 1}", tones, DriveButtonKind.SOFT) {
                        if (presentation() == DecisionPresentation.REPLACED) reviewVersion()
                    }
                    if (compareVersions != null) actions.press("Compare versions", tones, DriveButtonKind.OUTLINED) {
                        if (presentation() == DecisionPresentation.REPLACED) compareVersions()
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
