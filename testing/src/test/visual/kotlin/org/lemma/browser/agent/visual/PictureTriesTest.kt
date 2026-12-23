// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.agent.visual

import org.lemma.browser.agent.*
import java.net.URI
import java.util.concurrent.CompletableFuture

/**
 * B66 · when a lost picture is taken again, for a permission card and for a step at a point. The point cases run through
 * the real [StepRunner] as well. A picture here is a scripted answer after a scripted time.
 */
object PictureTriesTest {
    private class Clock : DriveScheduler {
        private class Task(val at: Long, val action: () -> Unit)
        private val tasks = mutableListOf<Task>()
        var now = 1_000L
        override fun nowMillis() = now
        override fun dispatch(action: () -> Unit) = action()
        override fun after(delayMillis: Long, action: () -> Unit): AutoCloseable {
            val task = Task(now + delayMillis, action)
            tasks += task
            return AutoCloseable { tasks.remove(task) }
        }
        fun advance(millis: Long) {
            val until = now + millis
            while (true) {
                val task = tasks.minByOrNull { it.at }?.takeIf { it.at <= until } ?: break
                tasks.remove(task)
                now = task.at
                task.action()
            }
            now = until
        }
    }

    private class Shot<T>(val after: Long, val take: PictureTake<T>)

    /** Each call is one complete capture. The camera counts them and answers in the scripted order. */
    private class Camera<T>(val clock: Clock, vararg shots: Shot<T>) {
        private val script = ArrayDeque(shots.toList())
        val begun = mutableListOf<Long>()
        fun take(): CompletableFuture<PictureTake<T>> {
            begun += clock.now
            val shot = script.removeFirst()
            return CompletableFuture<PictureTake<T>>().also { reply -> clock.after(shot.after) { reply.complete(shot.take) } }
        }
    }

    private fun <T> expired(after: Long = 2_200L) = Shot<T>(after, PictureTake.lost("deadline"))
    private fun <T> lost(reason: String?) = Shot<T>(100L, PictureTake.lost(reason))
    private fun same(after: Long = 300L) = Shot(after, PictureTake.of(true))
    private fun differs() = Shot(300L, PictureTake.of(false))
    private fun <T> CompletableFuture<T>.now(): T {
        check(isDone) { "still waiting" }
        return join()
    }

    @JvmStatic
    fun main(args: Array<String>) {
        words()
        card()
        point()
        everythingIsCheckedAgain()
        onlyBeforeTheFirstInput()
        clock()
        steps()
        println("B66 picture tries, press clock and step limit checks passed")
    }

    private fun words() {
        check(PictureTries.EXTRA == 2)
        for (word in listOf("deadline", "mutation", "scroll", "plan", "replaced", "secrets")) check(PictureTries.word(word) == word)
        for (text in listOf(null, "", "Deadline", "deadline ", "Card 4111 1111 1111 1111", "https://shop.test/?q=me")) {
            check(PictureTries.word(text) == "other")
            check(PictureTake.lost(text).lost == "other")
        }
    }

    /** The card waits for one picture and never presses, so any loss that the page reports is worth a new capture. */
    private fun card() {
        fun run(vararg shots: Shot<String>, before: (Int) -> Boolean = { true }): Pair<String?, Int> {
            val clock = Clock()
            val camera = Camera(clock, *shots)
            val picture = PictureTries.take(PictureTries.EXTRA, { before(camera.begun.size) }, { true }, once = camera::take)
            clock.advance(20_000)
            return picture.now().picture to camera.begun.size
        }
        val good = Shot(300L, PictureTake.of("element"))
        check(run(good) == "element" to 1)
        check(run(expired(), good) == "element" to 2)
        check(run(expired(), expired(), good) == "element" to 3)
        check(run(expired(), expired(), expired(), good) == null to 3) { "the number of tries is fixed" }
        check(run(lost("mutation"), good) == "element" to 2) { "as for a held request" }
        check(run(Shot(300L, PictureTake.of(null)), good) == null to 1) { "no reason from the page, no new try" }
        check(run(expired(), good, before = { false }) == null to 1) { "Stop, an answer, a navigation or a newer card ends it" }
        check(run(expired(), expired(), good, before = { it < 2 }) == null to 2)
    }

    private class Aim(vararg shots: Shot<Boolean>, extra: Int = PictureTries.EXTRA) {
        val clock = Clock()
        val camera = Camera(clock, *shots)
        val pictures = PressPictures(clock::nowMillis, extra)
        var allowed = true
        val answer = pictures.match({ allowed }, camera::take)
    }

    private fun point() {
        fun run(vararg shots: Shot<Boolean>): Pair<Boolean, Int> = Aim(*shots).run {
            clock.advance(20_000)
            answer.now() to camera.begun.size
        }
        check(run(same()) == true to 1)
        check(run(expired(), same()) == true to 2)
        check(run(expired(), expired(), same()) == true to 3)
        check(run(expired(), expired(), expired(), same()) == false to 3) { "lost every time" }
        check(run(differs(), same()) == false to 1) { "a picture that differs is refused at once" }
        check(run(expired(), differs(), same()) == false to 2) { "only the last picture counts" }
        for (reason in listOf("mutation", "scroll", "resize", "pointerdown", "plan", "replaced", "anything else", null)) {
            check(run(lost(reason), same()) == false to 1) { "$reason is not a proof that ran out" }
            check(run(expired(), lost(reason), same()) == false to 2)
        }
        check(run(Shot(300L, PictureTake.of(null)), same()) == false to 1)
    }

    private fun everythingIsCheckedAgain() {
        // What allows the press goes away while the first picture is taken: there is no second one.
        Aim(expired(), same()).run {
            clock.advance(1_000)
            allowed = false
            clock.advance(20_000)
            check(!answer.now() && camera.begun.size == 1)
        }
        // It goes away while the last, good picture is taken: that picture allows nothing.
        Aim(expired(), same()).run {
            clock.advance(2_300)
            check(camera.begun.size == 2)
            allowed = false
            clock.advance(20_000)
            check(!answer.now())
        }
        // Not allowed at the start: no picture at all.
        val clock = Clock()
        val camera = Camera(clock, same())
        check(!PressPictures(clock::nowMillis).match({ false }, camera::take).now() && camera.begun.isEmpty())
    }

    private fun onlyBeforeTheFirstInput() {
        for (first in listOf(same(), differs(), lost("mutation"))) Aim(first, same()).run {
            clock.advance(5_000)
            answer.now()
            check(!pictures.match({ true }, camera::take).now() && camera.begun.size == 1) { "one answer for one press" }
        }
        // The second tap of a double tap comes after the first was sent. It has no further try.
        Aim(expired(), same(), extra = 0).run {
            clock.advance(5_000)
            check(!answer.now() && camera.begun.size == 1)
        }
    }

    private fun clock() {
        // One picture: the time runs from its start, as before.
        Aim(same(1_900)).run {
            clock.advance(1_900)
            check(answer.now() && pictures.elapsed() == 1_900L && !pictures.expired())
            clock.advance(599)
            check(!pictures.expired())
            clock.advance(1)
            check(pictures.expired()) { "2.5 seconds after the start of the picture" }
        }
        // Taken again: the time runs from the start of the picture that allowed the press, not from the first one and
        // not from the comparison.
        Aim(expired(2_200), expired(2_400), same(1_900)).run {
            clock.advance(6_500)
            check(answer.now() && camera.begun == listOf(1_000L, 3_200L, 5_600L))
            check(pictures.elapsed() == 1_900L && !pictures.expired())
            clock.advance(600)
            check(pictures.expired())
        }
        // A good picture that itself took too long is still too old.
        Aim(expired(), same(2_500)).run {
            clock.advance(4_700)
            check(answer.now() && pictures.expired())
        }
        // A loss that is not tried again does not start the time again.
        Aim(lost("scroll"), same()).run {
            clock.advance(2_500)
            check(!answer.now() && pictures.expired())
        }
    }

    /** One tap through the real runner. The browser takes its pictures exactly as the press path does. */
    private class Seat(vararg shots: Shot<Boolean>, val pause: Long = 200L) : DriveBrowser {
        val clock = Clock()
        val camera = Camera(clock, *shots)
        var available = true
        var permission: StepPermission = StepPermission.Allow
        var samePage = true
        var presses = 0
        var pressedAt = 0L
        private var running: Any? = null
        private var code: String? = null
        override fun isAvailable() = available
        override fun tabs() = listOf(DriveTab("t1", "", false, true))
        override fun knowsScreenshot(step: DriveStep) = true
        override fun takeRefusal() = code.also { code = null }
        override fun cancelInput() { running = null }
        override fun prepare(step: DriveStep) = CompletableFuture.completedFuture<PreparedBrowserStep?>(object : PreparedBrowserStep {
            override val context = StepContext(step, "t1", URI("https://shop.test/"))
        })
        override fun perform(step: PreparedBrowserStep, stillAuthorized: () -> Boolean): CompletableFuture<Boolean> {
            val own = Any().also { running = it }
            val pictures = PressPictures(clock::nowMillis)
            fun allowed() = running === own && samePage && stillAuthorized()
            return pictures.match(::allowed, camera::take).thenCompose { matched ->
                val pressed = CompletableFuture<Boolean>()
                if (!matched) {
                    code = "stale_screenshot"
                    pressed.complete(false)
                } else clock.after(pause) {
                    val ready = allowed() && !pictures.expired()
                    if (ready) {
                        presses++
                        pressedAt = clock.now
                    }
                    pressed.complete(ready)
                }
                pressed
            }
        }
        val runner = StepRunner(this, { permission }, {
            CompletableFuture.completedFuture(object : GuardLease {
                override fun finish() = CompletableFuture.completedFuture(true)
                override fun cancel() = Unit
            })
        }, {}, clock, {})
        val result: CompletableFuture<List<StepResult>>
        init {
            check(runner.giveBack())
            result = runner.run(listOf(DriveStep.PointTap(ScreenshotRef("s1"), ScreenPoint(10, 10))))
        }
        fun outcome() = result.now().single().outcome
    }

    private fun steps() {
        Seat(expired(), expired(), same()).run {
            clock.advance(14_000)
            check(outcome() == StepOutcome.APPLIED && presses == 1 && camera.begun.size == 3)
            check(pressedAt - camera.begun.last() < PressPictures.LIMIT_MS)
        }
        Seat(expired(), expired(), expired(), same()).run {
            clock.advance(14_000)
            check(outcome() == StepOutcome.FAILED && result.now().single().code == "stale_screenshot")
            check(presses == 0 && camera.begun.size == 3)
        }
        // Every way to end a step between two tries. None may take another picture or press.
        val endings = mapOf<String, Seat.() -> Unit>(
            "Stop" to { runner.stop() },
            "the Owner's touch" to { runner.pause(PauseReason.TOUCH) },
            "Take over" to { runner.pause(PauseReason.TAKE_OVER) },
            "a page left" to { samePage = false },
            "a rule that changed" to { permission = StepPermission.Block },
            "a browser that is not in front" to { available = false },
        )
        for ((name, end) in endings) {
            Seat(expired(), same()).run {
                clock.advance(1_000)
                end()
                clock.advance(30_000)
                check(result.isDone && outcome() != StepOutcome.APPLIED && presses == 0 && camera.begun.size == 1) { "$name before a new try" }
            }
            Seat(expired(), same()).run {
                clock.advance(2_600)
                check(camera.begun.size == 2 && presses == 0)
                end()
                clock.advance(30_000)
                check(result.isDone && outcome() != StepOutcome.APPLIED && presses == 0) { "$name after the last picture, before the press" }
            }
        }
        // The step's own 15 seconds started once. New tries do not move them, and what comes later presses nothing.
        Seat(expired(6_000), expired(6_000), same(6_000)).run {
            clock.advance(14_999)
            check(!result.isDone && camera.begun.size == 3)
            clock.advance(1)
            check(outcome() == StepOutcome.FAILED)
            clock.advance(30_000)
            check(presses == 0 && camera.begun.size == 3)
        }
        Seat(expired(8_000), expired(8_000), same()).run {
            clock.advance(60_000)
            check(outcome() == StepOutcome.FAILED && presses == 0 && camera.begun.size == 2) { "no try after the step ended" }
        }
    }
}
