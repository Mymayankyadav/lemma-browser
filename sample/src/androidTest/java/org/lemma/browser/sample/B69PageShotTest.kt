// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.sample

import android.annotation.TargetApi
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.view.inspector.WindowInspector
import android.widget.EditText
import android.widget.TextView
import org.lemma.browser.shell.MenuContext
import org.lemma.browser.shell.MenuIds
import org.lemma.browser.shell.MenuTarget
import org.lemma.browser.shell.R
import org.lemma.browser.shell.omnibox.BrowserChromePreferences
import java.io.ByteArrayOutputStream
import java.net.URI
import kotlin.math.abs

/** Loopback fixture, actual Gecko masks and actual owner sheet. No chooser, file, or live app. */
@TargetApi(29)
class B69PageShotTest : GuardedBrowserFixtureTest() {
    fun testFiveScreensMakeOnePngWithOnlyOneOfEachBarAndNoReadableCodeOrPassword() {
        val test = instrumentation
        val prefs = test.targetContext.getSharedPreferences(BrowserChromePreferences.FILE_NAME, Context.MODE_PRIVATE)
        val flags = listOf(BrowserChromePreferences.KEY_LINE_LOOK, BrowserChromePreferences.KEY_V12_LOOK)
        val prior = flags.associateWith { prefs.all[it] as? Boolean }
        try {
            PersonalTabsFixture.withFreshTabs(test, { activity }) { owner, _, _ ->
                B34CompanionFixture.withHttpsPage(owner, test) { tls, _ ->
                    val url = tls.registerPage(URI(CATALOGUE + "b69-page-shot.html")).toASCIIString()
                    ui {
                        Bf1AskFixtures.edit(owner, url)
                        owner.findViewById<EditText>(R.id.browser_address).onEditorAction(EditorInfo.IME_ACTION_GO)
                    }
                    await { owner.tray.selectedPersonalTab()?.address == url && owner.title.toString() == "Picture fixture" }
                    B34GeckoFixture.awaitLabel(owner.companion, test, url)
                    val page = MenuContext(MenuTarget.PAGE, false, url = url)
                    ui {
                        assertFalse(owner.tray.menuRegistry.isAvailable(MenuIds.Picture, page))
                        prefs.edit().apply { flags.forEach { putBoolean(it, true) } }.apply()
                    }
                    await { owner.tray.menuRegistry.isAvailable(MenuIds.Picture, page) }
                    ui {
                        assertFalse(owner.tray.menuRegistry.isAvailable(MenuIds.Picture, page.copy(isPrivate = true)))
                        check(owner.tray.menuRegistry.perform(MenuIds.Picture, page))
                    }
                    await { label(R.string.shot_share)?.isEnabled == true }
                    ui { check(checkNotNull(label(R.string.shot_all)).performClick()) }
                    await { label(R.string.shot_all)?.isSelected == true && label(R.string.shot_share)?.isEnabled == true }
                    val first = png()
                    try {
                        val palette = listOf("#cc3366", "#33cccc", "#3366cc", "#33cc66", "#cc6633", "#6633cc", "#9933ff")
                        val observed = mutableListOf<Int>()
                        val counts = mutableMapOf<Int, Int>()
                        for (y in 0 until first.height) {
                            val paint = first.getPixel(first.width * 4 / 5, y)
                            if (observed.lastOrNull() != paint) observed += paint
                            counts[paint] = counts.getOrDefault(paint, 0) + 1
                        }
                        assertEquals(palette.map(Color::parseColor), observed)
                        val heights = observed.map { counts.getValue(it) }
                        val screen = heights[2]
                        assertTrue(abs(first.height - 5 * screen) <= 5)
                        assertTrue(abs(heights[0] + heights[1] - screen) <= 2)
                        assertTrue(abs(heights[5] + heights[6] - screen) <= 2)
                        checkBlack(first, 15)
                        checkBlack(first, 31)
                    } finally { first.recycle() }
                    ui {
                        val toggle = find { it.isClickable && it.contentDescription == owner.getString(R.string.shot_cover) }
                        check(checkNotNull(toggle).performClick())
                    }
                    await { label(R.string.shot_share)?.isEnabled == true }
                    val second = png()
                    try { checkBlack(second, 31) } finally { second.recycle() }
                    ui {
                        check(checkNotNull(find { it.contentDescription == owner.getString(R.string.shot_discard) }).performClick())
                        val host = checkNotNull(owner.companionFixture)
                        assertTrue(host.captureRequests.isEmpty() && host.uploads.isEmpty() && host.messages.isEmpty())
                    }
                }
            }
        } finally {
            prefs.edit().apply {
                for ((key, value) in prior) if (value == null) remove(key) else putBoolean(key, value)
            }.apply()
        }
    }

    private fun checkBlack(image: Bitmap, percent: Int) {
        val y = image.width * percent / 100
        for (x in image.width * 12 / 100 until image.width * 35 / 100) {
            assertEquals(Color.BLACK, image.getPixel(x, y))
        }
    }

    private fun png(): Bitmap {
        val edited = ui {
            val editor = checkNotNull(find { it.javaClass.simpleName == "ShotEditor" })
            editor.javaClass.getMethod("output").invoke(editor) as Bitmap
        }
        val data = ByteArrayOutputStream()
        try { check(edited.compress(Bitmap.CompressFormat.PNG, 100, data)) } finally { edited.recycle() }
        return checkNotNull(BitmapFactory.decodeByteArray(data.toByteArray(), 0, data.size()))
    }

    private fun <T> ui(block: () -> T): T {
        var answer: Result<T>? = null
        instrumentation.runOnMainSync { answer = runCatching(block) }
        return checkNotNull(answer).getOrThrow()
    }

    private fun await(condition: () -> Boolean) {
        val deadline = SystemClock.elapsedRealtime() + 45_000
        while (!ui(condition)) {
            check(SystemClock.elapsedRealtime() < deadline) {
                ui {
                    "Picture did not reach the requested state" +
                        " allSelected=${label(R.string.shot_all)?.isSelected}" +
                        " shareEnabled=${label(R.string.shot_share)?.isEnabled}" +
                        " capturing=${label(R.string.b45_draw_capturing) != null}" +
                        " unavailable=${label(R.string.b35_capture_unavailable) != null}"
                }
            }
            SystemClock.sleep(45)
        }
    }

    private fun label(id: Int) = find { it is TextView && it.text.toString() == it.context.getString(id) }

    private fun find(accept: (View) -> Boolean): View? {
        fun nested(view: View): View? {
            if (!view.isShown) return null
            if (accept(view)) return view
            if (view is ViewGroup) for (index in 0 until view.childCount) nested(view.getChildAt(index))?.let { return it }
            return null
        }
        return WindowInspector.getGlobalWindowViews().filter { it.hasWindowFocus() }.firstNotNullOfOrNull(::nested)
    }
}
