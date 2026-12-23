// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.features

import org.lemma.browser.shell.chrome.V12AlertBuilder
import android.app.Activity
import android.app.AlertDialog
import android.content.ActivityNotFoundException
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.widget.Toast
import org.lemma.browser.shell.R
import org.lemma.browser.shell.omnibox.BrowserChromePreferences
import org.mozilla.geckoview.AllowOrDeny
import org.mozilla.geckoview.GeckoResult
import org.mozilla.geckoview.GeckoSession.NavigationDelegate.LoadRequest

internal class AppLinks(private val activity: Activity, private val owner: OwnerInteraction) {
    fun decide(load: LoadRequest): GeckoResult<AllowOrDeny>? {
        val uri = Uri.parse(load.uri)
        val web = isHttpScheme(uri.scheme)
        val fallback = if (web) AllowOrDeny.ALLOW else AllowOrDeny.DENY
        if (uri.scheme == "about" && load.uri == "about:blank") return null
        if (uri.scheme in setOf("blob", "data") && !load.isDirectNavigation) return null
        if (!load.hasUserGesture || load.isRedirect || load.isDirectNavigation) {
            return if (web) null else GeckoResult.fromValue(fallback)
        }

        val destinationUri = (if (web) uri else externalTarget(uri)) ?: return GeckoResult.fromValue(fallback)
        val target = if (isHttpScheme(destinationUri.scheme)) {
            val address = geckoWebAddress(destinationUri.toString()) ?: return GeckoResult.fromValue(fallback)
            Uri.parse(address.toASCIIString()).normalizeScheme()
        } else destinationUri
        val intent = Intent(Intent.ACTION_VIEW, target).addCategory(Intent.CATEGORY_BROWSABLE)
        if (isHttpScheme(target.scheme)) {
            val flags = PackageManager.MATCH_DEFAULT_ONLY or PackageManager.GET_RESOLVED_FILTER
            val app = activity.packageManager.resolveActivity(intent, flags)
            if (app == null || (app.filter?.countDataAuthorities() ?: 0) == 0 || app.activityInfo.packageName == "android") {
                return GeckoResult.fromValue(fallback)
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) intent.addFlags(Intent.FLAG_ACTIVITY_REQUIRE_NON_BROWSER)
            // A change in the default handler after confirmation must not redirect the hand-off.
            intent.setPackage(app.activityInfo.packageName)
        }
        val result = GeckoResult<AllowOrDeny>()
        val destination = browserOrigin(target.toString()) ?: target.scheme.orEmpty()
        fun open() {
            val opened = try {
                activity.startActivity(intent)
                true
            } catch (_: ActivityNotFoundException) {
                false
            } catch (_: SecurityException) {
                false
            }
            if (!opened) Toast.makeText(activity, R.string.browser_open_app_failed, Toast.LENGTH_SHORT).show()
            result.complete(if (opened) AllowOrDeny.DENY else fallback)
        }
        if (BrowserChromePreferences(activity).lineLook) {
            LineQuestions.ask(activity, owner, { result.complete(fallback) }) { request ->
                LineQuestions.sheet(activity, request, activity.getString(R.string.line_open_app),
                    activity.getString(R.string.line_app_destination, destination),
                    R.string.line_open_it, ::open, R.string.line_stay_here)
            }
        } else {
            val request = owner.begin { result.complete(fallback) } ?: return result
            request.show(V12AlertBuilder(activity)
                .setTitle(R.string.browser_open_app)
                .setMessage(activity.getString(R.string.browser_open_app_description, destination))
                .setNegativeButton(android.R.string.cancel, null)
                .setPositiveButton(R.string.browser_open) { _, _ -> request.finish(::open) }.create())
        }
        return result
    }
}

/** Rebuild a browsable hand-off without page-supplied extras, flags, package or component. */
private fun externalTarget(uri: Uri): Uri? {
    val target = if (uri.scheme == "intent") {
        try { Intent.parseUri(uri.toString(), Intent.URI_INTENT_SCHEME).data } catch (_: java.net.URISyntaxException) { null }
    } else uri
    return target?.takeIf {
        it.scheme in setOf("mailto", "tel", "sms", "geo", "market") || isHttpScheme(it.scheme)
    }
}
