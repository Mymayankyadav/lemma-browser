/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */
package org.lemma.browser.sample

import android.content.ActivityNotFoundException
import android.content.ComponentName
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.res.Configuration
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.FrameLayout
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import org.json.JSONArray
import org.json.JSONObject
import org.lemma.browser.agent.watch.WatchAudit
import org.lemma.browser.agent.watch.WatchPolicy
import org.lemma.browser.core.ProfileManager
import org.lemma.browser.shell.ManualTabView
import org.lemma.browser.shell.MenuAction
import org.lemma.browser.shell.MenuGroup
import org.lemma.browser.shell.MenuTarget
import org.lemma.browser.shell.PrivateTabsActivity
import org.lemma.browser.shell.profiles.PersonalHandoff
import org.lemma.browser.shell.TabGroup
import org.lemma.browser.shell.companion.CompanionBrowser
import org.lemma.browser.shell.companion.CompanionDefault
import org.lemma.browser.shell.companion.CompanionFilePicker
import org.lemma.browser.shell.companion.CompanionHost
import org.lemma.browser.shell.companion.CompanionProtectedSurfaces
import org.lemma.browser.shell.media.MediaSaveAttachment
import org.lemma.browser.shell.media.MediaSaveHooks
import org.lemma.browser.shell.omnibox.BrowserChromePreferences
import org.lemma.browser.shell.provenance.BrowserProvenance
import org.lemma.browser.shell.provenance.ProvenanceActions
import org.lemma.browser.shell.provenance.ProvenanceSelection
import org.lemma.browser.shell.settings.AskSharing
import org.lemma.browser.shell.settings.BrowserActivityActions
import org.lemma.browser.shell.settings.BrowserPreferences
import org.lemma.browser.shell.settings.BrowserSettingsHost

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
    private var mediaSave: MediaSaveAttachment? = null
    internal val mediaSaveHooks = MediaSaveHooks()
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
        PersonalHandoff.registerHost(this, ComponentName(this, PersonalHandoffActivity::class.java))
        val privateEntry: () -> Unit = { PrivateTabsActivity.openSwitcher(this, CATALOGUE) }
        val fixtureAvailable = Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && debuggable
        val b6Fixture = if (fixtureAvailable) listOf(Button(this).apply {
            setText(R.string.open_private_fixture)
            isAllCaps = false
            setOnClickListener { openFixture("org.lemma.browser.core.PrivateBrowserFixtureActivity") }
        }) else emptyList()
        aiFixture = if (fixtureAvailable) AiFixturePanel(this, ::selectedPersonalTab) else null
        companionFixture = if (fixtureAvailable && !intent.getBooleanExtra(COMPANION_DRAFTS_FIXTURE, false)) SampleCompanion() else null
        val fixture = companionFixture
        val preferences = BrowserPreferences.from(this)
        val host = CompanionHost(
            transport = fixture,
            contextDefault = {
                when (preferences[BrowserPreferences.AskShares]) {
                    AskSharing.NOTHING -> CompanionDefault.NOTHING
                    AskSharing.SELECTION -> CompanionDefault.SELECTION
                    AskSharing.VISIBLE_TEXT -> CompanionDefault.VISIBLE_TEXT
                    AskSharing.PAGE_MAP -> CompanionDefault.PAGE_MAP
                }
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
        tray.setBrowserSettingsHost(BrowserSettingsHost(askSharingAvailable = true))
        mediaSave = MediaSaveAttachment(this, tray, mediaSaveHooks)
        researchFixture = if (fixtureAvailable && intent.getBooleanExtra("org.lemma.browser.sample.RESEARCH_FIXTURE", false)) {
            B38ResearchSamplePanel(this, tray, ::showCitedGroup)
        } else null
        setContentView(researchFixture ?: companion)
        val provenanceStore = if (fixtureAvailable) SampleProvenanceStore(this) else null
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
                if (researchFixture?.isShown != true && (companion.back() || tray.onBackPressed())) return
                if (BrowserChromePreferences(this@MainActivity).oneWindow) {
                    tray.leaveBrowser()
                    return
                }
                isEnabled = false
                onBackPressedDispatcher.onBackPressed()
                isEnabled = true
            }
        })
        if (savedInstanceState == null) openExternalLink(intent)
    }

    // The tray stays inside its Companion when another screen temporarily replaces the browser.
    private fun contentRoot(view: View?): View? =
        if (::companion.isInitialized && view === tray && tray.parent === companion) companion else view

    override fun setContentView(view: View?) = super.setContentView(contentRoot(view))

    override fun setContentView(view: View?, params: ViewGroup.LayoutParams?) =
        super.setContentView(contentRoot(view), params)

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

    private fun browserActivityActions(): BrowserActivityActions? =
        if (::companion.isInitialized) tray else null

    override fun onResume() {
        super.onResume()
        researchFixture?.setForeground(true)
        if (::companion.isInitialized) {
            companion.setOwnerVisible(true)
            PendingPersonalOpen.take()?.let { request ->
                if (!request.openIn(tray)) Toast.makeText(this, R.string.browser_link_unavailable, Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun selectedPersonalTab(): ManualTabView.SelectedTab? =
        if (::companion.isInitialized) tray.selectedPersonalTab() else null

    private fun picked(uri: Uri?) {
        val receive = picked
        picked = null
        receive?.invoke(uri)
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
        provenance?.stop()
        super.onPause()
    }

    override fun onTopResumedActivityChanged(isTopResumedActivity: Boolean) {
        super.onTopResumedActivityChanged(isTopResumedActivity)
        if (::companion.isInitialized) tray.onTopResumedActivityChanged(isTopResumedActivity)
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
        if (::companion.isInitialized) {
            companion.setBubble(inPictureInPictureMode)
            tray.onPictureInPictureModeChanged(inPictureInPictureMode)
        }
        researchFixture?.setBubble(inPictureInPictureMode)
    }

    override fun onDestroy() {
        mediaSave?.close()
        researchFixture?.close()
        provenance?.close()
        if (::companion.isInitialized) companion.close()
        super.onDestroy()
    }

    companion object {
        const val EXTRA_GECKO_FIXTURE_WINDOW = "org.lemma.browser.sample.GECKO_FIXTURE_WINDOW"
    }
}
