// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell

/** One synchronous owner read. This object retains neither images nor callbacks. */
internal class PersonalPreview(
    private val line: Boolean, private val personal: Boolean, private val active: Boolean,
    private val visible: Boolean, private val capturable: Boolean, private val unlocked: Boolean,
) {
    fun <Image : Any> copy(cached: () -> Image?, duplicate: (Image) -> Image?): Image? {
        if (!line || !personal || !active || !visible || !capturable || !unlocked) return null
        return cached()?.let(duplicate)
    }
}
