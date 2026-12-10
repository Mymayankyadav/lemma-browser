// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.agent.media

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build

/** The B9 resolution boundary. Never accept a package or intent extras supplied by the page. */
fun resolveMediaApp(context: Context, page: String): Intent? {
    val address = webMediaAddress(page) ?: return null
    val intent = Intent(Intent.ACTION_VIEW, Uri.parse(address.toASCIIString()).normalizeScheme())
        .addCategory(Intent.CATEGORY_BROWSABLE)
    val flags = PackageManager.MATCH_DEFAULT_ONLY or PackageManager.GET_RESOLVED_FILTER
    val app = context.packageManager.resolveActivity(intent, flags) ?: return null
    if ((app.filter?.countDataAuthorities() ?: 0) == 0 ||
        app.activityInfo.packageName in setOf("android", context.packageName)) return null
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) intent.addFlags(Intent.FLAG_ACTIVITY_REQUIRE_NON_BROWSER)
    return intent.setPackage(app.activityInfo.packageName)
}
