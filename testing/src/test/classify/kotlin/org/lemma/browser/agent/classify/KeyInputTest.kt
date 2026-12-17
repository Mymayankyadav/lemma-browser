// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.agent.classify

import org.lemma.browser.agent.DriveBrowser
import org.lemma.browser.agent.DriveKey
import org.lemma.browser.agent.DriveMode
import org.lemma.browser.agent.DriveScheduler
import org.lemma.browser.agent.DriveStep
import org.lemma.browser.agent.DriveTab
import org.lemma.browser.agent.ElementRef
import org.lemma.browser.agent.GuardLease
import org.lemma.browser.agent.PreparedBrowserStep
import org.lemma.browser.agent.SensitiveEditorRefusal
import org.lemma.browser.agent.StepContext
import org.lemma.browser.agent.StepOutcome
import org.lemma.browser.agent.StepPermission
import org.lemma.browser.agent.StepRunner
import org.lemma.browser.agent.StepTarget
import org.lemma.browser.agent.TargetRect
import org.lemma.browser.agent.keys.KeyInput
import java.net.URI
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CompletionException
import java.util.concurrent.CompletionStage
import java.util.concurrent.TimeUnit

object KeyInputTest {
    @JvmStatic fun main(args: Array<String>) {
        val codes = mapOf(
            DriveKey.ENTER to 66, DriveKey.ESCAPE to 111, DriveKey.TAB to 61, DriveKey.SHIFT_TAB to 61,
            DriveKey.BACKSPACE to 67, DriveKey.DELETE to 112, DriveKey.ARROW_UP to 19, DriveKey.ARROW_DOWN to 20,
            DriveKey.ARROW_LEFT to 21, DriveKey.ARROW_RIGHT to 22, DriveKey.HOME to 122, DriveKey.END to 123,
            DriveKey.PAGE_UP to 92, DriveKey.PAGE_DOWN to 93, DriveKey.SPACE to 62,
        )
        check(codes.keys == DriveKey.entries.toSet())
        for ((key, code) in codes) {
            val strokes = KeyInput.plan(key, 10)
            check(strokes.size == 10)
            check(strokes.all { it.keyCode == code && it.metaState == if (key == DriveKey.SHIFT_TAB) 1 else 0 })
            check(strokes.map { it.offsetMillis } == (0L..720L step 80L).toList())
            check(KeyInput.plan(key, 1).single().offsetMillis == 0L)
        }
        check(runCatching { KeyInput.plan(DriveKey.ENTER, 0) }.isFailure)
        check(runCatching { KeyInput.plan(DriveKey.ENTER, 11) }.isFailure)
        lateFocusedSensitivity()
    }

    /** The editor was plain at prepare. Only the live commit boundary discovers the sensitive field. */
    private fun lateFocusedSensitivity() {
        val edit = DriveStep.TypeFocused("Science")
        val field = StepTarget(ElementRef("123-456-789:1", "e1"), "textbox", "Shelf", "text", false,
            null, null, emptyList(), true, TargetRect(0f, 0f, 20f, 20f))
        val events = mutableListOf<String>()
        val browser = object : DriveBrowser {
            override fun isAvailable() = true
            override fun tabs() = listOf(DriveTab("t1", "", false, true))
            override fun prepare(step: DriveStep): CompletionStage<PreparedBrowserStep?> {
                events += "prepare"
                check(step === edit)
                return CompletableFuture.completedFuture(object : PreparedBrowserStep {
                    override val context = StepContext(step, "t1", URI("https://shop.test/"), target = field)
                    override fun screenPresentation() = CompletableFuture.completedFuture(true)
                })
            }
            override fun perform(step: PreparedBrowserStep, stillAuthorized: () -> Boolean): CompletionStage<Boolean> {
                check(step.context.step === edit && stillAuthorized())
                events += "attempt"
                return CompletableFuture.failedFuture(CompletionException(SensitiveEditorRefusal()))
            }
            override fun cancelInput() = Unit
        }
        val scheduler = object : DriveScheduler {
            override fun nowMillis() = 0L
            override fun dispatch(action: () -> Unit) = action()
            override fun after(delayMillis: Long, action: () -> Unit): AutoCloseable {
                if (delayMillis == 0L) action()
                return AutoCloseable { }
            }
        }
        val postCheck = CompletableFuture<Boolean>()
        val runner = StepRunner(browser, { StepPermission.Allow }, {
            events += "arm"
            CompletableFuture.completedFuture(object : GuardLease {
                override fun finish() = postCheck.also { events += "finish" }
                override fun cancel() = Unit
            })
        }, {}, scheduler)
        check(runner.giveBack())
        val pending = runner.run(listOf(edit, DriveStep.Key(DriveKey.ENTER)))
        check(!pending.isDone && runner.state.handOff == null) { "Handoff must wait for guard completion" }
        check(postCheck.complete(true))
        val result = pending.get(1, TimeUnit.SECONDS).single()
        check(result.outcome == StepOutcome.YOUR_TURN && result.code == "secure_field")
        check(runner.state.mode == DriveMode.YOUR_TURN)
        val masked = checkNotNull(runner.state.handOff?.target)
        check(masked.sensitive && masked.name == "Sensitive field" && masked.fields.isEmpty())
        check(events == listOf("prepare", "arm", "attempt", "finish")) { "No retry or subsequent Enter: $events" }
    }
}
