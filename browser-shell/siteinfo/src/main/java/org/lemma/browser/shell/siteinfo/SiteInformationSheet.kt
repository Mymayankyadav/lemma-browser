// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.siteinfo

import android.app.Activity
import android.app.AlertDialog
import android.app.Dialog
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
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
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Switch
import android.widget.TextView
import org.lemma.browser.shell.R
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
    val dialog = Dialog(activity)
    private var child: AlertDialog? = null
    private val rows = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
    private val permissions = mutableMapOf<SitePermission, PermissionSwitch>()
    private val connection = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
    private val feedback = horizontalRow().apply { visibility = View.GONE }
    private val feedbackText = text().apply { accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE }
    private val undo = button(R.string.b32_siteinfo_undo)
    private var usageVersion = 0
    private var claudeLookup = 0

    fun show(onDismiss: () -> Unit) {
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE)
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
        rows.addView(connection)
        refreshConnection()
        origin?.let {
            showPermissions(it)
            showData(it)
            showTracking(it)
            if (!backend.privateMode) showClaude(it)
        }
    }

    fun refreshConnection() {
        connection.removeAllViews()
        connection.addView(heading(R.string.b32_siteinfo_connection))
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
        connection.addView(text(status))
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
        connection.addView(action)
        connection.addView(details)
    }

    private fun showPermissions(site: BrowserOrigin) {
        rows.addView(heading(R.string.b32_siteinfo_permissions))
        rows.addView(text(R.string.b32_siteinfo_capture_stop))
        siteInformationPermissions.forEach { permission ->
            if (permission == SitePermission.POP_UPS) {
                rows.addView(heading(SitePermission.NOTIFICATIONS.label, 16f))
                rows.addView(text(R.string.b32_siteinfo_notifications_unsupported))
            }
            val control = PermissionSwitch(activity).apply {
                text = activity.getString(permission.label)
                textOn = activity.getString(R.string.b32_siteinfo_on)
                showText = true
                minHeight = dp(48)
                switchPadding = dp(10)
                isEnabled = false
                describeState(R.string.b32_siteinfo_loading)
            }
            permissions[permission] = control
            rows.addView(control, ViewGroup.LayoutParams(-1, -2))
        }
        val reset = button(R.string.b32_siteinfo_reset).apply { isEnabled = false }
        rows.addView(reset)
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
                showChild(AlertDialog.Builder(activity).setTitle(R.string.b32_autoplay_reload_title)
                    .setMessage(R.string.b32_autoplay_reload_message)
                    .setNegativeButton(R.string.b32_siteinfo_cancel, null)
                    .setPositiveButton(R.string.b32_autoplay_apply_reload) { _, _ -> applyChange(changes, success) })
            } else applyChange(changes, success)
        }
        reset.setOnClickListener {
            change(resettableSitePermissions.associateWith { null }, R.string.b32_siteinfo_permissions_reset)
        }
        for ((permission, control) in permissions) {
            control.setOnClickListener {
                if (!backend.matches(site)) return@setOnClickListener
                val states = PermissionState.entries
                val names = states.map { activity.getString(it.label) }.toTypedArray()
                val current = control.visibleState
                showChild(AlertDialog.Builder(activity)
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

    private fun showData(site: BrowserOrigin) {
        rows.addView(heading(R.string.b32_siteinfo_site_data))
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
        rows.addView(usage)
        rows.addView(text().apply {
            text = activity.getString(R.string.b32_siteinfo_usage_scope, site.value, site.host)
        })
        val clear = button(R.string.b32_siteinfo_clear_for_site)
        clear.setOnClickListener {
            if (!backend.matches(site)) return@setOnClickListener
            val confirmation = AlertDialog.Builder(activity)
                .setTitle(R.string.b32_siteinfo_clear_for_site)
                .setMessage(activity.getString(R.string.b32_siteinfo_clear_message, site.host))
                .setNegativeButton(R.string.b32_siteinfo_cancel, null)
                .setPositiveButton(R.string.b32_siteinfo_clear) { _, _ ->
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
            showChild(confirmation)
        }
        rows.addView(clear)
        rows.addView(status)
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
        rows.addView(heading(R.string.b32_siteinfo_tracking))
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
        rows.addView(mode)
        if (!backend.privateMode) {
            action.setOnClickListener {
                val reversal = backend.setTracking(site, !backend.trackingOff(site)) ?: return@setOnClickListener
                render()
                announce(R.string.b32_siteinfo_tracking_updated) { reversal(); render() }
            }
            rows.addView(action)
        }
        render()
    }

    private fun showClaude(site: BrowserOrigin) {
        if (backend.privateMode || !backend.matches(site)) return
        val actions = ClaudeSiteAccessActions(backend.privateMode, site.value, claudeHost)
        rows.addView(heading(R.string.b32_siteinfo_claude))
        val state = text(R.string.b32_siteinfo_loading)
        val duration = text()
        val revoke = button(R.string.b32_siteinfo_revoke)
        val approval = button(R.string.b32_siteinfo_phone_approval)
        val revoked = mutableSetOf<String>()
        var access: ClaudeSiteAccess? = null
        var revoking = false
        rows.addView(state)
        rows.addView(duration)
        rows.addView(revoke)
        rows.addView(approval)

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

    private fun showChild(builder: AlertDialog.Builder) {
        if (!dialog.isShowing) return
        child?.dismiss()
        val next = builder.create()
        if (backend.privateMode) next.window?.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        child = next
        next.setOnDismissListener { if (child === next) child = null }
        next.show()
    }

    private fun announce(label: Int, reversal: (() -> Unit)? = null) {
        feedbackText.setText(label)
        feedback.visibility = View.VISIBLE
        undo.visibility = if (reversal == null) View.GONE else View.VISIBLE
        undo.setOnClickListener {
            reversal?.invoke()
            feedback.visibility = View.GONE
        }
    }

    private fun heading(label: Int, size: Float = 18f) = text(label).apply {
        textSize = size
        setTypeface(typeface, Typeface.BOLD)
        setPadding(0, dp(12), 0, dp(4))
        if (Build.VERSION.SDK_INT >= 28) isAccessibilityHeading = true
    }

    private fun text(label: Int? = null) = TextView(activity).apply {
        textSize = 16f
        label?.let(::setText)
        setPadding(0, dp(4), 0, dp(4))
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
    }

    private fun View.describeState(label: Int) {
        val value = activity.getString(label)
        if (this is PermissionSwitch) visibleState = PermissionState.entries.firstOrNull { it.label == label }
        if (Build.VERSION.SDK_INT >= 30) stateDescription = value
        else if (this is TextView) contentDescription = activity.getString(R.string.b32_siteinfo_accessible_state, text, value)
    }

    private fun dp(value: Int): Int = (value * activity.resources.displayMetrics.density + 0.5f).toInt()

    /** The switch opens all three states. Its checked position reflects the selected state. */
    private class PermissionSwitch(activity: Activity) : Switch(activity) {
        var visibleState: PermissionState? = null
        override fun toggle() {}
    }
}
