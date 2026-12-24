// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.agent.frames

import org.lemma.browser.agent.ElementRef
import org.lemma.browser.agent.FrameReceiver
import org.lemma.browser.agent.StepPermission

/** Plain JVM checks; register with the existing agentTest source set and check task. */
object FrameMapsTest {
    @JvmStatic
    fun main(args: Array<String>) {
        childFrameIds()
        refusalLines()
        lostProofs()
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

    private fun childFrameIds() {
        // Gecko places the process ID above the low 31 bits. A child in process 1 used to become
        // negative, while children in process 2 and process 4 could appear to have the same ID.
        val odd = (1L shl 31) + 7
        val even = (2L shl 31) + 7
        val other = (4L shl 31) + 7
        val max = (1L shl 53) - 1
        check(FrameReceiver.childId(7) == 7L)
        check(FrameReceiver.childId(Int.MAX_VALUE) == Int.MAX_VALUE.toLong())
        for (id in listOf(1L shl 31, odd, even, other, max)) {
            val receiver = FrameReceiver(id, "doc")
            check(FrameReceiver.childId(id) == id && receiver.matches(id, "doc"))
            check(!receiver.matches(id, "changed") && !receiver.matches(id, null))
        }
        val held = FrameReceiver(even, "doc")
        check(!held.matches(other, "doc") && !held.matches(7, "doc"))
        check(FrameReceiver(7, "doc").matches(7, "doc"))
        // Zero identifies the top document in the extension. It must never bind as a child.
        for (bad in listOf(null, false, "7", "", 7.0, 7.5, Double.NaN, Double.POSITIVE_INFINITY,
            -1, 0, 0L, Long.MIN_VALUE, max + 1, Long.MAX_VALUE)) {
            check(FrameReceiver.childId(bad) == null)
            check(!FrameReceiver(7, "doc").matches(bad, "doc"))
        }
        check(runCatching { FrameReceiver(0, "top") }.isFailure)
        check(runCatching { FrameReceiver(max + 1, "doc") }.isFailure)
        val child = FrameMaps.Document(even, "doc", "https://widget.example")
        val target = FrameMaps.Target(ElementRef("10000:1", "e1"), ElementRef("20000:1", "e1"), child)
        val snapshot = FrameMaps.Snapshot("10000:1", listOf(target))
        check(snapshot.resolve(target.top, "10000:1", child, "20000:1") == target)
        check(snapshot.resolve(target.top, "10000:1", child.copy(frameId = other), "20000:1") == null)
        check(runCatching { child.copy(frameId = max + 1) }.isFailure)
    }

    /** The log names the check that refused a step in a frame, in fixed words and a distance only. */
    private fun refusalLines() {
        fun line(stage: String, detail: String = "") = FrameMaps.refusalLine("validate", stage, detail)
        check(line("") == "Input proof refused at validate")
        for (stage in listOf("child-proof", "boundary", "lease", "hit", "geometry")) {
            check(line(stage) == "Input proof refused at validate (frame $stage)")
        }
        for (detail in listOf("frame box, moved 3.0 px", "frame box", "frame identity", "hit test, moved 0.0 px", "visible target, moved 120.5 px",
            "outer frame")) {
            check(line("geometry", detail) == "Input proof refused at validate (frame geometry: $detail)") { line("geometry", detail) }
        }
        for (detail in listOf("Place order", "frame box, moved 3.0 px Place order", "frame box\nPlace order", "https://shop.test",
            "frame box, moved NaN px", "frame box, moved 12345678.0 px")) {
            check(line("geometry", detail) == "Input proof refused at validate (frame geometry)") { detail }
        }
        check(line("hit", "frame box") == "Input proof refused at validate (frame hit)")
        check(line("Place order", "frame box") == "Input proof refused at validate")
        check(line("no-answer") == "Input proof refused at validate (frame no-answer)")
    }

    /** Only a frame or a target that moved, or an answer that did not come, may be tried again. */
    private fun lostProofs() {
        for (detail in listOf("frame box, moved 3.0 px", "visible target, moved 120.5 px", "hit test, moved 0.4 px")) {
            check(FrameMaps.proofLost("geometry", detail)) { detail }
        }
        check(FrameMaps.proofLost("no-answer", ""))
        for (detail in listOf("", "frame box", "frame identity", "hit test, moved 0.0 px", "outer frame", "moved 3.0 px",
            "frame box, moved 3.0 px Place order")) check(!FrameMaps.proofLost("geometry", detail)) { detail }
        for (stage in listOf("", "child-proof", "boundary", "lease", "hit")) {
            check(!FrameMaps.proofLost(stage, "frame box, moved 3.0 px")) { stage }
        }
    }
}
