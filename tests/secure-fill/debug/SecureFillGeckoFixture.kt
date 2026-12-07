// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.securefill

import android.app.Activity
import android.os.Handler
import android.os.Looper
import org.lemma.browser.agent.DriveGeckoView
import org.lemma.browser.agent.DriveLifecycle
import org.lemma.browser.agent.DriveStep
import org.lemma.browser.agent.ElementRef
import org.lemma.browser.agent.GeckoDriveBrowser
import org.lemma.browser.agent.PauseReason
import java.util.concurrent.CompletionStage
import java.util.concurrent.CompletableFuture

/** Tests trusted Gecko input on a loopback page. Policy and approval are tested in SecureFillChecks. */
object SecureFillGeckoFixture {
    fun typeSyntheticCode(browser: GeckoDriveBrowser, field: ElementRef): CompletionStage<Boolean> =
        typeSyntheticCode(browser, field) { _, edit -> edit }

    fun typeSyntheticCodeSettled(browser: GeckoDriveBrowser, field: ElementRef): CompletionStage<Pair<Boolean, Boolean>> =
        typeSyntheticCode(browser, field) { prepared, edit ->
            edit.handle { applied, failure -> applied == true && failure == null }.thenCompose { applied ->
                prepared.revokeInput().thenApply { retired -> applied to retired }
            }
        }

    private fun <T> typeSyntheticCode(
        browser: GeckoDriveBrowser,
        field: ElementRef,
        afterEdit: (PreparedSecureFill, CompletionStage<Boolean>) -> CompletionStage<T>,
    ): CompletionStage<T> {
        val digits = CodeDigits(charArrayOf('5', '9', '3', '7'))
        return browser.prepare(DriveStep.SecureFill(field, FillKind.CODE)).thenCompose { prepared ->
            val target = checkNotNull(prepared as? PreparedSecureFill)
            val edit = target.typeCode(digits, fixtureInput(browser)).whenComplete { _, _ -> digits.wipe() }
            afterEdit(target, edit)
        }.whenComplete { _, _ -> digits.wipe() }
    }

    fun requestSyntheticDataset(
        browser: GeckoDriveBrowser,
        field: ElementRef,
        cancelled: CompletionStage<Unit>? = null,
        requestDataset: (Int, () -> Boolean) -> CompletionStage<Boolean>,
    ): CompletionStage<Boolean> = browser.prepare(DriveStep.SecureFill(field, FillKind.PASSWORD)).thenCompose { prepared ->
        val finished = CompletableFuture<Unit>()
        cancelled?.whenComplete { _, _ -> finished.complete(Unit) }
        checkNotNull(prepared as? PreparedSecureFill).fillPassword(requestDataset, fixtureInput(browser), finished)
            .whenComplete { _, _ -> finished.complete(Unit) }
    }

    fun checkDriveFocusTransitions(activity: Activity): CompletableFuture<Unit> {
        val view = DriveGeckoView(activity)
        val reasons = mutableListOf<PauseReason>()
        val lifecycle = DriveLifecycle(activity, view) { reasons.add(it) }
        var checkoutTapRevoked = false
        lifecycle.onWindowExit = { checkoutTapRevoked = true }
        try {
            view.securePromptOwnsFocus = { true }
            view.onWindowFocusChanged(false)
            lifecycle.onActivityPaused(activity)
            lifecycle.onActivityStopped(activity)
            check(reasons == listOf(PauseReason.WINDOW_FOCUS, PauseReason.WINDOW_FOCUS, PauseReason.ACTIVITY_STOP))
            check(!checkoutTapRevoked)

            view.securePromptOwnsFocus = { false }
            view.onWindowFocusChanged(false)
            check(checkoutTapRevoked && reasons.size == 3)
        } catch (failure: Throwable) {
            lifecycle.close()
            throw failure
        }

        val result = CompletableFuture<Unit>()
        Handler(Looper.getMainLooper()).post {
            try {
                check(reasons.size == 4 && reasons.last() == PauseReason.LEFT)
                result.complete(Unit)
            } catch (failure: Throwable) {
                result.completeExceptionally(failure)
            } finally {
                lifecycle.close()
            }
        }
        return result
    }

    private fun fixtureInput(browser: GeckoDriveBrowser): SecureInput {
        fun budget() = if (browser.isAvailable()) 3_000L else 0L
        return SecureInput(::budget, ::budget)
    }
}
