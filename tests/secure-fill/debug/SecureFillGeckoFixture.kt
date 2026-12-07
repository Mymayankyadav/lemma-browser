// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.securefill

import org.lemma.browser.agent.DriveStep
import org.lemma.browser.agent.ElementRef
import org.lemma.browser.agent.GeckoDriveBrowser
import java.util.concurrent.CompletionStage

/** Tests trusted Gecko input on a loopback page. Policy and approval are tested in SecureFillChecks. */
object SecureFillGeckoFixture {
    fun typeSyntheticCode(browser: GeckoDriveBrowser, field: ElementRef): CompletionStage<Boolean> {
        val digits = CodeDigits(charArrayOf('5', '9', '3', '7'))
        return browser.prepare(DriveStep.SecureFill(field, FillKind.CODE)).thenCompose { prepared ->
            checkNotNull(prepared as? PreparedSecureFill).typeCode(digits) { if (browser.isAvailable()) 3_000L else 0L }
        }.whenComplete { _, _ -> digits.wipe() }
    }
}
