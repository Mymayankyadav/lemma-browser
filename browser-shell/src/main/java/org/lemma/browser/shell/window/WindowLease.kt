// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.window

/**
 * B60: how long Private may stay unlocked while its window is not in front. Private counts Lemma's browser as one
 * place: changing between its two windows is not leaving it. Everything else is.
 *
 * Only a switch that Lemma started keeps Private open, and only until the other window reports in or the deadline
 * passes. Any call may come from a Binder thread; the owner posts the lock itself to its UI thread.
 */
internal class WindowLease(private val limitMillis: Long = LIMIT_MILLIS) {
    enum class Place { AWAY, PRIVATE, TO_PERSONAL, PERSONAL, TO_PRIVATE }

    private var state = Place.AWAY
    private var deadline = 0L

    @get:Synchronized
    val place: Place get() = state

    /** Private is unlocked behind the Personal window, or on the way from one to the other. */
    @Synchronized
    fun held(now: Long): Boolean = when (state) {
        Place.PERSONAL -> true
        Place.TO_PERSONAL, Place.TO_PRIVATE -> now < deadline
        Place.AWAY, Place.PRIVATE -> false
    }

    /** False means Private came to the front without a switch by Lemma: whatever was open must be locked. */
    @Synchronized
    fun privateInFront(now: Long): Boolean {
        val kept = when (state) {
            Place.PRIVATE -> true
            Place.TO_PRIVATE, Place.TO_PERSONAL -> now < deadline
            Place.PERSONAL, Place.AWAY -> false
        }
        state = Place.PRIVATE
        return kept
    }

    /** Call before Lemma asks Android for the Personal window. */
    @Synchronized
    fun startPersonal(now: Long): Boolean = start(Place.PRIVATE, Place.TO_PERSONAL, now)

    /** The Personal window calls this before it asks Android for the Private window. */
    @Synchronized
    fun startPrivate(now: Long): Boolean = start(Place.PERSONAL, Place.TO_PRIVATE, now)

    private fun start(from: Place, to: Place, now: Long): Boolean {
        if (state != from) return false
        state = to
        deadline = now + limitMillis
        return true
    }

    /** The Personal window is in front. It can continue a switch, never open one after the event. */
    @Synchronized
    fun personalInFront(now: Long): Boolean {
        when (state) {
            Place.PERSONAL -> return true
            Place.TO_PERSONAL, Place.TO_PRIVATE -> if (now < deadline) {
                state = Place.PERSONAL
                return true
            }
            Place.AWAY, Place.PRIVATE -> return false
        }
        state = Place.AWAY
        return false
    }

    /** Android refused a switch; the window that asked is still in front. */
    @Synchronized
    fun switchFailed() {
        state = when (state) {
            Place.TO_PERSONAL -> Place.PRIVATE
            Place.TO_PRIVATE -> Place.PERSONAL
            else -> state
        }
    }

    /** The Private window is no longer in front. True while a switch by Lemma explains it. */
    @Synchronized
    fun privateLeft(now: Long): Boolean {
        if (held(now)) return true
        state = Place.AWAY
        return false
    }

    /**
     * The Personal window left the screen, its process ended or the link to it broke. True means the lock is due.
     * A Private window that is already in front no longer depends on Personal.
     */
    @Synchronized
    fun personalLeft(): Boolean {
        if (state != Place.PERSONAL && state != Place.TO_PRIVATE) return false
        state = Place.AWAY
        return true
    }

    /** Neither window reported in. True means the lock is due. */
    @Synchronized
    fun expire(now: Long): Boolean {
        if ((state != Place.TO_PERSONAL && state != Place.TO_PRIVATE) || now < deadline) return false
        state = Place.AWAY
        return true
    }

    /** Home, screen off, Stop, or the end of the tray. True means the lock was still open. */
    @Synchronized
    fun end(): Boolean {
        val open = state != Place.AWAY
        state = Place.AWAY
        return open
    }

    companion object {
        const val LIMIT_MILLIS = 3_000L
    }
}
