// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.agent.visual

import java.util.concurrent.CompletableFuture

/** One complete attempt at a picture of the page: what it gave, or the reason the page gave for losing it. */
internal class PictureTake<out T> private constructor(val picture: T?, val lost: String?) {
    companion object {
        /** Null is no picture for a reason of the browser's own. That is never tried again. */
        fun <T> of(picture: T?): PictureTake<T> = PictureTake(picture, null)
        fun lost(reported: String?): PictureTake<Nothing> = PictureTake(null, PictureTries.word(reported))
    }
}

/**
 * B66 · The page proves for two seconds that nothing changed while its picture was taken. On a slow device those two
 * seconds can run out first. Then the picture may be taken again: a new capture with a proof of its own, a fixed
 * number of times.
 */
internal object PictureTries {
    /** The tries after the first one. */
    const val EXTRA = 2
    /** The page's word for a proof that ran out of time. Every other word means that something happened. */
    const val EXPIRED = "deadline"

    private val words = setOf(EXPIRED, "plan", "mutation", "scroll", "resize", "input", "change", "pointerdown", "keydown",
        "beforetoggle", "fullscreenchange", "selectionchange", "ended", "cleared", "replaced", "region-limit", "viewport",
        "unstable-after-paint", "proved", "not-started", "not-called", "credentials", "snapshot", "secrets", "scan-limit", "paint")

    /** What the log may say. The reply comes from the page's process, so only a known word is repeated. */
    fun word(reported: String?): String = reported?.takeIf(words::contains) ?: "other"

    /** [again] looks at the reason, [wanted] at everything that must still hold. Both are asked before each new try. */
    fun <T> take(
        extra: Int, wanted: () -> Boolean, again: (String) -> Boolean, beforeAgain: () -> Unit = {},
        once: () -> CompletableFuture<PictureTake<T>>,
    ): CompletableFuture<PictureTake<T>> = once().thenCompose { taken ->
        if (taken.lost != null && extra > 0 && again(taken.lost) && wanted()) {
            beforeAgain()
            take(extra - 1, wanted, again, beforeAgain, once)
        } else CompletableFuture.completedFuture(taken)
    }
}

/**
 * The fresh picture that must show what Claude's screenshot shows before a step at a point goes on, and the time since
 * it was begun. A press is allowed for [LIMIT_MS] from the start of the picture that allowed it. A picture taken again
 * is a new one, so its time starts again with it. Nothing else does.
 */
internal class PressPictures(private val now: () -> Long, private val extra: Int = PictureTries.EXTRA) {
    private var started = now()
    private var asked = false

    fun elapsed(): Long = now() - started
    fun expired(): Boolean = elapsed() >= LIMIT_MS

    /**
     * True only if the last picture was there, [compare] found the same in it, and [allowed] still holds. A picture that
     * differs ends it, and so does every loss but an expired proof. It answers once: whatever follows the answer, there
     * is no new picture for this press.
     */
    fun match(allowed: () -> Boolean, compare: () -> CompletableFuture<PictureTake<Boolean>>): CompletableFuture<Boolean> {
        if (asked || !allowed()) return CompletableFuture.completedFuture(false)
        asked = true
        return PictureTries.take(extra, allowed, { it == PictureTries.EXPIRED }, { started = now() }, compare)
            .thenApply { it.picture == true && allowed() }
    }

    companion object {
        const val LIMIT_MS = 2_500L
    }
}
