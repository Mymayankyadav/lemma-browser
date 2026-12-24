// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.window

import android.content.SharedPreferences
import android.content.pm.ActivityInfo
import java.lang.reflect.Proxy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.lemma.browser.shell.omnibox.BrowserChromePreferences

/** One browser is offered only where reordering two windows can never close one of them. */
class B60OneWindowTest {
    private val application = "org.lemma.host"
    private val browser = WindowRules(ActivityInfo.LAUNCH_SINGLE_TOP, ActivityInfo.DOCUMENT_LAUNCH_NEVER,
        "org.lemma.host.browser", application, exported = false, hiddenFromRecents = false)
    private val privateWindow = WindowRules(ActivityInfo.LAUNCH_SINGLE_TOP, ActivityInfo.DOCUMENT_LAUNCH_NONE,
        "org.lemma.host.browser", "$application:lemma_private", exported = false, hiddenFromRecents = false)

    private fun shares(first: WindowRules = browser, second: WindowRules = privateWindow) =
        canShareOneTask(first, second, application)

    @Test fun twoPlainWindowsOfOneAffinityShareATask() {
        assertTrue(shares())
        assertTrue(shares(browser.copy(launchMode = ActivityInfo.LAUNCH_MULTIPLE)))
        assertTrue("An app may export its browser window", shares(browser.copy(exported = true)))
    }

    @Test fun aLaunchModeThatClearsOtherWindowsIsRefused() {
        for (mode in listOf(ActivityInfo.LAUNCH_SINGLE_TASK, ActivityInfo.LAUNCH_SINGLE_INSTANCE,
            ActivityInfo.LAUNCH_SINGLE_INSTANCE_PER_TASK)) {
            assertFalse("browser $mode", shares(browser.copy(launchMode = mode)))
            assertFalse("private $mode", shares(second = privateWindow.copy(launchMode = mode)))
        }
    }

    @Test fun aWindowThatOpensItsOwnTaskIsRefused() {
        for (mode in listOf(ActivityInfo.DOCUMENT_LAUNCH_ALWAYS, ActivityInfo.DOCUMENT_LAUNCH_INTO_EXISTING)) {
            assertFalse(shares(browser.copy(documentLaunchMode = mode)))
            assertFalse(shares(second = privateWindow.copy(documentLaunchMode = mode)))
        }
        assertFalse(shares(second = privateWindow.copy(taskAffinity = "org.lemma.host.lemma_private")))
        assertFalse(shares(browser.copy(taskAffinity = null), privateWindow.copy(taskAffinity = null)))
        assertFalse(shares(browser.copy(taskAffinity = ""), privateWindow.copy(taskAffinity = "")))
    }

    @Test fun privateStaysInItsOwnClosedProcess() {
        assertFalse(shares(second = privateWindow.copy(process = application)))
        assertFalse(shares(second = privateWindow.copy(exported = true)))
        assertFalse(shares(browser.copy(process = "$application:other")))
    }

    @Test fun neitherWindowMayHideTheBrowserFromRecents() {
        assertFalse(shares(second = privateWindow.copy(hiddenFromRecents = true)))
        assertFalse(shares(browser.copy(hiddenFromRecents = true)))
    }

    @Test fun aHostOptsInAndTheEarlierLookOrAnOldAndroidKeepsSeparateWindows() {
        val values = mutableMapOf<String, Any?>()
        val preferences = BrowserChromePreferences(fakePreferences(values))
        preferences.v12Look = true
        preferences.privateByDefault = true
        assertFalse("Off until a host asks for it", preferences.oneWindow)
        assertFalse(preferences.oneWindowEnabled(35))

        preferences.oneWindow = true
        assertEquals(true, values["b60_one_window"])
        assertTrue(preferences.oneWindowEnabled(29))
        assertTrue(preferences.oneWindowEnabled(35))
        assertFalse(preferences.oneWindowEnabled(28))

        preferences.v12Look = false
        assertFalse(preferences.oneWindowEnabled(35))
        preferences.v12Look = true
        preferences.privateByDefault = false
        assertFalse(preferences.oneWindowEnabled(35))
    }

    @Test fun theOwnersSettingForNewTabsDecidesOnTopOfTheHost() {
        val values = mutableMapOf<String, Any?>()
        val preferences = BrowserChromePreferences(fakePreferences(values))
        preferences.v12Look = true
        preferences.privateByDefault = false
        assertFalse(preferences.oneWindowPossible(35))
        preferences.oneWindow = true
        assertTrue(preferences.oneWindowPossible(29))
        assertFalse(preferences.oneWindowPossible(28))
        assertFalse(preferences.oneWindowEnabled(35))
        preferences.v12Look = false
        assertFalse(preferences.oneWindowPossible(35))
    }

    @Test fun anOpenPrivateWindowStaysPartOfTheBrowser() {
        val browser = "Browser"
        val hidden = "Private"
        val handover = "Handover"
        fun both(base: String?, top: String?, count: Int) = holdsBoth(TaskWindows(base, top, count), browser, hidden)
        assertTrue("Personal in front", both(hidden, browser, 2))
        assertTrue("Private in front", both(browser, hidden, 2))
        assertTrue("Personal came forward without a reorder", both(browser, browser, 2))
        assertTrue("A page on its way to Personal", both(browser, handover, 3))
        assertTrue(both(hidden, handover, 3))
        assertFalse("Personal alone", both(browser, browser, 1))
        assertFalse("Private alone", both(hidden, hidden, 1))
        assertFalse("A picker above Personal", both(browser, handover, 2))
        assertFalse("Another task", both(handover, handover, 3))
        assertFalse(both(null, null, 0))
    }

    @Test fun thePrivateWindowItselfDecidesInItsOwnProcess() {
        val values = mutableMapOf<String, Any?>()
        val store = fakePreferences(values)
        assertTrue(BrowserChromePreferences(store, launchOneWindow = true).oneWindow)
        assertTrue("Private never writes the host's setting", values.isEmpty())
        BrowserChromePreferences(store).oneWindow = true
        assertFalse(BrowserChromePreferences(store, launchOneWindow = false).oneWindow)
    }

    private fun fakePreferences(values: MutableMap<String, Any?>): SharedPreferences {
        lateinit var editor: SharedPreferences.Editor
        editor = Proxy.newProxyInstance(javaClass.classLoader, arrayOf(SharedPreferences.Editor::class.java)) { proxy, method, args ->
            if (method.name == "putBoolean") values[args[0] as String] = args[1]
            if (method.returnType == SharedPreferences.Editor::class.java) proxy else null
        } as SharedPreferences.Editor
        return Proxy.newProxyInstance(javaClass.classLoader, arrayOf(SharedPreferences::class.java)) { _, method, args ->
            when (method.name) {
                "edit" -> editor
                "getBoolean" -> values[args[0] as String] ?: args[1]
                else -> error(method.name)
            }
        } as SharedPreferences
    }
}
