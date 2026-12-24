// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.siteinfo

import org.lemma.browser.shell.chrome.V12AlertBuilder
import android.app.Activity
import android.app.AlertDialog
import org.lemma.browser.approvals.look.*
import org.lemma.browser.core.R as Signs
import android.app.Dialog
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.text.format.DateFormat
import android.text.format.Formatter
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.Window
import android.view.WindowManager
import android.widget.Button
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Switch
import android.widget.TextView
import org.lemma.browser.shell.R
import org.lemma.browser.shell.chrome.V12ButtonKind
import org.lemma.browser.shell.chrome.V12Icon
import org.lemma.browser.shell.chrome.V12IconDrawable
import org.lemma.browser.shell.chrome.V12Palette
import org.lemma.browser.shell.chrome.V12Row
import org.lemma.browser.shell.chrome.V12Sheet
import org.lemma.browser.shell.chrome.V12SheetHead
import org.lemma.browser.shell.chrome.V12Tokens
import org.lemma.browser.shell.chrome.v12Button
import org.lemma.browser.shell.chrome.v12Hairline
import org.lemma.browser.shell.chrome.v12RowBackground
import org.lemma.browser.shell.chrome.v12RoundedButton
import org.lemma.browser.shell.chrome.v12SheetBody
import org.lemma.browser.shell.chrome.v12SheetSize
import org.lemma.browser.shell.chrome.v12SheetWindow
import org.lemma.browser.shell.chrome.v12Text
import org.lemma.browser.shell.omnibox.BrowserChromePreferences
import org.lemma.browser.shell.settings.BrowserOrigin
import org.lemma.browser.shell.settings.PermissionState
import org.lemma.browser.shell.settings.SitePermission
import org.lemma.browser.shell.settings.TrackingProtectionMode
import org.mozilla.geckoview.GeckoSession.ProgressDelegate.SecurityInformation
import java.time.Instant
import java.util.Date

internal val siteInformationPermissions = listOf(
    SitePermission.LOCATION, SitePermission.CAMERA, SitePermission.MICROPHONE, SitePermission.POP_UPS,
    SitePermission.SOUND, SitePermission.AUTOPLAY, SitePermission.PROTECTED_CONTENT, SitePermission.CLIPBOARD,
)

internal val SitePermission.label: Int
    get() = when (this) {
        SitePermission.LOCATION -> R.string.b32_siteinfo_location
        SitePermission.CAMERA -> R.string.b32_siteinfo_camera
        SitePermission.MICROPHONE -> R.string.b32_siteinfo_microphone
        SitePermission.NOTIFICATIONS -> R.string.b32_siteinfo_notifications
        SitePermission.POP_UPS -> R.string.b32_siteinfo_popups
        SitePermission.SOUND -> R.string.b32_siteinfo_sound
        SitePermission.AUTOPLAY -> R.string.b32_siteinfo_autoplay
        SitePermission.PROTECTED_CONTENT -> R.string.b32_siteinfo_protected_content
        SitePermission.CLIPBOARD -> R.string.b32_siteinfo_clipboard
        SitePermission.JAVASCRIPT -> R.string.b32_siteinfo_javascript
        SitePermission.STORAGE -> R.string.b32_siteinfo_storage
    }

private val PermissionState.label: Int
    get() = when (this) {
        PermissionState.ON -> R.string.b32_siteinfo_on
        PermissionState.OFF -> R.string.b32_siteinfo_off
        PermissionState.ASK -> R.string.b32_siteinfo_ask
    }

internal class SiteInformationSheet(
    private val activity: Activity,
    private val backend: GeckoSiteInformation,
    private val origin: BrowserOrigin?,
    private val claudeHost: ClaudeSiteAccessHost?,
) {
    private val line = BrowserChromePreferences(activity).lineLook
    /** B43: the v12 sheet of frame v9-b11 when the v12 look is on; the same controls, states and TalkBack names. */
    private val v12 = BrowserChromePreferences(activity).v12Look
    private val palette: V12Palette = V12Tokens.palette(activity)
    private val wide = V12Sheet.wide(activity)
    private var child: Dialog? = null
    private val rows = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
    private val note = if (line) LineNote(activity) else null
    val dialog: Dialog = if (line) LineSheet(activity,
        origin?.host ?: activity.getString(R.string.b32_siteinfo_title), rows, footer = note) else Dialog(activity)
    private var sectionRows = rows
    private val permissions = mutableMapOf<SitePermission, PermissionSwitch>()
    private val connection = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
    private val feedback = horizontalRow().apply { visibility = View.GONE }
    private val feedbackText = text().apply { accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE }
    private val undo = button(R.string.b32_siteinfo_undo)
    private var usageVersion = 0
    private var claudeLookup = 0

    fun show(onDismiss: () -> Unit) {
        if (line) {
            if (backend.privateMode) dialog.window?.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
            dialog.setOnDismissListener {
                child?.dismiss()
                child = null
                onDismiss()
            }
            dialog.show()
            showSections()
            return
        }
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE)
        if (v12) return showV12(onDismiss)
        val backgroundValue = TypedValue().apply { activity.theme.resolveAttribute(android.R.attr.colorBackground, this, true) }
        val baseColor = if (backgroundValue.resourceId == 0) backgroundValue.data else activity.getColor(backgroundValue.resourceId)
        val panel = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            background = GradientDrawable().apply {
                setColor(baseColor)
                cornerRadii = floatArrayOf(dp(22).toFloat(), dp(22).toFloat(), dp(22).toFloat(), dp(22).toFloat(), 0f, 0f, 0f, 0f)
            }
            setPadding(dp(20), dp(8), dp(20), dp(10))
        }
        panel.addView(horizontalRow().apply {
            addView(heading(R.string.b32_siteinfo_title, 22f), LinearLayout.LayoutParams(0, -2, 1f))
            addView(button(R.string.b32_siteinfo_close) { dialog.dismiss() })
        })
        origin?.let {
            panel.addView(text().apply {
                text = it.value
                textDirection = View.TEXT_DIRECTION_LTR
                setPadding(0, 0, 0, dp(12))
            })
        }
        val maximumHeight = activity.resources.displayMetrics.heightPixels * 2 / 3
        panel.addView(object : ScrollView(activity) {
            override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
                val allowed = MeasureSpec.getSize(heightMeasureSpec)
                val limit = if (MeasureSpec.getMode(heightMeasureSpec) == MeasureSpec.UNSPECIFIED) maximumHeight
                    else minOf(maximumHeight, allowed)
                super.onMeasure(widthMeasureSpec, MeasureSpec.makeMeasureSpec(limit, MeasureSpec.AT_MOST))
            }
        }.apply {
            isFillViewport = false
            addView(rows, ViewGroup.LayoutParams(-1, -2))
        }, LinearLayout.LayoutParams(-1, -2, 1f))
        feedback.addView(feedbackText, LinearLayout.LayoutParams(0, -2, 1f))
        feedback.addView(undo)
        panel.addView(feedback)

        dialog.setContentView(panel)
        dialog.setCanceledOnTouchOutside(true)
        dialog.window?.apply {
            setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            setGravity(Gravity.BOTTOM)
            if (backend.privateMode) addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        }
        dialog.setOnDismissListener {
            child?.dismiss()
            child = null
            onDismiss()
        }
        dialog.show()
        dialog.window?.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        showSections()
    }

    private fun showSections() {
        if (line && origin != null && !backend.privateMode) {
            val count = activity.lineWords("", LineTypes.second, LineWords.quiet).apply { visibility = View.GONE }
            rows.addView(count)
            backend.shield?.reading(activity, origin) { summary ->
                if (dialog.isShowing && backend.matches(origin)) {
                    count.text = summary
                    count.visibility = View.VISIBLE
                }
            }
        }
        rows.addView(connection)
        refreshConnection()
        origin?.let {
            if (!line && v12 && wide) addTabletDisclosure()
            showPermissions(it)
            showData(it)
            showTracking(it)
            if (!backend.privateMode && (!line || claudeHost != null)) showClaude(it)
        }
    }

    private fun addTabletDisclosure() {
        val details = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
        }
        val arrow = ImageView(activity).apply {
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            setImageDrawable(V12IconDrawable(activity, V12Icon.CHEVRON_DOWN, palette.text, dp(16)))
        }
        val disclosure = V12Row(activity, palette, V12Icon.SITE, activity.getString(R.string.b46_site_permissions)).apply {
            background = GradientDrawable().apply {
                setColor(palette.sunken)
                cornerRadius = dp(10).toFloat()
                setStroke(dp(1), palette.border)
            }
            contentDescription = activity.getString(R.string.b32_siteinfo_permissions)
            titleView.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            isFocusable = true
            addTrailing(arrow)
            fun announceState(expanded: Boolean) {
                val state = if (expanded) R.string.b32_siteinfo_expanded else R.string.b32_siteinfo_collapsed
                if (Build.VERSION.SDK_INT >= 30) stateDescription = activity.getString(state)
                else contentDescription = activity.getString(R.string.b32_siteinfo_accessible_state,
                    activity.getString(R.string.b32_siteinfo_permissions), activity.getString(state))
            }
            announceState(false)
            setOnClickListener {
                val opening = details.visibility != View.VISIBLE
                details.visibility = if (opening) View.VISIBLE else View.GONE
                arrow.rotation = if (opening) 180f else 0f
                announceState(opening)
            }
        }
        rows.addView(disclosure, LinearLayout.LayoutParams(-1, -2).apply {
            marginStart = dp(V12Sheet.INSET)
            marginEnd = dp(V12Sheet.INSET)
            topMargin = dp(12)
            bottomMargin = dp(8)
        })
        rows.addView(details)
        sectionRows = details
        rows.addView(v12Hairline(activity, palette))
        rows.addView(horizontalRow().apply {
            setPaddingRelative(0, dp(8), dp(V12Sheet.INSET), dp(12))
            addView(button(R.string.b46_site_info_done) { dialog.dismiss() }.apply {
                v12RoundedButton(palette, V12ButtonKind.PRIMARY)
                val check = V12IconDrawable(activity, V12Icon.CHECK, palette.onAccent, dp(18))
                check.setBounds(0, 0, check.intrinsicWidth, check.intrinsicHeight)
                setCompoundDrawablesRelative(check, null, null, null)
                compoundDrawablePadding = dp(8)
            })
        })
        rows.addView(v12Hairline(activity, palette))
    }

    /** B43: the v12 sheet: the 56 head (grabber on a phone, Close in a 44 slot) over the same sections. */
    private fun showV12(onDismiss: () -> Unit) {
        val panel = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            v12SheetBody(palette, wide)
        }
        panel.addView(V12SheetHead(activity, palette, activity.getString(R.string.b32_siteinfo_title),
            activity.getString(R.string.b32_siteinfo_close), grabber = !wide, onClose = { dialog.dismiss() }, closeTarget = 48))
        val visible = android.graphics.Rect().also(activity.window.decorView::getWindowVisibleDisplayFrame)
        val available = listOf(visible.height(), dp(activity.resources.configuration.screenHeightDp))
            .filter { it > 0 }.minOrNull() ?: activity.resources.displayMetrics.heightPixels
        // Phone frame shows the permission list nearly full height; leave space for the sheet head and feedback.
        val maximumHeight = if (wide) available * 2 / 3
            else (available - dp(V12Sheet.HEAD + 56)).coerceAtLeast(dp(V12Sheet.ROW))
        panel.addView(object : ScrollView(activity) {
            override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
                val allowed = MeasureSpec.getSize(heightMeasureSpec)
                val limit = if (MeasureSpec.getMode(heightMeasureSpec) == MeasureSpec.UNSPECIFIED) maximumHeight
                    else minOf(maximumHeight, allowed)
                super.onMeasure(widthMeasureSpec, MeasureSpec.makeMeasureSpec(limit, MeasureSpec.AT_MOST))
            }
        }.apply {
            isFillViewport = false
            addView(rows, ViewGroup.LayoutParams(-1, -2))
        }, LinearLayout.LayoutParams(-1, -2, 1f))
        feedback.setPaddingRelative(0, dp(4), dp(8), dp(4))
        feedback.addView(feedbackText, LinearLayout.LayoutParams(0, -2, 1f))
        feedback.addView(undo)
        panel.addView(feedback)
        dialog.setContentView(panel)
        dialog.setCanceledOnTouchOutside(true)
        dialog.v12SheetWindow(activity, wide, backend.privateMode)
        dialog.setOnDismissListener {
            child?.dismiss()
            child = null
            onDismiss()
        }
        dialog.show()
        dialog.v12SheetSize(activity, wide)
        showSections()
    }

    fun refreshConnection() {
        connection.removeAllViews()
        if (!v12) connection.addView(heading(R.string.b32_siteinfo_connection))
        val info = backend.securityInfo(origin)
        val status = when {
            origin == null -> R.string.b32_siteinfo_connection_unavailable
            info?.isException == true -> R.string.b32_siteinfo_certificate_exception
            info?.mixedModeActive == SecurityInformation.CONTENT_LOADED ||
                info?.mixedModePassive == SecurityInformation.CONTENT_LOADED -> R.string.b32_siteinfo_mixed_content
            origin.scheme == "http" || info?.isSecure == false -> R.string.b32_siteinfo_connection_insecure
            info?.isSecure == true -> R.string.b32_siteinfo_connection_secure
            else -> R.string.b32_siteinfo_connection_unverified
        }
        if (line) {
            val secure = status == R.string.b32_siteinfo_connection_secure && origin != null
            val words = if (secure) activity.getString(R.string.line_site_proved, origin?.host)
                else activity.getString(status)
            val next = if (secure) activity.getString(R.string.line_site_private) else null
            connection.addView(LineRows.row(activity, words, next,
                if (secure) Signs.drawable.line_icon_lock else Signs.drawable.line_icon_info))
        }
        val site = if (v12 && !line) v12SiteRow(status) else null
        if (!v12) connection.addView(text(status))
        if (info?.isSecure != true) return
        val certificate = info.certificate ?: return
        val details = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
            addView(text().apply {
                text = activity.getString(R.string.b32_siteinfo_issuer, certificate.issuerX500Principal.name)
            })
            addView(text().apply {
                text = activity.getString(R.string.b32_siteinfo_expires, DateFormat.getLongDateFormat(activity).format(certificate.notAfter))
            })
        }
        val action = button(R.string.b32_siteinfo_details)
        action.describeState(R.string.b32_siteinfo_collapsed)
        action.setOnClickListener {
            val expanded = details.visibility != View.VISIBLE
            details.visibility = if (expanded) View.VISIBLE else View.GONE
            action.describeState(if (expanded) R.string.b32_siteinfo_expanded else R.string.b32_siteinfo_collapsed)
        }
        if (site != null) {
            // B43: Details sits at the end of the site row, a quiet accent action with its chevron (frame v9-b11).
            val chevron = V12IconDrawable(activity, V12Icon.CHEVRON_RIGHT, palette.accentInk, dp(16))
            chevron.setBounds(0, 0, chevron.intrinsicWidth, chevron.intrinsicHeight)
            action.setCompoundDrawablesRelative(null, null, chevron, null)
            action.compoundDrawablePadding = dp(4)
            action.setPaddingRelative(dp(12), 0, dp(8), 0)
            (action.layoutParams as? ViewGroup.MarginLayoutParams)?.marginStart = 0
            site.addView(action, LinearLayout.LayoutParams(-2, -2))
            details.setPaddingRelative(dp(V12Sheet.INSET), 0, dp(V12Sheet.INSET), dp(8))
        } else connection.addView(action)
        connection.addView(details)
    }

    /** B43: the site row of frame v9-b11: the lock, the site, and the connection state in its status colour. */
    private fun v12SiteRow(status: Int): LinearLayout {
        val secure = status == R.string.b32_siteinfo_connection_secure
        val warning = status == R.string.b32_siteinfo_connection_insecure || status == R.string.b32_siteinfo_mixed_content ||
            status == R.string.b32_siteinfo_certificate_exception
        val ink = when {
            secure -> palette.success
            warning -> palette.danger
            else -> palette.muted
        }
        val row = horizontalRow().apply {
            minimumHeight = dp(V12Sheet.LIST_ROW + 8)
            setPaddingRelative(dp(V12Sheet.INSET), dp(8), dp(if (wide) V12Sheet.INSET else 8), dp(8))
        }
        val iconSize = if (wide) 36 else 24
        row.addView(ImageView(activity).apply {
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            scaleType = ImageView.ScaleType.CENTER
            if (wide) {
                background = GradientDrawable().apply {
                    setColor(palette.sunken)
                    cornerRadius = dp(10).toFloat()
                }
            }
            setImageDrawable(V12IconDrawable(activity, if (secure) V12Icon.LOCK else V12Icon.SITE,
                if (wide && secure) palette.accentInk else ink, dp(if (wide) 18 else V12Sheet.ROW_ICON + 2)))
        }, LinearLayout.LayoutParams(dp(iconSize), dp(iconSize)).apply { marginEnd = dp(12) })
        row.addView(LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            origin?.let {
                addView(TextView(activity).apply {
                    text = it.value.removePrefix("https://")
                    v12Text(palette.text, 16f, 600)
                    textDirection = View.TEXT_DIRECTION_LTR
                    maxLines = 2
                })
            }
            addView(TextView(activity).apply {
                setText(status)
                v12Text(if (wide && secure) palette.muted else ink, V12Sheet.ROW_DETAIL_SP + 1f)
            })
        }, LinearLayout.LayoutParams(0, -2, 1f))
        connection.addView(row)
        if (!wide) connection.addView(v12Hairline(activity, palette))
        return row
    }

    private fun showPermissions(site: BrowserOrigin) {
        val reset = button(R.string.b32_siteinfo_reset).apply { isEnabled = false }
        if (v12 && !line) {
            // B43: the heading with Reset permissions at its end, then the rows with their values (frame v9-b11).
            reset.v12Button(palette, V12ButtonKind.QUIET)
            reset.setPaddingRelative(dp(12), 0, dp(12), 0)
            sectionRows.addView(horizontalRow().apply {
                addView(heading(R.string.b32_siteinfo_permissions), LinearLayout.LayoutParams(0, -2, 1f))
                addView(reset, LinearLayout.LayoutParams(-2, -2).apply { marginEnd = dp(4) })
            })
        } else sectionRows.addView(heading(if (line) R.string.line_site_use else R.string.b32_siteinfo_permissions))
        sectionRows.addView(text(R.string.b32_siteinfo_capture_stop))
        val showNotices = line && !backend.privateMode
        val visiblePermissions = if (showNotices) siteInformationPermissions + SitePermission.NOTIFICATIONS else siteInformationPermissions
        visiblePermissions.forEach { permission ->
            if (!line && permission == SitePermission.POP_UPS) {
                if (v12) v12NotificationsRow() else {
                    sectionRows.addView(heading(SitePermission.NOTIFICATIONS.label, 16f))
                    sectionRows.addView(text(R.string.b32_siteinfo_notifications_unsupported))
                }
            }
            val control = PermissionSwitch(activity).apply {
                text = activity.getString(if (permission == SitePermission.NOTIFICATIONS) R.string.line_notice_while_open else permission.label)
                textOn = activity.getString(R.string.b32_siteinfo_on)
                showText = true
                minHeight = dp(48)
                switchPadding = dp(10)
                isEnabled = false
                if (line) {
                    showText = false
                    thumbDrawable = null
                    trackDrawable = null
                    switchPadding = dp(8)
                    background = null
                    minHeight = dp(58)
                    lineAppearance(LineTypes.row)
                    showValues(LineWords.quiet.of(activity),
                        activity.getDrawable(Signs.drawable.line_icon_next)!!.mutate().apply {
                            setTint(LineWords.quiet.of(activity))
                        }, dp(6))
                } else if (v12) v12Permission(this)
                describeState(R.string.b32_siteinfo_loading)
            }
            permissions[permission] = control
            if (v12 && !line) sectionRows.addView(v12PermissionRow(control)) else sectionRows.addView(control, ViewGroup.LayoutParams(-1, -2))
        }
        if (!v12 || line) sectionRows.addView(reset)
        fun load() = backend.permissionStates(site) { states ->
            if (!dialog.isShowing) return@permissionStates
            if (states == null) {
                announce(R.string.b32_siteinfo_permissions_unavailable)
                return@permissionStates
            }
            reset.isEnabled = true
            for ((permission, control) in permissions) {
                val state = states.getValue(permission)
                control.textOff = activity.getString(if (state == PermissionState.ON) R.string.b32_siteinfo_off else state.label)
                control.isChecked = state == PermissionState.ON
                control.describeState(state.label)
                control.isEnabled = true
            }
        }
        fun applyChange(changes: Map<SitePermission, PermissionState?>, success: Int) {
            reset.isEnabled = false
            permissions.values.forEach { it.isEnabled = false }
            backend.changePermissions(site, changes) { changed, reversal ->
                if (!dialog.isShowing) return@changePermissions
                announce(if (changed) success else R.string.b32_siteinfo_update_failed, reversal?.let {
                    { it(); load() }
                })
                load()
            }
        }
        fun change(changes: Map<SitePermission, PermissionState?>, success: Int) {
            if (changes.containsKey(SitePermission.AUTOPLAY) &&
                backend.autoplayChangeNeedsReload(site, changes[SitePermission.AUTOPLAY])) {
                if (line) {
                    confirm(R.string.b32_autoplay_reload_title, activity.getString(R.string.b32_autoplay_reload_message),
                        R.string.b32_autoplay_apply_reload) { applyChange(changes, success) }
                    return
                }
                showChild(V12AlertBuilder(activity).setTitle(R.string.b32_autoplay_reload_title)
                    .setMessage(R.string.b32_autoplay_reload_message)
                    .setNegativeButton(R.string.b32_siteinfo_cancel, null)
                    .setPositiveButton(R.string.b32_autoplay_apply_reload) { _, _ -> applyChange(changes, success) })
            } else applyChange(changes, success)
        }
        reset.setOnClickListener {
            val cleared = if (showNotices) resettableSitePermissions + SitePermission.NOTIFICATIONS else resettableSitePermissions
            change(cleared.associateWith { null }, R.string.b32_siteinfo_permissions_reset)
        }
        for ((permission, control) in permissions) {
            control.setOnClickListener {
                if (!backend.matches(site)) return@setOnClickListener
                val states = if (permission == SitePermission.NOTIFICATIONS) {
                    listOf(PermissionState.ASK, PermissionState.OFF)
                } else PermissionState.entries
                val names = states.map { activity.getString(it.label) }.toTypedArray()
                val current = control.visibleState
                if (line) {
                    val body = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
                    val sheet = LineSheet(activity, activity.getString(permission.label), body)
                    for (state in states) {
                        val check = if (state == current) activity.lineIcon(Signs.drawable.line_icon_check, 24) else null
                        body.addView(LineRows.row(activity, activity.getString(state.lineLabel), end = check, onTap = {
                            sheet.dismiss()
                            if (dialog.isShowing && backend.matches(site)) {
                                change(mapOf(permission to state), R.string.b32_siteinfo_permission_updated)
                            }
                        }).apply { isSelected = state == current })
                    }
                    showChild(sheet)
                    return@setOnClickListener
                }
                showChild(V12AlertBuilder(activity)
                    .setTitle(permission.label)
                    .setSingleChoiceItems(names, current?.ordinal ?: -1) { chooser, index ->
                        chooser.dismiss()
                        change(mapOf(permission to states[index]), R.string.b32_siteinfo_permission_updated)
                    }
                    .setNegativeButton(R.string.b32_siteinfo_cancel, null))
            }
        }
        load()
    }

    /**
     * B43: a permission reads as a row, the name on the left and its value with a chevron on the right ("Ask"); the
     * switch keeps its name, checked state, state description and the chooser it opens, but draws no thumb or track.
     */
    private fun v12Permission(control: PermissionSwitch) {
        control.showText = false
        control.thumbDrawable = null
        control.trackDrawable = null
        control.switchPadding = dp(8)
        // The press ink is a foreground: a Switch keeps its background's hotspot on the thumb, which v12 does not draw.
        control.background = null
        control.foreground = v12RowBackground(palette)
        control.v12Text(palette.text, V12Sheet.ROW_TITLE_SP)
        control.minHeight = dp(V12Sheet.LIST_ROW)
        control.setPaddingRelative(dp(V12Sheet.INSET), 0, dp(V12Sheet.INSET), 0)
        control.showValues(palette.muted, V12IconDrawable(activity, V12Icon.CHEVRON_DOWN, palette.muted, dp(16)), dp(4))
    }

    private fun v12PermissionRow(control: PermissionSwitch): View = LinearLayout(activity).apply {
        orientation = LinearLayout.VERTICAL
        addView(control, LinearLayout.LayoutParams(-1, -2))
        addView(v12Hairline(activity, palette))
    }

    private fun v12NotificationsRow() {
        sectionRows.addView(LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            addView(horizontalRow().apply {
                minimumHeight = dp(V12Sheet.ROW)
                setPaddingRelative(dp(V12Sheet.INSET), dp(4), dp(V12Sheet.INSET), dp(4))
                addView(TextView(activity).apply {
                    setText(SitePermission.NOTIFICATIONS.label)
                    v12Text(palette.muted, V12Sheet.ROW_TITLE_SP)
                    if (Build.VERSION.SDK_INT >= 28) isAccessibilityHeading = true
                }, LinearLayout.LayoutParams(0, -2, 1f))
                addView(TextView(activity).apply {
                    setText(R.string.b32_siteinfo_notifications_unsupported)
                    v12Text(palette.muted, 12f)
                })
            })
            addView(v12Hairline(activity, palette))
        })
    }

    private fun showData(site: BrowserOrigin) {
        sectionRows.addView(heading(if (line) R.string.line_site_keep else R.string.b32_siteinfo_site_data))
        val usage = text(R.string.b32_siteinfo_loading).apply { accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE }
        val status = text().apply {
            visibility = View.GONE
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        }
        fun refresh() {
            val previous = ++usageVersion
            backend.readSiteData(site) { totals ->
                if (dialog.isShowing && previous == usageVersion) usage.text = formatUsage(totals)
            }
        }
        sectionRows.addView(usage)
        sectionRows.addView(text().apply {
            text = activity.getString(R.string.b32_siteinfo_usage_scope, site.value, site.host)
        })
        val clear = button(R.string.b32_siteinfo_clear_for_site)
        clear.setOnClickListener {
            if (!backend.matches(site)) return@setOnClickListener
            fun clearConfirmed() {
                if (!dialog.isShowing || !backend.matches(site)) return
                clear.isEnabled = false
                status.visibility = View.GONE
                backend.clearSiteData(site) { completed ->
                    if (!dialog.isShowing) return@clearSiteData
                    status.setText(if (completed) R.string.b32_siteinfo_cleared else R.string.b32_siteinfo_clear_failed)
                    status.visibility = View.VISIBLE
                    clear.isEnabled = true
                    refresh()
                }
            }
            val message = activity.getString(R.string.b32_siteinfo_clear_message, site.host)
            if (line) confirm(R.string.b32_siteinfo_clear_for_site, message, R.string.b32_siteinfo_clear, ::clearConfirmed)
            else showChild(V12AlertBuilder(activity)
                .setTitle(R.string.b32_siteinfo_clear_for_site)
                .setMessage(message)
                .setNegativeButton(R.string.b32_siteinfo_cancel, null)
                .setPositiveButton(R.string.b32_siteinfo_clear) { _, _ -> clearConfirmed() })
        }
        sectionRows.addView(clear)
        sectionRows.addView(status)
        refresh()
    }

    private fun formatUsage(usage: SiteDataUsage?): CharSequence {
        val size = usage?.storageBytes?.let { Formatter.formatFileSize(activity, it) }
        val cookies = usage?.cookies?.let { activity.resources.getQuantityString(R.plurals.b32_siteinfo_cookies, it, it) }
        return when {
            size != null && cookies != null -> activity.getString(R.string.b32_siteinfo_usage, size, cookies)
            size != null -> activity.getString(R.string.b32_siteinfo_usage_size, size)
            cookies != null -> cookies
            else -> activity.getString(R.string.b32_siteinfo_usage_unavailable)
        }
    }

    private fun showTracking(site: BrowserOrigin) {
        if (line && backend.shield != null) {
            val total = backend.shield.counts.total
            val kept = activity.resources.getQuantityString(R.plurals.line_site_kept, total, total)
            sectionRows.addView(LineRows.row(activity, kept, onTap = {
                backend.shieldDetails(site)?.let(::showChild)
            }))
            return
        }
        sectionRows.addView(heading(R.string.b32_siteinfo_tracking))
        val mode = text()
        val action = button(R.string.b32_siteinfo_tracking_off)
        fun render() {
            val state = if (backend.trackingOff(site)) R.string.b32_siteinfo_off_for_site
            else when (backend.trackingMode()) {
                TrackingProtectionMode.STANDARD -> R.string.b32_siteinfo_standard
                TrackingProtectionMode.STRICT -> R.string.b32_siteinfo_strict
            }
            mode.setText(state)
            action.setText(if (backend.trackingOff(site)) R.string.b32_siteinfo_tracking_on else R.string.b32_siteinfo_tracking_off)
            action.describeState(state)
        }
        sectionRows.addView(mode)
        if (!backend.privateMode) {
            action.setOnClickListener {
                val reversal = backend.setTracking(site, !backend.trackingOff(site)) ?: return@setOnClickListener
                render()
                announce(R.string.b32_siteinfo_tracking_updated) { reversal(); render() }
            }
            sectionRows.addView(action)
        }
        render()
    }

    private fun showClaude(site: BrowserOrigin) {
        if (backend.privateMode || !backend.matches(site)) return
        val actions = ClaudeSiteAccessActions(backend.privateMode, site.value, claudeHost)
        if (line) {
            val name = activity.window.decorView.lineHost()?.assistant ?: return
            val label = activity.getString(R.string.line_site_access, name.displayName(activity, true))
            sectionRows.addView(activity.lineWords(label, LineTypes.section))
        } else sectionRows.addView(heading(R.string.b32_siteinfo_claude))
        val state = text(R.string.b32_siteinfo_loading)
        val duration = text()
        val revoke = button(R.string.b32_siteinfo_revoke)
        val approval = button(R.string.b32_siteinfo_phone_approval)
        val revoked = mutableSetOf<String>()
        var access: ClaudeSiteAccess? = null
        var revoking = false
        sectionRows.addView(state)
        sectionRows.addView(duration)
        sectionRows.addView(revoke)
        sectionRows.addView(approval)

        fun currentRow() = claudeSiteRow(backend.privateMode, access, Instant.now().epochSecond, revoked)
        fun render(loading: Boolean = false) {
            val row = currentRow() ?: return
            when (val visible = row.access) {
                ClaudeSiteAccess.NotOnList -> state.setText(R.string.b32_siteinfo_claude_not_listed)
                ClaudeSiteAccess.NeverAsk -> state.setText(R.string.b32_siteinfo_claude_never_ask)
                is ClaudeSiteAccess.Granted -> state.setText(when (visible.level) {
                    ClaudeSiteLevel.READ_ONLY -> R.string.b32_siteinfo_claude_read_only
                    ClaudeSiteLevel.EVERYDAY -> R.string.b32_siteinfo_claude_everyday
                })
                null -> state.setText(if (loading) R.string.b32_siteinfo_loading else R.string.b32_siteinfo_claude_unavailable)
            }
            val until = (row.access as? ClaudeSiteAccess.Granted)?.duration
            duration.visibility = if (until == null) View.GONE else View.VISIBLE
            duration.text = when (until) {
                null -> ""
                ClaudeGrantDuration.UntilRevoked -> activity.getString(R.string.b32_siteinfo_until_revoked)
                is ClaudeGrantDuration.Session -> {
                    val expiry = runCatching { Date.from(Instant.ofEpochSecond(until.expiresAtEpochSecond)) }.getOrNull()
                    if (expiry == null) activity.getString(R.string.b32_siteinfo_session)
                    else activity.getString(R.string.b32_siteinfo_session_expiry,
                        DateFormat.getDateFormat(activity).format(expiry), DateFormat.getTimeFormat(activity).format(expiry))
                }
            }
            revoke.visibility = if (row.revokeGrantId == null) View.GONE else View.VISIBLE
            approval.visibility = if (row.canOpenPhoneApproval) View.VISIBLE else View.GONE
            revoke.isEnabled = !revoking
            approval.isEnabled = !revoking
        }
        fun load() {
            if (!actions.isAvailable) return render()
            val request = ++claudeLookup
            render(loading = true)
            try {
                actions.read { result ->
                    activity.runOnUiThread {
                        if (dialog.isShowing && request == claudeLookup && backend.matches(site)) {
                            access = result
                            render()
                        }
                    }
                }
            } catch (_: Exception) {
                access = null
                render()
            }
        }
        revoke.setOnClickListener {
            val row = currentRow()
            val grantId = row?.revokeGrantId ?: return@setOnClickListener
            if (!actions.isAvailable || revoking || !backend.matches(site)) return@setOnClickListener
            revoking = true
            render()
            try {
                actions.revoke(row) { removed ->
                    activity.runOnUiThread {
                        if (!dialog.isShowing || !backend.matches(site) || !revoking) return@runOnUiThread
                        revoking = false
                        if (removed) {
                            revoked += grantId
                            announce(R.string.b32_siteinfo_claude_revoked)
                            load()
                        } else {
                            announce(R.string.b32_siteinfo_claude_revoke_failed)
                            render()
                        }
                    }
                }
            } catch (_: Exception) {
                revoking = false
                announce(R.string.b32_siteinfo_claude_revoke_failed)
                render()
            }
        }
        approval.setOnClickListener {
            val row = currentRow()
            if (!actions.isAvailable || !backend.matches(site) || row?.canOpenPhoneApproval != true) return@setOnClickListener
            try {
                actions.openPhoneApproval(row)
                dialog.dismiss()
            } catch (_: Exception) {
                announce(R.string.b32_siteinfo_claude_unavailable)
            }
        }
        load()
    }

    private val PermissionState.lineLabel: Int
        get() = when (this) {
            PermissionState.ASK -> R.string.line_site_ask
            PermissionState.ON -> R.string.line_site_allowed
            PermissionState.OFF -> R.string.line_site_never
        }

    private fun confirm(title: Int, message: String, accept: Int, action: () -> Unit) {
        lateinit var next: LineSheet
        val ok = LineButtons.button(activity, activity.getString(accept)) {
            next.dismiss()
            if (dialog.isShowing && origin != null && backend.matches(origin)) action()
        }
        val cancel = LineButtons.button(activity, activity.getString(R.string.b32_siteinfo_cancel),
            LineButtons.Style.SECOND) { next.dismiss() }
        next = LineSheet(activity, activity.getString(title), activity.lineWords(message, LineTypes.read),
            footer = LineButtons.pair(activity, ok, cancel))
        showChild(next)
    }

    private fun showChild(builder: AlertDialog.Builder) {
        if (dialog.isShowing) showChild(builder.create())
    }

    private fun showChild(next: Dialog) {
        if (!dialog.isShowing) return
        child?.dismiss()
        if (backend.privateMode) next.window?.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        child = next
        next.setOnDismissListener { if (child === next) child = null }
        next.show()
    }

    private fun announce(label: Int, reversal: (() -> Unit)? = null) {
        note?.let {
            it.show(activity.getString(label), reversal?.let { activity.getString(R.string.b32_siteinfo_undo) }, reversal)
            return
        }
        feedbackText.setText(label)
        feedback.visibility = View.VISIBLE
        undo.visibility = if (reversal == null) View.GONE else View.VISIBLE
        undo.setOnClickListener {
            reversal?.invoke()
            feedback.visibility = View.GONE
        }
    }

    private fun heading(label: Int, size: Float = 18f) = text(label).apply {
        if (line) {
            lineAppearance(LineTypes.section)
            setPaddingRelative(0, dp(14), 0, dp(6))
        } else if (v12) {
            // B43: a v12 group heading, 12/600 capitals in the muted ink at the 16 inset.
            v12Text(palette.muted, V12Sheet.HEADING_SP, 600)
            isAllCaps = true
            letterSpacing = V12Sheet.HEADING_TRACKING
            setPaddingRelative(dp(V12Sheet.INSET), dp(14), dp(V12Sheet.INSET), dp(6))
        } else {
            textSize = size
            setTypeface(typeface, Typeface.BOLD)
            setPadding(0, dp(12), 0, dp(4))
        }
        if (Build.VERSION.SDK_INT >= 28) isAccessibilityHeading = true
    }

    private fun text(label: Int? = null) = TextView(activity).apply {
        textSize = 16f
        label?.let(::setText)
        setPadding(0, dp(4), 0, dp(4))
        if (line) lineAppearance(LineTypes.second, LineWords.quiet)
        else if (v12) {
            v12Text(palette.muted, V12Sheet.ROW_DETAIL_SP + 1f)
            setPaddingRelative(dp(V12Sheet.INSET), dp(4), dp(V12Sheet.INSET), dp(4))
        }
    }

    private fun horizontalRow() = LinearLayout(activity).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
    }

    private fun button(label: Int, action: (() -> Unit)? = null) = Button(activity).apply {
        setText(label)
        isAllCaps = false
        minHeight = dp(48)
        minimumHeight = dp(48)
        minWidth = dp(48)
        action?.let { setOnClickListener { _ -> it() } }
        if (line) {
            background = activity.lineShape(LineFill.tint, 24)
            lineAppearance(LineTypes.smallButton)
            setPaddingRelative(dp(16), dp(10), dp(16), dp(10))
            layoutParams = LinearLayout.LayoutParams(-2, -2).apply { topMargin = dp(4); bottomMargin = dp(4) }
        } else if (v12) {
            // B43: an outlined v12 button at the 16 inset; Details, Reset and Undo turn quiet where they are placed.
            v12Button(palette, if (label == R.string.b32_siteinfo_undo || label == R.string.b32_siteinfo_details)
                V12ButtonKind.QUIET else V12ButtonKind.OUTLINED)
            layoutParams = LinearLayout.LayoutParams(-2, -2).apply {
                marginStart = dp(V12Sheet.INSET)
                topMargin = dp(4)
                bottomMargin = dp(4)
            }
        }
    }

    private fun View.describeState(label: Int) {
        val value = activity.getString(label)
        if (this is PermissionSwitch) {
            visibleState = PermissionState.entries.firstOrNull { it.label == label }
            showValue(if (line) visibleState?.let { activity.getString(it.lineLabel) } ?: value else value)
        }
        if (Build.VERSION.SDK_INT >= 30) stateDescription = value
        else if (this is TextView) contentDescription = activity.getString(R.string.b32_siteinfo_accessible_state, text, value)
    }

    private fun dp(value: Int): Int = (value * activity.resources.displayMetrics.density + 0.5f).toInt()

    /** The switch opens all three states. Its checked position reflects the selected state. */
    private class PermissionSwitch(activity: Activity) : Switch(activity) {
        var visibleState: PermissionState? = null
        // B43: in the v12 look the switch draws its value and a chevron where its thumb was ("Ask ▾").
        private var valuePaint: Paint? = null
        private var chevron: Drawable? = null
        private var gap = 0
        private var shownValue: String? = null

        fun showValues(color: Int, chevron: Drawable, gap: Int) {
            valuePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                this.color = color
                textSize = this@PermissionSwitch.textSize
                typeface = this@PermissionSwitch.typeface
            }
            this.chevron = chevron.apply { setBounds(0, 0, intrinsicWidth, intrinsicHeight) }
            this.gap = gap
        }

        fun showValue(value: String) {
            val paint = valuePaint ?: return
            shownValue = value
            switchMinWidth = paint.measureText(value).toInt() + gap + (chevron?.intrinsicWidth ?: 0)
            requestLayout()
            invalidate()
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            val paint = valuePaint ?: return
            val value = shownValue ?: return
            val icon = chevron ?: return
            val rtl = layoutDirection == LAYOUT_DIRECTION_RTL
            val textWidth = paint.measureText(value)
            val middle = height / 2f
            val baseline = middle - (paint.descent() + paint.ascent()) / 2f
            val iconTop = (middle - icon.intrinsicHeight / 2f).toInt()
            if (rtl) {
                val start = paddingLeft
                icon.setBounds(start, iconTop, start + icon.intrinsicWidth, iconTop + icon.intrinsicHeight)
                canvas.drawText(value, start + icon.intrinsicWidth + gap.toFloat(), baseline, paint)
            } else {
                val end = width - paddingRight
                icon.setBounds(end - icon.intrinsicWidth, iconTop, end, iconTop + icon.intrinsicHeight)
                canvas.drawText(value, end - icon.intrinsicWidth - gap - textWidth, baseline, paint)
            }
            icon.draw(canvas)
        }
        override fun toggle() {}
    }
}
