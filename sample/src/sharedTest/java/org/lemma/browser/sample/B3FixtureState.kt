// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.sample

internal data class B3FixtureBounds(val left: Double, val top: Double, val right: Double, val bottom: Double)

internal data class B3FixtureViewport(val width: Double, val height: Double, val pageX: Double, val pageY: Double) {
    fun contains(bounds: B3FixtureBounds): Boolean =
        bounds.left < bounds.right && bounds.top < bounds.bottom &&
            bounds.left >= pageX && bounds.top >= pageY &&
            bounds.right <= pageX + width && bounds.bottom <= pageY + height
}

internal data class B3FixtureState(
    val rendered: Boolean,
    val fieldValue: String,
    val dropdown: String,
    val dropdownIndex: Int,
    val viewport: B3FixtureViewport,
    val disclosureControls: B3FixtureBounds,
) {
    fun readyForDisclosure(): Boolean =
        rendered && fieldValue.isEmpty() && dropdown == "blue" && dropdownIndex == 0 &&
            viewport.contains(disclosureControls)
}
