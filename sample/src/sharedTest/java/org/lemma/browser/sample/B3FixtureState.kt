// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.sample

import kotlin.math.abs

internal data class B3FixtureViewport(val width: Double, val height: Double, val pageX: Double, val pageY: Double) {
    fun matches(expected: B3FixtureViewport): Boolean =
        abs(width - expected.width) <= 1 && abs(height - expected.height) <= 1 &&
            abs(pageX - expected.pageX) <= 1 && abs(pageY - expected.pageY) <= 1
}

internal data class B3FixtureState(
    val rendered: Boolean,
    val fieldValue: String,
    val dropdown: String,
    val dropdownIndex: Int,
    val viewport: B3FixtureViewport,
) {
    fun readyForDisclosure(initialViewport: B3FixtureViewport): Boolean =
        rendered && fieldValue.isEmpty() && dropdown == "blue" && dropdownIndex == 0 && viewport.matches(initialViewport)
}
