// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell

/** Absolute media position, not a relative skip. Reject unavailable or invalid positions. */
internal fun companionMediaSeekPosition(seconds: Double, duration: Double, seekable: Boolean): Double? =
    seconds.takeIf { seekable && it.isFinite() && it >= 0 && duration.isFinite() && duration > 0 && it <= duration }
