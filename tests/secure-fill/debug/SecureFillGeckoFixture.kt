// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.securefill

import org.lemma.browser.agent.DriveStep
import org.lemma.browser.agent.ElementRef
import org.lemma.browser.agent.GeckoDriveBrowser
import java.util.concurrent.CompletionStage
import java.util.concurrent.CompletableFuture

/** Tests trusted Gecko input on a loopback page. Policy and approval are tested in SecureFillChecks. */
object SecureFillGeckoFixture {
    fun typeSyntheticCode(browser: GeckoDriveBrowser, field: ElementRef): CompletionStage<Boolean> {
        val digits = CodeDigits(charArrayOf('5', '9', '3', '7'))
        return browser.prepare(DriveStep.SecureFill(field, FillKind.CODE)).thenCompose { prepared ->
            checkNotNull(prepared as? PreparedSecureFill).typeCode(digits, fixtureInput(browser))
        }.whenComplete { _, _ -> digits.wipe() }
    }

    fun requestSyntheticDataset(
        browser: GeckoDriveBrowser,
        field: ElementRef,
        requestDataset: (Int, () -> Boolean) -> CompletionStage<Boolean>,
    ): CompletionStage<Boolean> = browser.prepare(DriveStep.SecureFill(field, FillKind.PASSWORD)).thenCompose { prepared ->
        val finished = CompletableFuture<Unit>()
        checkNotNull(prepared as? PreparedSecureFill).fillPassword(requestDataset, fixtureInput(browser), finished)
            .whenComplete { _, _ -> finished.complete(Unit) }
    }

    private fun fixtureInput(browser: GeckoDriveBrowser): SecureInput {
        fun budget() = if (browser.isAvailable()) 3_000L else 0L
        return SecureInput(::budget, ::budget)
    }
}
