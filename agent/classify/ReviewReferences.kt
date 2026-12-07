// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.agent.classify

import org.lemma.browser.agent.DriveStep
import org.lemma.browser.agent.ElementRef
import org.lemma.browser.agent.PreparedBrowserStep
import org.lemma.browser.agent.StepContext
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CompletionStage

internal data class ReviewReference(val ref: String, val role: String, val name: String, val type: String = "")

/** Only renew refs admitted by native preparation before this batch's own review reads evict them. */
internal class ReviewReferences {
    private data class Pin(val context: StepContext, val fields: ReviewReference)
    private data class Snapshot(val context: StepContext, val id: String, val entries: Map<String, ReviewReference>)
    private val pins = mutableMapOf<ElementRef, Pin>()
    private val snapshots = ArrayDeque<Snapshot>()
    private var epoch = 0L

    fun clear() {
        epoch++
        pins.clear()
        snapshots.clear()
    }

    fun capture(
        steps: List<DriveStep>, prepare: (DriveStep) -> CompletionStage<PreparedBrowserStep?>,
    ): CompletableFuture<Unit> {
        clear()
        val capturedEpoch = epoch
        var pending: CompletionStage<Unit> = CompletableFuture.completedFuture(Unit)
        for (step in steps) {
            if (step.refs().isEmpty()) continue
            if (step is DriveStep.Select && step.target.snapshotId != step.option.snapshotId) continue
            pending = pending.thenCompose {
                prepare(step).handle { prepared, _ ->
                    val context = prepared?.context
                    val target = context?.target
                    if (epoch == capturedEpoch && context?.step === step && target != null && target.ref == step.refs().first()) {
                        pins[target.ref] = Pin(context, ReviewReference(target.ref.ref, target.role, target.name, target.type))
                        if (step is DriveStep.Select && target.choiceLabel != null) {
                            pins[step.option] = Pin(context, ReviewReference(step.option.ref, "option", target.choiceLabel))
                        }
                    }
                    Unit
                }
            }
        }
        return pending.toCompletableFuture()
    }

    fun observe(context: StepContext, id: String, entries: List<ReviewReference>) {
        snapshots.addLast(Snapshot(context, id, entries.associateBy(ReviewReference::ref)))
        while (snapshots.size > 2) snapshots.removeFirst()
    }

    fun renew(step: DriveStep): DriveStep? {
        // Other valid steps may have pinned both refs. Preserve the caller's
        // same-snapshot contract so StepRunner still rejects an invalid pair.
        if (step is DriveStep.Select && step.target.snapshotId != step.option.snapshotId) return step
        val refs = step.refs()
        if (refs.isEmpty() || refs.any { it !in pins }) return step
        val bound = refs.map { pins.getValue(it) }
        val latest = snapshots.reversed().firstOrNull { current ->
            bound.all { pin -> pin.context.tabId == current.context.tabId && pin.context.page == current.context.page } &&
                refs.all { it.snapshotId.substringBefore(':') == current.id.substringBefore(':') && it.ref in current.entries }
        } ?: return step
        // Preparation uses tag names for links/selects; maps publish type only for input/button.
        if (refs.indices.any { index ->
            val observed = latest.entries.getValue(refs[index].ref)
            val pinned = bound[index].fields
            observed.ref != pinned.ref || observed.role != pinned.role || observed.name != pinned.name ||
                observed.type.isNotEmpty() && observed.type != pinned.type
        }) return null
        fun updated(ref: ElementRef) = ElementRef(latest.id, ref.ref)
        return when (step) {
            is DriveStep.Click -> step.copy(target = updated(step.target))
            is DriveStep.Type -> step.copy(target = updated(step.target))
            is DriveStep.Select -> step.copy(target = updated(step.target), option = updated(step.option))
            is DriveStep.Check -> step.copy(target = updated(step.target))
            is DriveStep.Download -> step.copy(target = updated(step.target))
            else -> step
        }
    }

    private fun DriveStep.refs(): List<ElementRef> = when (this) {
        is DriveStep.Click -> listOf(target)
        is DriveStep.Type -> listOf(target)
        is DriveStep.Select -> listOf(target, option)
        is DriveStep.Check -> listOf(target)
        is DriveStep.Download -> listOf(target)
        else -> emptyList()
    }
}
