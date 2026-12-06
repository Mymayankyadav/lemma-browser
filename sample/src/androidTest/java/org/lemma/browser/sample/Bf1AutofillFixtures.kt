// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.sample

import android.app.Activity
import android.view.View
import android.view.ViewGroup
import junit.framework.Assert.assertEquals
import junit.framework.Assert.assertFalse
import junit.framework.Assert.assertTrue
import org.lemma.browser.shell.autofill.AndroidPasswordFilling
import org.mozilla.geckoview.GeckoView

object Bf1AutofillFixtures {
    @JvmStatic fun verifyPolicy(activity: Activity) {
        val browser = checkNotNull(geckoView(activity.window.decorView)) { "The manual tab has no Gecko view" }
        assertTrue(browser.autofillEnabled)
        assertEquals(View.IMPORTANT_FOR_AUTOFILL_YES, browser.importantForAutofill)
        assertEquals(View.IMPORTANT_FOR_AUTOFILL_NO,
            activity.findViewById<View>(org.lemma.browser.shell.R.id.browser_address).importantForAutofill)

        // API 35's emulator image does not include the owner's password manager.
        val privateView = GeckoView(activity)
        AndroidPasswordFilling.configure(privateView, personal = false)
        assertFalse(privateView.autofillEnabled)
        assertEquals(View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS, privateView.importantForAutofill)
    }

    private fun geckoView(view: View): GeckoView? {
        if (view is GeckoView) return view
        if (view !is ViewGroup) return null
        for (index in 0 until view.childCount) geckoView(view.getChildAt(index))?.let { return it }
        return null
    }
}
