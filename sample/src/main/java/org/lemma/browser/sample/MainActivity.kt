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
import android.widget.Button
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.OnBackPressedCallback
import org.lemma.browser.shell.ManualTabView
import org.lemma.browser.shell.MenuAction
import org.lemma.browser.shell.MenuGroup
import org.lemma.browser.shell.MenuTarget
import org.lemma.browser.shell.PrivateTabsActivity
import org.lemma.browser.shell.provenance.BrowserProvenance
import org.lemma.browser.shell.provenance.ProvenanceActions
import org.lemma.browser.shell.provenance.ProvenanceSelection

internal const val CATALOGUE = "http://127.0.0.1:8765/"

class MainActivity : ComponentActivity() {
    private lateinit var tray: ManualTabView
    private var aiFixture: AiFixturePanel? = null
    private var provenance: BrowserProvenance? = null
    private val chooseImage = registerForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        uri?.let { provenance?.findSource(ProvenanceSelection.File(it)) }
    }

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
        val provenanceStore = if (fixtureAvailable) SampleProvenanceStore(this) else null
        tray = ManualTabView.personal(this, CATALOGUE, privateEntry, b6Fixture + listOfNotNull(aiFixture))
        setContentView(tray)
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
                if (!tray.onBackPressed()) {
                    isEnabled = false
                    onBackPressedDispatcher.onBackPressed()
                    isEnabled = true
                }
            }
        })
    }

    private fun selectedPersonalTab(): ManualTabView.SelectedTab? =
        if (::tray.isInitialized) tray.selectedPersonalTab() else null

    private fun openFixture(component: String) {
        startActivity(Intent().setClassName(packageName, component))
    }

    override fun onPause() {
        aiFixture?.stop()
        provenance?.stop()
        super.onPause()
    }

    override fun onPictureInPictureModeChanged(inPictureInPictureMode: Boolean, newConfig: Configuration) {
        super.onPictureInPictureModeChanged(inPictureInPictureMode, newConfig)
        if (::tray.isInitialized) tray.onPictureInPictureModeChanged(inPictureInPictureMode)
    }

    override fun onDestroy() {
        provenance?.close()
        if (::tray.isInitialized) tray.close()
        super.onDestroy()
    }
}
