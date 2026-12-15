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
import org.lemma.browser.shell.chrome.ripple
import org.lemma.browser.shell.chrome.V12Sheet
import org.lemma.browser.shell.chrome.V12Tokens
import org.lemma.browser.shell.chrome.v12Button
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

/** A tab delivered by the host's established cross-device transport, never a local send target. */
data class BrowserReceivedTab(
    val address: String,
    val title: String,
    val sourceDevice: String,
    val waitingDriveRequest: Boolean = false,
)

/**
 * Owner-facing page (v12) or sheet for the existing Continue on phone flow. The sender reports
 * acceptance through its result. Call from the activity's UI thread.
 */
class SendToDevices(
    private val activity: Activity,
    private val tabs: ManualTabView,
    private val sendToPhone: (deviceId: String, address: String) -> CompletionStage<Boolean>,
    private val qr: BrowserHandoffQr? = null,
    private val reviewWaitingRequest: ((BrowserHandoffDevice) -> Unit)? = null,
) : AutoCloseable {
    private val ui = Handler(Looper.getMainLooper())
    private val snackbar = BrowserUndoSnackbar(activity)
    private var sheet: Sheet? = null
    private var receivedPage: BrowserContentOverlay? = null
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

    /**
     * A received-tab route does not use selectedPersonalTab(), since the destination may
     * still be on its native new-tab page. The host owns opening the received URL.
     */
    fun showReceivedTab(
        received: BrowserReceivedTab,
        openBrowser: (String) -> Unit,
        reviewRequest: (() -> Unit)? = null,
    ): Boolean {
        if (closed || sheet != null || receivedPage != null || activity.isFinishing || activity.isDestroyed ||
            !tabs.canReceivePersonalTab() || !tabs.isAttachedToWindow ||
            !BrowserChromePreferences(activity).v12Look || !BrowserSurfaceOptions.from(activity).enabled
        ) return false
        val parsed = webAddress(received.address) ?: return false
        if (!parsed.scheme.equals("https", true) && !parsed.scheme.equals("http", true)) return false
        val address = parsed.toASCIIString()
        val viewport = browserContentViewport(activity) ?: return false
        val palette = V12Tokens.palette(activity)
        val scale = activity.resources.displayMetrics.density
        fun px(value: Int) = (value * scale + 0.5f).toInt()
        lateinit var content: BrowserContentOverlay
        content = BrowserContentOverlay(activity, onBack = { content.dismiss() }, onDismiss = {
            if (receivedPage === content) receivedPage = null
        })
        val wide = activity.resources.configuration.screenWidthDp > 700
        val body = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(px(if (wide) 32 else 16), px(24), px(if (wide) 32 else 16), px(24))
            fun paragraph(value: CharSequence, size: Float = 15f, strong: Boolean = false) {
                addView(TextView(activity).apply {
                    text = value
                    v12Text(if (strong) palette.text else palette.muted, size, if (strong) 650 else 400)
                }, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = px(10) })
            }
            paragraph(activity.getText(R.string.b47j_continue_title), if (wide) 30f else 25f, true)
            paragraph(activity.getText(R.string.b47j_received_description))
            paragraph(activity.getText(R.string.b43_tab_to_continue), 18f, true)
            paragraph(received.title.ifBlank { address }, 16f, true)
            paragraph(address, 12f)
            paragraph(activity.getText(R.string.b43_your_devices), 18f, true)
            paragraph(received.sourceDevice, 16f, true)
            addView(Button(activity).apply {
                id = R.id.b47j_open_browser
                setText(R.string.b47j_open_browser)
                v12Button(palette, V12ButtonKind.PRIMARY)
                setOnClickListener {
                    if (receivedPage === content) {
                        content.dismiss()
                        openBrowser(address)
                    }
                }
            }, LinearLayout.LayoutParams(MATCH_PARENT, px(48)).apply { topMargin = px(16) })
            if (received.waitingDriveRequest) {
                paragraph(activity.getText(R.string.b47j_also_on_phone), 18f, true)
                paragraph(activity.getText(R.string.browser_device_waiting))
                addView(Button(activity).apply {
                    id = R.id.b47j_review_request
                    setText(R.string.b47j_review_request)
                    v12Button(palette, V12ButtonKind.OUTLINED)
                    isEnabled = reviewRequest != null
                    setOnClickListener {
                        if (receivedPage === content && reviewRequest != null) {
                            content.dismiss()
                            reviewRequest()
                        }
                    }
                }, LinearLayout.LayoutParams(MATCH_PARENT, px(48)).apply { topMargin = px(12) })
            }
            addView(Button(activity).apply {
                setText(R.string.b47j_back_to_browser)
                v12Button(palette, V12ButtonKind.OUTLINED)
                setOnClickListener { content.dismiss() }
            }, LinearLayout.LayoutParams(MATCH_PARENT, px(48)).apply { topMargin = px(16) })
        }
        content.addView(ScrollView(activity).apply {
            isFillViewport = true
            setBackgroundColor(palette.page)
            addView(body)
        }, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        receivedPage = content
        content.showIn(viewport)
        return true
    }

    /** Open directly from the existing device handoff action. */
    fun show(knownDevices: List<BrowserHandoffDevice>): Boolean {
        if (sheet != null || receivedPage != null) return false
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
        receivedPage?.dismiss()
        receivedPage = null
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
        private val origin: String,
        private val colors: LemmaColors,
        suppliedDevices: List<BrowserHandoffDevice>,
    ) {
        private val dialog = Dialog(activity)
        // Snapshot the look on entry, as in the legacy sheet.
        private val v12 = BrowserChromePreferences(activity).v12Look
        private val palette = V12Tokens.palette(activity)
        private val wide = V12Sheet.wide(activity)
        private val state = SendToDevicesState(suppliedDevices, qrAvailable = qr != null)
        private val title = activity.title?.takeIf { it.isNotBlank() } ?: origin
        private var page: BrowserContentOverlay? = null
        private var sendTask: Runnable? = null
        private val devices = RadioGroup(activity).apply { orientation = LinearLayout.VERTICAL }
        private val status = label("", LemmaTokens.Type.supporting, colors.textSecondary).apply {
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
            setPadding(0, dp(8), 0, dp(8))
        }
        private val send = button(R.string.browser_send_tab, primary = true) { sendTab() }
        private val qrCode = button(R.string.browser_handoff_qr, primary = false) { showQr() }

        init {
            dialog.requestWindowFeature(Window.FEATURE_NO_TITLE)
            dialog.setTitle(R.string.browser_send_tab_to)
            if (v12) showV12() else dialog.setContentView(ScrollView(activity).apply {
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
            if (!v12) dialog.window?.apply {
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
            if (v12) {
                val viewport = browserContentViewport(activity)
                val content = page
                if (viewport == null || content == null) {
                    sheet = null
                    return false
                }
                content.showIn(viewport)
                return true
            }
            try {
                dialog.show()
            } catch (_: WindowManager.BadTokenException) {
                sheet = null
                return false
            }
            dialog.window?.setLayout(minOf(dp(520), activity.resources.displayMetrics.widthPixels), WRAP_CONTENT)
            return true
        }

        private fun dismissSurface() {
            if (v12) page?.dismiss() else dialog.dismiss()
        }

        /** Native content page: the existing browser chrome stays outside the viewport. */
        private fun showV12() {
            send.v12Button(palette, V12ButtonKind.PRIMARY)
            send.contentDescription = activity.getText(R.string.browser_send_tab)
            qrCode.v12Button(palette, V12ButtonKind.OUTLINED)
            status.v12Text(palette.muted, 14f)
            val content = BrowserContentOverlay(activity, onBack = { dismissSurface() }, onDismiss = {
                if (sheet === this && (state.canChoose || state.phase == SendToDevicesState.Phase.SENT)) sheet = null
            })
            page = content
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                content.accessibilityPaneTitle = activity.getText(R.string.b47j_continue_title)
            }
            content.addView(pageBody().apply {
                addView(card(if (wide) 24 else 16).apply {
                    minimumHeight = dp(if (wide) 196 else 148)
                    gravity = Gravity.CENTER_VERTICAL
                    addView(hero(activity.getText(R.string.b47j_continue_title)))
                    addView(copy(activity.getText(R.string.b47j_continue_description)), row(top = 12))
                }, row())
                val columns = LinearLayout(activity).apply {
                    orientation = if (wide) LinearLayout.HORIZONTAL else LinearLayout.VERTICAL
                    gravity = Gravity.TOP
                }
                val tabColumn = LinearLayout(activity).apply {
                    orientation = LinearLayout.VERTICAL
                    addView(v12Heading(R.string.b43_tab_to_continue), row())
                    addView(card(16).apply {
                        addView(copy(origin, 12f))
                        addView(TextView(activity).apply {
                            text = title
                            v12Text(palette.text, 16f, 650)
                            maxLines = 2
                            ellipsize = TextUtils.TruncateAt.END
                        }, row(top = 4))
                        addView(copy(activity.getText(R.string.b43_personal_tab), 12f), row(top = 4))
                    }, row(top = 16))
                }
                val deviceColumn = LinearLayout(activity).apply {
                    orientation = LinearLayout.VERTICAL
                    addView(v12Heading(R.string.b43_your_devices), row())
                    if (state.devices.size == 1) {
                        addView(card(16).apply {
                            addView(devices, row())
                            addView(status, row())
                            addView(send, row(top = 12).apply { if (wide) width = WRAP_CONTENT })
                        }, row(top = 16))
                    } else {
                        addView(devices, row(top = 8))
                        addView(status, row())
                        addView(send, row(top = 12))
                    }
                    addView(qrCode, row(top = 8))
                }
                if (wide) {
                    columns.addView(tabColumn, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1.35f).apply { marginEnd = dp(20) })
                    columns.addView(deviceColumn, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
                } else {
                    columns.addView(tabColumn, row())
                    columns.addView(deviceColumn, row(top = 24))
                }
                addView(columns, row(top = 28))
                val waitingDevice = state.devices.firstOrNull { it.hasWaitingDriveRequest }
                if (waitingDevice != null) {
                    addView(card(16).apply {
                        addView(v12Heading(R.string.b47j_also_on_phone), row())
                        addView(copy(activity.getText(R.string.browser_device_waiting)), row(top = 8))
                        addView(button(R.string.b47j_review_request, primary = false) {
                            if (reviewWaitingRequest != null) {
                                dismissSurface()
                                reviewWaitingRequest(waitingDevice)
                            }
                        }.apply {
                            id = R.id.b47j_review_request
                            v12Button(palette, V12ButtonKind.OUTLINED)
                            isEnabled = reviewWaitingRequest != null
                        }, row(top = 12))
                        addView(backButton(), row(top = 12))
                    }, row(top = 24))
                } else addView(backButton(), row(top = 16))
            }.let(::scrollPage), FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        }

        private fun pageBody() = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(if (wide) 32 else 16), dp(if (wide) 32 else 16),
                dp(if (wide) 32 else 16), dp(24))
        }

        private fun scrollPage(body: LinearLayout) = ScrollView(activity).apply {
            setBackgroundColor(palette.page)
            isFillViewport = true
            addView(body, FrameLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        }

        private fun card(padding: Int) = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            background = v12Card(selected = false)
            setPadding(dp(padding), dp(padding), dp(padding), dp(padding))
        }

        private fun hero(value: CharSequence) = TextView(activity).apply {
            text = value
            v12Text(palette.text, if (wide) 34f else 26f, 500)
            typeface = Typeface.create("serif", Typeface.NORMAL)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) isAccessibilityHeading = true
        }

        private fun copy(value: CharSequence, size: Float = 14f) = TextView(activity).apply {
            text = value
            v12Text(palette.muted, size)
        }

        private fun backButton() = button(R.string.b47j_back_to_browser, primary = false) { dismissSurface() }.apply {
            v12Button(palette, V12ButtonKind.OUTLINED)
        }

        /** Only a confirmed existing send gets this preview; it never sends again. */
        private fun showSentPreview(device: BrowserHandoffDevice): Boolean {
            val content = page ?: return false
            content.removeAllViews()
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                content.accessibilityPaneTitle = activity.getText(R.string.b47j_preview_title)
            }
            content.addView(pageBody().apply {
                addView(card(24).apply {
                    addView(TextView(activity).apply {
                        val check = V12IconDrawable(activity, V12Icon.CHECK, palette.accent, dp(18))
                        check.setBounds(0, 0, dp(18), dp(18))
                        setCompoundDrawables(check, null, null, null)
                        background = GradientDrawable().apply {
                            setColor(palette.accentSoft)
                            cornerRadius = dp(10).toFloat()
                        }
                        gravity = Gravity.CENTER
                        setPadding(dp(9), dp(9), dp(9), dp(9))
                    }, LinearLayout.LayoutParams(dp(36), dp(36)))
                    addView(hero(activity.getString(R.string.b47j_preview_for, device.name)), row(top = 12))
                    addView(copy(activity.getString(R.string.browser_tab_sent, device.name)), row(top = 8))
                    addView(card(12).apply {
                        background = GradientDrawable().apply {
                            setColor(palette.sunken)
                            cornerRadius = dp(12).toFloat()
                            setStroke(maxOf(1, dp(1)), palette.border)
                        }
                        addView(TextView(activity).apply {
                            text = title
                            v12Text(palette.text, 16f, 650)
                        })
                        addView(copy(origin, 12f), row(top = 4))
                    }, row(top = 16))
                    addView(backButton(), row(top = 16))
                }, row())
            }.let(::scrollPage), FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
            return show()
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
            if (selected) setStroke(dp(2), palette.accent) else setStroke(maxOf(1, dp(1)), palette.border)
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
            if (state.devices.size == 1) setPaddingRelative(0, 0, 0, 0)
            background = if (state.devices.size == 1) null else android.graphics.drawable.StateListDrawable().apply {
                addState(intArrayOf(android.R.attr.state_checked),
                    RippleDrawable(ColorStateList.valueOf(palette.ripple), v12Card(selected = true), null))
                addState(intArrayOf(), RippleDrawable(ColorStateList.valueOf(palette.ripple), v12Card(selected = false), null))
            }
        }

        fun close() {
            sendTask?.let(ui::removeCallbacks)
            sendTask = null
            dismissSurface()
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
                devices.addView(radio, RadioGroup.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply {
                    topMargin = if (v12 && state.devices.size == 1) 0 else dp(8)
                })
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
            if (v12) {
                val selected = state.devices.firstOrNull { it.id == state.selectedId }
                send.text = if (selected == null) activity.getText(R.string.browser_send_tab)
                    else activity.getString(R.string.b47j_send_to_device, selected.name)
            }
            qrCode.visibility = if (state.qrAvailable) View.VISIBLE else View.GONE
            qrCode.isEnabled = state.canShowQr
        }

        private fun sendTab() {
            if (!canAct()) return
            val anchor = activity.findViewById<FrameLayout>(android.R.id.content) ?: return
            val scheduled = state.scheduleSend(SystemClock.uptimeMillis()) ?: return
            val task = Runnable { deliver(scheduled, anchor) }
            sendTask = task
            dismissSurface()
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
                } else if (accepted && v12 && availableTab() == tab && activity.hasWindowFocus() &&
                    showSentPreview(scheduled.device)) {
                    // The confirmation is now a native page instead of a snackbar.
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
            dismissSurface()
            qr?.show(activity, tab.address)
        }

        private fun canAct(): Boolean = sheet === this && availableTab() == tab &&
            if (v12) page?.isShowing == true && activity.hasWindowFocus()
            else dialog.isShowing && dialog.window?.decorView?.hasWindowFocus() == true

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
