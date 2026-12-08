// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.chrome

import android.app.Activity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import org.lemma.browser.shell.R
import org.mozilla.geckoview.WebRequestError

internal enum class BrowserError(
    val title: Int,
    val message: Int,
    val action: Int,
) {
    OFFLINE(R.string.browser_error_offline, R.string.browser_offline_detail, R.string.browser_try_again),
    DNS(R.string.browser_error_dns, R.string.browser_dns_detail, R.string.browser_try_again),
    CERTIFICATE(R.string.browser_error_certificate, R.string.browser_certificate_detail, R.string.browser_site_info),
    RULE(R.string.browser_error_rule, R.string.browser_rule_detail, R.string.browser_back),
    SAFE_BROWSING(R.string.browser_error_safe_browsing, R.string.browser_safe_browsing_detail, R.string.browser_back),
    NETWORK(R.string.browser_error_network, R.string.browser_network_detail, R.string.browser_try_again);

    companion object {
        fun fromGecko(error: WebRequestError, offline: Boolean): BrowserError = when {
            error.category == WebRequestError.ERROR_CATEGORY_SAFEBROWSING -> SAFE_BROWSING
            error.category == WebRequestError.ERROR_CATEGORY_SECURITY -> CERTIFICATE
            error.code == WebRequestError.ERROR_PORT_BLOCKED -> RULE
            error.code == WebRequestError.ERROR_OFFLINE || offline -> OFFLINE
            error.code == WebRequestError.ERROR_UNKNOWN_HOST || error.code == WebRequestError.ERROR_UNKNOWN_PROXY_HOST -> DNS
            else -> NETWORK
        }
    }
}

internal data class BrowserFailure(
    val type: BrowserError,
    val address: String?,
    val code: Int? = null,
)

internal fun browserErrorPage(activity: Activity, failure: BrowserFailure, primaryAction: () -> Unit): View =
    ScrollView(activity).apply {
        id = R.id.browser_error_page
        isFillViewport = true
        val colors = ChromeColors(activity)
        setBackgroundColor(colors.surface)
        addView(LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            gravity = android.view.Gravity.CENTER_VERTICAL
            setPadding(dp(24), dp(24), dp(24), dp(24))
            addView(TextView(activity).apply {
                id = R.id.browser_error_title
                setText(failure.type.title)
                setTextColor(colors.ink)
                textSize = 26f
                if (android.os.Build.VERSION.SDK_INT >= 28) isAccessibilityHeading = true
            }, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
            addView(TextView(activity).apply {
                setText(failure.type.message)
                setTextColor(colors.secondary)
                textSize = 16f
                setPadding(0, dp(12), 0, dp(12))
            }, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
            addView(Button(activity).apply {
                id = R.id.browser_error_action
                setText(failure.type.action)
                isAllCaps = false
                minimumHeight = dp(48)
                setOnClickListener { primaryAction() }
            }, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
            val details = TextView(activity).apply {
                id = R.id.browser_error_reason
                val host = failure.address?.let(::browserDisplayAddress)?.first
                text = listOfNotNull(host, failure.code?.let { activity.getString(R.string.browser_gecko_error, it) })
                    .ifEmpty { listOf(activity.getString(R.string.browser_rule_detail)) }
                    .joinToString("\n")
                setTextColor(colors.secondary)
                textSize = 14f
                visibility = View.GONE
                setPadding(0, dp(8), 0, dp(12))
            }
            addView(Button(activity).apply {
                id = R.id.browser_error_details
                setText(R.string.browser_details)
                isAllCaps = false
                minimumHeight = dp(48)
                if (android.os.Build.VERSION.SDK_INT >= 30) stateDescription = activity.getString(R.string.browser_collapsed)
                setOnClickListener {
                    val expanded = details.visibility != View.VISIBLE
                    details.visibility = if (expanded) View.VISIBLE else View.GONE
                    if (android.os.Build.VERSION.SDK_INT >= 30) {
                        stateDescription = activity.getString(if (expanded) R.string.browser_expanded else R.string.browser_collapsed)
                    }
                }
            }, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
            addView(details, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        }, android.widget.FrameLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
    }
