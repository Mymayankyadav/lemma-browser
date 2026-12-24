// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.sample

import android.accessibilityservice.AccessibilityServiceInfo
import android.app.Instrumentation
import android.graphics.Rect
import android.os.Build
import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.TextView
import androidx.room.Room
import org.json.JSONArray
import org.json.JSONObject
import org.lemma.browser.shell.R
import org.lemma.browser.shell.companion.CompanionEvent
import org.lemma.browser.shell.settings.AskSharing
import org.lemma.browser.shell.settings.BrowserPreferences
import org.lemma.browser.shell.tabs.TabDatabase
import org.mozilla.geckoview.GeckoView
import java.io.File
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit

/** The real Companion link buttons operate on real Gecko tabs and the persisted named group. */
class B47ConversationLinksFixtureTest : GuardedBrowserFixtureTest() {
    fun testSeekAndReopenGroupedTab() {
        val test = instrumentation
        PersonalTabsFixture.withFreshV12Tabs(test, { activity }) { owner, _, _ ->
            val prefs = BrowserPreferences.from(owner)
            val restore = onUi(test) { prefs.set(BrowserPreferences.AskShares, AskSharing.NOTHING) }
            try {
                exercise(owner, test)
            } finally {
                onUi(test) { owner.companion.hide(); restore?.undo() }
            }
        }
    }

    private fun exercise(owner: MainActivity, test: Instrumentation) {
        // Start observing window changes before navigation, even when this fixture runs first.
        val automation = test.uiAutomation
        // The fixture catalogue is the host's start page and its address is deliberately
        // omitted by PersonalTabStore. Give the tab to be reopened a distinct, stored URL.
        val book = CATALOGUE + "book.html"
        onUi(test) {
            owner.tray.openOmnibox()
            owner.findViewById<EditText>(R.id.browser_address).apply {
                setText(book)
                onEditorAction(EditorInfo.IME_ACTION_GO)
            }
        }
        await(test, "original group page") {
            owner.title.toString() == "Sample book record" && owner.tray.selectedPersonalTab()?.address == book
        }
        // B29's first Add to group command is in a separate PopupWindow. Verify that
        // Android sees the live book first, without activating its marker button.
        val originalFlags = automation.serviceInfo.flags
        try {
            automation.serviceInfo = automation.serviceInfo.apply {
                flags = flags or AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS
            }
            check(PersonalTabsFixture.findControl(test, "Set temporary tab marker", false, 15_000, null)) {
                "The book page was not visible to Android before opening the group menu"
            }
            B29TabFixtures.createGroup(owner, test)
        } finally {
            automation.serviceInfo = automation.serviceInfo.apply { flags = originalFlags }
        }
        onUi(test) { owner.onBackPressedDispatcher.onBackPressed() }
        val groupDb = Room.databaseBuilder(owner, TabDatabase::class.java,
            File(owner.noBackupFilesDir, "manual-personal-tabs.db").absolutePath)
            .addMigrations(TabDatabase.MIGRATION_1_2, TabDatabase.MIGRATION_2_3, TabDatabase.MIGRATION_3_4).build()
        try {
            val namedGroup = groupDb.snapshot().groups().single { it.name == "Fixture study" }
            val group = namedGroup.id
            fun members(): Set<String> = groupDb.openHelper.readableDatabase.query(
                "SELECT id FROM tab_details WHERE groupId = ?", arrayOf(group),
            ).use { cursor ->
                buildSet { while (cursor.moveToNext()) add(cursor.getString(0)) }
            }
            val originalMembers = members()
            check(originalMembers.size == 2)
            val videoTab = onUi(test) { checkNotNull(owner.tray.selectedPersonalTab()).id }
            val closedTab = originalMembers.single { it != videoTab }
            val closedAddress = checkNotNull(groupDb.snapshot().tabs().single { it.id == closedTab }.address)
            check(closedAddress == book)
            Bf4PasskeyTlsFixture().use { tls ->
                tls.verifyHandshake()
                val video = tls.registerMediaResource("b36/direct-ask.html")
                tls.registerMediaResource("b36/direct.mp4")
                tls.registerMediaResource("b36/captions.vtt")
                val ready = CompletableFuture<Unit>()
                onUi(test) {
                    val gecko = descendants(owner.tray).filterIsInstance<GeckoView>().single { it.isShown }
                    tls.attachCertificate(checkNotNull(gecko.session), video, "B36 direct Ask", ready)
                    owner.tray.openOmnibox()
                    owner.findViewById<EditText>(R.id.browser_address).apply {
                        setText(video.toASCIIString())
                        onEditorAction(EditorInfo.IME_ACTION_GO)
                    }
                }
                ready.get(25, TimeUnit.SECONDS)
                await(test, "seekable video") {
                    owner.title.toString() == "B36 direct Ask" &&
                        owner.tray.canSeekPersonalTab(videoTab, video.toASCIIString(), 2.0)
                }

                val fake = checkNotNull(owner.companionFixture)
                val attachment = onUi(test) {
                    owner.companion.open("Find the lecture and the other page")
                    fake.confirm(group)
                }
                await(test, "confirmed Companion") { B34CompanionFixture.header(owner).contains("listening") }
                onUi(test) { check(owner.findViewById<View>(R.id.companion_send).performClick()) }
                await(test, "sent group turn") { fake.messages.isNotEmpty() }
                val sent = onUi(test) { fake.messages.values.single().getJSONObject("payload").getJSONArray("tabs") }
                check((0 until sent.length()).map { sent.getJSONObject(it).getString("tab_ref") }.toSet() == originalMembers)

                // SampleCompanion.say only constructs text and refs. Deliver a real Say event
                // through the fixture transport's existing observer, not directly to the view.
                val step = JSONObject().put("kind", "say").put("text", "Here are the two pages.")
                    .put("links", JSONArray()
                        .put(JSONObject().put("label", "At two seconds").put("tab_ref", videoTab).put("seek_seconds", 2))
                        .put(JSONObject().put("label", "Reopen the other page").put("tab_ref", closedTab)))
                onUi(test) {
                    val receiver = SampleCompanion::class.java.getDeclaredField("receiver").apply { isAccessible = true }
                    @Suppress("UNCHECKED_CAST")
                    val deliver = receiver.get(fake) as (CompanionEvent) -> Unit
                    deliver(CompanionEvent.Say(group, attachment.sessionId, null, step.toString()))
                }
                await(test, "seek link") { B34CompanionFixture.textPresent(owner.companion, "At two seconds") }
                clickLink(owner, test, "At two seconds")
                // direct-ask.html updates its title on seeked only when |currentTime - 2| < 0.1 s.
                await(test, "video currentTime within one second of 2") {
                    owner.tray.selectedPersonalTab()?.id == videoTab &&
                        owner.title.toString() == "B36 direct Ask at two seconds"
                }

                await(test, "other tab link") {
                    B34CompanionFixture.textPresent(owner.companion, "Reopen the other page")
                }
                onUi(test) {
                    owner.companion.hide()
                    owner.tray.openTabSwitcher()
                    // A new group starts collapsed. Its tab controls mount only after expansion.
                    val header = descendants(owner.tray).single {
                        it.id == R.id.tab_switcher_group && it.tag == group && it.isShown
                    }
                    val expand = owner.getString(R.string.switcher_expand_group, namedGroup.name)
                    check(descendants(header.parent as ViewGroup).single {
                        it.isShown && it.isClickable && it.contentDescription == expand
                    }.performClick())
                }
                check(!groupDb.snapshot().groups().single { it.id == group }.collapsed)
                await(test, "named group close control") {
                    descendants(owner.tray).any { it.id == R.id.tab_switcher_close_tab && it.tag == closedTab && it.isShown }
                }
                onUi(test) {
                    check(descendants(owner.tray).single {
                        it.id == R.id.tab_switcher_close_tab && it.tag == closedTab && it.isShown
                    }.performClick())
                    check(owner.tray.onBackPressed())
                    owner.companion.open()
                }
                check(members() == setOf(videoTab)) { "The original group tab was not closed" }
                await(test, "closed tab link") {
                    B34CompanionFixture.textPresent(owner.companion, "Reopen the other page")
                }
                clickLink(owner, test, "Reopen the other page")
                await(test, "reopened tab selected") {
                    owner.tray.selectedPersonalTab()?.id?.let { it != videoTab } == true
                }
                val reopened = onUi(test) { checkNotNull(owner.tray.selectedPersonalTab()) }
                check(reopened.address == closedAddress) { "The link reopened the wrong page" }
                check(members() == setOf(videoTab, reopened.id)) { "The link did not reopen into the original named group" }
            }
        } finally {
            groupDb.close()
        }
    }

    private fun clickLink(owner: MainActivity, test: Instrumentation, label: String) {
        // Companion consumes an outside touch while the keyboard is up. Newly appended
        // answers also schedule a scroll. Wait for the actual button to settle before tapping.
        onUi(test) {
            owner.getSystemService(InputMethodManager::class.java)
                .hideSoftInputFromWindow(owner.companion.windowToken, 0)
        }
        var previous: Rect? = null
        await(test, "stable, visible link: $label") {
            if (!owner.hasWindowFocus() || (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R &&
                    owner.companion.rootWindowInsets?.isVisible(WindowInsets.Type.ime()) == true)) return@await false
            val link = descendants(owner.companion).filterIsInstance<TextView>().singleOrNull {
                it.isShown && it.isEnabled && it.isClickable && it.text.toString() == label
            } ?: return@await false
            if (link.isLayoutRequested || link.width == 0 || link.height == 0) return@await false
            val visible = Rect()
            if (!link.getLocalVisibleRect(visible) || visible.height() < link.height) {
                link.requestRectangleOnScreen(Rect(0, 0, link.width, link.height), true)
                previous = null
                return@await false
            }
            val location = IntArray(2).also(link::getLocationOnScreen)
            visible.offset(location[0], location[1])
            val stable = previous == visible
            previous = visible
            stable
        }
        val bounds = checkNotNull(previous)
        val point = bounds.exactCenterX() to bounds.exactCenterY()
        val down = SystemClock.uptimeMillis()
        for (action in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) {
            val event = MotionEvent.obtain(down, SystemClock.uptimeMillis(), action, point.first, point.second, 0)
            event.source = InputDevice.SOURCE_TOUCHSCREEN
            try { test.sendPointerSync(event) } finally { event.recycle() }
        }
    }

    private fun descendants(view: View): Sequence<View> = sequence {
        yield(view)
        if (view is ViewGroup) for (index in 0 until view.childCount) yieldAll(descendants(view.getChildAt(index)))
    }

    private fun await(test: Instrumentation, description: String, condition: () -> Boolean) {
        val deadline = SystemClock.elapsedRealtime() + 15_000
        while (SystemClock.elapsedRealtime() < deadline) {
            if (onUi(test, condition)) return
            SystemClock.sleep(50)
        }
        error("Timed out waiting for $description")
    }

    private fun <T> onUi(test: Instrumentation, block: () -> T): T = B34CompanionFixture.onUi(test, block)
}
