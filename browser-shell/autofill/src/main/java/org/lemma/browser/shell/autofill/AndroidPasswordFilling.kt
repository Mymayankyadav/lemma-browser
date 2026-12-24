// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.autofill

import android.view.View
import android.view.autofill.AutofillManager
import android.graphics.Rect
import org.mozilla.geckoview.GeckoView

/** Gecko's virtual form fields are filled by the owner's selected Android Autofill service. */
object AndroidPasswordFilling {
    fun configure(view: GeckoView, personal: Boolean) {
        view.importantForAutofill = if (personal) View.IMPORTANT_FOR_AUTOFILL_YES
            else View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS
        view.setAutofillEnabled(personal)
    }

    /** Ask Android about the ordinary box Gecko has just focused. Never inspect the
     * value or publish the form structure ourselves. The service retains its chooser. */
    internal fun another(view: GeckoView): Boolean {
        val session = view.session ?: return false
        if (!view.autofillEnabled || session.settings.usePrivateMode || !view.hasWindowFocus() ||
            !view.isShown || !session.isOpen) return false
        val manager = view.context.getSystemService(AutofillManager::class.java) ?: return false
        if (!manager.isEnabled) return false
        val fields = session.autofillSession ?: return false
        val target = fields.focused ?: return false
        val data = fields.focusedData ?: return false
        val type = target.getAttribute("type")?.lowercase().orEmpty()
        if (type !in setOf("", "email", "text", "tel") || !target.enabled || !target.focusable) return false
        val description = listOf("autocomplete", "aria-label", "name", "id", "placeholder")
            .joinToString(" ") { target.getAttribute(it).orEmpty() }
        if (protectedBox.containsMatchIn(description)) return false
        val bounds = Rect(target.screenRect)
        if (bounds.isEmpty && !view.getGlobalVisibleRect(bounds)) return false
        manager.requestAutofill(view, data.id, bounds)
        return true
    }

    private val protectedBox = Regex(
        "password|username|passcode|passkey|one.?time|otp|pin|cc-|card|cvv|cvc|csc|bank|iban|security|verification|token",
        RegexOption.IGNORE_CASE,
    )
}
