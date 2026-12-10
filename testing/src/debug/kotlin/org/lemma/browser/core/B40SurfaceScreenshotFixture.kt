// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.core

import android.content.Context
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Insets
import android.graphics.Rect
import android.os.Build
import android.view.ContextThemeWrapper
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.widget.Button
import android.widget.FrameLayout
import android.widget.TextView
import org.lemma.browser.agent.DriveAudit
import org.lemma.browser.agent.DriveAuditEvent
import org.lemma.browser.agent.DriveApproval
import org.lemma.browser.agent.DriveHandOff
import org.lemma.browser.agent.DriveMode
import org.lemma.browser.agent.DriveScheduler
import org.lemma.browser.agent.DriveState
import org.lemma.browser.agent.ElementRef
import org.lemma.browser.agent.StepRunner
import org.lemma.browser.agent.StepKind
import org.lemma.browser.agent.StepOutcome
import org.lemma.browser.agent.driveKeyboardVisible
import org.lemma.browser.agent.approval.ApprovalAuthority
import org.lemma.browser.agent.approval.ApprovalDetails
import org.lemma.browser.agent.approval.ApprovalSummary
import org.lemma.browser.agent.approval.PasskeyPrompt
import org.lemma.browser.agent.payment.PaymentPrompt
import org.lemma.browser.approvals.BrowserSurfaceOptions
import org.lemma.browser.approvals.BrowserSurfaceTheme
import org.lemma.browser.approvals.DriveChrome
import org.lemma.browser.approvals.DriveActivityLog
import org.lemma.browser.approvals.DriveOrderConfirmation
import org.lemma.browser.approvals.LemmaTokens
import org.lemma.browser.rules.Origin
import org.lemma.browser.rules.Preset
import org.lemma.browser.rules.RuleDefaults
import org.lemma.browser.rules.RuleEngine
import org.lemma.browser.rules.RuleRequest
import java.util.Locale
import java.util.concurrent.CompletableFuture
import kotlin.math.abs

/** Device-only capture of the production Android surfaces with a controlled viewport and clock. */
object B40SurfaceScreenshotFixture {
    private const val WIDTH = 390
    private const val HEIGHT = 844
    private const val TOOLBAR_HEIGHT = 110
    private const val MERCHANT = "transaction.fixture.invalid"
    private const val PAYEE = "Fieldwork Nursery"
    private const val AMOUNT = "₹1,370"
    private const val TASK = "Find a moth orchid"
    private const val DEADLINE = 720_000L

    fun verify(context: Context, dark: Boolean, band: Bitmap, approval: Bitmap, payment: Bitmap) {
        val phone = themeContext(context, dark)
        val clock = FixtureClock()
        var stops = 0
        var handbacks = 0
        val chrome = DriveChrome(phone, LemmaTokens.warmPaper, clock,
            takeOver = {}, giveBack = { handbacks++ }, stop = { stops++ }, decide = { _, _ -> error("Unexpected step decision") },
            crop = { CompletableFuture.completedFuture(null) }, locate = { CompletableFuture.completedFuture(null) })
        val log = DriveActivityLog(DriveAudit {})
        chrome.setDriveActivityLog(log)
        // The audit remains complete when appearance is enabled during an existing session.
        log.record(DriveAuditEvent(StepKind.TAB_OPEN, "fixture-tab", MERCHANT, StepOutcome.APPLIED))
        log.record(DriveAuditEvent(StepKind.READ_MAP, "fixture-tab", MERCHANT, StepOutcome.APPLIED))
        chrome.update(DriveState(DriveMode.DRIVING), "Claude", TASK, DEADLINE)
        chrome.setBrowserSurfaceOptions(BrowserSurfaceOptions(true, BrowserSurfaceTheme.SYSTEM))
        val siteChip = TextView(phone).apply {
            text = MERCHANT
            gravity = Gravity.CENTER
            minHeight = TOOLBAR_HEIGHT
        }
        var keyboardVisible = false
        val page = object : FrameLayout(phone) {
            override fun getWindowVisibleDisplayFrame(outRect: Rect) {
                val occluded = if (keyboardVisible) (240 * resources.displayMetrics.density).toInt() else 0
                outRect.set(0, 0, rootView.width, rootView.height - occluded)
            }
            override fun getRootWindowInsets(): WindowInsets? = if (Build.VERSION.SDK_INT >= 30) {
                WindowInsets.Builder().setInsets(WindowInsets.Type.ime(), Insets.of(0, 0, 0, if (keyboardVisible) 240 else 0))
                    .setVisible(WindowInsets.Type.ime(), keyboardVisible).build()
            } else super.getRootWindowInsets()
        }.apply { addView(View(phone), FrameLayout.LayoutParams(-1, -1)) }
        chrome.setBrowserView(page)
        chrome.setToolbar(siteChip)

        chrome.update(DriveState(DriveMode.DRIVING), "Claude", TASK, DEADLINE)
        chrome.withScreenshot { verifyBand(chrome, it, band, siteChip, page) }
        chrome.landmark<View>(R.id.b40_activity_card).visibleLabel("Opened 1 tab · read 1 page")
        chrome.landmark<View>(R.id.b40_drive_band).visibleButton("Stop").performClick()
        check(stops == 1) { "The Drive band's Stop must dispatch on one tap" }

        val prompt = approvalPrompt(clock)
        chrome.update(DriveState(DriveMode.WAITING_FOR_YOU, passkeyApproval = prompt), "Claude", TASK, DEADLINE)
        chrome.withScreenshot { actual ->
            val panel = chrome.landmark<View>(R.id.b40_approval_sheet)
            val details = chrome.landmark<View>(R.id.b40_approval_details)
            val action = chrome.landmark<Button>(R.id.b40_approve_action)
            val headline = panel.visibleLabel("Place order · $AMOUNT · Moth orchid · $MERCHANT")
            val countdown = chrome.landmark<TextView>(R.id.b40_approval_countdown)
            check(countdown.text.toString() == "Expires in 1:00" && countdown.boundsIn(chrome).height() > 0)
            check(action.isEnabled && action.text.toString() == "Approve with fingerprint")
            check(panel.visibleLabel("Approve only this step").boundsIn(chrome).top >= details.boundsIn(chrome).bottom)
            check(details.visibleLabel("Moth orchid").boundsIn(chrome).height() > 0)
            verifySheet(chrome, actual, approval, siteChip, panel, details, action, headline, APPROVAL)
        }

        check(chrome.paymentPayeeUpdater() == null)
        chrome.update(DriveState(DriveMode.YOUR_TURN), "Claude", TASK, DEADLINE, PaymentPrompt(MERCHANT, AMOUNT))
        val updatePayee = checkNotNull(chrome.paymentPayeeUpdater())
        check(updatePayee(PAYEE))
        val openUpi = chrome.landmark<Button>(R.id.b40_open_upi)
        check(chrome.paymentAppLaunchAcknowledgement() == null)
        chrome.withScreenshot { actual ->
            val panel = chrome.landmark<View>(R.id.b40_payment_sheet)
            val details = chrome.landmark<View>(R.id.b40_payment_details)
            val headline = panel.visibleLabel("Pay $AMOUNT")
            val notice = panel.visibleLabel("Claude can't pay. Pay in your UPI app; Claude waits.")
            check(notice.boundsIn(chrome).top >= headline.boundsIn(chrome).bottom)
            check(details.visibleLabel(PAYEE).boundsIn(chrome).height() > 0)
            check(openUpi.isEnabled && openUpi.text.toString() == "Open UPI app")
            check(chrome.descendants().filterIsInstance<Button>().none { it.text.toString() == "Done, I paid" })
            verifySheet(chrome, actual, payment, siteChip, panel, details, openUpi, headline, PAYMENT)
        }
        check(openUpi.performClick())
        check(chrome.findViewById<View>(R.id.b40_payment_sheet) == null)
        check(chrome.descendants().filterIsInstance<Button>().none { it.text.toString() == "Done, I paid" })
        // Existing B24 owner completion also works for QR/collect and hosts without app-launch notifications.
        check(chrome.landmark<View>(R.id.b40_drive_band).visibleButton("Give back").performClick())
        check(handbacks == 1)
        val reportLaunch = checkNotNull(chrome.paymentAppLaunchAcknowledgement())
        check(chrome.landmark<View>(R.id.b40_drive_band).visibleButton("Give back").isEnabled)
        check(reportLaunch())
        check(chrome.landmark<View>(R.id.b40_drive_band).visibleButton("Done, I paid").isEnabled)
        verifyCompanionAndReceipt(chrome, phone, page, siteChip)
        verifyOrdinarySiteApproval(chrome, clock)
        var retries = 0
        chrome.update(DriveState(DriveMode.YOUR_TURN), "Claude", TASK, DEADLINE,
            PaymentPrompt(MERCHANT, AMOUNT, canRetry = true)) { retries++ }
        check(!updatePayee(PAYEE))
        chrome.landmark<View>(R.id.b40_payment_details).visibleLabel("Shown in your UPI app")
        val paymentGiveBack = chrome.landmark<View>(R.id.b40_payment_sheet).visibleButton("Give back")
        if (Build.VERSION.SDK_INT >= 30) {
            keyboardVisible = true
            check(page.driveKeyboardVisible(useModernInsets = false)) { "The API 26–29 path must detect IME behind the payment wrapper" }
            chrome.viewTreeObserver.dispatchOnGlobalLayout()
            check(!paymentGiveBack.isEnabled)
            paymentGiveBack.performClick()
            check(handbacks == 1)
            keyboardVisible = false
            check(!page.driveKeyboardVisible(useModernInsets = false))
            chrome.viewTreeObserver.dispatchOnGlobalLayout()
            check(paymentGiveBack.isEnabled)
        }
        check(paymentGiveBack.performClick())
        check(handbacks == 2)
        check(chrome.dismissSheet())
        paymentGiveBack.performClick()
        check(handbacks == 2) { "A detached payment sheet cannot give back after its version retires" }
        check(chrome.landmark<View>(R.id.b40_drive_band).visibleButton("Give back").performClick())
        check(handbacks == 3)
        check(chrome.visibleButton("Continue checkout").performClick() && retries == 1)
        check(chrome.paymentAppLaunchAcknowledgement() == null && !reportLaunch())
        chrome.update(DriveState(DriveMode.STOPPED), "Claude", TASK, DEADLINE)
    }

    private fun verifyBand(chrome: DriveChrome, actual: Bitmap, golden: Bitmap, siteChip: View, page: View) {
        val band = chrome.landmark<View>(R.id.b40_drive_band)
        val bounds = band.boundsIn(chrome)
        val takeover = band.visibleButton("Take over").boundsIn(chrome)
        val stop = band.visibleButton("Stop").boundsIn(chrome)
        val title = band.visibleLabel("Claude is driving").boundsIn(chrome)
        val task = band.visibleLabel("$TASK · 12 min").boundsIn(chrome)
        check(bounds.width() == WIDTH && bounds.height() == 56 && bounds.top == 0)
        val activity = chrome.landmark<View>(R.id.b40_activity_card).boundsIn(chrome)
        check(activity.top >= bounds.bottom && activity.bottom <= page.boundsIn(chrome).top)
        check(bounds.bottom <= siteChip.boundsIn(chrome).top)
        check(title.left >= 40 && title.right <= takeover.left && task.top >= title.bottom)
        check(takeover.width() >= 48 && takeover.height() >= 48 && stop.width() >= 48 && stop.height() >= 48)
        check(takeover.top == stop.top && takeover.right <= stop.left && bounds.contains(takeover) && bounds.contains(stop))

        val baseline = Region(golden, Rect(0, 0, WIDTH, 64))
        val capture = Region(actual, bounds)
        compareFill("Drive band", baseline, capture, golden.getPixel(4, 32), change = .12)
        val dividerColor = golden.getPixel(4, 63)
        check(capture.rowCoverage(capture.height - 1, dividerColor) >= .95) { "Drive band bottom divider differs from golden" }
        compareRounded("Take over", Region(golden, Rect(210, 8, 318, 56)), Region(actual, takeover),
            golden.getPixel(220, 25), 12, change = .16)

        // The v9 eye uses status-info instead of the v8 icon's rose. Its badge stays in the left 48 px.
        val badge = Region(actual, Rect(bounds.left, bounds.top, bounds.left + 48, bounds.bottom - 1))
        val tone = if (capture.colorAt(0, 0) == 0xFFFFFFFF.toInt()) 0xFF2F6DB5.toInt() else 0xFF8DB8EA.toInt()
        check(badge.coverage(tone, tolerance = 13) > .004) { "The Drive eye lost its status-info ink" }
    }

    private fun verifyCompanionAndReceipt(chrome: DriveChrome, context: Context, page: View, siteChip: View) {
        val reason = "The site needs your delivery preference."
        chrome.update(DriveState(DriveMode.YOUR_TURN,
            handOff = DriveHandOff("Choose delivery", reason, null)), "Claude", TASK, DEADLINE)
        chrome.withScreenshot {
            val strip = chrome.landmark<View>(R.id.b40_your_turn_reason)
            strip.visibleLabel(reason)
            check(strip.boundsIn(chrome).top >= page.boundsIn(chrome).bottom)
            check(strip.boundsIn(chrome).bottom <= siteChip.boundsIn(chrome).top)
        }
        val companion = FrameLayout(context)
        chrome.setCompanionStripHost(companion)
        check(companion.findViewById<View>(R.id.b40_your_turn_reason) != null)
        companion.visibleLabel(reason)
        chrome.update(DriveState(DriveMode.YOU_ARE_DRIVING), "Claude", TASK, DEADLINE)
        check(companion.getChildAt(0).visibility == View.GONE)
        chrome.setCompanionStripHost(null)

        var opened = 0
        val receipt = DriveOrderConfirmation(MERCHANT, listOf("Moth orchid"), AMOUNT, "fixture-order")
        chrome.setOrderConfirmation(receipt) { opened++ }
        chrome.withScreenshot {
            chrome.landmark<View>(R.id.b40_order_confirmation).visibleLabel("Order confirmed")
            check(page.importantForAccessibility == View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS)
        }
        val replacement = View(context)
        chrome.setBrowserView(replacement)
        check(chrome.findViewById<View>(R.id.b40_order_confirmation) == null && opened == 0)
        check(page.importantForAccessibility != View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS)
        check(replacement.importantForAccessibility == View.IMPORTANT_FOR_ACCESSIBILITY_AUTO)
        chrome.setOrderConfirmation(receipt) { opened++ }
        chrome.landmark<View>(R.id.b40_order_confirmation).visibleButton("Open order").performClick()
        check(opened == 1 && chrome.findViewById<View>(R.id.b40_order_confirmation) == null)

        // Back only exposes the real checkout; it is not a payment-app launch either.
        chrome.update(DriveState(DriveMode.YOUR_TURN), "Claude", TASK, DEADLINE, PaymentPrompt(MERCHANT, AMOUNT))
        check(chrome.dismissSheet())
        check(chrome.descendants().filterIsInstance<Button>().none { it.text.toString() == "Done, I paid" })
        check(chrome.landmark<View>(R.id.b40_drive_band).visibleButton("Give back").isEnabled)
    }

    private fun verifyOrdinarySiteApproval(chrome: DriveChrome, clock: FixtureClock) {
        val address = "https://nursery.fixture.invalid/orchids"
        for ((index, kind) in listOf(StepKind.NAVIGATE, StepKind.TAB_OPEN).withIndex()) {
            val approval = DriveApproval(100L + index, kind, null, address, false, clock.now, clock.now + 60_000)
            chrome.update(DriveState(DriveMode.WAITING_FOR_YOU, approval = approval), "Claude", TASK, DEADLINE)
            val title = if (kind == StepKind.TAB_OPEN) "Open $address in a new tab?" else "Open $address?"
            chrome.withScreenshot {
                val panel = chrome.landmark<View>(R.id.b40_approval_sheet)
                val heading = panel.visibleLabel(title).boundsIn(chrome)
                check(heading.bottom <= chrome.landmark<View>(R.id.b40_approval_details).boundsIn(chrome).top)
            }
        }
    }

    private fun verifySheet(
        chrome: DriveChrome, actual: Bitmap, golden: Bitmap, siteChip: View, panel: View, details: View,
        action: View, headline: View, reference: SheetReference,
    ) {
        val bounds = panel.boundsIn(chrome)
        val table = details.boundsIn(chrome)
        val button = action.boundsIn(chrome)
        val heading = headline.boundsIn(chrome)
        check(bounds.left == 16 && bounds.right == WIDTH - 16 && bounds.bottom == siteChip.boundsIn(chrome).top - 12)
        check(bounds.height() in 310..650 && heading.top in (bounds.top + 50)..(table.top - 1))
        check(table.left in (bounds.left + 16)..(bounds.left + 18) && table.right in (bounds.right - 18)..(bounds.right - 16))
        check(table.height() >= 45 && table.top >= heading.bottom && button.top > table.bottom)
        check(bounds.contains(table) && bounds.contains(button) && button.width() >= 48 && button.height() >= 48)

        compareRounded("${reference.name} sheet", Region(golden, reference.panel), Region(actual, bounds),
            golden.getPixel(63, reference.panel.top + 10), 16, change = .20)
        compareRounded("${reference.name} details", Region(golden, reference.table), Region(actual, table),
            golden.getPixel(39, reference.table.top + 24), 12, change = .12)
        compareRounded("${reference.name} primary action", Region(golden, reference.action), Region(actual, button),
            golden.getPixel(reference.action.left + 8, reference.action.top + 12), 12, change = .16)
        val border = golden.getPixel(reference.panel.left, reference.panel.centerY())
        val panelCapture = Region(actual, bounds)
        val detailCapture = Region(actual, table)
        for (side in listOf(0, 1)) {
            check(panelCapture.railCoverage(side, 16, border) >= .9) { "${reference.name} sheet border differs from golden" }
            check(detailCapture.railCoverage(side, 12, border) >= .85) { "${reference.name} details border differs from golden" }
        }
    }

    private fun approvalPrompt(clock: FixtureClock): PasskeyPrompt {
        val defaults = RuleDefaults.bundled()
        val origin = checkNotNull(Origin.parse("https://$MERCHANT"))
        val details = ApprovalDetails.Order(listOf("Moth orchid"), AMOUNT, "UPI", "Fixture delivery")
        val summary = ApprovalSummary("fixture-session", "fixture-order", "fixture-tab", origin,
            ElementRef("123-456-789:1", "e1"), details)
        val decision = RuleEngine(defaults, passkeyEnabled = true).evaluateStep(
            RuleRequest("fixture-owner", "fixture-phone", summary.sessionId, defaults.revision, origin,
                details.action, Preset.STANDARD), summary.bytes())
        val authority = ApprovalAuthority({ error("A screenshot cannot start signing") }, { null })
        return checkNotNull(PasskeyPrompt.open(summary, decision.passkey, authority, clock)).also {
            check(it.markPresented())
            clock.now = StepRunner.APPROVAL_TIMEOUT_MS - 60_000L
        }
    }

    private fun themeContext(context: Context, dark: Boolean): Context {
        val configuration = Configuration(context.resources.configuration).apply {
            densityDpi = 160
            fontScale = 1f
            uiMode = (uiMode and Configuration.UI_MODE_NIGHT_MASK.inv()) or
                (if (dark) Configuration.UI_MODE_NIGHT_YES else Configuration.UI_MODE_NIGHT_NO)
            setLocale(Locale.US)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) fontWeightAdjustment = 0
        }
        return ContextThemeWrapper(context.createConfigurationContext(configuration), android.R.style.Theme_Material_Light_NoActionBar)
    }

    private fun DriveChrome.withScreenshot(verify: (Bitmap) -> Unit) {
        val widthSpec = View.MeasureSpec.makeMeasureSpec(WIDTH, View.MeasureSpec.EXACTLY)
        val heightSpec = View.MeasureSpec.makeMeasureSpec(HEIGHT, View.MeasureSpec.EXACTLY)
        // First layout determines the toolbar height used to position the independently drawn sheet.
        repeat(2) {
            measure(widthSpec, heightSpec)
            layout(0, 0, WIDTH, HEIGHT)
        }
        val bitmap = Bitmap.createBitmap(WIDTH, HEIGHT, Bitmap.Config.ARGB_8888)
        try {
            draw(Canvas(bitmap))
            verify(bitmap)
        } finally {
            bitmap.recycle()
        }
    }

    private fun View.boundsIn(root: ViewGroup) = Rect(0, 0, width, height).also {
        check(width > 0 && height > 0 && visibility == View.VISIBLE) { "Invisible or empty view in screenshot: $this" }
        root.offsetDescendantRectToMyCoords(this, it)
    }

    private inline fun <reified T : View> DriveChrome.landmark(id: Int): T = checkNotNull(findViewById<T>(id)) {
        "Missing screenshot view ${resources.getResourceEntryName(id)}"
    }

    private fun View.descendants(): Sequence<View> = sequence {
        yield(this@descendants)
        val group = this@descendants as? ViewGroup ?: return@sequence
        for (index in 0 until group.childCount) yieldAll(group.getChildAt(index).descendants())
    }

    private fun View.visibleButton(text: String): Button = descendants().filterIsInstance<Button>()
        .first { it.visibility == View.VISIBLE && it.text.toString() == text }

    private fun View.visibleLabel(text: String): TextView = descendants().filterIsInstance<TextView>()
        .first { it.visibility == View.VISIBLE && it.text.toString() == text }

    private fun compareFill(name: String, golden: Region, actual: Region, filmColor: Int, change: Double) {
        val expected = golden.coverage(filmColor)
        val captured = actual.coverage(filmColor)
        check(expected > .50 && abs(expected - captured) <= change) {
            "$name fill coverage differs from golden: captured $captured, expected $expected ±$change"
        }
    }

    private fun compareRounded(name: String, golden: Region, actual: Region, color: Int, radius: Int, change: Double) {
        compareFill(name, golden, actual, color, change)
        // Compare all four rounded silhouettes at the reference's original dp scale. The 1–2 px
        // edge raster and glyphs differ between the v8 web renders and native Android.
        for (corner in 0..3) {
            check(abs(golden.cornerTipFill(corner, color) - actual.cornerTipFill(corner, color)) <= 3) {
                "$name corner $corner lost the golden's clipped tip"
            }
            val differences = (3..radius).map { offset ->
                abs(golden.firstCornerFill(corner, offset, color, radius * 2) -
                    actual.firstCornerFill(corner, offset, color, radius * 2))
            }
            check(differences.average() <= 3.0 && differences.max() <= 7) {
                "$name corner $corner differs from golden: $differences"
            }
        }
    }

    private class Region(image: Bitmap, bounds: Rect) {
        val width = bounds.width()
        val height = bounds.height()
        private val pixels = IntArray(width * height).also {
            image.getPixels(it, 0, width, bounds.left, bounds.top, width, height)
        }

        fun colorAt(x: Int, y: Int) = pixels[y * width + x]

        fun coverage(color: Int, tolerance: Int = 2): Double =
            pixels.count { nearColor(it, color, tolerance) }.toDouble() / pixels.size

        fun rowCoverage(row: Int, color: Int): Double =
            (0 until width).count { nearColor(colorAt(it, row), color, 3) }.toDouble() / width

        fun railCoverage(side: Int, inset: Int, color: Int): Double =
            (inset until height - inset).count { y ->
                (0..1).any { x -> nearColor(colorAt(if (side == 0) x else width - 1 - x, y), color, 4) }
            }.toDouble() / (height - inset * 2)

        fun firstCornerFill(corner: Int, offset: Int, color: Int, limit: Int): Int {
            return (0 until limit).firstOrNull { x -> nearColor(cornerPixel(corner, x, offset), color, 2) } ?: limit
        }

        fun cornerTipFill(corner: Int, color: Int) = (0..3).sumOf { y ->
            (0..3).count { x -> nearColor(cornerPixel(corner, x, y), color, 2) }
        }

        private fun cornerPixel(corner: Int, x: Int, y: Int) =
            colorAt(if (corner % 2 == 0) x else width - 1 - x, if (corner < 2) y else height - 1 - y)

        private fun nearColor(actual: Int, expected: Int, tolerance: Int) =
            abs(Color.red(actual) - Color.red(expected)) <= tolerance &&
                abs(Color.green(actual) - Color.green(expected)) <= tolerance &&
                abs(Color.blue(actual) - Color.blue(expected)) <= tolerance
    }

    private data class SheetReference(val name: String, val panel: Rect, val table: Rect, val action: Rect)

    private val APPROVAL = SheetReference("Approval", Rect(16, 219, 374, 721), Rect(33, 453, 357, 555), Rect(166, 660, 300, 708))
    private val PAYMENT = SheetReference("Payment", Rect(16, 199, 374, 721), Rect(33, 397, 357, 499), Rect(33, 660, 185, 708))

    private class FixtureClock(var now: Long = 0) : DriveScheduler {
        override fun nowMillis() = now
        override fun after(delayMillis: Long, action: () -> Unit) = AutoCloseable { }
        override fun dispatch(action: () -> Unit) = action()
    }
}
