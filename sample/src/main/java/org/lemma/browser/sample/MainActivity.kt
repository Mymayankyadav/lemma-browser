/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */
package org.lemma.browser.sample

import android.content.Intent
import android.content.ActivityNotFoundException
import android.content.res.Configuration
import android.content.pm.ApplicationInfo
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.view.View
import android.widget.Button
import android.widget.FrameLayout
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.OnBackPressedCallback
import org.lemma.browser.core.ProfileManager
import org.lemma.browser.shell.ManualTabView
import org.lemma.browser.shell.MenuAction
import org.lemma.browser.shell.MenuGroup
import org.lemma.browser.shell.MenuTarget
import org.lemma.browser.shell.PrivateTabsActivity
import org.lemma.browser.shell.TabGroup
import org.lemma.browser.shell.settings.BrowserActivityActions
import org.lemma.browser.shell.media.MediaSaveAttachment
import org.lemma.browser.shell.media.MediaSaveHooks
import org.lemma.browser.shell.provenance.BrowserProvenance
import org.lemma.browser.shell.provenance.ProvenanceActions
import org.lemma.browser.shell.provenance.ProvenanceSelection

internal const val CATALOGUE = "http://127.0.0.1:8765/"
internal const val DRIVE_FIXTURE_WINDOW = "org.lemma.browser.sample.DRIVE_FIXTURE_WINDOW"

class MainActivity : ComponentActivity() {
    private lateinit var tray: ManualTabView
    private var mediaSave: MediaSaveAttachment? = null
    internal val mediaSaveHooks = MediaSaveHooks()
    private var aiFixture: AiFixturePanel? = null
    private var researchFixture: B38ResearchSamplePanel? = null
    internal val researchTabTray: ManualTabView get() = tray
    private var provenance: BrowserProvenance? = null
    private val chooseImage = registerForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        uri?.let { provenance?.findSource(ProvenanceSelection.File(it)) }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val debuggable = applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE != 0
        if (debuggable && (intent.getBooleanExtra(EXTRA_GECKO_FIXTURE_WINDOW, false) ||
                intent.getBooleanExtra(DRIVE_FIXTURE_WINDOW, false))) {
            // Drive and Watch instrumentation mount their own Gecko view in this activity.
            ProfileManager(this).openPersonal(this, "about:blank") { }.close()
            setContentView(FrameLayout(this))
            return
        }
        val privateAvailable = Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q
        val privateEntry: () -> Unit = { PrivateTabsActivity.openSwitcher(this, CATALOGUE) }
        val fixtureAvailable = privateAvailable && debuggable
        val b6Fixture = if (fixtureAvailable) listOf(Button(this).apply {
            setText(R.string.open_private_fixture)
            isAllCaps = false
            setOnClickListener { openFixture("org.lemma.browser.core.PrivateBrowserFixtureActivity") }
        }) else emptyList()
        aiFixture = if (fixtureAvailable) AiFixturePanel(this, ::selectedPersonalTab) else null
        val provenanceStore = if (fixtureAvailable) SampleProvenanceStore(this) else null
        tray = ManualTabView.personal(this, CATALOGUE, privateEntry, b6Fixture + listOfNotNull(aiFixture))
        mediaSave = MediaSaveAttachment(this, tray, mediaSaveHooks)
        researchFixture = if (fixtureAvailable && intent.getBooleanExtra("org.lemma.browser.sample.RESEARCH_FIXTURE", false)) {
            B38ResearchSamplePanel(this, tray, ::showCitedGroup)
        } else null
        setContentView(researchFixture ?: tray)
        provenance = provenanceStore?.let { store ->
            tray.menuRegistry.register(MenuTarget.PAGE, MenuAction("sample.provenance.pick", MenuGroup.WITH_CLAUDE,
                getString(R.string.provenance_pick_image)) { chooseImage.launch("image/*") })
            tray.menuRegistry.register(MenuTarget.PAGE, MenuAction("sample.provenance.notes", MenuGroup.LEMMA,
                getString(R.string.provenance_notes)) { store.showNotes() })
            BrowserProvenance.install(this, tray, store.audit, ProvenanceActions(openSource = { source ->
                try {
                    startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(source.toASCIIString())))
                } catch (_: ActivityNotFoundException) {
                    android.widget.Toast.makeText(this, R.string.provenance_source_unavailable, android.widget.Toast.LENGTH_SHORT).show()
                }
            }, saveToNotes = store::save), ownerRules = store::ownerRules)
        }
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (researchFixture?.isShown == true || !tray.onBackPressed()) {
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

    override fun onResume() {
        super.onResume()
        researchFixture?.setForeground(true)
    }

    private fun selectedPersonalTab(): ManualTabView.SelectedTab? =
        if (::tray.isInitialized) tray.selectedPersonalTab() else null

    private fun showCitedGroup(group: TabGroup, addresses: List<String>): Boolean {
        if (!tray.openTabGroupAddresses(group, addresses)) return false
        setContentView(tray)
        return true
    }

    private fun openFixture(component: String) {
        startActivity(Intent().setClassName(packageName, component))
    }

    override fun onPause() {
        researchFixture?.setForeground(false)
        aiFixture?.stop()
        provenance?.stop()
        super.onPause()
    }

    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        browserActivityActions()?.onUserLeaveHint()
    }

    override fun onStart() {
        super.onStart()
        mediaSave?.setForeground(true)
    }

    override fun onStop() {
        mediaSave?.setForeground(false)
        super.onStop()
    }

    override fun onPictureInPictureModeChanged(inPictureInPictureMode: Boolean, newConfig: Configuration) {
        super.onPictureInPictureModeChanged(inPictureInPictureMode, newConfig)
        if (::tray.isInitialized) tray.onPictureInPictureModeChanged(inPictureInPictureMode)
        researchFixture?.setBubble(inPictureInPictureMode)
    }

    override fun onDestroy() {
        mediaSave?.close()
        researchFixture?.close()
        provenance?.close()
        if (::tray.isInitialized) tray.close()
        super.onDestroy()
    }

    companion object {
        const val EXTRA_GECKO_FIXTURE_WINDOW = "org.lemma.browser.sample.GECKO_FIXTURE_WINDOW"
    }
}
