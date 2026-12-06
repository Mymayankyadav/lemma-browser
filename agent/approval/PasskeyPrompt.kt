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
) {
    val shownAtMs = scheduler.nowMillis()
    val expiresAtMs = shownAtMs + StepRunner.APPROVAL_TIMEOUT_MS
    private val reply = CompletableFuture<PasskeyReply>()
    val result: CompletionStage<PasskeyReply> get() = reply.thenApply { it }
    var signing = false
        private set
    @Volatile private var retired = false
    private var signed: SignedApproval? = null
    private var signingRequest: CompletableFuture<SignedApproval?>? = null
    private var timeout: AutoCloseable? = scheduler.after(StepRunner.APPROVAL_TIMEOUT_MS, ::cancel)

    fun codeTimeLeftMs(): Long? {
        val code = summary.details as? ApprovalDetails.Code ?: return null
        val now = authority.nowMillis()
        return if (now < code.receivedAtMs) 0 else (code.expiresAtMs - now).coerceAtLeast(0)
    }

    fun canChoose(choice: PasskeyChoice): Boolean {
        val now = scheduler.nowMillis()
        if (retired || now !in shownAtMs + StepRunner.APPROVAL_TAP_GUARD_MS until expiresAtMs) return false
        return when (choice) {
            PasskeyChoice.APPROVE -> !reply.isDone && !signing && codeTimeLeftMs() != 0L
            PasskeyChoice.YOUR_TURN -> !reply.isDone
            PasskeyChoice.BLOCK -> !reply.isDone || signed != null
        }
    }

    fun choose(choice: PasskeyChoice): Boolean {
        if (scheduler.nowMillis() >= expiresAtMs) cancel()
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

    private fun requestSignature() {
        signing = true
        try {
            val request = authority.requestSignature(summary) { !retired && scheduler.nowMillis() < expiresAtMs }
            if (!retired) signingRequest = request
            request.whenComplete { approval, error ->
                scheduler.dispatch {
                    if (signingRequest !== request || retired) {
                        approval?.let { authority.discard(it.frame) }
                        return@dispatch
                    }
                    signingRequest = null
                    if (approval == null || error != null || scheduler.nowMillis() >= expiresAtMs || codeTimeLeftMs() == 0L) {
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
        request?.cancel(false)
    }

    companion object {
        /** A blocked rule or a requirement for another action, origin, or summary leaves the step blocked. */
        fun open(
            summary: ApprovalSummary,
            requirement: PasskeyRequirement?,
            authority: ApprovalAuthority,
            scheduler: DriveScheduler,
        ): PasskeyPrompt? = if (summary.matches(requirement)) PasskeyPrompt(summary, authority, scheduler) else null
    }
}
