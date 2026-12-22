// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.sample

import android.app.Instrumentation
import org.json.JSONObject
import org.lemma.browser.agent.DriveStep
import org.lemma.browser.core.DriveRuntimeFixture
import org.mozilla.geckoview.GeckoRuntimeSettings
import java.net.URI

/**
 * B61 · One page, without a background of its own, with a picture that never arrives and no box that clips it. Its labels
 * stay readable, by day and with the dark setting on. The row under the picture's own place stays withheld until the
 * picture is gone.
 *
 * The device's own server answers the picture's address with a page. The engine then shows the replacement text, as it
 * does for a picture that the guard refused.
 */
internal object B61PictureFixture {
    private val labels = listOf("Harbour desk", "Row above", "Row below", "Tide table")
    private const val COVERED = "Berth list"

    private val page = """
        <!doctype html><html lang="en"><title>Harbour desk</title>
        <meta name="viewport" content="width=device-width, initial-scale=1">
        <style>body{color:#123;font:18px system-ui;margin:48px 16px} button{font:18px system-ui;padding:14px}</style>
        <h1>Harbour desk</h1><p>Row above</p>
        <div style="position:relative"><p>$COVERED</p>
        <img src="/boats.png" alt="Boats" style="position:absolute;left:0;top:0;width:100%;height:100%"></div>
        <p>Row below</p><p><a href="/tides">Tide table</a></p>
        <button type="button" onclick="document.querySelector('img').remove()">Remove picture</button>
        <p id="setting"></p><script>
          const dark = matchMedia('(prefers-color-scheme: dark)');
          const show = () => { document.querySelector('#setting').textContent = dark.matches ? 'Setting dark' : 'Setting light'; };
          dark.onchange = show; show();
        </script></html>
    """.trimIndent()

    @JvmStatic
    fun run(activity: MainActivity, test: Instrumentation) {
        // The engine asks this setting first and the phone's own setting only if it says "system".
        val settings = test.onUi { DriveRuntimeFixture.runtime(activity).settings }
        val saved = test.onUi { settings.preferredColorScheme }
        fun setting(scheme: Int) = test.onUi { settings.preferredColorScheme = scheme }
        try {
            setting(GeckoRuntimeSettings.COLOR_SCHEME_LIGHT)
            B48HardSitesFixture.FramePage(8766, page).use {
                B48HardSitesFixture.Seat(activity, test, URI("http://127.0.0.1:8766/"), setOf(8766)).use { s ->
                    s.start()
                    fun named(map: JSONObject, name: String) = s.entries(map).any { it.optString("name") == name }
                    fun labelsWithoutCoveredRow(setting: String): JSONObject {
                        val map = s.awaitMap { m -> named(m, setting) && labels.all { named(m, it) } }
                        s.expect(!map.toString().contains(COVERED)) { "the row under the picture was published" }
                        return map
                    }
                    s.at("the labels around a missing picture are in the map")
                    labelsWithoutCoveredRow("Setting light")

                    s.at("the dark setting leaves this page white, so its labels stay in the map")
                    setting(GeckoRuntimeSettings.COLOR_SCHEME_DARK)
                    val map = labelsWithoutCoveredRow("Setting dark")

                    s.at("the row is in the map once Claude has removed the picture")
                    s.applied(DriveStep.Click(s.ref(map, "Remove picture")))
                    s.awaitText(COVERED)
                }
            }
        } finally {
            setting(saved)
        }
    }
}
