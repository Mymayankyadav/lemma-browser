// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.approvals

/**
 * The v12 token colours the B48 point surfaces take when the host's v12 look is on (specs/B48.md Part F Done 4): the
 * point ripple, the approval crop and the new B48 labels. Android ARGB ints, in the roles the host's `V12Tokens`
 * palette names `surface`, `sunken`, `accent`, `text` and `muted`.
 *
 * approvals-ui cannot read the host's `v12Look` preference or its `V12Tokens` without a new module dependency
 * (`BrowserChromePreferences` and `V12Tokens` live in browser-shell). The host that already knows both passes this
 * in through [BrowserSurfaceOptions.v12]; null is "v12Look off" and keeps the existing colours.
 */
data class B48V12Look(val surface: Int, val sunken: Int, val accent: Int, val text: Int, val muted: Int)

/** The colours the B48 surfaces draw with, for one palette and look. */
internal data class B48SurfaceColors(
    val ring: Int, val ringHalo: Int, val crosshair: Int, val crosshairHalo: Int, val cropGround: Int,
    val text: Int, val muted: Int,
)

internal object B48SurfaceLook {
    /** With [look] null these are exactly the colours the surfaces used before the v12 look existed. */
    fun resolve(palette: LemmaColors, look: B48V12Look?): B48SurfaceColors = if (look == null) B48SurfaceColors(
        ring = palette.trustAi.toInt(), ringHalo = palette.surfaceRaised.toInt(),
        crosshair = palette.trustAi.toInt(), crosshairHalo = palette.surfaceRaised.toInt(),
        cropGround = palette.surfaceSunken.toInt(), text = palette.textPrimary.toInt(), muted = palette.textSecondary.toInt(),
    ) else B48SurfaceColors(
        ring = look.accent, ringHalo = look.surface, crosshair = look.accent, crosshairHalo = look.surface,
        cropGround = look.sunken, text = look.text, muted = look.muted,
    )
}
