// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.features

import android.app.Activity
import android.app.Dialog
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.TextUtils
import android.text.style.BackgroundColorSpan
import android.text.style.ForegroundColorSpan
import android.text.style.RelativeSizeSpan
import android.text.style.StyleSpan
import android.text.style.TypefaceSpan
import android.view.Gravity
import android.view.Menu
import android.view.MenuItem
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.Window
import android.view.WindowManager
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.ScrollView
import android.widget.TextView
import org.lemma.browser.approvals.BrowserSurfaceOptions
import org.lemma.browser.approvals.LemmaColors
import org.lemma.browser.approvals.LemmaTokens
import org.lemma.browser.shell.ManualTabView
import org.lemma.browser.shell.R
import org.lemma.browser.shell.chrome.V12ButtonKind
import org.lemma.browser.shell.chrome.V12Icon
import org.lemma.browser.shell.chrome.V12IconDrawable
import org.lemma.browser.shell.chrome.V12Sheet
import org.lemma.browser.shell.chrome.V12SheetHead
import org.lemma.browser.shell.chrome.V12Tokens
import org.lemma.browser.shell.chrome.ripple
import org.lemma.browser.shell.chrome.v12Button
import org.lemma.browser.shell.chrome.v12SheetBody
import org.lemma.browser.shell.chrome.v12SheetSize
import org.lemma.browser.shell.chrome.v12SheetWindow
import org.lemma.browser.shell.chrome.v12Text
import org.lemma.browser.shell.chrome.v12Typeface
import org.lemma.browser.shell.omnibox.BrowserChromePreferences
import org.lemma.browser.shell.webAddress
import java.util.concurrent.CompletionStage
import kotlin.math.roundToInt

/** The D30-approved QR encoder and screen provided by the host when available. */
fun interface BrowserHandoffQr {
    fun show(activity: Activity, address: String)
}

/**
 * Owner-facing sheet for the existing Continue on phone flow. The sender reports
 * acceptance through its result. Call from the activity's UI thread.
 */
class SendToDevices(
    private val activity: Activity,
    private val tabs: ManualTabView,
    private val sendToPhone: (deviceId: String, address: String) -> CompletionStage<Boolean>,
    private val qr: BrowserHandoffQr? = null,
) : AutoCloseable {
    private val ui = Handler(Looper.getMainLooper())
    private val snackbar = BrowserUndoSnackbar(activity)
    private var sheet: Sheet? = null
    private var closed = false
    private val attachment = object : View.OnAttachStateChangeListener {
        override fun onViewAttachedToWindow(view: View) = Unit
        override fun onViewDetachedFromWindow(view: View) = close()
    }

    init { tabs.addOnAttachStateChangeListener(attachment) }

    /** Use the device list already available to the host's existing handoff action. */
    fun addActionTo(menu: Menu, knownDevices: () -> List<BrowserHandoffDevice>): MenuItem? {
        if (availableTab() == null) return null
        return menu.add(R.string.browser_send_to_devices).setOnMenuItemClickListener { show(knownDevices()) }
    }

    /** Open directly from the existing device handoff action. */
    fun show(knownDevices: List<BrowserHandoffDevice>): Boolean {
        if (sheet != null) return false
        val tab = availableTab() ?: return false
        val origin = webAddress(tab.address)?.host ?: return false
        val colors = BrowserSurfaceOptions.from(activity).palette(activity)
        val pending = Sheet(tab, origin, colors, knownDevices)
        sheet = pending
        return pending.show()
    }

    override fun close() {
        if (closed) return
        closed = true
        tabs.removeOnAttachStateChangeListener(attachment)
        val open = sheet
        sheet = null
        open?.close()
        snackbar.dismiss()
    }

    private fun availableTab(): ManualTabView.SelectedTab? {
        if (closed || tabs.context !== activity || activity.isFinishing || activity.isDestroyed || activity.isInPictureInPictureMode ||
            !tabs.isShown || !tabs.isAttachedToWindow || !BrowserSurfaceOptions.from(activity).enabled
        ) return null
        return tabs.selectedPersonalTab()
    }

    private inner class Sheet(
        private val tab: ManualTabView.SelectedTab,
        origin: String,
        private val colors: LemmaColors,
        suppliedDevices: List<BrowserHandoffDevice>,
    ) {
        private val dialog = Dialog(activity)
        /** B43 VP03: frame browser-open-phone's look while v12 is on (read when the sheet opens); it stays a sheet. */
        private val v12 = BrowserChromePreferences(activity).v12Look
        private val palette = V12Tokens.palette(activity)
        private val wide = V12Sheet.wide(activity)
        private val state = SendToDevicesState(suppliedDevices, qrAvailable = qr != null)
        private var sendTask: Runnable? = null
        private val devices = RadioGroup(activity).apply { orientation = LinearLayout.VERTICAL }
        private val status = label("", LemmaTokens.Type.supporting, colors.textSecondary).apply {
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
            setPadding(0, dp(8), 0, dp(8))
        }
        private val send = button(R.string.browser_send_tab, primary = true) { sendTab() }
        private val qrCode = button(R.string.browser_handoff_qr, primary = false) { showQr() }

        init {
            val title = activity.title?.takeIf { it.isNotBlank() } ?: origin
            dialog.requestWindowFeature(Window.FEATURE_NO_TITLE)
            dialog.setTitle(R.string.browser_send_tab_to)
            if (v12) showV12(origin, title) else dialog.setContentView(ScrollView(activity).apply {
                background = panel(colors.surfaceOverlay, corners = floatArrayOf(24f, 24f, 24f, 24f, 0f, 0f, 0f, 0f))
                addView(LinearLayout(activity).apply {
                    orientation = LinearLayout.VERTICAL
                    setPadding(dp(16), dp(16), dp(16), dp(16))
                    addView(label(activity.getText(R.string.browser_send_tab_to), LemmaTokens.Type.subhead, colors.textPrimary).apply {
                        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) isAccessibilityHeading = true
                    }, row())
                    addView(LinearLayout(activity).apply {
                        orientation = LinearLayout.VERTICAL
                        background = panel(colors.surfaceRaised, radius = 12f, border = colors.borderSubtle)
                        setPadding(dp(12), dp(8), dp(12), dp(8))
                        addView(label(origin, LemmaTokens.Type.caption, colors.textSecondary))
                        if (title != origin) addView(label(title, LemmaTokens.Type.body, colors.textPrimary).apply {
                            maxLines = 2
                            ellipsize = TextUtils.TruncateAt.END
                            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                        })
                    }, row(top = 12))
                    addView(devices, row(top = 8))
                    addView(status, row())
                    addView(send, row(top = 8))
                    addView(qrCode, row(top = 8))
                })
            })
            if (v12) dialog.v12SheetWindow(activity, wide, secure = false) else dialog.window?.apply {
                setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
                setGravity(Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL)
                addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
                setDimAmount(0.35f)
            }
            dialog.setOnDismissListener {
                if (sheet === this && state.canChoose) sheet = null
            }
            installDevices()
            render()
        }

        fun show(): Boolean {
            try {
                dialog.show()
            } catch (_: WindowManager.BadTokenException) {
                sheet = null
                return false
            }
            if (v12) dialog.v12SheetSize(activity, wide)
            else dialog.window?.setLayout(minOf(dp(520), activity.resources.displayMetrics.widthPixels), WRAP_CONTENT)
            return true
        }

        /**
         * Frame browser-open-phone as a v12 sheet: "Tab to continue" over the tab's card, "Your devices" over the
         * device cards (the chosen one ringed in accent), Send tab as the accent button and the QR code outlined.
         */
        private fun showV12(origin: String, title: CharSequence) {
            send.v12Button(palette, V12ButtonKind.PRIMARY)
            qrCode.v12Button(palette, V12ButtonKind.OUTLINED)
            status.v12Text(palette.muted, 14f)
            dialog.setContentView(LinearLayout(activity).apply {
                orientation = LinearLayout.VERTICAL
                v12SheetBody(palette, wide)
                addView(V12SheetHead(activity, palette, activity.getText(R.string.browser_send_tab_to),
                    activity.getText(R.string.b43_close), grabber = !wide, onClose = dialog::dismiss))
                addView(ScrollView(activity).apply {
                    addView(LinearLayout(activity).apply {
                        orientation = LinearLayout.VERTICAL
                        setPadding(dp(16), dp(2), dp(16), dp(16))
                        addView(v12Heading(R.string.b43_tab_to_continue), row())
                        addView(LinearLayout(activity).apply {
                            orientation = LinearLayout.VERTICAL
                            background = v12Card(selected = false)
                            setPadding(dp(12), dp(12), dp(12), dp(12))
                            addView(TextView(activity).apply {
                                text = origin
                                v12Text(palette.muted, 12f)
                            })
                            if (title != origin) addView(TextView(activity).apply {
                                text = title
                                v12Text(palette.text, 16f, 650)
                                maxLines = 2
                                ellipsize = TextUtils.TruncateAt.END
                            }, row(top = 2))
                            addView(TextView(activity).apply {
                                setText(R.string.b43_personal_tab)
                                v12Text(palette.muted, 12f)
                            }, row(top = 4))
                        }, row(top = 8))
                        addView(v12Heading(R.string.b43_your_devices), row(top = 20))
                        addView(devices, row())
                        addView(status, row())
                        addView(send, row(top = 12))
                        addView(qrCode, row(top = 8))
                    })
                }, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
            })
        }

        private fun v12Heading(label: Int) = TextView(activity).apply {
            setText(label)
            v12Text(palette.text, 18f, 675)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) isAccessibilityHeading = true
        }

        /** A v12 card: the surface with a hairline edge, radius 16; the chosen device is ringed in accent. */
        private fun v12Card(selected: Boolean) = GradientDrawable().apply {
            setColor(palette.surface)
            cornerRadius = dp(16).toFloat()
            if (selected) setStroke(dp(2), palette.accent) else setStroke(maxOf(1, dp(1)), palette.hairline)
        }

        /**
         * Frame browser-open-phone's device card: the phone on a 48 accent-tinted tile (radius 12), the name 16/650
         * over its detail 14 (the name's weight is a span from [deviceLabel]), padding 16, gap 12.
         */
        private fun RadioButton.v12Device() {
            buttonDrawable = null
            setTextColor(palette.text)
            textSize = 16f
            typeface = v12Typeface(400)
            setPaddingRelative(dp(16), dp(16), dp(16), dp(16))
            val tile = android.graphics.drawable.LayerDrawable(arrayOf(
                GradientDrawable().apply {
                    setColor(palette.accentSoft)
                    cornerRadius = dp(12).toFloat()
                    setSize(dp(48), dp(48))
                },
                android.graphics.drawable.InsetDrawable(V12IconDrawable(activity, V12Icon.SMARTPHONE, palette.accent, dp(24)), dp(12)),
            ))
            tile.setBounds(0, 0, dp(48), dp(48))
            val check = V12IconDrawable(activity, V12Icon.CHECK, palette.accent, dp(20))
            val mark = android.graphics.drawable.StateListDrawable().apply {
                addState(intArrayOf(android.R.attr.state_checked), check)
                addState(intArrayOf(), ColorDrawable(Color.TRANSPARENT))
                setBounds(0, 0, check.intrinsicWidth, check.intrinsicHeight)
            }
            setCompoundDrawablesRelative(tile, null, mark, null)
            compoundDrawablePadding = dp(12)
            background = android.graphics.drawable.StateListDrawable().apply {
                addState(intArrayOf(android.R.attr.state_checked),
                    RippleDrawable(ColorStateList.valueOf(palette.ripple), v12Card(selected = true), null))
                addState(intArrayOf(), RippleDrawable(ColorStateList.valueOf(palette.ripple), v12Card(selected = false), null))
            }
        }

        fun close() {
            sendTask?.let(ui::removeCallbacks)
            sendTask = null
            dialog.dismiss()
        }

        private fun installDevices() {
            val byRow = mutableMapOf<Int, BrowserHandoffDevice>()
            state.devices.forEach { device ->
                val radio = RadioButton(activity).apply {
                    id = View.generateViewId()
                    minimumHeight = dp(56)
                    setPadding(dp(12), dp(4), dp(12), dp(4))
                    textSize = LemmaTokens.Type.body
                    setTextColor(colors.textPrimary.toInt())
                    text = deviceLabel(device)
                    buttonTintList = ColorStateList(
                        arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf()),
                        intArrayOf(colors.linkFg.toInt(), colors.textSecondary.toInt()),
                    )
                    background = RippleDrawable(
                        ColorStateList.valueOf(colors.statePressed.toInt()),
                        panel(colors.surfaceRaised, radius = 12f, border = colors.borderSubtle), null,
                    )
                    if (v12) v12Device()
                }
                byRow[radio.id] = device
                devices.addView(radio, RadioGroup.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(8) })
            }
            byRow.entries.firstOrNull { it.value.id == state.selectedId }?.let { devices.check(it.key) }
            devices.setOnCheckedChangeListener { _, checked ->
                byRow[checked]?.let { state.select(it.id) }
                render()
            }
        }

        private fun deviceLabel(device: BrowserHandoffDevice) = SpannableStringBuilder(device.name).apply {
            if (v12) setSpan(
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) TypefaceSpan(v12Typeface(650)) else StyleSpan(Typeface.BOLD),
                0, length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE,
            )
            device.detail?.takeIf { it.isNotBlank() }?.let { detail ->
                append('\n')
                val start = length
                append(detail)
                setSpan(ForegroundColorSpan(if (v12) palette.muted else colors.textSecondary.toInt()), start, length,
                    Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                setSpan(RelativeSizeSpan(0.875f), start, length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            }
            if (device.hasWaitingDriveRequest) {
                append('\n')
                val start = length
                append(activity.getText(R.string.browser_device_waiting))
                setSpan(ForegroundColorSpan(if (v12) palette.warning else colors.statusWarning.toInt()), start, length,
                    Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                setSpan(BackgroundColorSpan(if (v12) palette.warning and 0x00FFFFFF or 0x1F000000 else colors.statusWarningSubtle.toInt()),
                    start, length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                setSpan(RelativeSizeSpan(0.875f), start, length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            }
        }

        private fun render() {
            val message = when (state.phase) {
                SendToDevicesState.Phase.CHOOSING -> R.string.browser_devices_empty.takeIf { state.devices.isEmpty() }
                SendToDevicesState.Phase.SEND_FAILED -> R.string.browser_device_send_failed
                SendToDevicesState.Phase.WAITING_TO_SEND, SendToDevicesState.Phase.SENDING, SendToDevicesState.Phase.SENT -> null
            }
            status.visibility = if (message == null) View.GONE else View.VISIBLE
            if (message != null) status.setText(message)
            for (index in 0 until devices.childCount) devices.getChildAt(index).isEnabled = state.canChoose
            send.isEnabled = state.canSend
            qrCode.visibility = if (state.qrAvailable) View.VISIBLE else View.GONE
            qrCode.isEnabled = state.canShowQr
        }

        private fun sendTab() {
            if (!canAct()) return
            val anchor = activity.findViewById<FrameLayout>(android.R.id.content) ?: return
            val scheduled = state.scheduleSend(SystemClock.uptimeMillis()) ?: return
            val task = Runnable { deliver(scheduled, anchor) }
            sendTask = task
            dialog.dismiss()
            snackbar.show(anchor, colors, activity.getString(R.string.browser_tab_send_pending, scheduled.device.name),
                onUndo = {
                    if (sheet === this && state.undoSend(scheduled, SystemClock.uptimeMillis())) {
                        ui.removeCallbacks(task)
                        sendTask = null
                        sheet = null
                    }
                })
            // Dispatch follows the owner-confirmed deadline even if the snackbar is dismissed.
            ui.postAtTime(task, scheduled.deadlineMillis)
        }

        private fun deliver(scheduled: SendToDevicesState.ScheduledSend, anchor: FrameLayout) {
            sendTask = null
            if (sheet !== this) return
            snackbar.dismiss()
            if (activity.isFinishing || activity.isDestroyed || !state.beginDelivery(scheduled, SystemClock.uptimeMillis())) {
                sheet = null
                return
            }
            onResult({ sendToPhone(scheduled.device.id, tab.address) }) { result ->
                val accepted = result == true
                if (sheet !== this || !state.finishDelivery(scheduled, accepted)) return@onResult
                if (!accepted && availableTab() == tab && activity.hasWindowFocus() && show()) {
                    render()
                } else {
                    sheet = null
                    val message = if (accepted) {
                        activity.getString(R.string.browser_tab_sent, scheduled.device.name)
                    } else {
                        activity.getString(R.string.browser_device_send_failed)
                    }
                    if (!activity.isFinishing && !activity.isDestroyed && anchor.isAttachedToWindow) {
                        snackbar.show(anchor, colors, message)
                    }
                }
            }
        }

        private fun showQr() {
            if (!state.canShowQr || !canAct()) return
            dialog.dismiss()
            qr?.show(activity, tab.address)
        }

        private fun canAct(): Boolean = sheet === this && dialog.isShowing &&
            dialog.window?.decorView?.hasWindowFocus() == true && availableTab() == tab

        private fun button(label: Int, primary: Boolean, action: () -> Unit) = Button(activity).apply {
            setText(label)
            isAllCaps = false
            minimumHeight = dp(48)
            minHeight = dp(48)
            backgroundTintList = null
            textSize = LemmaTokens.Type.supporting
            val color = if (primary) colors.textOnAction else colors.linkFg
            val face = if (primary) colors.actionBg else colors.surfaceOverlay
            val border = colors.borderSubtle.takeUnless { primary }
            setTextColor(ColorStateList(
                arrayOf(intArrayOf(-android.R.attr.state_enabled), intArrayOf()),
                intArrayOf(colors.textTertiary.toInt(), color.toInt()),
            ))
            background = android.graphics.drawable.StateListDrawable().apply {
                addState(intArrayOf(-android.R.attr.state_enabled), panel(colors.surfacePage, radius = 12f))
                addState(intArrayOf(), RippleDrawable(
                    ColorStateList.valueOf(colors.statePressed.toInt()), panel(face, radius = 12f, border = border), null,
                ))
            }
            setOnClickListener { action() }
        }
    }

    private fun <T> onResult(operation: () -> CompletionStage<T>, receive: (T?) -> Unit) {
        val pending = try {
            operation()
        } catch (_: RuntimeException) {
            receive(null)
            return
        }
        pending.whenComplete { result, failure -> ui.post { receive(result.takeIf { failure == null }) } }
    }

    private fun label(text: CharSequence, size: Float, color: Long) = TextView(activity).apply {
        this.text = text
        textSize = size
        setTextColor(color.toInt())
    }

    private fun row(top: Int = 0) = LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(top) }

    private fun panel(color: Long, radius: Float = 0f, border: Long? = null, corners: FloatArray? = null) =
        GradientDrawable().apply {
            setColor(color.toInt())
            if (corners == null) cornerRadius = radius * activity.resources.displayMetrics.density
            else cornerRadii = corners.map { it * activity.resources.displayMetrics.density }.toFloatArray()
            if (border != null) setStroke(dp(1), border.toInt())
        }

    private fun dp(value: Int) = (value * activity.resources.displayMetrics.density).roundToInt()
}
