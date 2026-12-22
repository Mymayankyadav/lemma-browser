// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.approvals

import android.content.Context
import android.content.res.Configuration

/** The fill, ink and outline of a badge, a note or a card. Android ARGB ints, as everything in this file. */
data class DriveTone(val fill: Int, val ink: Int, val line: Int = fill)

/**
 * B59: the colours of the Drive v7 frames, for the surfaces that are neutral (the task sheet, its cards and its lists).
 * The day values are read from the frames. The frames have no dark version: the night values keep the v12 night tokens
 * for grounds, lines and text, and every tinted pair is derived from its day hue (listed in docs/current/B59.md).
 *
 * They live in browser-core because its own Drive views need them and cannot read the browser shell; the shell can read
 * these, so both sides draw one set.
 */
data class DriveTones(
    val night: Boolean,
    /** Ground of a full page, a sheet or a white card, the sand card on it, and the sunken field or note. */
    val card: Int, val sand: Int, val sunken: Int,
    val border: Int, val hairline: Int,
    val text: Int, val muted: Int,
    val accent: Int, val onAccent: Int, val danger: Int,
    /** Berry: Claude, the chosen answer, and the outline of a request to approve. */
    val berry: DriveTone,
    /** Lavender: anything about a Private tab on a neutral ground. */
    val violet: DriveTone,
    /** The number box of a Private tab. */
    val violetBox: DriveTone,
    /** Mint: anything about the Personal profile on a neutral ground. */
    val mint: DriveTone,
    val good: DriveTone, val receipt: DriveTone, val info: DriveTone, val slate: DriveTone, val warn: DriveTone,
) {
    companion object {
        val day = DriveTones(
            night = false,
            card = 0xFFFFFFFF.toInt(), sand = 0xFFFAF9F5.toInt(), sunken = 0xFFF0EEE6.toInt(),
            border = 0xFFD4D1C9.toInt(), hairline = 0xFFE3E0D7.toInt(),
            text = 0xFF141413.toInt(), muted = 0xFF5E5D59.toInt(),
            accent = 0xFFA8476D.toInt(), onAccent = 0xFFFFFFFF.toInt(), danger = 0xFFA6372C.toInt(),
            berry = DriveTone(0xFFF3E4E8.toInt(), 0xFF7E3150.toInt(), 0xFFD6A9BA.toInt()),
            violet = DriveTone(0xFFF0EAF9.toInt(), 0xFF694898.toInt(), 0xFFD9CDED.toInt()),
            violetBox = DriveTone(0xFF694898.toInt(), 0xFFFFFFFF.toInt()),
            mint = DriveTone(0xFFDDEFE9.toInt(), 0xFF235F58.toInt(), 0xFFC4E1D8.toInt()),
            good = DriveTone(0xFFEDF4ED.toInt(), 0xFF356E49.toInt()),
            receipt = DriveTone(0xFFE8F4EF.toInt(), 0xFF356E49.toInt(), 0xFFC4E1D8.toInt()),
            info = DriveTone(0xFFE5EDF8.toInt(), 0xFF285E97.toInt()),
            slate = DriveTone(0xFFEDF2F7.toInt(), 0xFF223D62.toInt()),
            warn = DriveTone(0xFFFCF1DC.toInt(), 0xFF7F5206.toInt()),
        )

        val night = DriveTones(
            night = true,
            card = 0xFF30302E.toInt(), sand = 0xFF393937.toInt(), sunken = 0xFF262624.toInt(),
            border = 0xFF6B6A65.toInt(), hairline = 0xFF4A4A46.toInt(),
            text = 0xFFFAF9F5.toInt(), muted = 0xFFC2C0B6.toInt(),
            accent = 0xFFD885A2.toInt(), onAccent = 0xFF141413.toInt(), danger = 0xFFF5917E.toInt(),
            berry = DriveTone(0xFF4D353E.toInt(), 0xFFF2B8CB.toInt(), 0xFF8A5B6C.toInt()),
            violet = DriveTone(0xFF3E3354.toInt(), 0xFFD7C6F0.toInt(), 0xFF64557F.toInt()),
            violetBox = DriveTone(0xFFDCCBF8.toInt(), 0xFF4A2C75.toInt()),
            mint = DriveTone(0xFF2B4640.toInt(), 0xFFA6DACC.toInt(), 0xFF47685F.toInt()),
            good = DriveTone(0xFF2F4034.toInt(), 0xFFA3CC92.toInt()),
            receipt = DriveTone(0xFF2A3D34.toInt(), 0xFFA3CC92.toInt(), 0xFF47685F.toInt()),
            info = DriveTone(0xFF2F3C4E.toInt(), 0xFFA5C8EC.toInt()),
            slate = DriveTone(0xFF38424F.toInt(), 0xFFC9D8EA.toInt()),
            warn = DriveTone(0xFF46391F.toInt(), 0xFFEBBD6E.toInt()),
        )

        fun of(night: Boolean): DriveTones = if (night) DriveTones.night else day

        /** The host's in-app day/night choice when it made one, else the system's. */
        fun of(context: Context): DriveTones = of(when (BrowserSurfaceOptions.from(context).theme) {
            BrowserSurfaceTheme.DAY -> false
            BrowserSurfaceTheme.NIGHT -> true
            BrowserSurfaceTheme.SYSTEM -> context.resources.configuration.uiMode and
                Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES
        })
    }
}

/** A surface that belongs to one browser profile: the toolbar, the blank tab and the tab tiles. */
data class DriveProfileTones(
    /** Toolbar and tab tile. */
    val bar: Int,
    /** The address pill, and the page behind a blank tab. */
    val pill: Int, val ground: Int,
    /** An icon box or a field on [ground], the note card on it, and the preview block on [bar]. */
    val box: Int, val note: Int, val preview: Int,
    val line: Int,
    val text: Int, val muted: Int,
    /** Icons and the emphasised second line on [ground], [bar], [box], [note] and [preview]. */
    val ink: Int,
    /** The profile switch, and a solid button that belongs to the profile. */
    val solid: DriveTone,
    val star: Int,
) {
    companion object {
        /** Private is the same deep purple by day and by night. */
        val private = DriveProfileTones(
            bar = 0xFF342849.toInt(), pill = 0xFF4E4065.toInt(), ground = 0xFF261C39.toInt(),
            box = 0xFF44365E.toInt(), note = 0xFF372B4C.toInt(), preview = 0xFF46385F.toInt(),
            line = 0xFF44365E.toInt(), text = 0xFFFFFFFF.toInt(), muted = 0xFFD7C6F0.toInt(), ink = 0xFFD7C6F0.toInt(),
            solid = DriveTone(0xFFDCCBF8.toInt(), 0xFF603990.toInt()), star = 0xFFF5ABCA.toInt(),
        )

        val personalDay = DriveProfileTones(
            bar = 0xFFEDF7F2.toInt(), pill = 0xFFFFFFFF.toInt(), ground = 0xFFF6F8F3.toInt(),
            box = 0xFFDDEFE9.toInt(), note = 0xFFE1F0EA.toInt(), preview = 0xFFEDF2F7.toInt(),
            line = 0xFFD2E6DF.toInt(), text = 0xFF141413.toInt(), muted = 0xFF5E5D59.toInt(), ink = 0xFF235F58.toInt(),
            solid = DriveTone(0xFFDDEFE9.toInt(), 0xFF235F58.toInt()), star = 0xFFA8476D.toInt(),
        )

        val personalNight = DriveProfileTones(
            bar = 0xFF22332E.toInt(), pill = 0xFF2F453F.toInt(), ground = 0xFF1A2623.toInt(),
            box = 0xFF2B4640.toInt(), note = 0xFF24372F.toInt(), preview = 0xFF2C3F39.toInt(),
            line = 0xFF38524A.toInt(), text = 0xFFFAF9F5.toInt(), muted = 0xFFC2C9C1.toInt(), ink = 0xFFA6DACC.toInt(),
            solid = DriveTone(0xFF2B4640.toInt(), 0xFFA6DACC.toInt()), star = 0xFFE79AB5.toInt(),
        )

        fun personal(night: Boolean): DriveProfileTones = if (night) personalNight else personalDay
    }
}
