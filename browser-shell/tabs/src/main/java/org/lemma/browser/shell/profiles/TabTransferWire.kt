// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.profiles

import android.os.Parcel

/** A bounded, versioned native record. No page can manufacture these fields. */
internal fun Parcel.writeTabOrigin(origin: TabTransferOrigin?) {
    writeInt(if (origin == null) 0 else 1)
    if (origin == null) return
    writeString(origin.ref)
    writeInt(origin.version)
    writeString(origin.openerRef)
    writeInt(origin.openerVersion ?: 0)
    writeInt(if (origin.switching) 1 else 0)
}

internal fun Parcel.readTabOrigin(): TabTransferOrigin? {
    if (readInt() != 1) return null
    val ref = readString()?.takeIf(::validNativeTabRef) ?: return null
    val version = readInt().takeIf { it in 1..Int.MAX_VALUE - 1 } ?: return null
    val openerRef = readString()
    val openerVersion = readInt()
    val switching = readInt() == 1
    if (openerRef != null && (!validNativeTabRef(openerRef) || openerVersion < 1)) return null
    if (openerRef == null && openerVersion != 0) return null
    return TabTransferOrigin(ref, version, openerRef, openerVersion.takeIf { it > 0 }, switching)
}

private fun validNativeTabRef(ref: String): Boolean =
    ref.length in 5..40 && ref.startsWith("tab-") && ref.drop(4).all { it in '0'..'9' } &&
        ref.drop(4).firstOrNull() in '1'..'9'
