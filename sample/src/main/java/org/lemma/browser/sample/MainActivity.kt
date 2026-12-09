/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */
package org.lemma.browser.sample

import android.content.Intent
import android.content.res.Configuration
import android.content.pm.ApplicationInfo
import android.os.Build
import android.os.Bundle
import android.view.View
import android.widget.Button
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback
import org.lemma.browser.shell.ManualTabView
import org.lemma.browser.shell.PrivateTabsActivity
import org.lemma.browser.shell.settings.BrowserActivityActions

internal const val CATALOGUE = "http://127.0.0.1:8765/"

class MainActivity : ComponentActivity() {
    private lateinit var tray: ManualTabView
    private var aiFixture: AiFixturePanel? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val privateAvailable = Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q
        val privateEntry: () -> Unit = { PrivateTabsActivity.openSwitcher(this, CATALOGUE) }
        val fixtureAvailable = privateAvailable && applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE != 0
        val b6Fixture = if (fixtureAvailable) listOf(Button(this).apply {
            setText(R.string.open_private_fixture)
            isAllCaps = false
            setOnClickListener { openFixture("org.lemma.browser.core.PrivateBrowserFixtureActivity") }
        }) else emptyList()
        aiFixture = if (fixtureAvailable) AiFixturePanel(this, ::selectedPersonalTab) else null
        tray = ManualTabView.personal(this, CATALOGUE, privateEntry, b6Fixture + listOfNotNull(aiFixture))
        setContentView(tray)
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (!tray.onBackPressed()) {
                    isEnabled = false
                    onBackPressedDispatcher.onBackPressed()
                    isEnabled = true
                }
            }
        })
        if (savedInstanceState == null) openExternalLink(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        openExternalLink(intent)
    }

    private fun openExternalLink(request: Intent?) {
        if (request?.action != Intent.ACTION_VIEW) return
        val address = request.dataString ?: return
        val actions = browserActivityActions()
        if (actions != null) actions.openExternalAddress(address)
        else Toast.makeText(this, R.string.browser_link_unavailable, Toast.LENGTH_SHORT).show()
    }

    private fun browserActivityActions(): BrowserActivityActions? {
        if (!::tray.isInitialized) return null
        val browser: View = tray
        return browser as? BrowserActivityActions
    }

    private fun selectedPersonalTab(): ManualTabView.SelectedTab? =
        if (::tray.isInitialized) tray.selectedPersonalTab() else null

    private fun openFixture(component: String) {
        startActivity(Intent().setClassName(packageName, component))
    }

    override fun onPause() {
        aiFixture?.stop()
        super.onPause()
    }

    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        browserActivityActions()?.onUserLeaveHint()
    }

    override fun onPictureInPictureModeChanged(inPictureInPictureMode: Boolean, newConfig: Configuration) {
        super.onPictureInPictureModeChanged(inPictureInPictureMode, newConfig)
        if (::tray.isInitialized) tray.onPictureInPictureModeChanged(inPictureInPictureMode)
    }

    override fun onDestroy() {
        if (::tray.isInitialized) tray.close()
        super.onDestroy()
    }
}
