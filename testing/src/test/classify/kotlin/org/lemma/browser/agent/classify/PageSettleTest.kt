// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.agent.classify

import org.lemma.browser.agent.settle.PageSettle
import org.lemma.browser.agent.settle.PageSettle.Status

object PageSettleTest {
    @JvmStatic fun main(args: Array<String>) {
        val quiet = PageSettle.Observation(1L, 0L, 0L, 0)
        val tracker = PageSettle(0)
        check(tracker.observe(0, quiet) == Status.WAITING)
        check(tracker.observe(499, quiet) == Status.WAITING)
        check(tracker.observe(500, quiet) == Status.SETTLED)

        val busy = PageSettle(0)
        check(busy.observe(0, quiet) == Status.WAITING)
        check(busy.observe(300, quiet.copy(mutationRevision = 1L)) == Status.WAITING)
        check(busy.observe(500, quiet.copy(mutationRevision = 1L, requestRevision = 1L, requestsInFlight = 1)) == Status.WAITING)
        val completed = quiet.copy(mutationRevision = 1L, requestRevision = 2L)
        check(busy.observe(700, completed) == Status.WAITING)
        check(busy.observe(1199, completed) == Status.WAITING)
        check(busy.observe(1200, completed) == Status.SETTLED)

        val changed = PageSettle(0)
        check(changed.observe(0, quiet) == Status.WAITING)
        check(changed.observe(499, quiet.copy(document = 2L)) == Status.WAITING)
        check(changed.observe(998, quiet.copy(document = 2L)) == Status.WAITING)
        check(changed.observe(999, quiet.copy(document = 2L)) == Status.SETTLED)

        val unknown = PageSettle(0)
        check(unknown.observe(0, quiet) == Status.WAITING)
        check(unknown.observe(499, null) == Status.WAITING)
        check(unknown.observe(500, quiet) == Status.WAITING)
        check(unknown.observe(999, quiet) == Status.WAITING)
        check(unknown.observe(1000, quiet) == Status.SETTLED)

        val cap = PageSettle(0)
        check(cap.observe(7999, null) == Status.WAITING)
        check(cap.observe(8000, quiet) == Status.TIMED_OUT)
    }
}
