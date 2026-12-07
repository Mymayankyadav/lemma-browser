// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.autofill

import android.view.View
import org.mozilla.geckoview.GeckoView

/** Gecko's virtual form fields are filled by the owner's selected Android Autofill service. */
object AndroidPasswordFilling {
    fun configure(view: GeckoView, personal: Boolean) {
        view.importantForAutofill = if (personal) View.IMPORTANT_FOR_AUTOFILL_YES
            else View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS
        view.setAutofillEnabled(personal)
    }
}
