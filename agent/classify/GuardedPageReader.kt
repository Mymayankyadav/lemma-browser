// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.agent.classify

import org.lemma.browser.agent.DriveGuard
import org.lemma.browser.agent.DriveScheduler
import org.lemma.browser.agent.GeckoDriveBrowser
import org.lemma.browser.agent.GuardLease
import org.lemma.browser.agent.MappedPage
import org.lemma.browser.agent.PageMapper
import org.lemma.browser.agent.PageRead
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CompletionStage
import java.util.concurrent.Executor

internal class GuardedPage(val page: MappedPage, val publication: PageMapper.ReadPublication)

/** A B12 read shared by the native seat and its review check. Only the caller publishes the result. */
internal class GuardedPageReader(
    private val browser: GeckoDriveBrowser,
    private val guard: DriveGuard,
    private val scheduler: DriveScheduler,
) {
    private val ui = Executor { task -> scheduler.dispatch(task::run) }

    fun read(
        binding: GeckoDriveBrowser.ReadBinding,
        request: PageRead,
        authorized: () -> Boolean,
        beforeRead: (() -> CompletionStage<Boolean>)? = null,
        reviewOnly: Boolean = false,
    ): CompletableFuture<GuardedPage> {
        val result = CompletableFuture<GuardedPage>()
        var lease: GuardLease? = null
        var page: MappedPage? = null
        fun current() = !result.isDone && browser.readBinding() == binding && authorized()
        result.whenComplete { accepted, _ -> scheduler.dispatch {
            if (accepted == null) {
                runCatching { lease?.cancel() }
                page?.screenshot?.recycle()
            }
            lease = null
            page = null
        } }
        try {
            if (!current()) throw IncompleteReview()
            guard.arm(binding.context).thenComposeAsync({ armed ->
                if (armed == null || !current()) {
                    runCatching { armed?.cancel() }
                    throw IncompleteReview()
                }
                lease = armed
                beforeRead?.invoke() ?: CompletableFuture.completedFuture(true)
            }, ui).thenComposeAsync({ ready ->
                if (ready != true || !current()) throw IncompleteReview()
                browser.read(binding, request, reviewOnly)
            }, ui).thenComposeAsync({ snapshot ->
                if (!current()) {
                    snapshot.screenshot?.recycle()
                    throw IncompleteReview()
                }
                page = snapshot
                browser.validateReadAfterGuard(binding, snapshot, checkNotNull(lease), ::current).thenApplyAsync({ proof ->
                    if (proof == null || proof.snapshot !== snapshot.snapshotProof || !current()) throw IncompleteReview()
                    GuardedPage(snapshot, proof)
                }, ui)
            }, ui).whenComplete { snapshot, failure ->
                if (failure == null) result.complete(snapshot) else result.completeExceptionally(failure)
            }
        } catch (failure: RuntimeException) {
            result.completeExceptionally(failure)
        }
        return result
    }
}
