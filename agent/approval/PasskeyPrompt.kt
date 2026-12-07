// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.agent.approval

import org.lemma.browser.agent.DriveScheduler
import org.lemma.browser.agent.StepRunner
import org.lemma.browser.rules.PasskeyRequirement
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CompletionStage

enum class PasskeyChoice { APPROVE, YOUR_TURN, BLOCK }

sealed interface PasskeyReply {
    class Signed(val approval: SignedApproval) : PasskeyReply
    data object YourTurn : PasskeyReply
    data object Blocked : PasskeyReply
}

/** One native sheet, owned by the Drive UI thread. The caller must verify its reply at the effect boundary. */
class PasskeyPrompt private constructor(
    val summary: ApprovalSummary,
    private val authority: ApprovalAuthority,
    private val scheduler: DriveScheduler,
    private val canStartSigning: () -> Boolean,
) {
    @Volatile private var shownAtMs: Long? = null
    private val reply = CompletableFuture<PasskeyReply>()
    val result: CompletionStage<PasskeyReply> get() = reply.thenApply { it }
    private val retiredReply = CompletableFuture<Unit>()
    internal val retirement: CompletionStage<Unit> get() = retiredReply.thenApply { it }
    var signing = false
        private set
    private var nativeWindowLostFocus = false
    private var nativeWindowReturnedFocus = false
    internal val awaitingNativeWindow: Boolean get() = signing && !nativeWindowReturnedFocus
    @Volatile private var retired = false
    private var signed: SignedApproval? = null
    private var signingRequest: CompletableFuture<SignedApproval?>? = null
    private var timeout: AutoCloseable? = null

    /** Start the tap guard and timeout when the attached sheet is first drawn. */
    fun markPresented(): Boolean {
        if (retired || shownAtMs != null) return false
        val now = scheduler.nowMillis()
        timeout = scheduler.after(StepRunner.APPROVAL_TIMEOUT_MS, ::cancel)
        shownAtMs = now
        return true
    }

    fun approvalTimeLeftMs(): Long = shownAtMs?.let {
        (it + StepRunner.APPROVAL_TIMEOUT_MS - scheduler.nowMillis()).coerceAtLeast(0)
    } ?: StepRunner.APPROVAL_TIMEOUT_MS

    fun codeTimeLeftMs(): Long? {
        val code = summary.details as? ApprovalDetails.Code ?: return null
        val now = authority.nowMillis()
        return if (now < code.receivedAtMs) 0 else (code.expiresAtMs - now).coerceAtLeast(0)
    }

    fun canChoose(choice: PasskeyChoice): Boolean {
        val shown = shownAtMs ?: return false
        val now = scheduler.nowMillis()
        if (retired || now - shown !in StepRunner.APPROVAL_TAP_GUARD_MS until StepRunner.APPROVAL_TIMEOUT_MS) return false
        return when (choice) {
            PasskeyChoice.APPROVE -> !reply.isDone && !signing && codeTimeLeftMs() != 0L &&
                runCatching(canStartSigning).getOrDefault(false)
            PasskeyChoice.YOUR_TURN -> !reply.isDone
            PasskeyChoice.BLOCK -> !reply.isDone || signed != null
        }
    }

    fun choose(choice: PasskeyChoice): Boolean {
        if (approvalTimeLeftMs() == 0L) cancel()
        if (!canChoose(choice)) return false
        when (choice) {
            PasskeyChoice.BLOCK -> cancel()
            PasskeyChoice.YOUR_TURN -> complete(PasskeyReply.YourTurn)
            PasskeyChoice.APPROVE -> requestSignature()
        }
        return true
    }

    fun cancel() {
        retired = true
        signed?.let { authority.discard(it.frame) }
        signed = null
        complete(PasskeyReply.Blocked)
    }

    /** The runner has consumed the signing window's one foreground resumption. */
    internal fun finishSigning() {
        signing = false
    }

    internal fun observeWindowFocus(focused: Boolean) {
        if (!signing) return
        if (!focused) nativeWindowLostFocus = true
        else if (nativeWindowLostFocus) nativeWindowReturnedFocus = true
    }

    private fun requestSignature() {
        signing = true
        try {
            val request = authority.requestSignature(summary) { !retired && approvalTimeLeftMs() > 0 }
            if (!retired) signingRequest = request
            request.whenComplete { approval, error ->
                scheduler.dispatch {
                    if (signingRequest !== request || retired) {
                        approval?.let { authority.discard(it.frame) }
                        return@dispatch
                    }
                    signingRequest = null
                    if (approval == null || error != null || approvalTimeLeftMs() == 0L || codeTimeLeftMs() == 0L) {
                        approval?.let { authority.discard(it.frame) }
                        cancel()
                        return@dispatch
                    }
                    signed = approval
                    complete(PasskeyReply.Signed(approval))
                }
            }
            if (retired) request.cancel(false)
        } catch (_: RuntimeException) {
            cancel()
        }
    }

    private fun complete(outcome: PasskeyReply) {
        if (outcome is PasskeyReply.Signed) {
            reply.complete(outcome)
            return
        }
        retired = true
        signing = false
        timeout?.close()
        timeout = null
        val request = signingRequest
        signingRequest = null
        reply.complete(outcome)
        retiredReply.complete(Unit)
        request?.cancel(false)
    }

    companion object {
        /** A blocked rule or a requirement for another action, origin, or summary leaves the step blocked. */
        fun open(
            summary: ApprovalSummary,
            requirement: PasskeyRequirement?,
            authority: ApprovalAuthority,
            scheduler: DriveScheduler,
            canStartSigning: () -> Boolean = { true },
        ): PasskeyPrompt? = if (summary.matches(requirement)) {
            PasskeyPrompt(summary, authority, scheduler, canStartSigning)
        } else null
    }
}
