// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.chrome

import android.app.Activity
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.LinearLayout
import android.widget.ScrollView
import org.lemma.browser.approvals.look.LineButtons
import org.lemma.browser.approvals.look.LineFill
import org.lemma.browser.approvals.look.LineType
import org.lemma.browser.approvals.look.LineWords
import org.lemma.browser.approvals.look.lineDp
import org.lemma.browser.approvals.look.lineIcon
import org.lemma.browser.approvals.look.lineLarge
import org.lemma.browser.approvals.look.lineShape
import org.lemma.browser.approvals.look.lineWords
import org.lemma.browser.core.R as Signs
import org.lemma.browser.shell.R
import org.lemma.browser.shell.webAddress
import org.mozilla.geckoview.WebRequestError

/** A single typo in a previously visited HTTPS hostname. Never suggest its path, query or credentials. */
internal fun nearbyHost(address: String?, history: List<String>): String? {
    val wanted = address?.let(::webAddress)?.host?.lowercase()?.takeIf { it.length in 5..253 } ?: return null
    return history.asSequence().mapNotNull(::webAddress)
        .filter { it.scheme.equals("https", true) && it.port in listOf(-1, 443) }
        .map { it.host.lowercase() }.firstOrNull { name ->
            if (name == wanted || name.length !in 5..253 || kotlin.math.abs(wanted.length - name.length) > 1 ||
                name.substringAfterLast('.') != wanted.substringAfterLast('.')) return@firstOrNull false
            val at = name.commonPrefixWith(wanted).length
            when {
                wanted.length > name.length -> wanted.drop(at + 1) == name.drop(at)
                name.length > wanted.length -> name.drop(at + 1) == wanted.drop(at)
                else -> name.drop(at + 1) == wanted.drop(at + 1) ||
                    at + 1 < name.length && name[at] == wanted[at + 1] && name[at + 1] == wanted[at] &&
                    name.drop(at + 2) == wanted.drop(at + 2)
            }
        }
}

internal enum class LineRecovery(val words: Int) {
    BACK(R.string.line_back_page), RETRY(R.string.line_retry), NOW(R.string.line_try_now),
    EDIT(R.string.line_edit_address), SEARCH(R.string.line_search_instead), VISIT(R.string.line_go_there),
    OPEN(R.string.line_reopen), CLOSE(R.string.line_close_it), RETURN(R.string.line_return),
    SAVED(R.string.line_read_saved),
}

internal data class LineError(
    val sign: Int, val title: Int, val words: Int, val first: LineRecovery, val second: LineRecovery? = null,
)

internal fun BrowserFailure.lineError(personal: Boolean): LineError = when {
    crashed -> LineError(Signs.drawable.line_sign_page_stopped, R.string.line_stopped,
        if (memory) R.string.line_no_memory else R.string.line_lost, LineRecovery.OPEN, LineRecovery.CLOSE)
    type == BrowserError.RULE -> LineError(Signs.drawable.line_sign_rule, R.string.line_rule, R.string.line_rule_detail,
        LineRecovery.BACK)
    type == BrowserError.CERTIFICATE -> LineError(Signs.drawable.line_sign_not_proved, R.string.line_certificate,
        R.string.line_certificate_detail, LineRecovery.BACK, LineRecovery.RETRY)
    type == BrowserError.SAFE_BROWSING -> {
        val (title, detail) = when (code) {
            WebRequestError.ERROR_SAFEBROWSING_PHISHING_URI -> R.string.line_phishing to R.string.line_phishing_detail
            WebRequestError.ERROR_SAFEBROWSING_UNWANTED_URI -> R.string.line_unwanted to R.string.line_unwanted_detail
            else -> R.string.line_harm to R.string.line_harm_detail
        }
        LineError(Signs.drawable.line_sign_danger, title, detail, LineRecovery.RETURN)
    }
    type == BrowserError.OFFLINE -> LineError(Signs.drawable.line_sign_no_connection, R.string.line_offline,
        R.string.line_offline_detail, LineRecovery.NOW, if (personal) LineRecovery.SAVED else null)
    type == BrowserError.DNS && personal && nearby != null -> LineError(Signs.drawable.line_sign_no_such_name,
        R.string.line_name_error, R.string.line_known_host, LineRecovery.VISIT, LineRecovery.SEARCH)
    type == BrowserError.DNS -> LineError(Signs.drawable.line_sign_no_such_name,
        R.string.line_name_error, R.string.line_unknown_host, LineRecovery.EDIT, LineRecovery.SEARCH)
    code == WebRequestError.ERROR_NET_TIMEOUT -> LineError(Signs.drawable.line_sign_too_slow,
        R.string.line_too_slow, R.string.line_too_slow_detail, LineRecovery.RETRY, LineRecovery.BACK)
    else -> LineError(Signs.drawable.line_sign_failed, R.string.line_network, R.string.line_network_detail,
        LineRecovery.RETRY, LineRecovery.BACK)
}

internal fun lineErrorPage(activity: Activity, failure: BrowserFailure, personal: Boolean,
    action: (LineRecovery) -> Unit,
): View = with(activity) {
    val error = failure.lineError(personal)
    val danger = failure.type == BrowserError.SAFE_BROWSING
    val title = getString(error.title)
    val host = failure.address?.let(::webAddress)?.host ?: getString(R.string.line_site)
    val message = getString(error.words, host, failure.nearby.orEmpty())
    val column = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        gravity = if (danger) Gravity.BOTTOM else Gravity.CENTER_VERTICAL
        val side = lineDp(24)
        setPadding(side, lineDp(16), side, lineDp(if (danger) 26 else 68))
    }
    fun add(view: View, gap: Int, width: Int = MATCH_PARENT, height: Int = WRAP_CONTENT) {
        column.addView(view, LinearLayout.LayoutParams(width, height).apply { topMargin = lineDp(gap) })
    }
    add(lineIcon(error.sign, 81, null), 0, lineDp(if (danger) 120 else 225), lineDp(if (danger) 120 else 81))
    add(lineWords(title, if (danger) LineType(38f, 43f, 640, -.57f) else LineType(30f, 34f, 640, -.45f),
        if (danger) LineWords.white else LineWords.words, balanced = true).apply {
        id = R.id.browser_error_title
        if (android.os.Build.VERSION.SDK_INT >= 28) isAccessibilityHeading = true
    }, if (danger) 18 else 20)
    add(lineWords(message, if (danger) LineType(20f, 27f) else LineType(18f, 24f, 460),
        if (danger) LineWords.white else LineWords.quiet).apply { id = R.id.browser_error_reason }, if (danger) 10 else 8)
    val first = if (danger) lineWords(getString(error.first.words), LineType(20f, 21f, 620), LineWords.onGold).apply {
        background = lineShape(LineFill.marigold, 28)
        gravity = Gravity.CENTER
        minimumHeight = lineDp(56)
        setOnClickListener { action(error.first) }
    } else LineButtons.button(this, getString(error.first.words)) { action(error.first) }
    first.id = R.id.browser_error_action
    val second = error.second?.let { choice ->
        LineButtons.button(this, getString(choice.words), LineButtons.Style.SECOND) { action(choice) }
            .apply { id = R.id.browser_error_details }
    }
    val stack = lineLarge || resources.configuration.screenWidthDp < 390 || danger
    val buttons = LinearLayout(this).apply {
        if (stack) orientation = LinearLayout.VERTICAL
        val width = if (stack) MATCH_PARENT else WRAP_CONTENT
        addView(first, width, WRAP_CONTENT)
        if (second != null) addView(second, LinearLayout.LayoutParams(width, WRAP_CONTENT).apply {
            if (stack) topMargin = lineDp(10) else marginStart = lineDp(10)
        })
    }
    add(buttons, if (danger) 26 else 20)
    ScrollView(this).apply {
        id = R.id.browser_error_page
        isFillViewport = true
        setBackgroundColor((if (danger) LineFill.hibiscus else LineFill.ground).of(context))
        addView(column, MATCH_PARENT, WRAP_CONTENT)
    }
}
