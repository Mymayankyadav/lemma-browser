// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.companion

import android.app.Activity
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import org.lemma.browser.approvals.look.*
import org.lemma.browser.shell.ManualTabView
import org.lemma.browser.shell.R
import java.time.Instant
import java.util.concurrent.Executor

/** One Personal window owns the status subscription, independently of an open chooser. */
internal class LineCallOwnerView(
    private val activity: Activity,
    private val parent: FrameLayout,
    private val browser: ManualTabView,
    private val host: CompanionHost,
    private val main: Executor,
    private val current: (CompanionTab) -> Boolean,
    private val thread: (CompanionTab) -> CompanionThread,
    private val wordsOnly: () -> Boolean,
    private val draftChanged: () -> Unit,
    private val modal: (Boolean) -> Unit,
    private val task: (() -> Unit)?,
) : PageEvents.Listener, AutoCloseable {
    private val session = CompanionCallSession(::changed)
    private var requested = false
    private var sheet: LineCallSheet? = null
    private var videoWatch: (() -> Unit)? = null
    private var videoDropped: (() -> Unit)? = null
    private var waiting: View? = null
    private var codePending = false
    private var savedAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_AUTO
    private var insetTop = 0
    private var insetBottom = 0
    private var insetEnd = 0

    init { browser.pages.add(this) }

    val open get() = sheet != null
    val state get() = session.state

    fun refresh(page: CompanionTab?) {
        if (!requested) return
        val calls = if (page != null && current(page)) host.calls?.invoke() else null
        if (calls == null || page == null) return retire()
        if (session.page != page) retire()
        session.watch(calls, page) { current(page) && host.calls?.invoke() === calls }
    }

    override fun loaded(page: PageRef) = leave(page)
    override fun hidden(page: PageRef) = leave(page)
    override fun closed(page: PageRef) = leave(page)

    private fun leave(page: PageRef) {
        if (session.page?.id == page.id || codePending) retire()
    }

    fun retire() {
        session.close()
        dismiss()
        clearWaiting()
    }

    override fun close() {
        browser.pages.remove(this)
        requested = false
        retire()
    }

    fun insets(top: Int, bottom: Int, end: Int) {
        insetTop = top
        insetBottom = bottom
        insetEnd = end
        sheet?.setPaddingRelative(0, top, end, bottom)
        waiting?.let { it.layoutParams = waitingLayout() }
    }

    fun show(page: CompanionTab, watchFiles: (() -> Unit)? = null, dropped: (() -> Unit)? = null) {
        if (open || !current(page)) return
        requested = true
        if (state?.phase == CompanionCallPhase.UNAVAILABLE) session.close()
        refresh(page)
        if (session.page != page) return
        lateinit var view: LineCallSheet
        fun here() = sheet === view && current(page)
        view = LineCallSheet(activity, object : LineCallSheet.Actions {
            override fun dismiss() {
                if (sheet === view) this@LineCallOwnerView.dismiss()
            }

            override fun current(state: CompanionCallStatus) = here() && session.state === state && !session.pending

            override fun refresh() {
                if (!here()) return
                dismiss()
                session.close()
                show(page)
            }

            override fun notice(label: Int) {
                if (here()) browser.note(activity.getText(label))
            }

            override fun choose(state: CompanionCallStatus, recipient: CompanionRecipient) {
                if (here() && !activity.lineOffline() && session.choose(state, recipient)) render()
            }

            override fun cancel(state: CompanionCallStatus) {
                if (!here()) return
                val accepted = session.cancel(state)
                if (videoDropped != null) dismiss() else if (accepted) render()
            }

            override fun code(state: CompanionCallStatus) {
                val transport = host.transport ?: return
                if (!here() || codePending || activity.lineOffline() || !session.useCode(state)) return
                requested = false
                codePending = true
                fun finish(offer: CompanionAttachOffer?) {
                    if (!here() || !codePending) return
                    val copied = offer != null && offer.expiresAt > Instant.now() && activity.copyConnectPrompt(offer.code)
                    if (copied) thread(page).attachOffer = offer
                    dismiss()
                    browser.note(activity.getText(if (copied) R.string.line_who_copied else R.string.line_who_failed))
                }
                val offer = thread(page).attachOffer?.takeIf { it.expiresAt > Instant.now() }
                if (offer != null) finish(offer)
                else runCatching { transport.offerAttachCode(page.group) }
                    .onFailure { finish(null) }
                    .onSuccess { it.whenCompleteAsync({ value, error -> finish(value.takeIf { error == null }) }, main) }
            }

            override fun draft(words: String) {
                if (!here() || !wordsOnly()) return
                thread(page).draft = words
                draftChanged()
            }

            override fun send(state: CompanionCallStatus, words: String) {
                if (!here() || !wordsOnly() || activity.lineOffline()) return
                val active = thread(page)
                if (active.draft != words) return
                val revision = active.draftRevision
                view.submission(true)
                val accepted = session.send(state, words) { ok ->
                    if (ok && active.draftRevision == revision) {
                        active.draft = ""
                        draftChanged()
                    }
                    if (here()) {
                        if (ok) dismiss() else view.submission(false)
                        browser.note(activity.getText(if (ok) R.string.line_call_sent else R.string.line_chat_no_reply_detail))
                    }
                }
                if (!accepted) view.submission(false)
            }
        }, session.options(), task?.let { selected -> {
            if (here()) {
                dismiss()
                selected()
            }
        } })
        sheet = view
        videoWatch = watchFiles
        videoDropped = dropped
        view.setPaddingRelative(0, insetTop, insetEnd, insetBottom)
        clearWaiting()
        savedAccessibility = browser.importantForAccessibility
        browser.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        modal(true)
        parent.addView(view, FrameLayout.LayoutParams(-1, -1))
        render()
    }

    fun dismiss(): Boolean {
        val here = sheet ?: return false
        val drop = videoDropped
        videoDropped = null
        videoWatch = null
        sheet = null
        codePending = false
        here.close()
        parent.removeView(here)
        browser.importantForAccessibility = savedAccessibility
        modal(false)
        updateWaiting()
        drop?.invoke()
        return true
    }

    private fun render() {
        val page = session.page ?: return
        val watch = videoWatch
        sheet?.render(state, thread(page).draft, wordsOnly(), host.transport != null, session.pending,
            offline = activity.lineOffline(), watchFiles = watch?.let { action ->
                {
                    if (videoWatch === action && current(page) && state?.canSend == true && !activity.lineOffline()) {
                        videoDropped = null
                        dismiss()
                        action()
                    }
                }
            })
    }

    private fun changed() {
        if (open) render() else updateWaiting()
    }

    private fun waitingLayout() = FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM).apply {
        val gap = activity.lineDp(8)
        setMargins(gap, 0, gap, gap + insetBottom)
    }

    private fun clearWaiting() {
        val old = waiting ?: return
        waiting = null
        parent.removeView(old)
        browser.coverBar(this, false)
    }

    /** Closing the picker does not cancel the call. Cancel remains in the bar while waiting. */
    private fun updateWaiting() {
        val offered = state
        val wasWaiting = waiting != null
        clearWaiting()
        if (offered?.phase != CompanionCallPhase.WAITING || !offered.canCancel) {
            if (wasWaiting && offered != null && offered.phase in setOf(CompanionCallPhase.NOBODY, CompanionCallPhase.LEFT)) {
                browser.note(activity.getText(offered.phase.callWords()))
            }
            return
        }
        val label = activity.getText(R.string.line_call_waiting)
        val cancel = LineButtons.button(activity, activity.getText(R.string.line_call_cancel), LineButtons.Style.NOTE) {
            session.cancel(offered)
        }
        val bar = LineRows.row(activity, label, face = LineStates.waiting(activity, label), end = cancel).apply {
            background = activity.lineShape(LineFill.sheet, 30)
            setPadding(0, 0, activity.lineDp(8), 0)
            isClickable = true
        }
        waiting = bar
        browser.coverBar(this, true)
        parent.addView(bar, waitingLayout())
    }
}
