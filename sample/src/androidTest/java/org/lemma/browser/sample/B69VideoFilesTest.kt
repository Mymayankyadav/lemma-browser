// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.sample

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.Rect
import android.graphics.drawable.BitmapDrawable
import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.ImageView
import android.widget.TextView
import org.json.JSONObject
import org.lemma.browser.approvals.look.Assistant
import org.lemma.browser.shell.R
import org.lemma.browser.shell.companion.*
import org.lemma.browser.shell.omnibox.BrowserChromePreferences
import java.io.ByteArrayOutputStream
import java.util.Base64
import java.util.UUID
import kotlin.math.abs

/** Real Personal page, chooser, file composer and sender. The sample relay records each wire envelope. */
class B69VideoFilesTest : GuardedBrowserFixtureTest() {
    private class Calls : CompanionCalls {
        val listener = CompanionRecipient(Assistant.OTHER, UUID.randomUUID())
        val choices = mutableListOf<CompanionRecipient>()
        var publish: ((CompanionCallStatus) -> Unit)? = null

        override fun observe(tab: String, group: String, receive: (CompanionCallStatus) -> Unit): AutoCloseable {
            publish = receive
            receive(CompanionCallStatus(CompanionCallPhase.NONE, offers = listOf(listener)))
            return AutoCloseable { if (publish === receive) publish = null }
        }
        override fun call(tab: String, group: String, recipient: CompanionRecipient) = choices.add(recipient)
        override fun cancel(tab: String, group: String, id: UUID) = error("No call cancellation requested")
        override fun useCode() = error("A video cannot request a copy")
        override fun send(tab: String, group: String, words: String, done: (Boolean) -> Unit) =
            error("The selected files require ordinary reviewed Send")
    }

    private fun View.tree(): List<View> = buildList {
        if (isShown) {
            add(this@tree)
            if (this@tree is ViewGroup) for (i in 0 until childCount) addAll(getChildAt(i).tree())
        }
    }

    private fun colour(frame: Int) = Color.rgb(30 + 60 * (frame % 4), 30 + 60 * (frame / 4), 150)

    private fun jpeg(frame: Int): ByteArray {
        val image = Bitmap.createBitmap(96, 64, Bitmap.Config.ARGB_8888)
        return try {
            image.eraseColor(colour(frame))
            val buffer = ByteArrayOutputStream()
            check(image.compress(Bitmap.CompressFormat.JPEG, 95, buffer))
            buffer.toByteArray()
        } finally { image.recycle() }
    }

    private fun checkFrame(expected: Int, image: Bitmap) {
        val pixel = image.getPixel(image.width / 2, image.height / 2)
        val target = colour(expected)
        check(abs(Color.red(pixel) - Color.red(target)) <= 10 &&
            abs(Color.green(pixel) - Color.green(target)) <= 10 &&
            abs(Color.blue(pixel) - Color.blue(target)) <= 10) { "Wrong picture at frame $expected" }
    }

    fun testOnlyReviewedBoardFilesLeaveAfterWatchAndExplicitSend() {
        val test = instrumentation
        PersonalTabsFixture.withFreshTabs(test, { activity }) { owner, _, _ ->
            val prefs = owner.getSharedPreferences(BrowserChromePreferences.FILE_NAME, Context.MODE_PRIVATE)
            val keys = listOf(BrowserChromePreferences.KEY_V12_LOOK, BrowserChromePreferences.KEY_LINE_LOOK)
            val saved = prefs.all
            val relay = SampleCompanion()
            val calls = Calls()
            lateinit var api: CompanionVideoFiles
            val wrapper = B34CompanionFixture.onUi(test) {
                owner.companion.close()
                prefs.edit().apply { keys.forEach { putBoolean(it, true) } }.apply()
                CompanionBrowser.personal(owner, CATALOGUE, CompanionHost(transport = relay, calls = { calls },
                    videoFiles = { api = it; AutoCloseable {} })).also { owner.setContentView(it) }
            }
            fun waitFor(wanted: String, ready: () -> Boolean) {
                val deadline = SystemClock.elapsedRealtime() + 15_000
                do {
                    if (B34CompanionFixture.onUi(test, ready)) return
                    SystemClock.sleep(35)
                } while (SystemClock.elapsedRealtime() < deadline)
                error("Video review did not show $wanted")
            }
            fun has(label: Int) = B34CompanionFixture.textPresent(wrapper, owner.getString(label))
            fun label(id: Int) = wrapper.tree().filterIsInstance<TextView>().single { it.text.toString() == owner.getString(id) }
            fun press(id: Int) {
                val target = generateSequence<View>(label(id)) { it.parent as? View }.first { it.isClickable }
                check(target.isEnabled && target.performClick())
            }
            fun watchVisible(): Boolean = owner.hasWindowFocus() && has(R.string.line_video_active) &&
                has(R.string.companion_stop) && label(R.string.line_video_active).getGlobalVisibleRect(Rect()) &&
                label(R.string.companion_stop).run { isEnabled && getGlobalVisibleRect(Rect()) }
            fun pictures() = wrapper.tree().filterIsInstance<ImageView>().filter { it.id == R.id.companion_photo_thumbnail }
            fun noSend() {
                check(relay.authorizations == 0 && relay.captureRequests.isEmpty() && relay.uploads.isEmpty())
                check(relay.prompts.isEmpty() && relay.messages.isEmpty())
            }
            val chosen = listOf(0, 1, 3, 4, 5, 7, 9, 12, 15)
            val question = "Which examples are on the board?"
            var requests = 0
            var dropped = 0
            fun review(frames: List<Int>) {
                val images = frames.map(::jpeg)
                B34CompanionFixture.onUi(test) {
                    check(api.review(images, question, { true }, { dropped++ }))
                    images.forEach { it.fill(0) }
                }
                waitFor("the exact numbered list, Watch and Stop") {
                    pictures().size == frames.size && has(R.string.line_video_drop) && watchVisible()
                }
                B34CompanionFixture.onUi(test) {
                    pictures().forEachIndexed { index, image ->
                        check(image.contentDescription == owner.getString(R.string.line_video_photo, index + 1, frames.size))
                        checkFrame(frames[index], (image.drawable as BitmapDrawable).bitmap)
                    }
                    val first = pictures().first()
                    check(first.performClick() && first.isSelected && watchVisible())
                    check(first.performClick() && !first.isSelected && watchVisible())
                }
            }
            try {
                B34CompanionFixture.withHttpsPageFor(owner, test, wrapper) { _, address ->
                    waitFor("the active Personal document") {
                        owner.hasWindowFocus() && wrapper.browser.page?.let { !it.isPrivate && it.address == address } == true
                    }
                    B34CompanionFixture.onUi(test) {
                        check(calls.choices.isEmpty() && wrapper.browser.assistant == null && requests == 0)
                        check(!api.review(listOf(jpeg(2)), question, { true }, { error("No lease") }))
                        check(api.choose({ requests++ }, { dropped++ }))
                        check(has(R.string.line_who_title) && requests == 0 && !has(R.string.line_video_active))
                        press(R.string.line_call_use)
                        check(calls.choices == listOf(calls.listener))
                        val publish = checkNotNull(calls.publish)
                        val call = UUID.randomUUID()
                        publish(CompanionCallStatus(CompanionCallPhase.WAITING, call, selected = true))
                        check(requests == 0 && !has(R.string.line_video_active))
                        publish(CompanionCallStatus(CompanionCallPhase.JOINED, call, calls.listener.assistant, true))
                    }
                    waitFor("a separate Watch action") { has(R.string.line_video_watch) }
                    B34CompanionFixture.onUi(test) {
                        check(requests == 0 && !has(R.string.line_video_active))
                        noSend()
                        press(R.string.line_video_watch)
                        check(requests == 1 && dropped == 0)
                        check(api.offer(relay.offerAttachCode("ungrouped").get(), { dropped++ }))
                        check(!api.review(listOf(jpeg(2)), question, { true }, { error("No attachment") }))
                        noSend()
                        relay.confirm()
                    }
                    waitFor("the confirmed listener") { watchVisible() }
                    review(listOf(2))
                    B34CompanionFixture.onUi(test) {
                        press(R.string.line_video_drop)
                        check(dropped == 1 && pictures().isEmpty())
                        noSend()
                    }
                    review(chosen)
                    B34CompanionFixture.onUi(test) {
                        noSend()
                        val editor = wrapper.findViewById<EditText>(R.id.companion_compose)
                        check(editor.isShown && editor.isEnabled && editor.text.toString() == question)
                        editor.onEditorAction(EditorInfo.IME_ACTION_SEND)
                    }
                    waitFor("one sent message and a cleared selection") {
                        relay.messages.size == 1 && dropped == 2 && pictures().isEmpty()
                    }
                    B34CompanionFixture.onUi(test) {
                        check(relay.authorizations == 1 && relay.prompts.isEmpty() && relay.uploads.size == chosen.size)
                        val payload = relay.messages.values.single().getJSONObject("payload")
                        check(payload.getString("text") == question)
                        val ids = payload.getJSONArray("capture_ids")
                        check(ids.length() == chosen.size && relay.captureRequests.size == chosen.size)
                        relay.captureRequests.forEachIndexed { index, wire ->
                            val envelope = JSONObject(wire)
                            val file = envelope.getJSONObject("capture")
                            check(envelope.getString("kind") == "capture" && file.getString("kind") == "file")
                            check(file.getString("url").isEmpty() && file.getString("capture_id") == ids.getString(index))
                            val raw = Base64.getDecoder().decode(envelope.getString("image_base64"))
                            val image = checkNotNull(BitmapFactory.decodeByteArray(raw, 0, raw.size))
                            try { checkFrame(chosen[index], image) } finally { image.recycle() }
                        }
                        check(wrapper.hide())
                    }
                    review(listOf(14))
                    B34CompanionFixture.onUi(test) {
                        press(R.string.companion_stop)
                        check(dropped == 3 && relay.stopped.size == 1 && pictures().isEmpty())
                        check(!api.review(listOf(jpeg(14)), question, { true }, { error("Stopped") }))
                        check(relay.authorizations == 1 && relay.messages.size == 1 && relay.captureRequests.size == chosen.size)
                    }
                }
            } finally {
                B34CompanionFixture.onUi(test) {
                    wrapper.close()
                    prefs.edit().apply {
                        for (key in keys) if (key in saved) putBoolean(key, saved[key] as Boolean) else remove(key)
                    }.apply()
                }
            }
        }
    }
}
