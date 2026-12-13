// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.chrome

import java.io.File
import javax.xml.parsers.DocumentBuilderFactory
import kotlin.math.pow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.w3c.dom.Element

/** B42 · the v12 browser chrome model: placement, the token table and the one icon set (assets-v12 spec). */
class V12ChromeTest {
    @Test fun aPhoneShowsOnlyTheSettledRowOnEitherEdge() {
        for (top in listOf(false, true)) {
            val layout = V12ChromeLayout.of(wide = false, addressAtTop = top)
            assertEquals(emptyList<V12Slot>(), layout.focusBar)
            assertEquals(emptyList<V12Slot>(), layout.band)
            assertEquals(listOf(V12Slot.CLOSE, V12Slot.OMNIBOX, V12Slot.ASK, V12Slot.TABS, V12Slot.MENU), layout.browserRow)
            assertEquals(top, layout.omniboxAtTop)
        }
    }

    @Test fun tabletAndDesktopUseTheSameSingleRowAndBothPositions() {
        for (top in listOf(false, true)) {
            val layout = V12ChromeLayout.of(wide = true, addressAtTop = top)
            assertEquals(emptyList<V12Slot>(), layout.focusBar)
            assertEquals(emptyList<V12Slot>(), layout.band)
            assertEquals(listOf(V12Slot.CLOSE, V12Slot.OMNIBOX, V12Slot.ASK, V12Slot.TABS, V12Slot.MENU), layout.browserRow)
            assertEquals(top, layout.omniboxAtTop)
        }
    }

    @Test fun activeSessionMinutesRoundUpAndNeverAppearInPrivateOrFlagOffChrome() {
        val now = 12_345L
        val deadline = now + 23 * 60_000L
        assertEquals(23, v12AiChromeMinutes(true, false, deadline, now))
        assertEquals(23, v12AiChromeMinutes(true, false, deadline, now + 59_999))
        assertEquals(22, v12AiChromeMinutes(true, false, deadline, now + 60_000))
        assertEquals(1, v12AiChromeMinutes(true, false, deadline, deadline - 1))
        assertEquals(null, v12AiChromeMinutes(true, false, deadline, deadline))
        assertEquals(null, v12AiChromeMinutes(true, false, deadline, deadline + 1))
        assertEquals(null, v12AiChromeMinutes(true, false, null, now))
        assertEquals(null, v12AiChromeMinutes(false, false, deadline, now))
        assertEquals(null, v12AiChromeMinutes(true, true, deadline, now))
    }

    @Test fun theSizesAreTheSpecSizes() {
        assertEquals(56, V12Size.FOCUS_BAR_PHONE)
        assertEquals(64, V12Size.FOCUS_BAR_WIDE)
        assertEquals(52, V12Size.BROWSER_ROW)
        assertEquals(48, V12Size.OMNIBOX_PHONE)
        assertEquals(40, V12Size.OMNIBOX_WIDE)
        assertEquals(64, V12Size.BAND)
        assertEquals(22, V12Size.ICON)
        assertEquals(18, V12Size.OMNIBOX_ICON)
        assertTrue("No chrome text is under 12", listOf(V12Size.LABEL_SP, V12Size.DOMAIN_SP, V12Size.TITLE_SP, V12Size.ADDRESS_SP).all { it >= 12f })
    }

    @Test fun theTokensAreTheSpecTableAndReadInBothModes() {
        val day = V12Tokens.day
        val night = V12Tokens.night
        assertEquals(listOf(0xFAF9F5, 0xFFFFFF, 0xF0EEE6, 0xD4D1C9, 0xE3E0D7, 0x141413, 0x5E5D59, 0x6C6B66, 0xA8476D, 0xF3E4E8, 0x7E3150, 0xFFFFFF),
            day.values())
        assertEquals(listOf(0x262624, 0x30302E, 0x1F1E1D, 0x50504D, 0x3D3D3A, 0xFAF9F5, 0xC2C0B6, 0x9C9A92, 0xD885A2, 0x443138, 0xF2B8CB, 0x141413),
            night.values())
        for (palette in listOf(day, night)) {
            for ((ink, ground) in listOf(palette.text to palette.page, palette.muted to palette.page, palette.text to palette.surface,
                palette.text to palette.sunken, palette.muted to palette.sunken, palette.accentInk to palette.accentSoft,
                palette.onAccent to palette.accent)) {
                assertTrue("Contrast %06X on %06X".format(ink and 0xFFFFFF, ground and 0xFFFFFF), contrast(ink, ground) >= 4.5)
            }
            assertTrue("Disabled browser controls stay readable", contrast(palette.tertiary, palette.page) >= 3.0)
        }
    }

    @Test fun thePrivateGroundIsTheFramesLavenderAndStaysReadable() {
        // B43 VP03: frames native-private-home, -results and -article (day and night).
        assertEquals(listOf(0xEDE9F4, 0xFBFAFA, 0xD9D1E4, 0x6E4592), V12Tokens.privateDay.let {
            listOf(it.page, it.surface, it.border, it.accent).map { color -> color and 0xFFFFFF } })
        assertEquals(listOf(0x181521, 0x251F31, 0x40364D, 0xD4ABEE), V12Tokens.privateNight.let {
            listOf(it.page, it.surface, it.border, it.accent).map { color -> color and 0xFFFFFF } })
        for (palette in listOf(V12Tokens.privateDay, V12Tokens.privateNight)) {
            for ((ink, ground) in listOf(palette.text to palette.page, palette.muted to palette.page, palette.text to palette.surface,
                palette.muted to palette.surface, palette.text to palette.sunken, palette.accentInk to palette.accentSoft,
                palette.onAccent to palette.accent)) {
                assertTrue("Contrast %06X on %06X".format(ink and 0xFFFFFF, ground and 0xFFFFFF), contrast(ink, ground) >= 4.5)
            }
            assertTrue("The private accent marks controls", contrast(palette.accent, palette.page) >= 3.0)
        }
    }

    @Test fun theIconSetIsTheV12SetAtTwentyTwoWithRoundStrokes() {
        val shell = (File("browser-shell").takeIf { it.isDirectory } ?: File(".")).canonicalFile
        val drawables = File(shell, "src/main/res/drawable").listFiles { file -> file.name.startsWith("v12_icon_") }.orEmpty()
        assertEquals(V12Icon.entries.map { "v12_icon_" + it.name.lowercase() + ".xml" }.sorted(), drawables.map(File::getName).sorted())
        val factory = DocumentBuilderFactory.newInstance().apply {
            isNamespaceAware = true
            setFeature("http://apache.org/xml/features/disallow-doctype-decl", true)
        }
        val android = "http://schemas.android.com/apk/res/android"
        for (file in drawables) {
            val vector = factory.newDocumentBuilder().parse(file).documentElement
            assertEquals(file.name, "vector", vector.tagName)
            assertEquals(file.name, "22dp", vector.getAttributeNS(android, "width"))
            assertEquals(file.name, "24", vector.getAttributeNS(android, "viewportWidth"))
            val paths = vector.getElementsByTagName("path")
            assertTrue(file.name, paths.length > 0)
            for (index in 0 until paths.length) {
                val path = paths.item(index) as Element
                if (path.hasAttributeNS(android, "fillColor")) continue
                assertEquals(file.name, "2", path.getAttributeNS(android, "strokeWidth"))
                assertEquals(file.name, "round", path.getAttributeNS(android, "strokeLineCap"))
                assertEquals(file.name, "round", path.getAttributeNS(android, "strokeLineJoin"))
            }
        }
    }

    private fun V12Palette.values() = listOf(page, surface, sunken, border, hairline, text, muted, tertiary, accent, accentSoft,
        accentInk, onAccent).map { it and 0xFFFFFF }

    private fun contrast(first: Int, second: Int): Double {
        val (light, dark) = listOf(luminance(first), luminance(second)).sortedDescending()
        return (light + 0.05) / (dark + 0.05)
    }

    private fun luminance(color: Int): Double {
        fun channel(shift: Int): Double {
            val value = (color shr shift and 0xFF) / 255.0
            return if (value <= 0.03928) value / 12.92 else ((value + 0.055) / 1.055).pow(2.4)
        }
        return 0.2126 * channel(16) + 0.7152 * channel(8) + 0.0722 * channel(0)
    }
}
