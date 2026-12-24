// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.features

import org.json.JSONObject

internal const val DOWNLOAD_SIZE_DEADLINE_MILLIS = 1_500L

/** The actor returns only an exact, nonnegative Content-Length from a body-free request. */
internal fun downloadSize(reply: JSONObject?): Long? = downloadSize(reply?.optBoolean("ok"), reply?.opt("size"))

internal fun downloadSize(ok: Boolean?, raw: Any?): Long? {
    if (ok != true) return null
    val value = raw as? Number ?: return null
    val precise = value.toDouble()
    if (!precise.isFinite() || precise < 0 || precise > 9_007_199_254_740_991L) return null
    return value.toLong().takeIf { it.toDouble() == precise }
}
