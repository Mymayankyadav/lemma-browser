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
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.TextUtils
import android.text.style.BackgroundColorSpan
import android.text.style.ForegroundColorSpan
import android.text.style.RelativeSizeSpan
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
import android.widget.Toast
import org.lemma.browser.approvals.BrowserSurfaceOptions
import org.lemma.browser.approvals.LemmaColors
import org.lemma.browser.approvals.LemmaTokens
import org.lemma.browser.shell.ManualTabView
import org.lemma.browser.shell.R
import org.lemma.browser.shell.webAddress
import java.util.concurrent.CompletionStage
import kotlin.math.roundToInt

/** The D30-approved QR encoder and screen provided by the host when available. */
fun interface BrowserHandoffQr {
    fun show(activity: Activity, address: String)
}

/** Owner-facing entry for the host's Send action. Use on the activity's UI thread. */
class SendToDevices(
    private val activity: Activity,
    private val tabs: ManualTabView,
    private val handoff: BrowserDeviceHandoff,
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

    /** Install the action in the host's Share menu when a personal tab can be sent. */
    fun addActionTo(menu: Menu): MenuItem? {
        if (availableTab() == null) return null
        return menu.add(R.string.browser_send_to_devices).setOnMenuItemClickListener { show() }
    }

    /** Open directly from the existing device handoff action. */
    fun show(): Boolean {
        if (sheet != null) return false
        val tab = availableTab() ?: return false
        val origin = webAddress(tab.address)?.host ?: return false
        val colors = BrowserSurfaceOptions.from(activity).palette(activity)
        val pending = Sheet(tab, origin, colors)
        sheet = pending
        return pending.show()
    }

    override fun close() {
        if (closed) return
        closed = true
        tabs.removeOnAttachStateChangeListener(attachment)
        val open = sheet
        sheet = null
        open?.dialog?.dismiss()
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
    ) {
        val dialog = Dialog(activity)
        private val state = SendToDevicesState(qrAvailable = qr != null)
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
            dialog.setContentView(ScrollView(activity).apply {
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
            dialog.window?.apply {
                setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
                setGravity(Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL)
                addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
                setDimAmount(0.35f)
            }
            dialog.setOnDismissListener {
                if (sheet === this && state.phase != SendToDevicesState.Phase.SENDING) sheet = null
            }
            render()
        }

        fun show(): Boolean {
            try {
                dialog.show()
            } catch (_: WindowManager.BadTokenException) {
                sheet = null
                return false
            }
            dialog.window?.setLayout(minOf(dp(520), activity.resources.displayMetrics.widthPixels), WRAP_CONTENT)
            onResult(handoff::devices) { result ->
                if (sheet !== this || !dialog.isShowing) return@onResult
                state.loadFinished(result)
                installDevices()
                render()
            }
            return true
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
            device.detail?.takeIf { it.isNotBlank() }?.let { detail ->
                append('\n')
                val start = length
                append(detail)
                setSpan(ForegroundColorSpan(colors.textSecondary.toInt()), start, length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                setSpan(RelativeSizeSpan(0.875f), start, length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            }
            if (device.hasWaitingDriveRequest) {
                append('\n')
                val start = length
                append(activity.getText(R.string.browser_device_waiting))
                setSpan(ForegroundColorSpan(colors.statusWarning.toInt()), start, length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                setSpan(BackgroundColorSpan(colors.statusWarningSubtle.toInt()), start, length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                setSpan(RelativeSizeSpan(0.875f), start, length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            }
        }

        private fun render() {
            val message = when (state.phase) {
                SendToDevicesState.Phase.LOADING -> R.string.browser_devices_loading
                SendToDevicesState.Phase.LOAD_FAILED -> R.string.browser_devices_unavailable
                SendToDevicesState.Phase.CHOOSING -> R.string.browser_devices_empty.takeIf { state.devices.isEmpty() }
                SendToDevicesState.Phase.SENDING -> R.string.browser_device_sending
                SendToDevicesState.Phase.SEND_FAILED -> R.string.browser_device_send_failed
                SendToDevicesState.Phase.SENT -> null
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
            val destination = state.beginSend() ?: return
            render()
            onResult({ handoff.send(destination.id, tab.address) }) { delivery ->
                if (sheet !== this) return@onResult
                val sent = state.sendFinished(delivery)
                if (sent != null) {
                    sheet = null
                    dialog.dismiss()
                    showSent(sent)
                } else if (dialog.isShowing) {
                    render()
                } else {
                    sheet = null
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

        private fun showSent(device: BrowserHandoffDevice) {
            if (closed || activity.isFinishing || activity.isDestroyed) return
            val anchor = activity.findViewById<FrameLayout>(android.R.id.content) ?: return
            snackbar.show(anchor, colors, activity.getString(R.string.browser_tab_sent, device.name), onUndo = {
                val delivery = state.takeUndo() ?: return@show
                onResult(delivery::undo) { recalled ->
                    if (recalled != true && !closed && !activity.isFinishing && !activity.isDestroyed) {
                        Toast.makeText(activity, R.string.browser_tab_undo_failed, Toast.LENGTH_SHORT).show()
                    }
                }
            }, onDismiss = { state.takeUndo() })
        }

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
