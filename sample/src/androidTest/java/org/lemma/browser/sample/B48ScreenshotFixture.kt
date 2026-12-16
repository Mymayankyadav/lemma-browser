// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.sample

import android.app.Instrumentation
import android.graphics.Bitmap
import android.graphics.Color
import org.lemma.browser.agent.DriveStep
import org.lemma.browser.agent.ElementRef
import kotlin.math.max
import kotlin.math.min

/**
 * B48 Part A · a Drive screenshot is full resolution with private regions painted solid. A page with a password
 * field and three buttons: the field's area is the cover colour in every pixel, the buttons' labels stay legible
 * (not covered, not blurred to a coarse grid) and each button carries a numbered mark.
 */
internal object B48ScreenshotFixture {
    private const val COVER = 108

    @JvmStatic
    fun run(activity: MainActivity, test: Instrumentation) {
        lateinit var retainedPixels: Bitmap
        B48HardSitesFixture.seat(activity, test, "/b48-screenshot.html") { s ->
            s.at("the map has the three buttons and the password field")
            val map = s.awaitMap { m -> s.entries(m).any { it.optString("name") == "Gamma" } }
            val refs = listOf("Alpha", "Beta", "Gamma").map { ElementRef(map.getString("id"), s.entry(map, it).getString("ref")) }

            s.at("Claude asks for a screenshot with marks")
            val shot = s.screenshot()
            retainedPixels = shot.pixels
            s.expect(shot.width <= 1568 && shot.height <= 1568) { "the long side is at most 1568: ${shot.width}x${shot.height}" }
            s.expect(shot.width.toLong() * shot.height <= 1_150_000) { "at most 1.15 megapixels" }
            s.expect(shot.jpeg.size <= 1_000_000) { "at most 1 MB: ${shot.jpeg.size}" }
            s.expect(shot.ref.id.matches(Regex("s[1-9][0-9]*"))) { "ids are s1, s2, ...: ${shot.ref.id}" }
            s.expect(shot.marks.map { it.ref }.toSet() == refs.map { it.ref }.toSet()) { "one mark for each of the three buttons: ${shot.marks}" }
            s.expect(shot.marks.map { it.number }.toSet() == refs.map { it.ref.drop(1).toInt() }.toSet()) { "a mark's number is its ref's digits" }

            // The page reports its own geometry (hidden text is not in the map), so the fixture asks the page for it.
            s.at("the page's geometry")
            val width = s.awaitText("Width").let { s.textAfter(it, "Width")!!.toInt() }
            val perCss = shot.viewWidth.toDouble() / width * shot.scale
            fun box(id: String): IntArray {
                val line = s.awaitMap { m -> s.entries(m).any { it.optString("name").startsWith("Box $id ") } }
                val numbers = s.entries(line).first { it.optString("name").startsWith("Box $id ") }.optString("name")
                    .removePrefix("Box $id ").split(' ').map { it.toInt() }
                return intArrayOf((numbers[0] * perCss).toInt(), (numbers[1] * perCss).toInt(),
                    (numbers[2] * perCss).toInt(), (numbers[3] * perCss).toInt())
            }

            s.at("the password field is painted solid in every pixel")
            val pass = box("pass")
            for (y in pass[1] + 4 until pass[3] - 4) for (x in pass[0] + 4 until pass[2] - 4) {
                val pixel = shot.pixels.getPixel(x, y)
                s.expect(Color.red(pixel) in COVER - 3..COVER + 3 && Color.green(pixel) in COVER - 3..COVER + 3 &&
                    Color.blue(pixel) in COVER - 3..COVER + 3) { "pixel $x,$y of the password field is not covered: #${Integer.toHexString(pixel)}" }
            }

            s.at("the button labels stay legible")
            for (id in listOf("a", "b", "c")) {
                val area = box(id)
                var lightest = 0
                var darkest = 255
                var covered = 0
                var total = 0
                for (y in area[1] + 8 until area[3] - 8) for (x in area[0] + 8 until area[2] - 8) {
                    val pixel = shot.pixels.getPixel(x, y)
                    val grey = (Color.red(pixel) + Color.green(pixel) + Color.blue(pixel)) / 3
                    lightest = max(lightest, grey)
                    darkest = min(darkest, grey)
                    total++
                    if (Color.red(pixel) in COVER - 3..COVER + 3 && Color.green(pixel) in COVER - 3..COVER + 3) covered++
                }
                s.expect(lightest - darkest >= 150) { "button '$id' shows no text (contrast ${lightest - darkest}); a 32-pixel grid cannot" }
                s.expect(covered < total / 2) { "button '$id' is mostly covered" }
            }

            s.at("a point step may aim with the screenshot")
            s.applied(DriveStep.PointTap(shot.ref, s.insideControl(shot, refs[0])))
        }
        check(retainedPixels.isRecycled) { "Part A Done 3: closing the seat must recycle its retained screenshot" }
    }
}
