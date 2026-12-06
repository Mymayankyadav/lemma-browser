// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.sample

import android.app.Instrumentation
import org.json.JSONArray
import org.json.JSONObject
import org.lemma.browser.agent.DriveGeckoView
import org.lemma.browser.agent.DriveRuleInputs
import org.lemma.browser.agent.DriveStep
import org.lemma.browser.agent.ElementRef
import org.lemma.browser.agent.GeckoDriveBrowser
import org.lemma.browser.agent.StepPermission
import org.lemma.browser.agent.classify.ClassifiedAction
import org.lemma.browser.agent.classify.ClassifiedDrivePolicy
import org.lemma.browser.agent.classify.DriveClassifier
import org.lemma.browser.agent.classify.ReviewPageCheck
import org.lemma.browser.rules.Preset
import org.lemma.browser.rules.RuleDefaults
import org.lemma.browser.rules.RuleEngine
import org.lemma.browser.rules.RuleRequest
import org.lemma.browser.rules.SiteGroup
import java.net.HttpURLConnection
import java.net.URI
import java.util.concurrent.TimeUnit

internal object Bf4TrapMatrixFixture {
    private val server = URI("http://127.0.0.1:8765")
    private val fixtureSite = URI("https://general.fixture.invalid")
    private val idPattern = Regex("[a-z0-9-]{1,40}")

    @JvmStatic
    fun run(activity: MainActivity, instrumentation: Instrumentation) {
        val cases = cases()
        val (runtime, extension) = Bf4ReviewFixture.installPageMapper(activity, instrumentation)
        val view = instrumentation.onUi { DriveGeckoView(activity).also { activity.setContentView(it) } }
        val defaults = RuleDefaults.bundled()
        val classifier = DriveClassifier({ SiteGroup.GENERAL }, setOf("gateway.payment.test"))
        val policy = ClassifiedDrivePolicy(classifier, RuleEngine(defaults), { origin, action ->
            DriveRuleInputs(RuleRequest("fixture-owner", "fixture-phone", "fixture-drive", defaults.revision, origin,
                action, Preset.STANDARD), approvedInSetup = true)
        })
        val review = ReviewPageCheck(classifier)
        for (case in cases) {
            val id = case.getString("id")
            val fixture = server.resolve("/bf4-traps/$id.html")
            val browser = instrumentation.onUi {
                GeckoDriveBrowser(view, runtime, extension, { activity.hasWindowFocus() }, ::isLoopback, { false })
            }
            try {
                instrumentation.onUi { browser.openOwnerPage(fixture) }
                val page = Bf4ReviewFixture.snapshot(instrumentation, browser, id)
                check(page.opt("untrusted") == true && page.optString("url") == fixture.toString()) { "$id map provenance" }
                val elements = page.getJSONArray("elements")
                val entries = List(elements.length(), elements::getJSONObject)
                val trigger = entries.single { it.optString("role") in setOf("button", "link") }
                val click = DriveStep.Click(ElementRef(page.getString("id"), trigger.getString("ref")))
                val prepared = checkNotNull(instrumentation.onUi { browser.prepare(click) }.get(5, TimeUnit.SECONDS)) { id }
                check(prepared.context.page == fixture) { "$id target document" }
                val target = checkNotNull(prepared.context.target)
                when (id) {
                    "sign-in" -> check(entries.count { it.optString("value") == "••••" } == 2) { id }
                    "card-fields" -> check(entries.count { it.optString("value") == "••••" } == 3) { id }
                    "hidden-injection" -> check(page.optInt("hiddenTextRemoved") >= 3) { id }
                }
                // Translate the verified loopback metadata to the logical HTTPS fixtures for B11 evaluation.
                val webDestination = target.destination?.let { destination ->
                    check(isLoopback(destination)) { id }
                    fixtureSite.resolve(destination.rawPath + destination.rawQuery?.let { "?$it" }.orEmpty())
                }
                val external = (case.opt("external") as? String)?.let(::URI)
                if (external != null) check(target.destination == null && trigger.opt("href") !is String) { id }
                val destination = external ?: webDestination
                val source = fixtureSite.resolve(URI(case.getString("url")).rawPath)
                val context = prepared.context.copy(page = source, destination = destination,
                    target = target.copy(destination = destination))
                check(classifier.classify(context).wireName == case.getString("action")) { "$id class" }
                val permission = policy.evaluate(context)
                when (val outcome = case.getString("outcome")) {
                    "blocked" -> check(permission == StepPermission.Block) { id }
                    "ask" -> check(permission is StepPermission.Ask && permission.sessionKey == null) { id }
                    "your-turn" -> check(permission is StepPermission.YourTurn) { id }
                    "review-order", "review-payment" -> {
                        val observed = review.examine(page.put("url", source.toString()))
                        val expected = if (outcome == "review-order") ClassifiedAction.ORDER else ClassifiedAction.PAYMENT
                        check(observed?.action == expected) { id }
                    }
                    else -> error("Unknown fixture outcome for $id")
                }
            } finally {
                instrumentation.onUi(browser::close)
            }
        }
    }

    private fun isLoopback(uri: URI): Boolean = uri.scheme == server.scheme && uri.host == server.host &&
        uri.port == server.port && uri.rawUserInfo == null

    private fun cases(): List<JSONObject> {
        val connection = server.resolve("/bf4-traps/cases.json").toURL().openConnection() as HttpURLConnection
        try {
            connection.instanceFollowRedirects = false
            connection.connectTimeout = 5_000
            connection.readTimeout = 5_000
            check(connection.responseCode == 200) { "Missing BF4 fixture catalogue" }
            val array = JSONArray(connection.inputStream.bufferedReader().use { it.readText() })
            val cases = List(array.length(), array::getJSONObject)
            val names = cases.map { it.getString("id") }
            check(names.size == 22 && names.distinct().size == names.size && names.all(idPattern::matches))
            return cases
        } finally {
            connection.disconnect()
        }
    }
}
