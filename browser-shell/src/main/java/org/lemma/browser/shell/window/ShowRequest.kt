// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.window

import android.os.Parcel
import org.lemma.browser.shell.profiles.validNativeTabRef

/** One tab as both processes know it. A profile change keeps the reference and raises the version. */
internal data class SharedTabKey(val ref: String, val version: Int)

/** "Come to the front", for one tab or with the tab list open. It never carries an address or a title. */
internal data class ShowRequest(val tab: SharedTabKey? = null, val list: Boolean = false)

internal fun Parcel.writeTabKey(key: SharedTabKey) {
    writeString(key.ref)
    writeInt(key.version)
}

internal fun Parcel.readTabKey(): SharedTabKey? {
    val ref = readString()
    val version = readInt()
    return if (ref != null && validNativeTabRef(ref) && version > 0) SharedTabKey(ref, version) else null
}

internal fun Parcel.writeShowRequest(request: ShowRequest?) {
    writeInt(if (request == null) 0 else 1)
    if (request == null) return
    writeInt(if (request.list) 1 else 0)
    writeInt(if (request.tab == null) 0 else 1)
    request.tab?.let { writeTabKey(it) }
}

/** A malformed request fails the whole reply; it is never read as "nothing asked". */
internal fun Parcel.readShowRequest(): ShowRequest? = when (readInt()) {
    0 -> null
    1 -> {
        val list = readInt()
        val named = readInt()
        require(list in 0..1 && named in 0..1)
        ShowRequest(if (named == 1) requireNotNull(readTabKey()) else null, list == 1)
    }
    else -> throw IllegalArgumentException("Unknown window request")
}
