// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.testing.b35

import org.json.JSONArray
import org.json.JSONObject
import org.lemma.browser.agent.watch.PageBox
import org.lemma.browser.agent.watch.ViewPageElement
import org.lemma.browser.agent.watch.ViewPageGeometry
import org.lemma.browser.agent.watch.ViewPageState
import org.lemma.browser.agent.watch.ViewSessionMode
import org.lemma.browser.agent.watch.ViewStepDecode
import org.lemma.browser.agent.watch.ViewStepExecutor
import org.lemma.browser.agent.watch.ViewStepWire
import java.io.File

object ViewStepContractCheck {
    @JvmStatic
    fun main(args: Array<String>) {
        verify(File(args.single()).readText())
    }

    fun verify(source: String) {
        val fixtures = JSONObject(source)
        each(fixtures.getJSONArray("valid")) { step ->
            check(ViewStepWire.decode(step) is ViewStepDecode.Valid) { "Valid step rejected: $step" }
        }
        for (group in listOf("invalid", "invalidSemantic")) {
            each(fixtures.getJSONArray(group)) { step ->
                check(ViewStepWire.decode(step) is ViewStepDecode.Refused) { "Invalid step accepted: $step" }
            }
        }
        each(fixtures.getJSONArray("invalidContext")) { vector ->
            val step = (ViewStepWire.decode(vector.getJSONObject("step")) as ViewStepDecode.Valid).step
            val mode = ViewSessionMode.valueOf(vector.getString("session_mode").uppercase())
            val region = PageBox(12.0, 12.0, 30.0, 30.0)
            val secure = vector.optJSONArray("secure_field_element_ids") ?: JSONArray()
            val elements = buildMap {
                for (i in 0 until secure.length()) put(secure.getString(i), ViewPageElement(region, secure = true))
            }
            val page = ViewPageGeometry("fixture-document", PageBox(0.0, 0.0, 200.0, 200.0), elements)
            val executor = ViewStepExecutor({ ViewPageState(page, mode, "fixture-attach", viewAllowed = true) },
                { _, _ -> error("Refused step tried to scroll") }, { _, _ -> error("Refused step tried to apply a Watch overlay") }, {})
            val result = executor.execute(step).join()
            val expected = vector.getJSONObject("expected")
            check(result.wireResult == "refused:" + expected.getString("code")) { result }
            check(executor.presentation().count == 0)
        }
    }

    private fun each(array: JSONArray, test: (JSONObject) -> Unit) {
        for (i in 0 until array.length()) test(array.getJSONObject(i))
    }
}
