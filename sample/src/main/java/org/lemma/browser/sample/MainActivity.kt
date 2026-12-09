/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */
package org.lemma.browser.sample

import android.content.Intent
import android.app.AlertDialog
import android.content.res.Configuration
import android.content.pm.ApplicationInfo
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.widget.Button
import android.widget.FrameLayout
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import org.lemma.browser.core.ProfileManager
import org.lemma.browser.shell.ManualTabView
import org.lemma.browser.shell.MenuIds
import org.lemma.browser.shell.PrivateTabsActivity
import org.lemma.browser.shell.TabGroup
import org.lemma.browser.shell.R as ShellR
import org.lemma.browser.shell.companion.CompanionBrowser
import org.lemma.browser.shell.companion.CompanionDefault
import org.lemma.browser.shell.companion.CompanionFilePicker
import org.lemma.browser.shell.companion.CompanionHost
import org.lemma.browser.shell.companion.CompanionProtectedSurfaces
import org.lemma.browser.agent.watch.WatchAudit
import org.lemma.browser.agent.watch.WatchPolicy
import org.lemma.browser.shell.omnibox.BrowserChromePreferences
import org.lemma.browser.shell.omnibox.ToolbarShortcut
import org.json.JSONArray
import org.json.JSONObject

internal const val CATALOGUE = "http://127.0.0.1:8765/"
internal const val COMPANION_DRAFTS_FIXTURE = "org.lemma.browser.sample.COMPANION_DRAFTS_FIXTURE"
internal const val DRIVE_FIXTURE_WINDOW = "org.lemma.browser.sample.DRIVE_FIXTURE_WINDOW"

class MainActivity : ComponentActivity() {
    internal val tray: ManualTabView get() = companion.browser
    internal lateinit var companion: CompanionBrowser
        private set
    internal var companionFixture: SampleCompanion? = null
        private set
    private var aiFixture: AiFixturePanel? = null
    private var researchFixture: B38ResearchSamplePanel? = null
    internal val researchTabTray: ManualTabView get() = tray
    private val aiSettings by lazy { getSharedPreferences("sample-browser-ai", MODE_PRIVATE) }
    private var picked: ((Uri?) -> Unit)? = null
    private val photo = registerForActivityResult(ActivityResultContracts.PickVisualMedia(), ::picked)
    private val pdf = registerForActivityResult(ActivityResultContracts.OpenDocument(), ::picked)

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
        val privateEntry: (() -> Unit)? = if (privateAvailable) {
            { PrivateTabsActivity.openSwitcher(this, CATALOGUE) }
        } else null
        val fixtureAvailable = privateAvailable && debuggable
        val b6Fixture = if (fixtureAvailable) listOf(Button(this).apply {
            setText(R.string.open_private_fixture)
            isAllCaps = false
            setOnClickListener { openFixture("org.lemma.browser.core.PrivateBrowserFixtureActivity") }
        }) else emptyList()
        aiFixture = if (fixtureAvailable) AiFixturePanel(this, ::selectedPersonalTab) else null
        companionFixture = if (fixtureAvailable && !intent.getBooleanExtra(COMPANION_DRAFTS_FIXTURE, false)) SampleCompanion() else null
        val fixture = companionFixture
        val host = CompanionHost(
            transport = fixture,
            contextDefault = {
                CompanionDefault.entries.firstOrNull { it.name == aiSettings.getString("default", null) }
                    ?: CompanionDefault.NOTHING
            },
            askOffForSite = { fixture != null && Uri.parse(it).host == "localhost" },
            pickFile = { kind, receive ->
                picked = receive
                if (kind == CompanionFilePicker.PHOTO) {
                    photo.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
                } else pdf.launch(arrayOf("application/pdf"))
            },
            openChat = { fixture?.openChat(it) == true },
            makeCard = { tab, answer -> saveAnswer("cards", "Card saved", tab.address, answer) },
            saveToNotes = { tab, answer -> saveAnswer("notes", "Note saved", tab.address, answer) },
            watchPolicy = WatchPolicy { origin, _ ->
                fixture != null && Uri.parse(origin.value).host?.endsWith(".localhost") == true
            },
            watchAudit = fixture?.let { fake -> WatchAudit { fake.watchAudit.add(it) } },
            protectedSurfaces = { fixture?.protectedSurfaces ?: CompanionProtectedSurfaces() },
        )
        companion = CompanionBrowser.personal(this, CATALOGUE, host, privateEntry, b6Fixture + listOfNotNull(aiFixture))
        tray.menuRegistry.register(MenuIds.Settings) { showAiSettings() }
        researchFixture = if (fixtureAvailable && intent.getBooleanExtra("org.lemma.browser.sample.RESEARCH_FIXTURE", false)) {
            B38ResearchSamplePanel(this, tray, ::showCitedGroup)
        } else null
        setContentView(researchFixture ?: companion)
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (researchFixture?.isShown == true || (!companion.back() && !tray.onBackPressed())) {
                    isEnabled = false
                    onBackPressedDispatcher.onBackPressed()
                    isEnabled = true
                }
            }
        })
    }

    override fun onResume() {
        super.onResume()
        researchFixture?.setForeground(true)
        if (::companion.isInitialized) companion.setOwnerVisible(true)
    }

    private fun selectedPersonalTab(): ManualTabView.SelectedTab? =
        if (::companion.isInitialized) tray.selectedPersonalTab() else null

    private fun picked(uri: Uri?) {
        val receive = picked
        picked = null
        receive?.invoke(uri)
    }

    private fun showAiSettings() {
        val defaults = CompanionDefault.entries
        val selected = defaults.indexOfFirst { it.name == aiSettings.getString("default", CompanionDefault.NOTHING.name) }
        AlertDialog.Builder(this).setTitle("AI in the browser · What Ask shares by default")
            .setSingleChoiceItems(arrayOf("Nothing", "Selection", "Visible text", "Page map"), selected) { dialog, which ->
                aiSettings.edit().putString("default", defaults[which].name).apply()
                dialog.dismiss()
            }.setNeutralButton(ShellR.string.b35_toolbar_shortcut) { _, _ -> showToolbarShortcuts() }
            .setNegativeButton(android.R.string.cancel, null).show()
    }

    private fun showToolbarShortcuts() {
        val preferences = BrowserChromePreferences(this)
        val choices = mapOf(
            ToolbarShortcut.FORWARD to ShellR.string.browser_forward,
            ToolbarShortcut.NEW_TAB to ShellR.string.new_tab,
            ToolbarShortcut.SHARE to ShellR.string.share_page,
            ToolbarShortcut.BOOKMARK to ShellR.string.history_save_bookmark,
            ToolbarShortcut.DRAW_TO_ASK to ShellR.string.b35_draw,
        )
        val shortcuts = choices.keys.toList()
        AlertDialog.Builder(this).setTitle(ShellR.string.b35_toolbar_shortcut)
            .setSingleChoiceItems(choices.values.map(::getString).toTypedArray(),
                shortcuts.indexOf(preferences.toolbarShortcut)) { dialog, which ->
                preferences.toolbarShortcut = shortcuts[which]
                dialog.dismiss()
            }.setNegativeButton(android.R.string.cancel, null).show()
    }

    private fun saveAnswer(key: String, message: String, address: String, answer: String) {
        val saved = JSONArray(aiSettings.getString(key, "[]"))
        saved.put(JSONObject().put("page", address).put("text", answer))
        aiSettings.edit().putString(key, saved.toString()).apply()
        Toast.makeText(this, message, Toast.LENGTH_SHORT).show()
    }

    private fun showCitedGroup(group: TabGroup, addresses: List<String>): Boolean {
        if (!tray.openTabGroupAddresses(group, addresses)) return false
        setContentView(companion)
        return true
    }

    private fun openFixture(component: String) {
        startActivity(Intent().setClassName(packageName, component))
    }

    override fun onPause() {
        researchFixture?.setForeground(false)
        aiFixture?.stop()
        if (::companion.isInitialized) companion.setOwnerVisible(false)
        super.onPause()
    }

    override fun onPictureInPictureModeChanged(inPictureInPictureMode: Boolean, newConfig: Configuration) {
        super.onPictureInPictureModeChanged(inPictureInPictureMode, newConfig)
        if (::companion.isInitialized) {
            companion.setBubble(inPictureInPictureMode)
            tray.onPictureInPictureModeChanged(inPictureInPictureMode)
        }
        researchFixture?.setBubble(inPictureInPictureMode)
    }

    override fun onDestroy() {
        researchFixture?.close()
        if (::companion.isInitialized) companion.close()
        super.onDestroy()
    }

    companion object {
        const val EXTRA_GECKO_FIXTURE_WINDOW = "org.lemma.browser.sample.GECKO_FIXTURE_WINDOW"
    }
}
