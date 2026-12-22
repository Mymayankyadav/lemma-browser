// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.chrome

import kotlin.math.pow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.lemma.browser.approvals.DRIVE_SEPARATOR
import org.lemma.browser.approvals.DriveButtonKind
import org.lemma.browser.approvals.DriveProfileTones
import org.lemma.browser.approvals.DriveTones
import org.lemma.browser.approvals.button
import org.lemma.browser.approvals.driveFact

/** B59: the Drive v7 colours can be read wherever the cards, the toolbar and the blank tab put them. */
class B59LookTest {
    private val both = listOf("day" to DriveTones.day, "night" to DriveTones.night)
    private val profiles = listOf("Private" to DriveProfileTones.private, "Personal day" to DriveProfileTones.personalDay,
        "Personal night" to DriveProfileTones.personalNight)

    @Test fun everyTextOfACardReadsOnTheCard() {
        for ((mode, tones) in both) {
            val grounds = listOf("card" to tones.card, "sand" to tones.sand, "sunken" to tones.sunken)
            for ((name, ground) in grounds) {
                read("$mode text on $name", tones.text, ground)
                read("$mode muted on $name", tones.muted, ground)
                read("$mode berry on $name", tones.berry.ink, ground)
            }
            for ((name, ground) in grounds.take(2)) {
                read("$mode info on $name", tones.info.ink, ground)
                read("$mode good on $name", tones.good.ink, ground)
                read("$mode danger on $name", tones.danger, ground)
            }
            // The badge of a filled menu row lies on the sheet's own ground.
            read("$mode Private badge on card", tones.violet.ink, tones.card)
            read("$mode Personal badge on card", tones.mint.ink, tones.card)
            // A Private request and a receipt put the same facts on their own ground.
            for ((name, tone) in listOf("violet" to tones.violet, "receipt" to tones.receipt)) {
                read("$mode text on $name", tones.text, tone.fill)
                read("$mode muted on $name", tones.muted, tone.fill)
            }
            // The owner's own message, and the "+" that is an icon alone.
            read("$mode text on berry", tones.text, tones.berry.fill)
            assertTrue("$mode plus on card", contrast(tones.accent, tones.card) >= 3.0)
            read("$mode berry on violet", tones.berry.ink, tones.violet.fill)
            read("$mode muted on mint", tones.muted, tones.mint.fill)
        }
    }

    @Test fun everyTintedPieceReadsOnItsOwnTint() {
        for ((mode, tones) in both) {
            for ((name, tone) in listOf("berry" to tones.berry, "violet" to tones.violet, "violet box" to tones.violetBox,
                "mint" to tones.mint, "good" to tones.good, "receipt" to tones.receipt, "info" to tones.info, "slate" to tones.slate,
                "warn" to tones.warn)) read("$mode $name", tone.ink, tone.fill)
            for (kind in DriveButtonKind.entries.filter { it != DriveButtonKind.QUIET }) {
                val tone = tones.button(kind)
                assertEquals("$mode $kind has a solid ground", 0xFF, tone.fill ushr 24)
                read("$mode $kind button", tone.ink, tone.fill)
            }
        }
    }

    @Test fun theToolbarAndTheBlankTabReadInEachProfile() {
        for ((name, tones) in profiles) {
            for ((place, ground) in listOf("bar" to tones.bar, "pill" to tones.pill, "ground" to tones.ground, "box" to tones.box,
                "note" to tones.note)) {
                read("$name text on $place", tones.text, ground)
                read("$name muted on $place", tones.muted, ground)
                read("$name ink on $place", tones.ink, ground)
            }
            read("$name preview", tones.ink, tones.preview)
            read("$name switch", tones.solid.ink, tones.solid.fill)
            assertTrue("$name star", contrast(tones.star, tones.bar) >= 3.0)
        }
    }

    @Test fun theProfileToolbarIsBuiltFromTheProfilesColours() {
        for ((palette, tones) in listOf(V12Tokens.profilePrivate to DriveProfileTones.private,
            V12Tokens.profilePersonalDay to DriveProfileTones.personalDay, V12Tokens.profilePersonalNight to DriveProfileTones.personalNight)) {
            assertEquals(listOf(tones.bar, tones.pill, tones.text, tones.muted, tones.star),
                listOf(palette.page, palette.sunken, palette.text, palette.muted, palette.accent))
            assertTrue("A control that is off stays visible", contrast(palette.tertiary, palette.page) >= 3.0)
            // Two rows a glance apart must not look alike.
            assertNotEquals(V12Tokens.day.page, palette.page)
            assertNotEquals(V12Tokens.night.page, palette.page)
        }
        assertTrue("Private is dark in both modes", luminance(DriveProfileTones.private.ground) < 0.05)
        assertTrue("Personal follows the mode", luminance(DriveProfileTones.personalDay.ground) > 0.8 &&
            luminance(DriveProfileTones.personalNight.ground) < 0.05)
    }

    @Test fun aFactIsSplitWithoutLosingAWord() {
        for (value in listOf("File · transcript.pdf · version 2", "To · https://apply.example.edu", "Ends · Less than a second left",
            "Private 2 · Preview hidden · Selected · File located")) {
            val (label, rest) = checkNotNull(driveFact(value))
            assertEquals(value, label + DRIVE_SEPARATOR + rest)
            assertTrue(DRIVE_SEPARATOR !in label)
        }
        for (plain in listOf("", "Read only", " · ", "File · ", "A site at 10·20")) assertNull(plain, driveFact(plain))
    }

    private fun read(what: String, ink: Int, ground: Int) {
        val found = contrast(ink, ground)
        assertTrue("%s: #%06X on #%06X is %.2f".format(what, ink and 0xFFFFFF, ground and 0xFFFFFF, found), found >= 4.5)
    }

    private fun luminance(color: Int): Double {
        fun part(shift: Int) = ((color shr shift and 0xFF) / 255.0).let { if (it <= 0.04045) it / 12.92 else ((it + 0.055) / 1.055).pow(2.4) }
        return 0.2126 * part(16) + 0.7152 * part(8) + 0.0722 * part(0)
    }

    private fun contrast(a: Int, b: Int): Double {
        val (high, low) = listOf(luminance(a), luminance(b)).sortedDescending()
        return (high + 0.05) / (low + 0.05)
    }
}
