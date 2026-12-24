// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.approvals.look

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.view.View
import android.view.animation.LinearInterpolator
import android.view.animation.PathInterpolator

/** One linear clock. Each track uses its own curve, sampled from the current value even on reversal. */
internal class LineClock(private val view: View) : View.OnAttachStateChangeListener {
    private val curves by lazy {
        LineMotion.curves.mapValues { (_, p) -> PathInterpolator(p[0], p[1], p[2], p[3]) }
    }
    private var animator: ValueAnimator? = null
    private var finish: (() -> Unit)? = null

    init { view.addOnAttachStateChangeListener(this) }

    fun cancel() {
        val previous = animator
        animator = null
        finish = null
        previous?.cancel()
    }

    fun play(
        name: String,
        vararg tracks: Pair<String, (Float) -> Unit>,
        done: () -> Unit = {},
    ) {
        cancel()
        val motion = LineMotion.motions.getValue(name)
        val end = {
            tracks.forEach { it.second(1f) }
            done()
        }
        if (!ValueAnimator.areAnimatorsEnabled() || !view.isShown || !view.isAttachedToWindow) return end()
        val updates = tracks.map { (key, update) ->
            val timing = motion.part(key)
            val curve = curves.getValue(timing.curve)
            val frame: (Long) -> Unit = { t -> update(curve.getInterpolation(timing.fraction(t))) }
            frame
        }
        finish = end
        val next = ValueAnimator.ofInt(0, motion.ms).apply {
            duration = motion.ms.toLong()
            interpolator = LinearInterpolator()
            addUpdateListener { clock ->
                val time = (clock.animatedValue as Int).toLong()
                updates.forEach { it(time) }
            }
            addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: Animator) {
                    if (animation !== animator) return
                    animator = null
                    finish = null
                    done()
                }
            })
        }
        animator = next
        next.start()
    }

    override fun onViewAttachedToWindow(v: View) = Unit
    override fun onViewDetachedFromWindow(v: View) {
        val end = finish
        cancel()
        end?.invoke()
    }
}
