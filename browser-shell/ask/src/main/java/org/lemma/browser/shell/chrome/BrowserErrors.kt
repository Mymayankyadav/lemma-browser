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
import org.lemma.browser.shell.omnibox.BrowserChromePreferences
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
            error.code == WebRequestError.ERROR_OFFLINE || offline -> OFFLINE
            error.code == WebRequestError.ERROR_UNKNOWN_HOST || error.code == WebRequestError.ERROR_UNKNOWN_PROXY_HOST -> DNS
            else -> NETWORK
        }
    }
}

internal data class BrowserFailure @JvmOverloads constructor(
    val type: BrowserError,
    val address: String?,
    val code: Int? = null,
    val reason: String? = null,
    val crashed: Boolean = false,
    val memory: Boolean = false,
    val nearby: String? = null,
    val missing: Boolean = false,
    val certificate: CertificateFacts? = null,
) {
    fun titleResource(v12: Boolean): Int = when {
        v12 && crashed -> R.string.b47h_crashed_title
        v12 && type == BrowserError.NETWORK && code == WebRequestError.ERROR_NET_TIMEOUT -> R.string.b47h_timeout_title
        else -> type.title
    }

    fun messageResource(v12: Boolean): Int = when {
        v12 && crashed -> R.string.b47h_crashed_detail
        v12 && type == BrowserError.NETWORK && code == WebRequestError.ERROR_NET_TIMEOUT -> R.string.b47h_timeout_detail
        else -> type.message
    }
}

internal fun browserErrorPage(
    activity: Activity,
    failure: BrowserFailure,
    v12: Boolean = BrowserChromePreferences(activity).v12Look,
    primaryAction: () -> Unit,
): View =
    ScrollView(activity).apply {
        id = R.id.browser_error_page
        isFillViewport = true
        val colors = ChromeColors(activity)
        // B43 (#84): with the v12 look the page takes the v12 tokens and its two buttons are v12 buttons,
        // not grey platform buttons. Ids, actions and TalkBack states are the same in both looks.
        val palette = V12Tokens.palette(activity).takeIf { v12 }
        setBackgroundColor(palette?.page ?: colors.surface)
        addView(object : LinearLayout(activity) {
            override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
                val width = if (v12 && MeasureSpec.getMode(widthMeasureSpec) != MeasureSpec.UNSPECIFIED)
                    MeasureSpec.makeMeasureSpec(minOf(MeasureSpec.getSize(widthMeasureSpec), activity.v12Px(560)), MeasureSpec.EXACTLY)
                else widthMeasureSpec
                super.onMeasure(width, heightMeasureSpec)
            }
        }.apply {
            orientation = LinearLayout.VERTICAL
            gravity = android.view.Gravity.CENTER_VERTICAL
            setPadding(dp(24), dp(24), dp(24), dp(24))
            addView(TextView(activity).apply {
                id = R.id.browser_error_title
                setText(failure.titleResource(v12))
                setTextColor(colors.ink)
                textSize = 26f
                palette?.let { v12Text(it.text, V12_ERROR_TITLE_SP, 600) }
                if (android.os.Build.VERSION.SDK_INT >= 28) isAccessibilityHeading = true
            }, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
            addView(TextView(activity).apply {
                setText(failure.messageResource(v12))
                setTextColor(colors.secondary)
                textSize = 16f
                palette?.let { v12Text(it.muted, V12_ERROR_MESSAGE_SP) }
                setPadding(0, dp(12), 0, dp(12))
            }, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
            addView(Button(activity).apply {
                id = R.id.browser_error_action
                setText(failure.type.action)
                isAllCaps = false
                minimumHeight = dp(48)
                palette?.let { v12Button(it, V12ButtonKind.PRIMARY) }
                setOnClickListener { primaryAction() }
            }, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
            val details = TextView(activity).apply {
                id = R.id.browser_error_reason
                val host = failure.address?.let(::browserDisplayAddress)?.first
                text = listOfNotNull(host, failure.reason,
                    failure.code?.let { activity.getString(R.string.browser_gecko_error, it) })
                    .ifEmpty { listOf(activity.getString(if (v12) failure.messageResource(true) else R.string.browser_rule_detail)) }
                    .joinToString("\n")
                setTextColor(colors.secondary)
                textSize = 14f
                palette?.let { v12Text(it.muted, 14f) }
                visibility = View.GONE
                setPadding(0, dp(8), 0, dp(12))
            }
            addView(Button(activity).apply {
                id = R.id.browser_error_details
                setText(R.string.browser_details)
                isAllCaps = false
                minimumHeight = dp(48)
                palette?.let { v12Button(it, V12ButtonKind.OUTLINED) }
                if (android.os.Build.VERSION.SDK_INT >= 30) stateDescription = activity.getString(R.string.browser_collapsed)
                setOnClickListener {
                    val expanded = details.visibility != View.VISIBLE
                    details.visibility = if (expanded) View.VISIBLE else View.GONE
                    if (android.os.Build.VERSION.SDK_INT >= 30) {
                        stateDescription = activity.getString(if (expanded) R.string.browser_expanded else R.string.browser_collapsed)
                    }
                }
            }, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { if (palette != null) topMargin = dp(8) })
            addView(details, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        }, android.widget.FrameLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply {
            if (v12) gravity = android.view.Gravity.CENTER_HORIZONTAL
        })
    }

/** B43: the v12 error page type (title 24/600, message 15 muted). */
internal const val V12_ERROR_TITLE_SP = 24f
internal const val V12_ERROR_MESSAGE_SP = 15f

/**
 * B43 (#82): the v12 focus bar names an error page by its failure ("You're offline"), never by the
 * "Loading page" title the tab kept while the load failed.
 */
internal fun v12FocusTitle(failureTitle: String?, pageTitle: String?): String? = failureTitle ?: pageTitle

/**
 * B43: the v12 focus bar title (frames native-search-results and v9-b01): an error page's failure first, then
 * "Search results" on the search engine's results, then the page title, the host, or "New tab".
 */
internal fun v12FocusBarTitle(
    title: String?,
    searchTerms: String?,
    host: String?,
    failed: Boolean,
    searchResults: String,
    newTab: String,
    placeholder: String? = null,
): String = when {
    failed && !title.isNullOrBlank() -> title
    searchTerms != null -> searchResults
    // A page that never committed (a download, a blocked hand-off) keeps the tab's "Loading page" placeholder; the
    // frames never show it, so the host stands in.
    else -> title?.takeIf { it.isNotBlank() && it != placeholder } ?: host ?: newTab
}
