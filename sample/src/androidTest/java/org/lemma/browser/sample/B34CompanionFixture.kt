// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.sample

import android.app.Activity
import android.app.Instrumentation
import android.content.Intent
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Rect
import android.graphics.drawable.BitmapDrawable
import android.os.SystemClock
import android.view.InputDevice
import android.view.KeyEvent
import android.view.View
import android.view.WindowInsets
import android.view.ViewGroup
import android.view.ViewConfiguration
import android.view.MotionEvent
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.view.inspector.WindowInspector
import android.widget.Button
import android.widget.EditText
import android.widget.ImageView
import android.widget.ListView
import android.widget.TextView
import org.json.JSONArray
import org.json.JSONObject
import org.lemma.browser.shell.ManualTabView
import org.lemma.browser.shell.MenuAskRequest
import org.lemma.browser.shell.MenuContext
import org.lemma.browser.shell.MenuIds
import org.lemma.browser.shell.MenuTarget
import org.lemma.browser.shell.R
import org.lemma.browser.shell.companion.CompanionBrowser
import org.lemma.browser.shell.companion.CompanionHost
import org.lemma.browser.shell.companion.CompanionTab
import org.lemma.browser.shell.companion.CompanionTask
import org.lemma.browser.shell.omnibox.BrowserChromePreferences
import org.lemma.browser.shell.settings.AskSharing
import org.lemma.browser.shell.settings.BrowserPreferences
import org.lemma.browser.lookups.ImageExifReader
import org.mozilla.geckoview.GeckoView
import java.io.File
import java.net.URI
import java.util.Base64
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ExecutionException
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException

object B34CompanionFixture {
    @JvmStatic fun exerciseSharedPhotoHandoff(activity: MainActivity, test: Instrumentation) = withHttpsPage(activity, test) { _, _ ->
        val fake = checkNotNull(activity.companionFixture)
        val source = test.context.assets.open("synthetic-gps.jpg").use { it.readBytes() }
        check(ImageExifReader.read(source.inputStream())?.software == "Synthetic Editor")
        val method = ManualTabView::class.java.getMethod("openCompanionHandoff", String::class.java, ByteArray::class.java)
        check(method.returnType == java.lang.Boolean.TYPE && java.lang.reflect.Modifier.isPublic(method.modifiers))
        val question = "  Explain this shared photo\nwith its caption. 🌿  "
        val preferences = BrowserPreferences.from(activity)
        val restore = onUi(test) { preferences.set(BrowserPreferences.AskShares, AskSharing.PAGE_MAP) }
        var seen: Bitmap? = null
        fun assertLocal() {
            check(fake.authorizations == 0 && fake.captureRequests.isEmpty() && fake.uploads.isEmpty() && fake.messages.isEmpty())
            check(fake.prompts.isEmpty() && fake.stopped.isEmpty())
        }
        try {
            onUi(test) { activity.companion.open("An existing draft"); fake.confirm() }
            await(test) { header(activity).contains("listening") && described(activity.companion, "Remove Whole page") != null }
            onUi(test) {
                val before = activity.findViewById<EditText>(R.id.companion_compose).text.toString()
                // A complete envelope is insufficient: the production Android JPEG decoder must refuse its body.
                for (invalid in listOf(byteArrayOf(), byteArrayOf(-1, -40, 0, 0, -1, -39), source.copyOf(source.size - 1),
                    ByteArray(10 * 1024 * 1024 + 1))) {
                    check(method.invoke(activity.tray, question, invalid) == false)
                    check(activity.findViewById<EditText>(R.id.companion_compose).text.toString() == before)
                    check(described(activity.companion, "Remove Whole page") != null)
                }
                check(method.invoke(activity.tray, "🌿".repeat(2_001), source) == false)
                val supplied = source.copyOf()
                check(method.invoke(activity.tray, question, supplied) == true)
                supplied.fill(0)
                assertLocal()
            }
            await(test) { header(activity).contains("Hand-off draft") &&
                activity.findViewById<View>(R.id.companion_photo_thumbnail)?.isShown == true }
            onUi(test) {
                check(activity.findViewById<EditText>(R.id.companion_compose).text.toString() == question)
                check(described(activity.companion, "Remove Whole page") == null)
                check(described(activity.companion, "Remove Photo") != null)
                check(activity.findViewById<View>(R.id.companion_send).isEnabled)
                check(activity.findViewById<View>(R.id.companion_photo_thumbnail).performClick())
            }
            fun preview() = WindowInspector.getGlobalWindowViews()
                .mapNotNull { it.findViewById<ImageView>(R.id.companion_photo_preview) }.singleOrNull { it.isShown }
            await(test) { preview() != null }
            onUi(test) {
                seen = checkNotNull((checkNotNull(preview()).drawable as BitmapDrawable).bitmap.copy(Bitmap.Config.ARGB_8888, false))
                check(WindowInspector.getGlobalWindowViews().any { root ->
                    root.findViewById<View>(android.R.id.button1)?.takeIf { it.isShown }?.performClick() == true
                })
                assertLocal()
                // Discard must not leave the imported caption in the still-attached Live composer.
                check(activity.companion.hide())
                activity.companion.open()
                check(activity.findViewById<EditText>(R.id.companion_compose).text.isEmpty())
                check(activity.findViewById<View>(R.id.companion_photo_chip) == null)
                // This replaces the in-flight default page capture from open(), too.
                check(method.invoke(activity.tray, question, source) == true)
            }
            await(test) { header(activity).contains("Hand-off draft") && described(activity.companion, "Remove Photo") != null }
            onUi(test) {
                assertLocal()
                check(activity.findViewById<View>(R.id.companion_send).isShown)
                check(activity.findViewById<View>(R.id.companion_send).performClick())
            }
            await(test) { fake.prompt != null && fake.captureRequests.size == 2 }
            onUi(test) {
                check(fake.authorizations == 1 && fake.uploads.size == 1 && fake.messages.isEmpty())
                val requests = fake.captureRequests.map(::JSONObject)
                check(requests.map { it.getString("kind") } == listOf("capture", "handoff_turn"))
                val capture = requests.first().getJSONObject("capture")
                val turn = requests.last().getJSONObject("turn")
                check(capture.getString("kind") == "file" && capture.getString("title") == "Photo" && capture.getString("url").isEmpty())
                check(turn.getString("question") == question)
                check(turn.getJSONArray("capture_ids").length() == 1 &&
                    turn.getJSONArray("capture_ids").getString(0) == capture.getString("capture_id"))
                val sent = Base64.getDecoder().decode(requests.first().getString("image_base64"))
                check(sent.size in 1..1_048_576 && ImageExifReader.read(sent.inputStream()) == null)
                val pixels = checkNotNull(BitmapFactory.decodeByteArray(sent, 0, sent.size))
                try {
                    check(pixels.width <= 1600 && pixels.height <= 1600)
                    check(pixels.sameAs(checkNotNull(seen))) { "Send changed the photo shown in the owner preview" }
                } finally { pixels.recycle() }
            }
        } finally {
            onUi(test) { restore?.undo() }
            seen?.recycle()
        }
    }

    @JvmStatic fun exerciseModes(activity: MainActivity, test: Instrumentation) = withHttpsPage(activity, test) { _, _ ->
        val fake = checkNotNull(activity.companionFixture)
        val heading = B34GeckoFixture.headingReference(activity.companion, test)
        onUi(test) { check(activity.findViewById<View>(R.id.browser_ask).performClick()) }
        await(test) { header(activity).contains("not attached") }
        onUi(test) {
            activity.companion.hide()
            Bf1AskFixtures.edit(activity, "@ask Which plan is cheaper?")
            activity.findViewById<EditText>(R.id.browser_address).onEditorAction(EditorInfo.IME_ACTION_GO)
        }
        await(test) { activity.findViewById<EditText>(R.id.companion_compose).text.toString() == "Which plan is cheaper?" }
        onUi(test) {
            check(fake.uploads.isEmpty() && fake.captureRequests.isEmpty() && fake.messages.isEmpty())
            fake.chatAvailable = false
            check(activity.findViewById<View>(R.id.companion_send).performClick())
        }
        await(test) { activity.findViewById<TextView>(R.id.companion_status).text.contains("Install Claude") }
        onUi(test) {
            check(fake.prompt == "Answer my Lemma browser question: QX7-K2P")
            check(fake.captureRequests.size == 1 && fake.uploads.isEmpty())
            fake.say("Annual plan is cheaper [1].", turnCode = SampleCompanion.HANDOFF, reference = heading)
        }
        await(test) { textPresent(activity.companion, "Annual plan is cheaper [1].") &&
            textPresent(activity.companion, "[1]") && textPresent(activity.companion, "Show on page") }
        clickText(activity, test, "Keep Claude here")
        await(test) { activity.findViewById<TextView>(R.id.companion_status).text.contains("K7Q-2PX") }
        onUi(test) {
            activity.companion.setOwnerVisible(false)
            fake.confirm()
        }
        await(test) { !fake.ownerVisible && fake.stopped.isEmpty() && header(activity).contains("not attached") }
        onUi(test) { activity.companion.setOwnerVisible(true) }
        await(test) { header(activity).contains("listening") && header(activity).contains("12 min") }
        onUi(test) {
            activity.findViewById<EditText>(R.id.companion_compose).setText("Explain the plan")
            check(activity.findViewById<View>(R.id.companion_send).performClick())
        }
        await(test) { fake.messages.values.singleOrNull()?.optJSONObject("payload")?.optString("text") == "Explain the plan" }
        onUi(test) { activity.companion.setBubble(true) }
        await(test, 1_000) { header(activity).contains("stopped listening") && fake.stopped.size == 1 }
        onUi(test) { activity.companion.setBubble(false); fake.confirm(seconds = 1) }
        await(test) { header(activity).contains("listening") }
        await(test, 2_000) { header(activity).contains("stopped listening") }
    }

    @JvmStatic fun openSuggestion(activity: MainActivity, expected: String) {
        val actions = activity.findViewById<ViewGroup>(R.id.ask_actions)
        check((0 until actions.childCount).map(actions::getChildAt).single { it.visibility == View.VISIBLE }.performClick())
        check(activity.findViewById<EditText>(R.id.companion_compose).text.toString() == expected)
        check(activity.companionFixture?.captureRequests?.isEmpty() == true)
    }

    @JvmStatic fun exerciseProviderDrafts(activity: MainActivity, test: Instrumentation) {
        check(activity.companionFixture == null)
        val intents = LinkedBlockingQueue<Intent>()
        val monitor = object : Instrumentation.ActivityMonitor() {
            override fun onStartActivity(intent: Intent): Instrumentation.ActivityResult? {
                if (intent.action != Intent.ACTION_VIEW || intent.data?.host !in setOf("claude.ai", "chatgpt.com")) return null
                intents.add(Intent(intent))
                return Instrumentation.ActivityResult(Activity.RESULT_OK, null)
            }
        }
        test.addMonitor(monitor)
        try {
            val question = "Orchids & café?"
            for ((id, expected) in listOf(
                R.id.ask_claude to "https://claude.ai/new?q=Orchids%20%26%20caf%C3%A9%3F",
                R.id.ask_chatgpt to "https://chatgpt.com/?prompt=Orchids%20%26%20caf%C3%A9%3F",
            )) {
                onUi(test) { Bf1AskFixtures.edit(activity, question) }
                await(test) { activity.findViewById<View>(R.id.ask_claude)?.isShown == true &&
                    activity.findViewById<View>(R.id.ask_chatgpt)?.isShown == true }
                onUi(test) { check(activity.findViewById<View>(id).performClick()) }
                val draft = checkNotNull(intents.poll(3, TimeUnit.SECONDS))
                check(draft.dataString == expected && draft.hasCategory(Intent.CATEGORY_BROWSABLE))
            }
        } finally {
            test.removeMonitor(monitor)
        }
    }

    @JvmStatic fun exerciseLateHandOff(activity: MainActivity, test: Instrumentation) {
        val address = CATALOGUE + "b34-companion.html"
        navigate(activity, test, address)
        B34GeckoFixture.awaitLabel(activity.companion, test, address)
        val fake = checkNotNull(activity.companionFixture)
        onUi(test) {
            activity.companion.open("Which plan costs less?")
            check(activity.findViewById<View>(R.id.companion_send).performClick())
        }
        await(test) { fake.prompt == "Answer my Lemma browser question: QX7-K2P" }
        onUi(test) { check(JSONObject(fake.captureRequests.single()).getJSONObject("turn").getString("url").isEmpty()) }
        onUi(test) { check(checkNotNull(described(activity.companion, "More Companion options")).performClick()) }
        clickWindowText(test, "New topic")
        val lateAnswer = "The first topic returned at ${SystemClock.elapsedRealtime()} [1]."
        onUi(test) {
            activity.findViewById<EditText>(R.id.companion_compose).setText("A new topic")
            fake.say(lateAnswer, turnCode = SampleCompanion.HANDOFF, reference = "pm:fixture")
        }
        await(test) { pinned(activity, lateAnswer, address) }
        onUi(test) {
            check(!textPresent(activity.companion, lateAnswer))
            check(!textPresent(activity.companion, "Which plan costs less?"))
            check(activity.findViewById<EditText>(R.id.companion_compose).text.toString() == "A new topic")
        }
    }

    @JvmStatic fun exerciseRestoredHandOff(activity: MainActivity, test: Instrumentation) =
        withHttpsPage(activity, test) { _, address ->
            val original = checkNotNull(activity.companionFixture)
            val heading = B34GeckoFixture.headingReference(activity.companion, test)
            onUi(test) {
                activity.companion.open("Will this answer survive recreation?")
                check(activity.findViewById<View>(R.id.companion_send).performClick())
            }
            await(test) { original.prompt == "Answer my Lemma browser question: QX7-K2P" }
            val monitor = test.addMonitor(MainActivity::class.java.name, null, false)
            try {
                onUi(test) { activity.recreate() }
                val recreated = checkNotNull(test.waitForMonitorWithTimeout(monitor, 15_000) as? MainActivity)
                check(recreated !== activity && recreated.companionFixture !== original)
                try {
                    // A fallback to the currently selected page must not satisfy this check.
                    await(test) { recreated.tray.selectedPersonalTab() != null }
                    navigate(recreated, test, CATALOGUE + "book.html", "Sample book record")
                    val answer = "Recreated browser answer ${SystemClock.elapsedRealtime()} [1]."
                    onUi(test) { checkNotNull(recreated.companionFixture).say(answer, turnCode = SampleCompanion.HANDOFF, reference = heading) }
                    await(test) { pinned(recreated, answer, address) }
                    onUi(test) {
                        recreated.companion.open()
                        check(!textPresent(recreated.companion, answer))
                        check(!textPresent(recreated.companion, "[1]"))
                        recreated.companion.hide()
                    }
                    navigate(recreated, test, address)
                    onUi(test) { recreated.companion.open() }
                    await(test) { textPresent(recreated.companion, answer) && textPresent(recreated.companion, "[1]") &&
                        textPresent(recreated.companion, "Show on page") }
                } finally {
                    onUi(test) { recreated.finish() }
                    test.waitForIdleSync()
                }
            } finally {
                test.removeMonitor(monitor)
            }
        }

    @JvmStatic fun exerciseHttpsCapture(activity: MainActivity, test: Instrumentation) {
        val fake = checkNotNull(activity.companionFixture)
        navigate(activity, test, CATALOGUE + "b34-companion.html")
        onUi(test) {
            activity.companion.open()
            check(described(activity.companion, "Add context") == null)
            check(activity.findViewById<View>(R.id.companion_compose).isShown)
            check(fake.authorizations == 0 && fake.captureRequests.isEmpty())
            activity.companion.hide()
        }
        withHttpsPage(activity, test) { _, address ->
            onUi(test) {
                activity.companion.open()
                fake.confirm()
            }
            await(test) { header(activity).contains("listening") }
            addContext(activity, test, "Whole page")
            await(test, failureDetail = {
                "Live whole-page chip: status=${activity.findViewById<TextView>(R.id.companion_status).text}, header=${header(activity)}"
            }) { described(activity.companion, "Remove Whole page") != null }
            onUi(test) {
                check(fake.authorizations == 0 && fake.captureRequests.isEmpty() && fake.uploads.isEmpty())
                activity.findViewById<EditText>(R.id.companion_compose).setText("What does this table compare?")
                check(activity.findViewById<View>(R.id.companion_send).performClick())
            }
            await(test) { fake.messages.size == 1 }
            onUi(test) {
                val capture = fake.uploads.values.single()
                check(JSONObject(fake.captureRequests.single()).getString("kind") == "capture")
                check(capture.getString("kind") == "page" && capture.getString("url") == address)
                val ids = fake.messages.values.single().getJSONObject("payload").getJSONArray("capture_ids")
                check(ids.length() == 1 && ids.getString(0) == capture.getString("capture_id"))
                check(capture.getString("text").contains("Annual plan costs less"))
            }
        }
    }

    @JvmStatic fun exerciseSendWithContext(activity: MainActivity, test: Instrumentation) {
        val fake = checkNotNull(activity.companionFixture)
        withHttpsPage(activity, test) { _, address ->
            B34GeckoFixture.headingReference(activity.companion, test)
            val question = "Which plan costs less?"
            onUi(test) {
                fake.chatAvailable = false
                activity.companion.open(question)
                check(activity.findViewById<View>(R.id.companion_send).performClick())
            }
            await(test) { fake.prompt == "Answer my Lemma browser question: QX7-K2P" }
            addContext(activity, test, "Whole page")
            await(test) { described(activity.companion, "Remove Whole page") != null }
            onUi(test) {
                check(fake.authorizations == 1 && fake.captureRequests.size == 1 && fake.uploads.isEmpty())
                activity.findViewById<EditText>(R.id.companion_compose).setText(question)
            }
            clickText(activity, test, "Open chat app")
            onUi(test) {
                check(fake.prompts.size == 2 && fake.prompts.distinct().single().endsWith("QX7-K2P"))
                check(fake.authorizations == 1 && fake.captureRequests.size == 1 && fake.uploads.isEmpty())
                check(activity.findViewById<EditText>(R.id.companion_compose).text.toString() == question)
                check(described(activity.companion, "Remove Whole page") != null)
                fake.chatAvailable = true
                check(activity.findViewById<View>(R.id.companion_send).performClick())
            }
            await(test) { fake.prompt == "Answer my Lemma browser question: QX7-K2Q" }
            onUi(test) {
                check(fake.authorizations == 2 && fake.captureRequests.size == 3)
                val (captureId, capture) = fake.uploads.entries.single()
                val requests = fake.captureRequests.map(::JSONObject)
                check(requests.map { it.getString("kind") } == listOf("handoff_turn", "capture", "handoff_turn"))
                val first = requests.first().getJSONObject("turn")
                val turn = requests.last().getJSONObject("turn")
                check(first.getJSONArray("capture_ids").length() == 0 && first.getString("turn_id") != turn.getString("turn_id"))
                check(turn.getString("question") == question && turn.getJSONArray("capture_ids").getString(0) == captureId)
                check(capture.getString("url") == address && capture.getString("kind") == "page")
                val text = capture.getString("text")
                check(text.contains("Annual plan costs less") && !text.contains("413907"))
            }
            val stamp = SystemClock.elapsedRealtime()
            val firstAnswer = "First turn answer $stamp [1]."
            val secondAnswer = "Second turn answer $stamp [1]."
            onUi(test) {
                fake.say(secondAnswer, turnCode = "QX7-K2Q", reference = "pm:fixture")
                fake.say(firstAnswer, turnCode = SampleCompanion.HANDOFF, reference = "pm:fixture")
            }
            await(test) { pinned(activity, firstAnswer, address) && pinned(activity, secondAnswer, address) }
        }
    }

    @JvmStatic fun exerciseExistingAskHost(activity: MainActivity, test: Instrumentation) {
        val requests = mutableListOf<MenuAskRequest>()
        val raw = onUi(test) {
            activity.companion.close()
            ManualTabView.personal(activity, CATALOGUE).apply {
                menuHost.askAbout = { requests.add(it) }
                activity.setContentView(this)
            }
        }
        try {
            await(test, 15_000) { raw.selectedPersonalTab()?.address == CATALOGUE }
            onUi(test) {
                raw.openOmnibox()
                activity.findViewById<EditText>(R.id.browser_address).setText("What is on this page?")
            }
            await(test) { activity.findViewById<View>(R.id.ask_claude)?.isShown == true }
            onUi(test) {
                check(raw.menuRegistry.perform(MenuIds.AskAboutPage, MenuContext(MenuTarget.PAGE, false, url = CATALOGUE)))
                check(raw.menuRegistry.perform(MenuIds.SelectionAsk,
                    MenuContext(MenuTarget.SELECTION, false, url = CATALOGUE, quote = "Fixture selection")))
                check(requests.map { it.context.target } == listOf(MenuTarget.PAGE, MenuTarget.SELECTION))
                check(requests.last().context.quote == "Fixture selection")
                check(activity.findViewById<ViewGroup>(android.R.id.content).getChildAt(0) === raw)
            }
        } finally {
            onUi(test) { raw.close() }
        }
    }

    @JvmStatic fun exerciseDefaultAskHost(activity: MainActivity, test: Instrumentation) {
        val raw = onUi(test) {
            activity.companion.close()
            ManualTabView.personal(activity, CATALOGUE).also { activity.setContentView(it) }
        }
        try {
            await(test, 15_000) { raw.parent is CompanionBrowser && raw.selectedPersonalTab()?.address == CATALOGUE }
            onUi(test) {
                val page = MenuContext(MenuTarget.PAGE, false, url = CATALOGUE)
                val wrapper = raw.parent as CompanionBrowser
                check(raw.menuRegistry.perform(MenuIds.AskAboutPage, page))
                check(wrapper.findViewById<View>(R.id.companion_panel).isShown)
                check(wrapper.hide())

                val requests = mutableListOf<MenuAskRequest>()
                val callback: (MenuAskRequest) -> Unit = { requests.add(it) }
                raw.menuHost.askAbout = callback
                check(raw.menuRegistry.perform(MenuIds.AskAboutPage, page))
                check(requests.single().context == page)
                wrapper.close()
                check(raw.menuHost.askAbout === callback)
            }
        } finally {
            onUi(test) { (raw.parent as? CompanionBrowser)?.close(); raw.close() }
        }
    }

    @JvmStatic fun exerciseTabGroups(activity: MainActivity, test: Instrumentation) {
        B29TabFixtures.createGroup(activity, test)
        onUi(test) {
            activity.onBackPressedDispatcher.onBackPressed()
            check(activity.tray.selectedPersonalTab() != null)
            activity.companion.open("A question for the study group")
        }
        await(test) { activity.findViewById<EditText>(R.id.companion_compose).text.toString() == "A question for the study group" }
        onUi(test) {
            check(activity.companion.hide())
            activity.tray.openTabSwitcher()
            check(activity.findViewById<View>(R.id.tab_switcher_add).performClick())
        }
        navigate(activity, test, "http://127.0.0.1:8765/b34-companion.html")
        onUi(test) {
            activity.companion.open()
            check(activity.findViewById<EditText>(R.id.companion_compose).text.isEmpty())
        }
    }

    @JvmStatic fun exerciseNeverAsk(activity: MainActivity, test: Instrumentation) {
        navigate(activity, test, "http://localhost:8765/b34-companion.html")
        onUi(test) { activity.companion.open() }
        await(test) { header(activity) == "Ask is off on this site" &&
            !activity.findViewById<View>(R.id.companion_compose).isShown }
        B34GeckoFixture.refuses(activity.companion, test)
        onUi(test) { check(activity.companionFixture?.captureRequests?.isEmpty() == true) }
    }

    @JvmStatic fun exerciseRedaction(activity: MainActivity, test: Instrumentation) = withHttpsPage(activity, test) { _, address ->
        onUi(test) { activity.companion.open() }
        await(test) { header(activity).contains("Hand-off") }
        val original = B34GeckoFixture.originalFrame(activity.companion, test)
        try {
            B34GeckoFixture.run(activity.companion, test, original)
            navigate(activity, test, "$address#shift-fixture")
            B34GeckoFixture.awaitLabel(activity.companion, test, "$address#shift-fixture")
            B34GeckoFixture.moved(activity.companion, test, original)
            navigate(activity, test, "$address#nested-scroll")
            B34GeckoFixture.awaitLabel(activity.companion, test, "$address#nested-scroll")
            B34GeckoFixture.refusesNestedScroll(activity.companion, test)
            onUi(test) { activity.companion.hide() }
        } finally {
            original.recycle()
        }
    }

    @JvmStatic fun exerciseStaging(activity: MainActivity, test: Instrumentation) = withHttpsPage(activity, test) { tls, address ->
        val other = tls.registerPage(URI(CATALOGUE + "book.html")).toASCIIString()
        B34GeckoFixture.headingReference(activity.companion, test)
        val main = checkNotNull(activity.companionFixture)
        fun assertLocal() = onUi(test) {
            check(main.authorizations == 0 && main.captureRequests.isEmpty() && main.uploads.isEmpty() && main.messages.isEmpty())
        }
        onUi(test) {
            check(activity.tray.menuRegistry.perform(MenuIds.OpenLinkNewTab,
                MenuContext(MenuTarget.LINK, false, url = address, linkUrl = other)))
            check(activity.tray.selectedPersonalTab()?.address == address)
            check(activity.findViewById<View>(R.id.browser_ask).performClick())
        }
        assertLocal()

        fun headingBounds(node: android.view.accessibility.AccessibilityNodeInfo): Rect? {
            if (node.isVisibleToUser && (node.text?.toString() == "Compare plans" ||
                    node.contentDescription?.toString() == "Compare plans")) {
                return Rect().also(node::getBoundsInScreen).takeUnless { it.isEmpty }
            }
            for (index in 0 until node.childCount) {
                node.getChild(index)?.let(::headingBounds)?.let { return it }
            }
            return null
        }
        val deadline = SystemClock.elapsedRealtime() + 8_000
        var renderedHeading = test.uiAutomation.rootInActiveWindow?.let(::headingBounds)
        while (renderedHeading == null && SystemClock.elapsedRealtime() < deadline) {
            SystemClock.sleep(35)
            renderedHeading = test.uiAutomation.rootInActiveWindow?.let(::headingBounds)
        }
        val heading = checkNotNull(renderedHeading) {
            "The rendered page did not expose the Compare plans heading"
        }
        addContext(activity, test, "Element")
        await(test) { described(activity.companion, "Select an element on the page")?.isLaidOut == true }
        onUi(test) {
            val overlay = checkNotNull(described(activity.companion, "Select an element on the page"))
            val origin = IntArray(2).also(overlay::getLocationOnScreen)
            heading.offset(-origin[0], -origin[1])
            check(heading.intersect(0, 0, overlay.width, overlay.height)) { "Heading is outside the element picker" }
            motion(overlay, MotionEvent.ACTION_DOWN, heading.exactCenterX(), heading.exactCenterY())
            motion(overlay, MotionEvent.ACTION_UP, heading.exactCenterX(), heading.exactCenterY())
        }
        await(test) {
            val status = activity.findViewById<TextView>(R.id.companion_status).text.toString()
            check(status != activity.getString(R.string.companion_pick_failed)) { "Element capture failed after picking the heading" }
            described(activity.companion, "Remove Element") != null
        }
        assertLocal()

        addContext(activity, test, "Area")
        await(test) { described(activity.companion, "Draw over the area to share")?.width?.let { it > 0 } == true }
        onUi(test) {
            val overlay = checkNotNull(described(activity.companion, "Draw over the area to share"))
            motion(overlay, MotionEvent.ACTION_DOWN, overlay.width * .03f, overlay.height * .01f)
            motion(overlay, MotionEvent.ACTION_MOVE, overlay.width * .9f, overlay.height * .6f)
            motion(overlay, MotionEvent.ACTION_UP, overlay.width * .9f, overlay.height * .6f)
        }
        await(test) { described(activity.companion, "Remove Area") != null }
        assertLocal()

        onUi(test) { main.confirm() }
        await(test) { header(activity).contains("listening") }
        addContext(activity, test, "Another tab")
        clickWindowText(test, other)
        await(test, 16_000) { described(activity.companion, "Remove Another tab") != null &&
            activity.tray.selectedPersonalTab()?.address == address && header(activity).contains("listening") &&
            main.stopped.isEmpty() && main.ownerVisible }
        assertLocal()
        onUi(test) { check(checkNotNull(described(activity.companion, "More Companion options")).performClick()) }
        clickWindowText(test, "Hide Companion")
        await(test) { activity.findViewById<View>(R.id.companion_panel).visibility == View.GONE }
        test.waitForIdleSync()
        assertLocal()
    }


    /** R20: exercise an actual visible IME, both ways of hiding it, the subsequent Back and a reopened group draft. */
    @android.annotation.TargetApi(30)
    @JvmStatic fun exerciseComposerKeyboard(activity: MainActivity, test: Instrumentation) {
        val prefs = BrowserChromePreferences(activity)
        val previous = onUi(test) { prefs.v12Look.also { prefs.v12Look = true } }
        val question = "Keep my unsent question"
        fun panel() = activity.findViewById<View>(R.id.companion_panel)
        fun field() = activity.findViewById<EditText>(R.id.companion_compose)
        fun imeVisible() = field().rootWindowInsets?.isVisible(WindowInsets.Type.ime()) == true
        fun showKeyboard() {
            onUi(test) {
                check(field().requestFocus())
                activity.getSystemService(InputMethodManager::class.java).showSoftInput(field(), InputMethodManager.SHOW_IMPLICIT)
            }
            await(test) { imeVisible() }
        }
        try {
            onUi(test) { activity.companion.open() }
            await(test) { panel().isShown && field().isShown && panel().height > 0 }
            val initialHeight = onUi(test) {
                val input = field()
                val composer = input.parent as ViewGroup
                check(composer.getChildAt(1) === input)
                check(composer.getChildAt(2).id == R.id.b35_composer_pen)
                check(composer.getChildAt(composer.childCount - 1).id == R.id.companion_send)
                check(!activity.findViewById<View>(R.id.companion_send).isEnabled)
                input.setText(question)
                check(activity.findViewById<View>(R.id.companion_send).isEnabled)
                panel().height
            }
            showKeyboard()
            test.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
            await(test) { !imeVisible() && panel().isShown && field().text.toString() == question && panel().height == initialHeight }

            showKeyboard()
            val target = onUi(test) {
                val label = activity.findViewById<View>(R.id.companion_state)
                val rect = Rect()
                check(label.getGlobalVisibleRect(rect)) { "Companion header is not visible above the keyboard" }
                rect
            }
            val start = SystemClock.uptimeMillis()
            for (action in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) {
                val event = MotionEvent.obtain(start, SystemClock.uptimeMillis(), action, target.exactCenterX(), target.exactCenterY(), 0)
                try { test.sendPointerSync(event) } finally { event.recycle() }
            }
            await(test) { !imeVisible() && panel().isShown && field().text.toString() == question && panel().height == initialHeight }

            test.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
            val docked = activity.resources.configuration.let {
                it.smallestScreenWidthDp >= 600 || it.orientation == Configuration.ORIENTATION_LANDSCAPE
            }
            await(test) {
                if (docked) !panel().isShown else panel().isShown && panel().height < initialHeight && field().text.toString() == question
            }
            onUi(test) {
                if (panel().isShown) check(activity.companion.hide())
                activity.companion.open()
                check(field().text.toString() == question)
            }
            onUi(test) {
                activity.companion.hide()
                activity.tray.openTabSwitcher()
                check(activity.findViewById<View>(R.id.tab_switcher_add).performClick())
            }
            await(test) { activity.tray.selectedPersonalTab() == null }
            onUi(test) { activity.companion.open() }
            await(test) {
                panel().isShown && !field().isShown &&
                    textPresent(activity.companion, activity.getString(R.string.b45_unavailable_title)) &&
                    textPresent(activity.companion, activity.getString(R.string.b45_unavailable_page))
            }
        } finally {
            onUi(test) {
                activity.companion.hide()
                prefs.v12Look = previous
            }
        }
    }

    /** R20: a fake native host supplies real task rows; opening the menu does not execute them. */
    @JvmStatic fun exerciseGroupedComposerMenu(activity: MainActivity, test: Instrumentation) {
        val prefs = BrowserChromePreferences(activity)
        val previous = onUi(test) { prefs.v12Look.also { prefs.v12Look = true } }
        var offerTasks = true
        var other: CompanionTab? = null
        val invoked = mutableListOf<String>()
        val tasks = listOf("drive" to "Drive", "watch" to "Watch", "research" to "Research",
            "saveOptions" to "Save options", "imageSources" to "Image sources").map { (id, label) ->
            CompanionTask(id, label) { invoked.add(id) }
        }
        val wrapper = onUi(test) {
            activity.companion.close()
            CompanionBrowser.personal(activity, CATALOGUE, CompanionHost(
                groupForTab = { "fixture-group" },
                personalTabs = { listOfNotNull(other) },
                pickFile = { _, _ -> error("File chooser must not run until tapped") },
                askClaudeTo = { if (offerTasks) tasks else emptyList() },
            )).also { activity.setContentView(it) }
        }
        try {
            withHttpsPageFor(activity, test, wrapper) { _, address ->
                onUi(test) {
                    other = CompanionTab("fixture-other", "fixture-group", address)
                    wrapper.open()
                }
                fun menuRoot(): View? = WindowInspector.getGlobalWindowViews().firstOrNull {
                    textPresent(it, activity.getString(R.string.b47d_add_message))
                }
                fun openMenu() {
                    onUi(test) { check(checkNotNull(described(wrapper, "Add context")).performClick()) }
                    await(test) { menuRoot() != null }
                }
                fun contains(root: View, label: String): Boolean {
                    if (root is TextView && root.text.toString() == label) return true
                    return root is ViewGroup && (0 until root.childCount).any { contains(root.getChildAt(it), label) }
                }
                fun row(root: View, label: String): View? {
                    if (root.isClickable && root.contentDescription == label) return root
                    if (root is ViewGroup) for (i in 0 until root.childCount) row(root.getChildAt(i), label)?.let { return it }
                    return null
                }
                openMenu()
                onUi(test) {
                    val root = checkNotNull(menuRoot())
                    check(contains(root, "Show Claude") && contains(root, "Ask Claude to"))
                    for (label in listOf("Part of page", "Image", "Draw on screen", "Whole page", "Another tab", "File or photo")) {
                        check(row(root, label) != null) { "Missing offered context: $label" }
                    }
                    for (label in listOf("Selection", "Video moment")) {
                        check(row(root, label) == null) { "Unavailable context offered: $label" }
                    }
                    for (task in tasks) check(row(root, task.label) != null) { "Missing host task: ${task.label}" }
                    check(invoked.isEmpty())
                    check(checkNotNull(row(root, "Drive")).performClick())
                    check(invoked == listOf("drive"))
                    offerTasks = false
                }
                await(test) { menuRoot() == null }
                openMenu()
                onUi(test) {
                    val root = checkNotNull(menuRoot())
                    check(contains(root, "Show Claude") && !contains(root, "Ask Claude to"))
                    for (task in tasks) check(row(root, task.label) == null)
                    check(checkNotNull(row(root, "Whole page")).performClick())
                }
                await(test) { described(wrapper, "Remove This page") != null }
                onUi(test) {
                    check(checkNotNull(described(wrapper, "Remove This page")).performClick())
                    check(described(wrapper, "Remove This page") == null)
                    check(invoked == listOf("drive"))
                }
            }
        } finally {
            onUi(test) { wrapper.close(); prefs.v12Look = previous }
        }
    }


    /** Walk 18 and v9-b08: use Gecko's actual selection and the rendered action, not fabricated selected text. */
    @JvmStatic fun exerciseWalkSelection(activity: MainActivity, test: Instrumentation) = withHttpsPage(activity, test) { _, _ ->
        val prefs = BrowserChromePreferences(activity)
        val old = onUi(test) { prefs.v12Look.also { prefs.v12Look = true } }
        val restore = onUi(test) { BrowserPreferences.from(activity).set(BrowserPreferences.AskShares, AskSharing.NOTHING) }
        try {
            for ((action, question) in listOf("Ask" to R.string.b47d_selection_question,
                "Explain" to R.string.companion_explain, "Define" to R.string.companion_define)) {
                val bounds = accessibleBounds(test, "Compare plans")
                val x = bounds.left + bounds.width() * .2f
                val y = bounds.exactCenterY()
                val down = SystemClock.uptimeMillis()
                pointer(test, down, MotionEvent.ACTION_DOWN, x, y)
                try { SystemClock.sleep(ViewConfiguration.getLongPressTimeout().toLong() + 350) }
                finally { pointer(test, down, MotionEvent.ACTION_UP, x, y) }
                await(test) {
                    activity.findViewById<View>(R.id.browser_selection_toolbar)?.let { textPresent(it, action) } == true
                }
                onUi(test) {
                    val toolbar = activity.findViewById<View>(R.id.browser_selection_toolbar)
                    check(checkNotNull(clickableText(toolbar, action)).performClick())
                }
                await(test) {
                    described(activity.companion, "Remove Selection") != null &&
                        activity.findViewById<EditText>(R.id.companion_compose).text.toString() == activity.getString(question)
                }
                onUi(test) {
                    check(activity.companionFixture?.captureRequests?.isEmpty() == true)
                    check(activity.companion.hide())
                }
            }
        } finally {
            onUi(test) { activity.companion.hide(); restore?.undo(); prefs.v12Look = old }
        }
    }

    /** Walk 19–22 and 25: choose actual picker targets, inspect the chips, then send through the existing fake relay. */
    @JvmStatic fun exerciseWalkPickerChipsAndSend(activity: MainActivity, test: Instrumentation) = withHttpsPage(activity, test) { tls, address ->
        val prefs = BrowserChromePreferences(activity)
        val old = onUi(test) { prefs.v12Look.also { prefs.v12Look = true } }
        val restore = onUi(test) { BrowserPreferences.from(activity).set(BrowserPreferences.AskShares, AskSharing.NOTHING) }
        val fake = checkNotNull(activity.companionFixture)
        val other = tls.registerPage(URI(CATALOGUE + "book.html")).toASCIIString()
        try {
            onUi(test) {
                check(activity.tray.menuRegistry.perform(MenuIds.OpenLinkNewTab,
                    MenuContext(MenuTarget.LINK, false, url = address, linkUrl = other)))
                check(activity.tray.selectedPersonalTab()?.address == address)
                activity.companion.open()
            }
            await(test) { activity.findViewById<View>(R.id.companion_panel).isShown && described(activity.companion, "Add context")?.isShown == true }

            clickComposerRow(activity, test, "Part of page")
            pickVisibleTarget(activity, test, "Compare plans")
            await(test) { described(activity.companion, "Remove Compare plans") != null }
            onUi(test) {
                check(fake.captureRequests.isEmpty())
                check(checkNotNull(described(activity.companion, "Remove Compare plans")).performClick())
            }

            clickComposerRow(activity, test, "Image")
            pickVisibleTarget(activity, test, "Orange cover")
            await(test) {
                val thumbnail = described(activity.companion, activity.getString(R.string.b47d_image_preview)) as? ImageView
                thumbnail?.drawable != null && described(activity.companion, "Remove Image") != null
            }
            onUi(test) { check(fake.captureRequests.isEmpty()) }

            clickComposerRow(activity, test, "Whole page")
            await(test) { described(activity.companion, "Remove This page") != null }

            clickComposerRow(activity, test, "Another tab")
            // A freshly opened, background tab may still display its address until it is loaded.
            await(test) {
                WindowInspector.getGlobalWindowViews().any { root ->
                    (described(root, other) ?: described(root, "Sample book record"))?.performClick() == true
                }
            }
            await(test, 16_000) {
                described(activity.companion, "Remove Sample book record") != null &&
                    activity.tray.selectedPersonalTab()?.address == address
            }
            val question = "Compare this page, image and book."
            onUi(test) {
                check(fake.authorizations == 0 && fake.captureRequests.isEmpty() && fake.uploads.isEmpty())
                activity.findViewById<EditText>(R.id.companion_compose).setText(question)
                check(activity.findViewById<View>(R.id.companion_send).performClick())
            }
            await(test, 16_000) {
                fake.captureRequests.map(::JSONObject).any { request ->
                    request.optString("kind") == "handoff_turn" &&
                        request.getJSONObject("turn").getString("question") == question &&
                        request.getJSONObject("turn").getJSONArray("capture_ids").length() == 3
                }
            }
            await(test) {
                textPresent(activity.companion, question) &&
                    activity.findViewById<EditText>(R.id.companion_compose).text.isEmpty() &&
                    described(activity.companion, "Remove This page") == null
            }
        } finally {
            onUi(test) { activity.companion.hide(); restore?.undo(); prefs.v12Look = old }
        }
    }

    /** Walk 23: both draw entry points work; committing ink displays a real drawing thumbnail. */
    @JvmStatic fun exerciseWalkDrawingChip(activity: MainActivity, test: Instrumentation) = withHttpsPage(activity, test) { _, _ ->
        val prefs = BrowserChromePreferences(activity)
        val old = onUi(test) { prefs.v12Look.also { prefs.v12Look = true } }
        val restore = onUi(test) { BrowserPreferences.from(activity).set(BrowserPreferences.AskShares, AskSharing.NOTHING) }
        try {
            onUi(test) { activity.companion.open() }
            await(test) { activity.findViewById<View>(R.id.b35_composer_pen).isShown }
            onUi(test) { check(activity.findViewById<View>(R.id.b35_composer_pen).performClick()) }
            await(test) { activity.findViewById<View>(R.id.b35_drawing_overlay)?.isShown == true }
            onUi(test) { check(activity.findViewById<View>(R.id.b45_draw_cancel).performClick()) }
            await(test) { activity.findViewById<View>(R.id.companion_panel).isShown }
            clickComposerRow(activity, test, "Draw on screen")
            await(test) {
                activity.findViewById<ViewGroup>(R.id.b35_drawing_overlay)?.let {
                    it.isShown && it.getChildAt(0).width > 0 && it.getChildAt(0).height > 0
                } == true
            }
            // Ink can enable Ask even before the verified frame arrives. Let the sheet and
            // IME finish resizing the page so the stroke belongs to the final viewport.
            fun drawingState(): String {
                val overlay = activity.findViewById<View>(R.id.b35_drawing_overlay)
                val status = overlay?.findViewById<TextView>(R.id.b45_draw_status)
                return "overlay=${overlay?.isShown} status=${status?.text} capture=${overlay?.getTag(R.id.b35_drawing_overlay)}"
            }
            await(test, 30_000, ::drawingState) {
                val overlay = activity.findViewById<ViewGroup>(R.id.b35_drawing_overlay)
                val status = overlay?.findViewById<TextView>(R.id.b45_draw_status)
                overlay?.isShown == true && overlay.hasWindowFocus() && status?.visibility == View.GONE
            }
            onUi(test) {
                val pad = activity.findViewById<ViewGroup>(R.id.b35_drawing_overlay).getChildAt(0)
                val ask = activity.findViewById<Button>(R.id.b45_draw_ask)
                check(!ask.isEnabled)
                motion(pad, MotionEvent.ACTION_DOWN, pad.width * .2f, pad.height * .5f)
                motion(pad, MotionEvent.ACTION_MOVE, pad.width * .5f, pad.height * .55f)
                motion(pad, MotionEvent.ACTION_UP, pad.width * .8f, pad.height * .5f)
                check(ask.isEnabled && ask.performClick())
            }
            await(test, 30_000, ::drawingState) {
                val chip = activity.findViewById<View>(R.id.b35_drawing_chip)
                val preview = chip?.let { described(it, activity.getString(R.string.b35_drawing_thumbnail)) } as? ImageView
                chip?.isShown == true && preview?.drawable != null
            }
            onUi(test) {
                check(activity.companionFixture?.captureRequests?.isEmpty() == true)
                val remove = described(activity.companion, activity.getString(R.string.b35_remove_drawing))
                check(checkNotNull(remove).performClick())
                check(activity.findViewById<View>(R.id.b35_drawing_chip) == null)
            }
        } finally {
            onUi(test) { activity.companion.hide(); restore?.undo(); prefs.v12Look = old }
        }
    }

    private fun clickComposerRow(activity: MainActivity, test: Instrumentation, label: String) {
        onUi(test) { check(checkNotNull(described(activity.companion, "Add context")).performClick()) }
        await(test) { WindowInspector.getGlobalWindowViews().any { root ->
            textPresent(root, activity.getString(R.string.b47d_add_message)) && described(root, label) != null
        } }
        onUi(test) {
            val root = WindowInspector.getGlobalWindowViews().first { textPresent(it, activity.getString(R.string.b47d_add_message)) }
            check(checkNotNull(described(root, label)).performClick())
        }
    }

    private fun clickableText(view: View, label: String): View? {
        if (view is TextView && view.isShown && view.isClickable && view.text.toString() == label) return view
        if (view is ViewGroup) for (index in 0 until view.childCount) clickableText(view.getChildAt(index), label)?.let { return it }
        return null
    }

    private fun accessibleBounds(test: Instrumentation, label: String): Rect {
        fun locate(node: android.view.accessibility.AccessibilityNodeInfo): Rect? {
            if (node.isVisibleToUser && (node.text?.toString() == label || node.contentDescription?.toString() == label)) {
                return Rect().also(node::getBoundsInScreen).takeUnless { it.isEmpty }
            }
            for (index in 0 until node.childCount) node.getChild(index)?.let(::locate)?.let { return it }
            return null
        }
        val deadline = SystemClock.elapsedRealtime() + 8_000
        do {
            test.uiAutomation.rootInActiveWindow?.let(::locate)?.let { return it }
            SystemClock.sleep(35)
        } while (SystemClock.elapsedRealtime() < deadline)
        error("No accessible page target: $label")
    }

    private fun pickVisibleTarget(activity: MainActivity, test: Instrumentation, label: String) {
        await(test) { described(activity.companion, activity.getString(R.string.companion_pick_element))?.isLaidOut == true }
        val bounds = accessibleBounds(test, label)
        onUi(test) {
            val overlay = checkNotNull(described(activity.companion, activity.getString(R.string.companion_pick_element)))
            val origin = IntArray(2).also(overlay::getLocationOnScreen)
            bounds.offset(-origin[0], -origin[1])
            check(bounds.intersect(0, 0, overlay.width, overlay.height)) { "$label is outside the native picker" }
            motion(overlay, MotionEvent.ACTION_DOWN, bounds.exactCenterX(), bounds.exactCenterY())
            motion(overlay, MotionEvent.ACTION_UP, bounds.exactCenterX(), bounds.exactCenterY())
        }
    }

    private fun pointer(test: Instrumentation, down: Long, action: Int, x: Float, y: Float) {
        val event = MotionEvent.obtain(down, SystemClock.uptimeMillis(), action, x, y, 0)
        event.source = InputDevice.SOURCE_TOUCHSCREEN
        try { test.sendPointerSync(event) } finally { event.recycle() }
    }

    internal fun withHttpsPage(activity: MainActivity, test: Instrumentation, run: (Bf4PasskeyTlsFixture, String) -> Unit) =
        withHttpsPageFor(activity, test, activity.companion, run)

    internal fun withHttpsPageFor(activity: MainActivity, test: Instrumentation, wrapper: CompanionBrowser,
                                 run: (Bf4PasskeyTlsFixture, String) -> Unit) {
        Bf4PasskeyTlsFixture().use { tls ->
            tls.verifyHandshake()
            val page = tls.registerPage(URI(CATALOGUE + "b34-companion.html"))
            val ready = CompletableFuture<Unit>()
            fun gecko(view: View): GeckoView? {
                if (view is GeckoView && view.isShown) return view
                if (view is ViewGroup) for (index in 0 until view.childCount) gecko(view.getChildAt(index))?.let { return it }
                return null
            }
            if (wrapper !== activity.companion) {
                await(test, 15_000) { gecko(wrapper.browser)?.session != null && wrapper.browser.selectedPersonalTab() != null }
            }
            val session = onUi(test) { checkNotNull(gecko(wrapper.browser)?.session) }
            val delegates = onUi(test) { Triple(session.navigationDelegate, session.progressDelegate, session.contentDelegate) }
            try {
                onUi(test) { tls.attachCertificate(session, page, "B34 Companion fixture", ready) }
                if (wrapper === activity.companion) {
                    navigate(activity, test, page.toASCIIString(), diagnostics = tls::diagnostics)
                } else {
                    onUi(test) {
                        wrapper.browser.openOmnibox()
                        activity.findViewById<EditText>(R.id.browser_address).apply {
                            check(requestFocus())
                            setText(page.toASCIIString())
                            onEditorAction(EditorInfo.IME_ACTION_GO)
                        }
                    }
                    await(test, 15_000, failureDetail = tls::diagnostics) {
                        wrapper.browser.selectedPersonalTab()?.address == page.toASCIIString() &&
                            activity.title.toString() == "B34 Companion fixture"
                    }
                }
                try {
                    ready.get(12, TimeUnit.SECONDS)
                } catch (timeout: TimeoutException) {
                    throw AssertionError("Gecko did not confirm the exact HTTPS document: ${tls.diagnostics()}", timeout)
                }
            } finally {
                onUi(test) {
                    session.navigationDelegate = delegates.first
                    session.progressDelegate = delegates.second
                    session.contentDelegate = delegates.third
                }
            }
            B34GeckoFixture.awaitLabel(wrapper, test, page.toASCIIString())
            run(tls, page.toASCIIString())
        }
    }

    private fun pinned(activity: Activity, text: String, address: String): Boolean = runCatching {
        val answers = JSONArray(File(activity.noBackupFilesDir, "lemma-pinned-answers.v1.json").readText())
        (0 until answers.length()).any {
            val answer = answers.getJSONObject(it)
            answer.getString("say") == text && answer.getString("page") == address &&
                answer.getJSONArray("sources").getJSONObject(0).getString("label") == "[1]"
        }
    }.getOrDefault(false)

    private fun navigate(activity: MainActivity, test: Instrumentation, url: String, title: String = "B34 Companion fixture",
                         diagnostics: () -> String = { "" }) {
        onUi(test) {
            Bf1AskFixtures.edit(activity, url)
            activity.findViewById<EditText>(R.id.browser_address).onEditorAction(EditorInfo.IME_ACTION_GO)
        }
        await(test, 15_000, failureDetail = {
            val addressMatches = activity.tray.selectedPersonalTab()?.address == url
            "at ${URI(url).rawPath} fragment=${URI(url).rawFragment} addressMatches=$addressMatches titleMatches=${activity.title.toString() == title} ${diagnostics()}"
        }) { activity.tray.selectedPersonalTab()?.address == url && activity.title.toString() == title }
    }

    internal fun header(activity: MainActivity) = activity.findViewById<TextView>(R.id.companion_state).text.toString()

    internal fun textPresent(view: View, text: String): Boolean {
        if (view is TextView && view.text.toString() == text && view.isShown) return true
        return view is ViewGroup && (0 until view.childCount).any { textPresent(view.getChildAt(it), text) }
    }

    private fun clickText(activity: MainActivity, test: Instrumentation, text: String) {
        fun find(view: View): View? {
            if (view is TextView && view.text.toString() == text && view.isShown && view.isClickable) return view
            if (view is ViewGroup) for (index in 0 until view.childCount) find(view.getChildAt(index))?.let { return it }
            return null
        }
        onUi(test) { check(checkNotNull(find(activity.companion)).performClick()) }
    }

    private fun addContext(activity: MainActivity, test: Instrumentation, chip: String) {
        onUi(test) { check(checkNotNull(described(activity.companion, "Add context")).performClick()) }
        clickWindowText(test, chip)
    }

    internal fun described(view: View, description: String): View? {
        if (view.isShown && view.contentDescription == description) return view
        if (view is ViewGroup) for (index in 0 until view.childCount) {
            described(view.getChildAt(index), description)?.let { return it }
        }
        return null
    }

    internal fun clickWindowText(test: Instrumentation, label: String) {
        fun labelled(view: View): Boolean {
            if (!view.isShown) return false
            if (view is TextView && view.text.toString() == label && view.getGlobalVisibleRect(Rect())) return true
            return view is ViewGroup && (0 until view.childCount).any { labelled(view.getChildAt(it)) }
        }
        fun select(view: View): Boolean {
            if (!view.isShown) return false
            if (view is ListView) {
                for (index in 0 until view.childCount) {
                    val row = view.getChildAt(index)
                    if (!labelled(row)) continue
                    val position = view.firstVisiblePosition + index
                    check(checkNotNull(view.adapter).isEnabled(position))
                    check(view.performItemClick(row, position, view.getItemIdAtPosition(position))) { "Menu rejected $label" }
                    return true
                }
                return false
            }
            return view is ViewGroup && (0 until view.childCount).any { select(view.getChildAt(it)) }
        }
        val end = SystemClock.elapsedRealtime() + 8_000
        do {
            // Both PopupMenu and AlertDialog dispatch selection on their list, not the label.
            val selected = onUi(test) {
                WindowInspector.getGlobalWindowViews().any { it.hasWindowFocus() && select(it) }
            }
            if (selected) {
                test.waitForIdleSync()
                return
            }
            SystemClock.sleep(50)
        } while (SystemClock.elapsedRealtime() < end)
        error("Could not choose $label")
    }

    internal fun motion(view: View, action: Int, x: Float, y: Float) {
        val now = SystemClock.uptimeMillis()
        val event = MotionEvent.obtain(now, now, action, x, y, 0)
        try { check(view.dispatchTouchEvent(event)) }
        finally { event.recycle() }
    }

    private fun await(test: Instrumentation, timeout: Long = 8_000, failureDetail: () -> String = { "" }, condition: () -> Boolean) {
        val deadline = SystemClock.elapsedRealtime() + timeout
        do {
            if (onUi(test, condition)) return
            SystemClock.sleep(35)
        } while (SystemClock.elapsedRealtime() < deadline)
        val caller = Throwable().stackTrace.first { it.fileName == "B34CompanionFixture.kt" && !it.methodName.startsWith("await") }
        val detail = onUi(test, failureDetail)
        error("Companion condition timed out at ${caller.methodName} (${caller.fileName}:${caller.lineNumber}) $detail")
    }

    internal fun <T> onUi(test: Instrumentation, execute: () -> T): T {
        val result = CompletableFuture<T>()
        test.runOnMainSync { runCatching(execute).fold(result::complete, result::completeExceptionally) }
        try {
            return result.get(3, TimeUnit.SECONDS)
        } catch (failure: ExecutionException) {
            throw failure.cause ?: failure
        }
    }
}

/** Discovered by the existing device runner; no new runner or dependency. */
class B47ComposerFixtureTest : GuardedBrowserFixtureTest() {
    fun testB47DKeyboardDraftAndUnavailablePage() {
        val test = instrumentation
        PersonalTabsFixture.withFreshTabs(test, { activity }) { owner, _, _ ->
            B34CompanionFixture.exerciseComposerKeyboard(owner, test)
        }
    }

    fun testB47DSelectionActions() {
        val test = instrumentation
        PersonalTabsFixture.withFreshTabs(test, { activity }) { owner, _, _ ->
            B34CompanionFixture.exerciseWalkSelection(owner, test)
        }
    }

    fun testB47DPickerChipsAndSend() {
        val test = instrumentation
        PersonalTabsFixture.withFreshTabs(test, { activity }) { owner, _, _ ->
            B34CompanionFixture.exerciseWalkPickerChipsAndSend(owner, test)
        }
    }

    fun testB47DDrawingChip() {
        val test = instrumentation
        PersonalTabsFixture.withFreshTabs(test, { activity }) { owner, _, _ ->
            B34CompanionFixture.exerciseWalkDrawingChip(owner, test)
        }
    }

    fun testB47DGroupedAddMenu() {
        val test = instrumentation
        PersonalTabsFixture.withFreshTabs(test, { activity }) { owner, _, _ ->
            B34CompanionFixture.exerciseGroupedComposerMenu(owner, test)
        }
    }
}
