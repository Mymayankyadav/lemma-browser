// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.sample

import android.app.Instrumentation
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Rect
import android.os.SystemClock
import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.view.inspector.WindowInspector
import android.widget.Button
import android.widget.EditText
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import org.json.JSONArray
import org.json.JSONObject
import org.mozilla.geckoview.GeckoSession
import org.lemma.browser.agent.watch.LiveWatchInput
import org.lemma.browser.agent.watch.PageBox
import org.lemma.browser.agent.watch.ViewSessionMode
import org.lemma.browser.agent.watch.WatchInputState
import org.lemma.browser.approvals.LemmaTokens
import org.lemma.browser.shell.R
import org.lemma.browser.shell.companion.CompanionAttachment
import org.lemma.browser.shell.companion.CompanionProtectedSurfaces
import org.lemma.browser.shell.companion.DrawingAttachment
import org.lemma.browser.shell.companion.DrawingImage
import org.lemma.browser.shell.marks.DrawingChip
import org.lemma.browser.shell.omnibox.BrowserChromePreferences
import org.lemma.browser.shell.omnibox.ToolbarShortcut
import org.mozilla.geckoview.GeckoView
import java.net.URI
import java.util.Base64
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import kotlin.math.ceil
import kotlin.math.floor

/** Exercise the installed personal browser and its signed Send path. Only the remote relay is a fake. */
internal class B35DrawingFixture(private val activity: MainActivity, private val test: Instrumentation) {
    private val relay = checkNotNull(activity.companionFixture)
    private fun <T : View> view(id: Int): T = checkNotNull(activity.findViewById<T>(id))
    private fun drawing(): View? = activity.findViewById(R.id.b35_drawing_overlay)
    private fun chip(): DrawingChip? = activity.findViewById(R.id.b35_drawing_chip)
    private fun gecko() = activity.tray.descendants().filterIsInstance<GeckoView>().single { it.isShown }
    private fun tabId() = checkNotNull(activity.tray.selectedPersonalTab()).id
    private fun button(root: View, text: String) = root.descendants().filterIsInstance<Button>().single { it.text.toString() == text }
    private fun clearShown() = activity.findViewById<View>(R.id.b35_marks_clear)?.isShown == true

    private fun run() {
        Bf4PasskeyTlsFixture().use { tls ->
            tls.verifyHandshake()
            val loginUrl = tls.registerPage(URI(CATALOGUE + "b35/login"))
            val fillUrl = tls.registerPage(URI(CATALOGUE + "b35/secure-fill"))
            val loaded = CompletableFuture<Unit>()
            val restore = onUi {
                val session = checkNotNull(gecko().session)
                val navigation = session.navigationDelegate
                val progress = session.progressDelegate
                val content = session.contentDelegate
                tls.attachCertificate(session, loginUrl, "Fixture autofill sign-in", loaded)
                navigate(loginUrl)
                val restoreDelegates = {
                    session.navigationDelegate = navigation
                    session.progressDelegate = progress
                    session.contentDelegate = content
                }
                restoreDelegates
            }
            try {
                loaded.get(30, TimeUnit.SECONDS)
            } catch (timeout: TimeoutException) {
                val selected = onUi { activity.tray.selectedPersonalTab()?.address == loginUrl.toASCIIString() }
                val titled = onUi { activity.title.toString() == "Fixture autofill sign-in" }
                throw AssertionError("Drawing login fixture failed to load: selected=$selected title=$titled ${tls.diagnostics()}", timeout)
            } finally {
                onUi(restore)
            }
            await("the login page in the selected tab") { activity.tray.selectedPersonalTab()?.address == loginUrl.toString() }

            // Both Cancel entry points exercise the real bindings and leave the relay untouched.
            onUi { check(view<View>(R.id.browser_ask).performLongClick()) }
            await("Ask long-press drawing") { drawing()?.isShown == true }
            onUi {
                val overlay = checkNotNull(drawing())
                check(overlay.hasFocus() && !gecko().hasFocus())
            }
            test.sendKeyDownUpSync(KeyEvent.KEYCODE_5)
            onUi { check(button(checkNotNull(drawing()), "Cancel").performClick()) }
            val preferences = BrowserChromePreferences(activity)
            val oldShortcut = preferences.toolbarShortcut
            try {
                onUi { preferences.toolbarShortcut = ToolbarShortcut.DRAW_TO_ASK }
                await("the configured draw shortcut") { view<View>(R.id.browser_forward).contentDescription == activity.getString(R.string.b35_draw) }
                onUi { check(view<View>(R.id.browser_forward).performClick()) }
                await("toolbar drawing") { drawing()?.isShown == true }
                onUi { check(button(checkNotNull(drawing()), "Cancel").performClick()) }
            } finally { onUi { preferences.toolbarShortcut = oldShortcut } }
            checkInputObserverRemount()
            val loginAttach = onUi { relay.confirm(mode = ViewSessionMode.WATCH) }
            onUi {
                check(chip() == null && relay.captureRequests.isEmpty() && relay.messages.isEmpty() && relay.authorizations == 0)
                check(view<View>(R.id.browser_ask).performClick())
                check(view<Button>(R.id.b35_composer_pen).performClick())
            }
            val loginMark = drawAndSend(loginAttach, listOf("password"), expanded = false)

            onUi { navigate(fillUrl) }
            await("navigation clears the drawn mark") {
                activity.tray.selectedPersonalTab()?.address == fillUrl.toString() && !clearShown() &&
                    activity.title.toString() == "Secure fill fixture"
            }
            check(step(loginAttach, loginMark).startsWith("refused:"))
            val liveAttach = onUi { relay.confirm(mode = ViewSessionMode.LIVE) }
            onUi { check(view<View>(R.id.browser_menu).performClick()) }
            await("Draw to ask in the browser menu") {
                val sheet = WindowInspector.getGlobalWindowViews().firstNotNullOfOrNull {
                    it.findViewById<View>(R.id.browser_menu_sheet)
                } ?: return@await false
                val row = sheet.descendants().filterIsInstance<Button>()
                    .singleOrNull { it.text == activity.getString(R.string.b35_draw) } ?: return@await false
                if (row.width == 0 || row.height == 0) return@await false
                row.requestRectangleOnScreen(Rect(0, 0, row.width, row.height), true)
                row.getGlobalVisibleRect(Rect()) && row.performClick()
            }
            val liveMark = drawAndSend(liveAttach, listOf("otp", "otp", "card", "pin", "card", "payment", "card", null),
                expanded = true)
            onUi {
                check(view<View>(R.id.browser_ask).performClick())
                check(button(activity.companion, "Stop").performClick())
            }
            await("Stop retires the Live attachment and its marks") { liveAttach in relay.stopped && !clearShown() }
            check(step(liveAttach, liveMark) == "refused:denied")
            drawAfterToolbarCollapses(tls)
            B35LiveRouteFixture.run(activity, test, tls) { overlay -> loop(overlay) }
        }
    }

    private fun drawAndSend(attach: CompanionAttachment, reasons: List<String?>, expanded: Boolean): JSONObject {
        val sends = onUi { relay.captureRequests.size }
        val messages = onUi { relay.messages.size }
        val authorizations = onUi { relay.authorizations }
        await("a verified frozen frame accepts the loop") {
            val overlay = drawing() ?: return@await false
            val ask = button(overlay, "Ask")
            if (!ask.isEnabled) loop(overlay)
            ask.isEnabled
        }
        if (!expanded) {
            twoFingerGesture(onUi { checkNotNull(drawing()) }, panUp = false)
            await("the ink survives a two-finger refreeze") { drawing()?.let { button(it, "Ask").isEnabled } == true }
        }

        // GeckoView captures only the page, underneath the native frozen canvas. This raw baseline
        // locates actual field interiors independently of the page map and both encoders.
        val (baseline, fields) = readBaseline(reasons.size)
        val drawing = try {
            onUi { check(button(checkNotNull(drawing()), "Ask").performClick()) }
            await("the real local Drawing chip") { chip()?.isShown == true }
            val staged = onUi {
                val local = checkNotNull(chip())
                check(!local.expanded && button(local, "Drawing · 1 mark").isShown)
                local.attachment
            }
            check(staged.markCount == 1 && staged.elements.any { it.text.contains("Second row") })
            check(staged.cropped.width < staged.wholeScreen.width)
            for (whole in listOf(false, true)) verifyOpaque(staged, whole, baseline, fields, reasons)
            staged
        } finally {
            baseline.recycle()
        }

        onUi {
            if (expanded) check(button(checkNotNull(chip()), "Drawing · 1 mark").performClick())
            check(checkNotNull(chip()).expanded == expanded)
            check(relay.authorizations == authorizations && relay.captureRequests.size == sends && relay.messages.size == messages)
            view<EditText>(R.id.companion_compose).setText(if (expanded) "Explain this whole screen" else "Explain this drawing")
            check(view<Button>(R.id.companion_send).performClick())
        }
        await("one committed capture and owner message") {
            relay.captureRequests.size == sends + 1 && relay.messages.size == messages + 1 && chip() == null
        }
        val selected = drawing.image(expanded)
        val id = onUi {
            val request = JSONObject(relay.captureRequests.last())
            val capture = request.getJSONObject("capture")
            val captureId = capture.getString("capture_id")
            val payload = relay.messages.values.last().getJSONObject("payload")
            check(payload.getJSONArray("capture_ids").length() == 1 && payload.getJSONArray("capture_ids").getString(0) == captureId)
            check(capture.getJSONObject("image").getInt("width") == selected.width &&
                capture.getJSONObject("image").getInt("height") == selected.height)
            check(capture.getJSONObject("strokes").getInt("count") == 1)
            check(capture.getString("text").contains("Second row"))
            check(Base64.getDecoder().decode(request.getString("image_base64")).contentEquals(selected.jpeg))
            check(activity.companion.hide())
            captureId
        }
        await("the page has focus after Send") { gecko().isShown && activity.hasWindowFocus() }
        val x = (selected.width * .9).toInt()
        val y = selected.height / 2
        val annotation = target(id, x, y)
        check(step(attach.copy(version = attach.version + 1), annotation).startsWith("refused:"))
        check(step(attach, annotation) == "applied")
        val rect = PageBox(x.toDouble(), y.toDouble(), x + 8.0, y + 8.0)
        val onPage = bounds(selected).project(rect, drawing.anchor(expanded).pageBounds)
        val viewport = drawing.anchor(true).pageBounds
        await("the box on the exact image selected on Send") { clearShown() && paintedAt(onPage, viewport) }
        if (expanded) {
            val secret = selected.redactions.first().rect
            check(step(attach, target(id, secret.x + secret.width / 2, secret.y + secret.height / 2)) == "refused:secure_field")
            try {
                onUi { relay.protectedSurfaces = CompanionProtectedSurfaces(approvalWaiting = true) }
                check(step(attach, annotation) == "refused:denied")
                await("an approval wait hides the mark") { clearShown() && !paintedAt(onPage, viewport) }
                onUi { relay.protectedSurfaces = CompanionProtectedSurfaces(paymentHandover = true) }
                check(step(attach, annotation) == "refused:region")
                check(onUi { !paintedAt(onPage, viewport) })
            } finally { onUi { relay.protectedSurfaces = CompanionProtectedSurfaces() } }
            await("closing the protected surface restores the mark") { clearShown() && paintedAt(onPage, viewport) }
        }
        val publicElement = drawing.elements.first { it.text == "Second row" }
        ownerTouchPausesNativeSteps(attach, publicElement.elementId, annotation)
        return annotation
    }

    private fun ownerTouchPausesNativeSteps(attach: CompanionAttachment, elementId: String, annotation: JSONObject) {
        val scroll = JSONObject().put("kind", "scroll_to").put("element_id", elementId)
        val fullWidth = onUi {
            check(view<Button>(R.id.b35_marks_clear).performClick())
            gecko().width
        }
        await("the previous annotation to clear") { !clearShown() }

        val touched = CompletableFuture<Unit>()
        val pending = onUi {
            val reply = relay.viewStep(scroll, attach, tabId())
            // The relay posts receipt on main. Queue owner input behind it, before Gecko can
            // return the requested geometry.
            activity.window.decorView.post {
                runCatching {
                    check(!reply.isDone) { "The native step finished before the owner touched the page" }
                    tapPage()
                }.fold(touched::complete, touched::completeExceptionally)
            }
            reply
        }
        touched.get(8, TimeUnit.SECONDS)
        check(pending.get(8, TimeUnit.SECONDS) == "refused:denied") { "${attach.mode} scrolled after owner input" }
        check(step(attach, scroll) == "refused:denied")
        check(step(attach, annotation) == "refused:denied")
        check(onUi { !clearShown() })

        val previous = onUi { relay.messages.size }
        onUi {
            activity.companion.open()
            view<EditText>(R.id.companion_compose).setText("Continue pointing on this page")
            check(view<Button>(R.id.companion_send).performClick())
        }
        await("the owner's text-only Send in ${attach.mode}") {
            relay.messages.size == previous + 1 && view<EditText>(R.id.companion_compose).text.isEmpty()
        }
        onUi {
            check(relay.messages.values.last().getJSONObject("payload").getJSONArray("capture_ids").length() == 0)
            check(activity.companion.hide())
        }
        await("the focused page after owner Send") { activity.hasWindowFocus() && gecko().width == fullWidth }
        check(step(attach, annotation) == "applied") { "Owner Send did not resume annotation in ${attach.mode}" }
        await("the resumed annotation") { clearShown() }
        check(step(attach, scroll) == "applied") { "Owner Send did not resume scrolling in ${attach.mode}" }
    }

    private fun checkInputObserverRemount() = onUi {
        val state = WatchInputState()
        fun mount() = LiveWatchInput.attach(activity.window, gecko(), state, {})
        val before = mount().use { checkNotNull(it.permit) }
        tapPage()
        mount().use { input ->
            check(input.permit == null) { "Remount accepted a step after an unobserved page touch" }
            check(checkNotNull(input.resumeFromOwner()) !== before)
        }
    }

    private fun tapPage() {
        val page = gecko()
        val location = IntArray(2).also(page::getLocationInWindow)
        val down = SystemClock.uptimeMillis()
        for (action in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) {
            val tap = MotionEvent.obtain(down, SystemClock.uptimeMillis(), action,
                location[0] + page.width * .85f, location[1] + page.height * .35f, 0)
            tap.source = InputDevice.SOURCE_TOUCHSCREEN
            try { activity.window.callback.dispatchTouchEvent(tap) } finally { tap.recycle() }
        }
    }

    private fun navigate(uri: URI) {
        Bf1AskFixtures.edit(activity, uri.toASCIIString())
        view<EditText>(R.id.browser_address).onEditorAction(EditorInfo.IME_ACTION_GO)
    }

    private fun drawAfterToolbarCollapses(tls: Bf4PasskeyTlsFixture) {
        val url = tls.registerPage(URI(CATALOGUE + "b35-drawing.html"))
        var painted = false
        val restore = onUi {
            activity.companion.hide()
            val session = checkNotNull(gecko().session)
            val content = checkNotNull(session.contentDelegate)
            val observer = B30MenuFixture.forwarding(GeckoSession.ContentDelegate::class.java, content,
                object : GeckoSession.ContentDelegate {
                    override fun onFirstContentfulPaint(session: GeckoSession) {
                        content.onFirstContentfulPaint(session)
                        painted = true
                    }
                })
            session.contentDelegate = observer
            navigate(url)
            val restoreDelegate = { if (session.contentDelegate === observer) session.contentDelegate = content }
            restoreDelegate
        }
        fun frameState(): String {
            val page = gecko()
            val insets = ViewCompat.getRootWindowInsets(page)
            val surface = Rect().also { page.session?.getSurfaceBounds(it) }
            val overlay = drawing()
            return " selected=${activity.tray.selectedPersonalTab()?.address == url.toString()}" +
                " titled=${activity.title.startsWith("B35:")} painted=$painted windowFocus=${activity.hasWindowFocus()}" +
                " omnibox=${view<View>(R.id.omnibox_overlay).isShown} ime=${insets?.isVisible(WindowInsetsCompat.Type.ime())}" +
                " gecko=${page.width}x${page.height} surface=$surface overlay=${overlay?.width}x${overlay?.height}"
        }
        try {
            await("the painted scrollable drawing page with the omnibox and keyboard closed", ::frameState) {
                val insets = ViewCompat.getRootWindowInsets(gecko())
                painted && activity.hasWindowFocus() && insets?.isVisible(WindowInsetsCompat.Type.ime()) == false &&
                    !view<View>(R.id.omnibox_overlay).isShown && activity.tray.selectedPersonalTab()?.address == url.toString() &&
                    activity.title.startsWith("B35:")
            }
        } finally {
            onUi(restore)
        }
        // The shell can publish the new title before the previous document's Companion port retires.
        B34GeckoFixture.awaitLabel(activity.companion, test, url.toASCIIString())
        var retiredAt: String? = null
        val opened = onUi {
            val ask = view<View>(R.id.browser_ask)
            check(ask.isShown && ask.performLongClick())
            val opened = checkNotNull(drawing()?.takeIf { it.isShown }) { "The scrollable page did not open its drawing overlay" }
            opened.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
                override fun onViewAttachedToWindow(v: View) = Unit
                override fun onViewDetachedFromWindow(v: View) {
                    retiredAt = Throwable().stackTrace.asSequence()
                        .filter { it.className.startsWith("org.lemma.browser.shell.") }.take(8)
                        .joinToString(" <- ") { "${it.className.substringAfterLast('.')}.${it.methodName}:${it.lineNumber}" }
                }
            })
            opened
        }
        fun drawingState() = "${frameState()} lastCaptureFailure=${opened.getTag(R.id.b35_drawing_overlay)} retiredAt=$retiredAt"
        await("the initial frame before scrolling", ::drawingState) {
            val overlay = checkNotNull(drawing()) { "The drawing overlay retired before the first stroke${drawingState()}" }
            if (!button(overlay, "Ask").isEnabled) loop(overlay)
            button(overlay, "Ask").isEnabled
        }
        twoFingerGesture(onUi { checkNotNull(drawing()) }, panUp = true)

        // Measure the real native strip relative to Gecko. Its underlying page pixels are still
        // present in GeckoView.capturePixels(), but the owner cannot see them through the chrome.
        val unit = PageBox(0.0, 0.0, 1.0, 1.0)
        var strip: PageBox? = null
        await("a usable frozen frame behind the toolbar reveal control") {
            val overlay = drawing() ?: return@await false
            val reveal = activity.tray.descendants().firstOrNull { it.isShown &&
                it.contentDescription == activity.getString(R.string.browser_show_toolbar) } ?: return@await false
            val surface = Rect()
            val covered = Rect()
            if (!gecko().getGlobalVisibleRect(surface) || !reveal.getGlobalVisibleRect(covered) ||
                !covered.intersect(surface)) return@await false
            strip = PageBox((covered.left - surface.left).toDouble() / surface.width(),
                (covered.top - surface.top).toDouble() / surface.height(),
                (covered.right - surface.left).toDouble() / surface.width(),
                (covered.bottom - surface.top).toDouble() / surface.height())
            loop(overlay, bottom = checkNotNull(strip).top.toFloat() - .01f)
            button(overlay, "Ask").isEnabled
        }
        val collapsedHeight = onUi { gecko().height }
        val raw = rawFrame()
        val drawing = try {
            onUi { check(button(checkNotNull(drawing()), "Ask").performClick()) }
            await("the drawing chip after the two-finger scroll") { chip()?.isShown == true }
            val attachment = onUi { checkNotNull(chip()).attachment }
            val viewport = attachment.anchor(true).pageBounds
            check(viewport.top > 0) { "The two-finger pan did not scroll Gecko" }
            val nativeBounds = unit.project(checkNotNull(strip), viewport)
            for (whole in listOf(false, true)) {
                val saved = attachment.image(whole)
                val anchor = attachment.anchor(whole)
                val part = checkNotNull(anchor.pageBounds.intersect(nativeBounds))
                val pixels = anchor.pageBounds.project(part, bounds(saved)).inset(4.0)
                check(pixels.valid && anchor.redactedPixels.any { it.contains(pixels) })
                val source = viewport.project(part, PageBox(0.0, 0.0, raw.width.toDouble(), raw.height.toDouble()))
                check(!dark(raw.getPixel(source.centerX.toInt(), source.centerY.toInt())))
                val image = checkNotNull(BitmapFactory.decodeByteArray(saved.jpeg, 0, saved.jpeg.size))
                try {
                    check(dark(image.getPixel(pixels.centerX.toInt(), pixels.centerY.toInt()))) {
                        "Native toolbar exclusion missing from the JPEG, whole=$whole"
                    }
                } finally { image.recycle() }
            }
            attachment
        } finally { raw.recycle() }

        val attach = onUi { relay.confirm(mode = ViewSessionMode.WATCH) }
        await("the Watch attachment for the collapsed capture") { button(activity.companion, "Stop").isShown }
        val sentBefore = onUi { relay.messages.size }
        onUi {
            view<EditText>(R.id.companion_compose).setText("Mark this crop")
            check(view<Button>(R.id.companion_send).performClick())
        }
        await("the committed crop") { relay.messages.size == sentBefore + 1 && chip() == null }
        val captureId = onUi {
            val ids = relay.messages.values.last().getJSONObject("payload").getJSONArray("capture_ids")
            check(ids.length() == 1 && activity.companion.hide())
            ids.getString(0)
        }
        await("the collapsed page after Send") { !view<View>(R.id.browser_ask).isShown && gecko().height == collapsedHeight }
        val image = drawing.cropped
        val x = image.width * 4 / 5
        val y = image.height / 2
        val rect = PageBox(x.toDouble(), y.toDouble(), x + 8.0, y + 8.0)
        val mark = bounds(image).project(rect, drawing.anchor(false).pageBounds)
        val viewport = drawing.anchor(true).pageBounds
        check(step(attach, target(captureId, x, y)) == "applied")
        await("the painted capture mark and Clear in the collapsed toolbar's reveal strip") {
            val clear = view<Button>(R.id.b35_marks_clear)
            val reveal = activity.tray.descendants().firstOrNull { it.isShown &&
                it.contentDescription == activity.getString(R.string.browser_show_toolbar) } ?: return@await false
            val clearBounds = Rect()
            val revealBounds = Rect()
            clear.text == activity.getString(R.string.b35_marks_clear, 1) && clear.getGlobalVisibleRect(clearBounds) &&
                reveal.getGlobalVisibleRect(revealBounds) && revealBounds.contains(clearBounds) &&
                !view<View>(R.id.browser_ask).isShown && gecko().height == collapsedHeight && paintedAt(mark, viewport)
        }
        val (tapX, tapY) = onUi {
            val clear = view<Button>(R.id.b35_marks_clear)
            val position = IntArray(2).also(clear::getLocationOnScreen)
            position[0] + clear.width / 2f to position[1] + clear.height / 2f
        }
        val down = SystemClock.uptimeMillis()
        for (action in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) {
            val event = MotionEvent.obtain(down, SystemClock.uptimeMillis(), action, tapX, tapY, 0)
            try { test.sendPointerSync(event) } finally { event.recycle() }
        }
        await("one tap clears the mark without opening the toolbar") {
            !clearShown() && !paintedAt(mark, viewport) && !view<View>(R.id.browser_ask).isShown
        }
    }

    private fun step(attach: CompanionAttachment, step: JSONObject): String =
        onUi { relay.viewStep(step, attach, tabId()) }.get(8, TimeUnit.SECONDS)

    private fun target(id: String, x: Int, y: Int): JSONObject {
        val rect = JSONObject().put("x", x).put("y", y).put("w", 8).put("h", 8)
        val target = JSONObject().put("capture_id", id).put("rect", rect)
        return JSONObject().put("kind", "annotate").put("marks", JSONArray().put(JSONObject().put("type", "box").put("target", target)))
    }

    private fun readBaseline(count: Int): Pair<Bitmap, List<PageBox>> {
        val deadline = SystemClock.elapsedRealtime() + 6_000
        do {
            val raw = rawFrame()
            val fields = try { templates(raw) } catch (failure: Throwable) {
                raw.recycle()
                throw failure
            }
            if (fields.size == count) return raw to fields
            // Gecko may still be displaying B34's verified cover for a compositor frame after end.
            raw.recycle()
            SystemClock.sleep(50)
        } while (SystemClock.elapsedRealtime() < deadline)
        error("The raw page did not render its $count visible credential templates")
    }

    /** Find the saturated, equal-width rows on the raw compositor image, including visible glyphs. */
    private fun templates(raw: Bitmap): List<PageBox> {
        val row = IntArray(raw.width)
        val regions = mutableListOf<PageBox>()
        var top = -1
        var left = raw.width
        var right = 0
        for (y in 0..raw.height) {
            var count = 0
            var first = raw.width
            var last = -1
            if (y < raw.height) {
                raw.getPixels(row, 0, raw.width, 0, y, raw.width, 1)
                for ((x, color) in row.withIndex()) {
                    if (Color.red(color) > 180 && Color.green(color) < 90 && Color.blue(color) < 140) {
                        first = minOf(first, x)
                        last = x
                        count++
                    }
                }
            }
            if (count > raw.width / 8) {
                if (top < 0) top = y
                left = minOf(left, first)
                right = maxOf(right, last + 1)
            } else if (top >= 0) {
                val bounds = PageBox(left.toDouble(), top.toDouble(), right.toDouble(), y.toDouble()).inset(3.0)
                check(bounds.valid)
                val hasGlyph = (ceil(bounds.top).toInt() until bounds.bottom.toInt()).any { fieldY ->
                    raw.getPixels(row, 0, raw.width, 0, fieldY, raw.width, 1)
                    (ceil(bounds.left).toInt() until bounds.right.toInt()).any { x -> dark(row[x]) }
                }
                check(hasGlyph) { "The unmasked source field ${regions.size} has no visible test glyph" }
                regions.add(bounds)
                top = -1
                left = raw.width
                right = 0
            }
        }
        return regions
    }

    private fun verifyOpaque(attachment: DrawingAttachment, whole: Boolean, raw: Bitmap, fields: List<PageBox>, reasons: List<String?>) {
        val saved = attachment.image(whole)
        val onPage = attachment.anchor(whole).pageBounds
        val viewport = attachment.anchor(true).pageBounds
        val rawBounds = PageBox(0.0, 0.0, raw.width.toDouble(), raw.height.toDouble())
        check(saved.jpeg.size <= 1_048_576 && maxOf(saved.height, saved.width) <= 1600)
        val image = checkNotNull(BitmapFactory.decodeByteArray(saved.jpeg, 0, saved.jpeg.size))
        try {
            check(image.width == saved.width && image.height == saved.height)
            // Sample a patch on the public reference's green background. A solid black
            // image with accurate metadata would otherwise pass the credential-only check.
            val control = rawBounds.project(PageBox(.29 * raw.width, .2 * raw.height,
                .31 * raw.width, .22 * raw.height), viewport)
            val publicPatch = onPage.project(control, bounds(saved))
            check(onPage.contains(control))
            val original = raw.getPixel((.30 * raw.width).toInt(), (.21 * raw.height).toInt())
            val after = image.getPixel(publicPatch.centerX.toInt(), publicPatch.centerY.toInt())
            check(green(original) && green(after)) { "Public reference missing from the capture, whole=$whole" }
            val row = IntArray(image.width)
            for ((index, field) in fields.withIndex()) {
                val fieldOnPage = rawBounds.project(field, viewport)
                check(onPage.contains(fieldOnPage)) { "Field $index is outside the selected image" }
                val region = onPage.project(fieldOnPage, bounds(saved))
                val reason = reasons[index]
                if (reason != null) check(saved.redactions.any { redaction ->
                    val rect = redaction.rect
                    val mask = PageBox(rect.x.toDouble(), rect.y.toDouble(), (rect.x + rect.width).toDouble(),
                        (rect.y + rect.height).toDouble())
                    redaction.reason.wireName == reason && mask.contains(region)
                }) { "Field $index is missing its own $reason classification" }
                for (y in ceil(region.top).toInt() until floor(region.bottom).toInt()) {
                    image.getPixels(row, 0, image.width, 0, y, image.width, 1)
                    for (x in ceil(region.left).toInt() until floor(region.right).toInt()) {
                        check(dark(row[x])) { "Field $index painted through at ($x, $y), whole=$whole" }
                    }
                }
            }
        } finally { image.recycle() }
    }

    private fun bounds(image: DrawingImage) = PageBox(0.0, 0.0, image.width.toDouble(), image.height.toDouble())
    private fun green(color: Int) = Color.green(color) > 150 && Color.red(color) < 60 && Color.blue(color) < 120
    private fun dark(color: Int) = Color.red(color) < 35 && Color.green(color) < 35 && Color.blue(color) < 35

    private fun paintedAt(rect: PageBox, viewport: PageBox) = activity.markPaintedAt(rect, viewport)

    private fun rawFrame(): Bitmap = onUi {
        val pixels = CompletableFuture<Bitmap>()
        gecko().capturePixels().accept(pixels::complete, pixels::completeExceptionally)
        pixels
    }.get(5, TimeUnit.SECONDS)

    private fun loop(view: View, bottom: Float = .88f) {
        val now = SystemClock.uptimeMillis()
        val corners = listOf(.2f to bottom, .77f to bottom, .77f to .16f, .2f to .16f, .2f to bottom)
        for ((i, point) in corners.withIndex()) {
            val action = when (i) {
                0 -> MotionEvent.ACTION_DOWN
                corners.lastIndex -> MotionEvent.ACTION_UP
                else -> MotionEvent.ACTION_MOVE
            }
            val event = MotionEvent.obtain(now, SystemClock.uptimeMillis(), action, view.width * point.first,
                view.height * point.second, 0)
            try { view.dispatchTouchEvent(event) } finally { event.recycle() }
        }
    }

    private fun twoFingerGesture(view: View, panUp: Boolean) {
        val now = SystemClock.uptimeMillis()
        val (width, height) = onUi { view.width to view.height }
        val fingers = Array(2) { MotionEvent.PointerProperties().apply { id = it; toolType = MotionEvent.TOOL_TYPE_FINGER } }
        val positions = Array(2) { index -> MotionEvent.PointerCoords().apply {
            x = width * if (index == 0) .3f else .7f
            y = height * .78f
            pressure = 1f
        } }
        fun event(action: Int, count: Int) = onUi {
            val input = MotionEvent.obtain(now, SystemClock.uptimeMillis(), action, count, fingers, positions,
                0, 0, 1f, 1f, 0, 0, InputDevice.SOURCE_TOUCHSCREEN, 0)
            try { view.dispatchTouchEvent(input) } finally { input.recycle() }
        }
        event(MotionEvent.ACTION_DOWN, 1)
        event(MotionEvent.ACTION_POINTER_DOWN or (1 shl MotionEvent.ACTION_POINTER_INDEX_SHIFT), 2)
        check(onUi { !button(view, "Ask").isEnabled }) { "The two-finger gesture retained the old frame" }
        if (panUp) for (move in 1..10) {
            SystemClock.sleep(20)
            positions.forEach { it.y = height * (.78f - .05f * move) }
            event(MotionEvent.ACTION_MOVE, 2)
        }
        event(MotionEvent.ACTION_POINTER_UP or (1 shl MotionEvent.ACTION_POINTER_INDEX_SHIFT), 2)
        event(MotionEvent.ACTION_UP, 1)
    }

    private fun View.descendants(): Sequence<View> = sequence {
        yield(this@descendants)
        if (this@descendants is ViewGroup) {
            for (i in 0 until childCount) yieldAll(getChildAt(i).descendants())
        }
    }

    private fun <T> onUi(work: () -> T): T {
        val result = CompletableFuture<T>()
        test.runOnMainSync { runCatching(work).fold(result::complete, result::completeExceptionally) }
        return result.get(10, TimeUnit.SECONDS)
    }

    private fun await(event: String, onTimeout: () -> String = { "" }, ready: () -> Boolean) {
        val deadline = SystemClock.elapsedRealtime() + 15_000
        do {
            if (onUi(ready)) return
            SystemClock.sleep(50)
        } while (SystemClock.elapsedRealtime() < deadline)
        error("B35 did not observe $event${onUi(onTimeout)}")
    }

    companion object {
        @JvmStatic fun capture(activity: MainActivity, test: Instrumentation) = B35DrawingFixture(activity, test).run()
    }
}

internal fun MainActivity.markPaintedAt(rect: PageBox, viewport: PageBox): Boolean {
    val layer = findViewById<View>(R.id.b35_marks_layer)
    if (!layer.isShown || layer.width == 0 || layer.height == 0) return false
    val surface = PageBox(0.0, 0.0, layer.width.toDouble(), layer.height.toDouble())
    val expected = viewport.project(rect, surface)
    val bitmap = Bitmap.createBitmap(layer.width, layer.height, Bitmap.Config.ARGB_8888)
    try {
        layer.draw(Canvas(bitmap))
        val ai = setOf(LemmaTokens.warmPaper.trustAi.toInt(), LemmaTokens.warmGraphite.trustAi.toInt())
        val x0 = (expected.left.toInt() - 3).coerceAtLeast(0)
        val x1 = (expected.right.toInt() + 3).coerceAtMost(layer.width - 1)
        val y0 = (expected.top.toInt() - 3).coerceAtLeast(0)
        val y1 = (expected.bottom.toInt() + 3).coerceAtMost(layer.height - 1)
        return (y0..y1).any { y -> (x0..x1).any { x -> bitmap.getPixel(x, y) in ai } }
    } finally { bitmap.recycle() }
}
