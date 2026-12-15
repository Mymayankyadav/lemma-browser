// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.sample

import android.app.Activity
import android.app.Instrumentation
import android.content.Intent
import android.graphics.Rect
import android.os.SystemClock
import android.util.AtomicFile
import android.view.View
import android.view.ViewGroup
import android.view.inspector.WindowInspector
import android.widget.EditText
import android.widget.ImageView
import android.widget.Switch
import android.widget.TextView
import org.json.JSONArray
import org.json.JSONObject
import org.lemma.browser.shell.MenuContext
import org.lemma.browser.shell.MenuIds
import org.lemma.browser.shell.MenuTarget
import org.lemma.browser.shell.R
import org.lemma.browser.shell.ask.AskSayAnswer
import org.lemma.browser.shell.ask.AskSource
import org.lemma.browser.shell.omnibox.BrowserChromePreferences
import java.io.File
import java.io.FileNotFoundException
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

/** B47I device acceptance checks; use the real routes and the sample's disposable stores. */
@Suppress("DEPRECATION")
class B47AnswersFixture : GuardedBrowserFixtureTest() {
    fun testAttachedAnswer() = fresh { activity, test ->
        val chat = Bf1AskFixtures.FakeChat()
        val answer = AskSayAnswer("A synthetic answer about orchids.", listOf(AskSource("Fixture source")), "Fixture answer")
        test.onMain {
            activity.tray.setAttachedAskChat(chat)
            chat.answer(answer)
        }
        try {
            await(test, "Attached answer") { activity.findViewById<View>(R.id.ask_answer)?.isShown == true }
            awaitText(activity, test, R.string.b47i_attached_chat)
            test.onMain {
                check(text(answer.say) != null)
                check(text("Fixture source") != null)
                val pin = checkNotNull(text(activity.getString(R.string.b47i_pin_answer)))
                check(pin.height >= dp(activity, 48))
                check(text(activity.getString(R.string.ask_copy)) != null)
                check(text(activity.getString(R.string.ask_dismiss)) != null)
            }
            click(activity, test, R.string.ask_dismiss)
            await(test, "Dismiss answer") { activity.findViewById<View>(R.id.ask_answer)?.isShown == false }
        } finally {
            test.onMain { activity.tray.setAttachedAskChat(null) }
        }
    }

    fun testChatGptComposerAnswerAndPinnedRoute() = withStore("lemma-pinned-answers.v1.json", "[]") {
        setActivityIntent(Intent().putExtra(COMPANION_DRAFTS_FIXTURE, true))
        fresh { activity, test ->
            val question = "Which orchid works in indirect light?"
            val answer = AskSayAnswer("A moth orchid suits indirect light.",
                listOf(AskSource("Fixture guide")), "Orchid guide", provider = "ChatGPT", question = question)
            val chat = Bf1AskFixtures.FakeChat()
            try {
                B34CompanionFixture.withHttpsPage(activity, test) { _, _ ->
                    exerciseChatGptProvider(activity, test, question)
                }
                test.onMain {
                    activity.tray.setAttachedAskChat(chat, "ChatGPT")
                    chat.answer(answer)
                }
                awaitText(activity, test, R.string.b47i_chatgpt_answer)
                test.onMain { check(text(question) != null && text(answer.say) != null) }
                click(activity, test, R.string.b47i_pin_answer)
                awaitText(activity, test, R.string.b47i_chatgpt_pinned)
                click(activity, test, R.string.ask_dismiss)
                open(activity, test, MenuIds.PinnedAnswers)
                await(test, "ChatGPT saved in native pins") { text("Orchid guide") != null }
                test.onMain {
                    val title = checkNotNull(text("Orchid guide"))
                    val clickable = generateSequence(title as View) { it.parent as? View }
                        .first { it.isClickable }
                    check(clickable.performClick())
                }
                awaitText(activity, test, R.string.b47i_chatgpt_pinned)
                test.onMain { check(text(question) != null && text(answer.say) != null) }
            } finally {
                test.onMain { activity.tray.setAttachedAskChat(null) }
            }
        }
    }

    private fun exerciseChatGptProvider(activity: MainActivity, test: Instrumentation, question: String) {
        check(activity.companionFixture == null)
        val intents = LinkedBlockingQueue<Intent>()
        val monitor = object : Instrumentation.ActivityMonitor() {
            override fun onStartActivity(intent: Intent): Instrumentation.ActivityResult? {
                if (intent.action != Intent.ACTION_VIEW) return null
                intents.add(Intent(intent))
                return Instrumentation.ActivityResult(Activity.RESULT_OK, null)
            }
        }
        fun chooseProvider() {
            test.onMain {
                val sparkle = checkNotNull(activity.findViewById<View>(R.id.browser_ask))
                check(sparkle.isShown && sparkle.performClick())
            }
            await(test, "Companion question field") {
                activity.findViewById<EditText>(R.id.companion_compose)?.let { it.isShown && it.isEnabled } == true
            }
            test.onMain {
                val input = checkNotNull(activity.findViewById<EditText>(R.id.companion_compose))
                input.setText("@ask $question")
                check(activity.findViewById<View>(R.id.b47i_chatgpt_provider)?.isShown != true)
                input.setText(question)
            }
            await(test, "Visible ChatGPT provider") {
                val provider = activity.findViewById<TextView>(R.id.b47i_chatgpt_provider)
                provider != null && provider.isShown && provider.isEnabled && provider.isClickable &&
                    provider.text.toString() == activity.getString(R.string.ask_chatgpt) &&
                    provider.height >= dp(activity, 48) && provider.getGlobalVisibleRect(Rect())
            }
            test.onMain { check(activity.findViewById<View>(R.id.b47i_chatgpt_provider).performClick()) }
            await(test, "Native composer replaces Companion") {
                activity.findViewById<View>(R.id.companion_panel)?.isShown != true &&
                    activity.findViewById<View>(R.id.b47i_chatgpt_input)?.getGlobalVisibleRect(Rect()) == true
            }
            test.onMain {
                val field = checkNotNull(activity.findViewById<EditText>(R.id.b47i_chatgpt_input))
                check(field.text.toString() == question)
                check(activity.findViewById<View>(R.id.b47i_chatgpt_send).isClickable)
            }
            awaitText(activity, test, R.string.b47i_chatgpt_composer)
            check(intents.isEmpty())
        }
        test.addMonitor(monitor)
        try {
            chooseProvider()
            click(activity, test, R.string.b47i_chatgpt_cancel)
            await(test, "Native composer closes") {
                activity.findViewById<View>(R.id.b47i_chatgpt_composer_page) == null
            }
            check(intents.isEmpty())
            chooseProvider()
            click(activity, test, R.string.b47i_chatgpt_continue)
            val draft = checkNotNull(intents.poll(3, TimeUnit.SECONDS))
            check(draft.hasCategory(Intent.CATEGORY_BROWSABLE))
            check(draft.dataString == "https://chatgpt.com/?prompt=Which%20orchid%20works%20in%20indirect%20light%3F")
            check(intents.isEmpty())
            await(test, "Continue leaves the native composer") {
                activity.findViewById<View>(R.id.b47i_chatgpt_composer_page) == null
            }
        } finally {
            test.removeMonitor(monitor)
        }
    }

    fun testPinnedAnswersEmpty() = withStore("lemma-pinned-answers.v1.json", "[]") {
        fresh { activity, test ->
            open(activity, test, MenuIds.PinnedAnswers)
            awaitText(activity, test, R.string.ask_pinned_answers)
            awaitText(activity, test, R.string.b47i_pins_empty_title)
            awaitText(activity, test, R.string.b47i_pins_empty_body)
            test.onMain {
                check(text(activity.getString(R.string.b47i_ask_page))?.isClickable == true)
                check(views().filterIsInstance<ImageView>().any { it.isShown && it.drawable != null && it.height >= dp(activity, 144) })
                check(activity.findViewById<View>(R.id.companion_panel)?.isShown != true)
            }
            click(activity, test, R.string.b47i_ask_page)
            await(test, "Companion opened from empty pins") {
                activity.findViewById<View>(R.id.companion_panel)?.isShown == true &&
                    text(activity.getString(R.string.b47i_pins_empty_title)) == null
            }
        }
    }

    fun testPinnedAnswersSearch() {
        val pins = JSONArray().put(JSONObject().put("title", "Fixture orchid answer")
            .put("say", "A synthetic answer").put("page", "").put("sources", JSONArray()
                .put(JSONObject().put("label", "Fixture source").put("address", ""))))
        withStore("lemma-pinned-answers.v1.json", pins.toString()) {
            fresh { activity, test ->
                open(activity, test, MenuIds.PinnedAnswers)
                awaitText(activity, test, R.string.ask_pinned_answers)
                awaitText(activity, test, R.string.b47i_pins_intro)
                await(test, "Pinned row") { text("Fixture orchid answer") != null }
                test.onMain {
                    val field = views().filterIsInstance<EditText>().single {
                        it.isShown && it.hint?.toString() == activity.getString(R.string.b47i_pins_search)
                    }
                    field.setText("not a matching title")
                    check(text("Fixture orchid answer") == null)
                    check(text(activity.getString(R.string.b47i_pins_no_match)) != null)
                    field.setText("ORCHID")
                    check(text("Fixture orchid answer") != null)
                }
                // Filtering rebuilds the row synchronously. Its new target is measured next frame.
                await(test, "Unpin target laid out") {
                    views().any { it.isShown && it.contentDescription?.toString() ==
                        activity.getString(R.string.b47i_unpin_named, "Fixture orchid answer") &&
                        it.isLaidOut && it.width > 0 && it.height > 0 }
                }
                test.onMain {
                    val remove = views().single { it.isShown && it.contentDescription?.toString() ==
                        activity.getString(R.string.b47i_unpin_named, "Fixture orchid answer") }
                    check(remove.width >= dp(activity, 48) && remove.height >= dp(activity, 48))
                    check(remove.performClick())
                }
                awaitText(activity, test, R.string.b47i_pins_empty_title)
            }
        }
    }

    fun testBrowsingMemoriesPagesAndUndo() {
        val draft = "Fixture orchid suggestion"
        val saved = "Fixture saved memory"
        fun memory(id: String, value: String) = JSONObject().put("id", id).put("category", "HOBBIES").put("text", value)
        val seed = JSONObject().put("categories", JSONArray().put("HOBBIES").put("LEARNING"))
            .put("pending", JSONArray().put(memory("b47i-draft", draft)))
            .put("kept", JSONArray().put(memory("b47i-saved", saved))).put("dismissed", JSONArray())
        withStore("lemma-browsing-memories.v1.json", seed.toString()) {
            fresh { activity, test ->
                open(activity, test, MenuIds.BrowsingMemories)
                awaitText(activity, test, R.string.memory_browsing)
                awaitText(activity, test, R.string.memory_to_review)
                awaitText(activity, test, R.string.memory_saved_memories)
                click(activity, test, R.string.memory_categories)
                awaitText(activity, test, R.string.memory_categories_intro)
                test.onMain {
                    val switches = views().filterIsInstance<Switch>().filter { it.isShown }.toList()
                    check(switches.size == 6)
                    check(switches.count { it.isChecked } == 2)
                    check(switches.all { it.height >= dp(activity, 48) && !it.contentDescription.isNullOrBlank() })
                    val choice = switches.first { !it.isChecked }
                    // CompoundButton.performClick toggles even when no OnClickListener
                    // consumes it. Check the state change and the category count directly.
                    check(choice.isEnabled && choice.isClickable)
                    choice.performClick()
                    check(choice.isChecked && switches.count { it.isChecked } == 3)
                }
                click(activity, test, android.R.string.cancel)
                awaitText(activity, test, R.string.memory_browsing)
                click(activity, test, R.string.memory_categories)
                awaitText(activity, test, R.string.memory_categories_intro)
                test.onMain { check(views().filterIsInstance<Switch>().count { it.isShown && it.isChecked } == 2) }
                click(activity, test, android.R.string.cancel)

                click(activity, test, R.string.memory_review_suggestion)
                awaitText(activity, test, R.string.memory_review_title)
                test.onMain {
                    val editor = views().filterIsInstance<EditText>().single { it.isShown && it.text.toString() == draft }
                    editor.setText("Fixture edited orchid suggestion")
                }
                click(activity, test, R.string.memory_keep)
                awaitText(activity, test, R.string.b47i_memory_kept)
                click(activity, test, R.string.browser_snackbar_undo)
                awaitText(activity, test, R.string.memory_to_review)
                await(test, "Edited draft restored") { text("Fixture edited orchid suggestion") != null }

                click(activity, test, R.string.memory_review_suggestion)
                awaitText(activity, test, R.string.memory_review_title)
                click(activity, test, R.string.memory_reject)
                awaitText(activity, test, R.string.b47i_suggestion_removed)
                click(activity, test, R.string.browser_snackbar_undo)
                awaitText(activity, test, R.string.memory_to_review)

                await(test, "Saved memory row") { text(saved) != null }
                test.onMain {
                    val row = generateSequence(checkNotNull(text(saved)) as View) { it.parent as? View }
                        .first { it.isClickable }
                    check(row.performClick())
                }
                awaitText(activity, test, R.string.memory_saved_memory)
                awaitText(activity, test, R.string.memory_why)
                click(activity, test, R.string.memory_remove)
                awaitText(activity, test, R.string.b47i_memory_removed)
                click(activity, test, R.string.browser_snackbar_undo)
                await(test, "Saved memory restored") { text(saved) != null }
                awaitText(activity, test, R.string.memory_saved_memories)
            }
        }
    }

    private fun fresh(block: (MainActivity, Instrumentation) -> Unit) {
        val test = instrumentation
        val preferences = BrowserChromePreferences(test.targetContext)
        val previous = preferences.v12Look
        preferences.v12Look = true
        try {
            PersonalTabsFixture.withFreshTabs(test, { activity }) { screen, _, _ -> block(screen, test) }
        } finally {
            preferences.v12Look = previous
        }
    }

    private fun withStore(name: String, seed: String, block: () -> Unit) {
        val file = AtomicFile(File(instrumentation.targetContext.noBackupFilesDir, name))
        val before = try { file.readFully() } catch (_: FileNotFoundException) { null }
        fun write(bytes: ByteArray) {
            val output = file.startWrite()
            try { output.write(bytes); file.finishWrite(output) }
            catch (error: Exception) { file.failWrite(output); throw error }
        }
        write(seed.toByteArray(Charsets.UTF_8))
        try { block() }
        finally { if (before == null) file.delete() else write(before) }
    }

    private fun open(activity: MainActivity, test: Instrumentation, id: String) = test.onMain {
        val page = MenuContext(MenuTarget.PAGE, false, url = activity.tray.selectedPersonalTab()?.address)
        check(activity.tray.menuRegistry.perform(id, page))
    }

    private fun views(): Sequence<View> = WindowInspector.getGlobalWindowViews().asSequence().flatMap(::descendants)
    private fun descendants(root: View): Sequence<View> = sequence {
        yield(root)
        if (root is ViewGroup) for (i in 0 until root.childCount) yieldAll(descendants(root.getChildAt(i)))
    }

    private fun text(value: String): TextView? =
        views().filterIsInstance<TextView>().firstOrNull { it.isShown && it.text.toString() == value }

    private fun awaitText(activity: MainActivity, test: Instrumentation, res: Int) =
        await(test, activity.getString(res)) { text(activity.getString(res)) != null }

    private fun click(activity: MainActivity, test: Instrumentation, res: Int) {
        val label = activity.getString(res)
        await(test, label) { views().filterIsInstance<TextView>().any { it.isShown && it.isClickable && it.text.toString() == label } }
        test.onMain {
            val action = views().filterIsInstance<TextView>().first { it.isShown && it.isClickable && it.text.toString() == label }
            check(action.performClick())
        }
    }

    private fun dp(activity: MainActivity, value: Int) = (value * activity.resources.displayMetrics.density + 0.5f).toInt()

    private fun await(test: Instrumentation, what: String, predicate: () -> Boolean) {
        val deadline = SystemClock.elapsedRealtime() + 10_000
        do {
            if (test.onMain(predicate)) return
            SystemClock.sleep(30)
        } while (SystemClock.elapsedRealtime() < deadline)
        error("Timed out waiting for " + what)
    }

    private fun <T> Instrumentation.onMain(block: () -> T): T {
        val value = AtomicReference<Result<T>>()
        runOnMainSync { value.set(runCatching(block)) }
        return value.get().getOrThrow()
    }
}
