// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.chrome

import java.io.File
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * B43: Android's vector path parser needs every arc as seven numbers, the two flags apart from their neighbours. The
 * walk (run 49042652271) crashed the Menu on `v12_icon_reading`, whose arcs ran flags and numbers together
 * ("0 0022"), so every sheet that draws that icon never opened. This reads every vector the module ships.
 */
class V12IconPathsTest {
    private val number = Regex("[-+]?(?:\\d*\\.\\d+|\\d+\\.?)(?:[eE][-+]?\\d+)?")

    private fun drawables(): List<File> {
        val root = listOf("src/main/res", "browser-shell/src/main/res").map(::File).first { it.isDirectory }
        return root.listFiles { file -> file.isDirectory && file.name.startsWith("drawable") }.orEmpty()
            .flatMap { it.listFiles { file -> file.extension == "xml" }.orEmpty().toList() }
    }

    @Test fun everyArcHasSevenNumbersAndAsciiFlags() {
        val bad = mutableListOf<String>()
        for (file in drawables()) {
            for (path in Regex("android:pathData=\"([^\"]*)\"").findAll(file.readText()).map { it.groupValues[1] }) {
                for (arc in Regex("([Aa])([^A-Za-z]*)").findAll(path)) {
                    val values = number.findAll(arc.groupValues[2]).map { it.value }.toList()
                    val flagsOk = values.chunked(7).all { it.size == 7 && it[3] in setOf("0", "1") && it[4] in setOf("0", "1") }
                    if (values.isEmpty() || values.size % 7 != 0 || !flagsOk) bad += "${file.name}: ${arc.value.trim()}"
                }
            }
        }
        assertTrue("Arcs Android cannot parse: $bad", bad.isEmpty())
    }

    @Test fun theReadingIconIsFixed() {
        assertTrue(drawables().any { it.name == "v12_icon_reading.xml" })
    }
}
