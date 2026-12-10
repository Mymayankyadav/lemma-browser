// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.sample

import android.app.Activity
import android.content.ClipboardManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.TextView
import android.widget.Button
import junit.framework.Assert.assertEquals
import junit.framework.Assert.assertFalse
import junit.framework.Assert.assertTrue
import org.lemma.browser.shell.R
import org.lemma.browser.shell.ask.AskChatTransport
import org.lemma.browser.shell.ask.AskOwnerMessage
import org.lemma.browser.shell.ask.AskSayAnswer
import java.io.File
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

object Bf1AskFixtures {
    class FakeChat(private val deferAcknowledgement: Boolean = false) : AskChatTransport {
        override val sessionId = "synthetic-watch-session"
        private val sent = LinkedBlockingQueue<AskOwnerMessage>()
        private val acknowledgements = LinkedBlockingQueue<(Boolean) -> Unit>()
        private var receive: ((AskSayAnswer) -> Unit)? = null
        val closed = AtomicInteger()
        val acceptMessages = AtomicBoolean(true)
        val failNextSubscription = AtomicBoolean(false)

        override fun sendOwnerMessage(event: AskOwnerMessage, complete: (Boolean) -> Unit) {
            if (deferAcknowledgement) acknowledgements.add(complete)
            sent.add(event)
            if (!deferAcknowledgement) complete(acceptMessages.get())
        }

        fun acknowledgeMessage() = checkNotNull(acknowledgements.poll())(acceptMessages.get())

        override fun observeSay(receive: (AskSayAnswer) -> Unit): AutoCloseable {
            check(!failNextSubscription.getAndSet(false)) { "Synthetic subscription failure" }
            this.receive = receive
            return AutoCloseable { closed.incrementAndGet() }
        }

        fun answer(answer: AskSayAnswer) = checkNotNull(receive).invoke(answer)
        fun takeMessage(): AskOwnerMessage = checkNotNull(sent.poll(10, TimeUnit.SECONDS))
    }

    @JvmStatic fun attach(activity: Activity, chat: FakeChat?) {
        (activity as MainActivity).tray.setAttachedAskChat(chat)
    }

    @JvmStatic fun edit(activity: Activity, text: String) {
        (activity as MainActivity).tray.openOmnibox()
        activity.findViewById<EditText>(R.id.browser_address).apply {
            assertTrue(requestFocus())
            setText(text)
        }
    }

    @JvmStatic fun openUnicodeSource(activity: Activity) {
        fun descendants(view: View): Sequence<View> = sequence {
            yield(view)
            if (view is ViewGroup) for (i in 0 until view.childCount) yieldAll(descendants(view.getChildAt(i)))
        }
        val source = descendants(activity.findViewById(R.id.ask_answer)).filterIsInstance<TextView>()
            .single { it.text.toString() == "Unicode source" }
        assertTrue("Unicode source was downgraded to a label", source.isClickable)
        assertTrue(source.performClick())
    }

    @JvmStatic fun snapshot(activity: Activity, answerPanel: Boolean) {
        val id = if (answerPanel) R.id.ask_answer else R.id.ask_actions
        val view = activity.findViewById<View>(id)
        assertTrue(view.isShown)
        assertTrue("Panel is not measured", view.width > 0 && view.height > 0)
        val screenshot = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(screenshot)
        canvas.drawColor(0xfffafafa.toInt())
        view.draw(canvas)
        val pixels = IntArray(screenshot.width * screenshot.height)
        screenshot.getPixels(pixels, 0, screenshot.width, 0, 0, screenshot.width, screenshot.height)
        assertTrue("Panel screenshot contains no rendered controls", pixels.toSet().size > 12)
        val directory = File(activity.cacheDir, "fixture-screenshots").apply { mkdirs() }
        val artifact = File(directory, if (answerPanel) "b18-attached.png" else "b18-providers.png")
        artifact.outputStream().use { assertTrue(screenshot.compress(Bitmap.CompressFormat.PNG, 100, it)) }
        val decoded = BitmapFactory.decodeFile(artifact.path)
        assertEquals(screenshot.width, decoded.width)
        assertEquals(screenshot.height, decoded.height)
        assertTrue(screenshot.sameAs(decoded))
        screenshot.recycle()
        decoded.recycle()
    }

    @JvmStatic fun assertClipboard(activity: Activity, text: String) {
        val clipboard = activity.getSystemService(ClipboardManager::class.java)
        assertEquals(text, clipboard?.primaryClip?.getItemAt(0)?.text?.toString())
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.P) clipboard?.clearPrimaryClip()
    }

    @JvmStatic fun assertPanelHidden(activity: Activity) {
        assertFalse(activity.findViewById<View>(R.id.ask_answer).isShown)
    }

    @JvmStatic fun assertDraft(activity: Activity, expected: String) {
        assertEquals(expected, activity.findViewById<EditText>(R.id.browser_address).text.toString())
    }

    @JvmStatic fun pinTwice(activity: Activity) {
        val panel = activity.findViewById<ViewGroup>(R.id.ask_answer)
        val controls = panel.getChildAt(panel.childCount - 1) as ViewGroup
        val pin = (0 until controls.childCount).map(controls::getChildAt).filterIsInstance<Button>()
            .single { it.text.toString() == activity.getString(R.string.ask_pin) }
        assertTrue(pin.performClick())
        assertTrue(pin.performClick())
    }
}
