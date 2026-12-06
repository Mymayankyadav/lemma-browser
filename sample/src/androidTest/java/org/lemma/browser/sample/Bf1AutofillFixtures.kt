// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.sample

import android.app.Activity
import android.app.Instrumentation
import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import junit.framework.Assert.assertEquals
import junit.framework.Assert.assertFalse
import junit.framework.Assert.assertNotNull
import junit.framework.Assert.assertTrue
import org.lemma.browser.shell.autofill.AndroidPasswordFilling
import org.mozilla.geckoview.Autofill
import org.mozilla.geckoview.GeckoView

object Bf1AutofillFixtures {
    @JvmStatic fun verifyPolicy(activity: Activity, instrumentation: Instrumentation) {
        lateinit var browser: GeckoView
        var addressImportance = View.IMPORTANT_FOR_AUTOFILL_AUTO
        var privateImportance = View.IMPORTANT_FOR_AUTOFILL_AUTO
        var privateEnabled = true
        var personalImportance = View.IMPORTANT_FOR_AUTOFILL_AUTO
        var personalEnabled = false
        var delegate: Autofill.Delegate? = null
        instrumentation.runOnMainSync {
            browser = checkNotNull(geckoView(activity.window.decorView)) { "The manual tab has no Gecko view" }
            personalImportance = browser.importantForAutofill
            personalEnabled = browser.autofillEnabled
            delegate = browser.session?.autofillDelegate
            addressImportance = activity.findViewById<View>(org.lemma.browser.shell.R.id.browser_address).importantForAutofill

            val privateView = GeckoView(activity)
            AndroidPasswordFilling.configure(privateView, personal = false)
            privateImportance = privateView.importantForAutofill
            privateEnabled = privateView.autofillEnabled
        }
        assertTrue(personalEnabled)
        assertEquals(View.IMPORTANT_FOR_AUTOFILL_YES, personalImportance)
        assertNotNull("The live Gecko session did not install the Android Autofill delegate", delegate)
        assertEquals(View.IMPORTANT_FOR_AUTOFILL_NO, addressImportance)
        assertFalse(privateEnabled)
        assertEquals(View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS, privateImportance)

        // The emulator has no owner vault. Verify Gecko prepares both fields for Android Autofill.
        val expectedFields = setOf("username", "password")
        var fields = emptySet<String>()
        val deadline = SystemClock.elapsedRealtime() + 10_000
        do {
            instrumentation.runOnMainSync {
                browser.session?.autofillSession?.root?.let { root -> fields = fieldNames(root).toSet() }
            }
            if (fields.containsAll(expectedFields)) return
            SystemClock.sleep(100)
        } while (SystemClock.elapsedRealtime() < deadline)
        assertEquals("Gecko did not expose both sign-in fields", expectedFields, fields)
    }

    private fun fieldNames(node: Autofill.Node): Sequence<String> = sequence {
        node.getAttribute("name")?.let { yield(it) }
        for (child in node.children) yieldAll(fieldNames(child))
    }

    private fun geckoView(view: View): GeckoView? {
        if (view is GeckoView) return view
        if (view !is ViewGroup) return null
        for (index in 0 until view.childCount) geckoView(view.getChildAt(index))?.let { return it }
        return null
    }
}
