// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.agent.frames

import org.lemma.browser.agent.ElementRef
import org.lemma.browser.agent.StepPermission

/** Plain JVM checks; register with the existing agentTest source set and check task. */
object FrameMapsTest {
    @JvmStatic
    fun main(args: Array<String>) {
        val top = "10000:1"
        val local = "20000:1"
        val a = FrameMaps.Document(1, "document-a", "https://widget.example")
        val b = FrameMaps.Document(2, "document-b", "https://widget.example")
        val one = FrameMaps.Target(ElementRef(top, "e1"), ElementRef(local, "e1"), a)
        val two = FrameMaps.Target(ElementRef(top, "e2"), ElementRef(local, "e1"), b)
        val snapshot = FrameMaps.Snapshot(top, listOf(one, two))

        check(snapshot.resolve(one.top, top, a, local) == one)
        check(snapshot.resolve(two.top, top, b, local) == two)
        check(snapshot.resolve(one.top, top, b, local) == null)
        check(snapshot.resolve(one.top, "10000:2", a, local) == null)
        check(snapshot.resolve(one.top, top, a.copy(documentId = "new-document"), local) == null)
        check(snapshot.resolve(one.top, top, a.copy(origin = "https://other.example"), local) == null)
        check(snapshot.resolve(one.top, top, a, "20000:2") == null)
        check(snapshot.resolve(ElementRef(top, "e3"), top, a, local) == null)
        check(runCatching { FrameMaps.Snapshot(top, listOf(one, two.copy(top = one.top))) }.isFailure)
        check(runCatching { FrameMaps.Snapshot(top, listOf(one, two.copy(document = a))) }.isFailure)
        check(runCatching { FrameMaps.Document(0, "top", "https://widget.example") }.isFailure)
        check(runCatching { FrameMaps.Document(1, "", "https://widget.example") }.isFailure)
        check(runCatching { FrameMaps.Document(1, "x", "https://user@widget.example") }.isFailure)
        check(FrameMaps.Document(1, "fixture", "http://127.0.0.1:8766").origin.endsWith(":8766"))

        check(FrameMaps.providerRestriction("https://js.stripe.com") is StepPermission.YourTurn)
        check(FrameMaps.providerRestriction("https://accounts.google.com") is StepPermission.YourTurn)
        val checkHandoff = FrameMaps.providerRestriction("https://challenges.cloudflare.com")
        check(checkHandoff is StepPermission.YourTurn && checkHandoff.prompt == "Complete the check yourself")
        check(FrameMaps.providerRestriction("https://stripe.com.evil.example") == null)
        check(FrameMaps.providerRestriction("https://widget.example") == null)
        check(FrameMaps.providerRestriction("https://widget.example/path") == StepPermission.Block)
        check(FrameMaps.providerRestriction("about:blank") == StepPermission.Block)
        check(FrameMaps.READ_TIMEOUT_MS == 300L)
    }
}
