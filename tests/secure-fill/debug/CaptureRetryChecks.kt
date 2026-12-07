// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.agent

import java.util.concurrent.CompletableFuture

/** Exercises the capture retry used by PageMapper with controlled Gecko replies. */
object CaptureRetryChecks {
    // Mirrors JSONObject.NULL, which also compares equal to Kotlin null.
    private object WithdrawnPlan {
        override fun equals(other: Any?) = other === this || other == null
        override fun hashCode() = 0
    }

    fun awaitsFreshProofAfterWithdrawal() {
        val first = CompletableFuture<Any?>()
        val next = CompletableFuture<Any?>()
        val replies = listOf(first, next).iterator()
        val freshPlan = Any()
        val freshProof = CompletableFuture<String?>()
        var attempts = 0
        var proofs = 0
        val image = captureWithRetry(2, { true }, { attempts++; replies.next() }, WithdrawnPlan) { plan, _ ->
            check(plan === freshPlan)
            proofs++
            freshProof
        }

        check(attempts == 1 && proofs == 0 && !image.isDone)
        first.complete(WithdrawnPlan)
        check(attempts == 2 && proofs == 0 && !image.isDone)
        next.complete(freshPlan)
        check(attempts == 2 && proofs == 1 && !image.isDone)
        freshProof.complete("verified crop")
        check(image.getNow(null) == "verified crop")
    }

    fun refusesMalformedRepliesAndFailedTransport() {
        val missing = CompletableFuture.completedFuture<Any?>(null)
        val malformed = CompletableFuture.completedFuture<Any?>(false)
        val failed = CompletableFuture<Any?>().apply { completeExceptionally(IllegalStateException("Port gone")) }
        for (reply in listOf(missing, malformed, failed)) {
            var attempts = 0
            var plans = 0
            val image = captureWithRetry<String>(2, { true }, { attempts++; reply }, WithdrawnPlan) { _, _ ->
                plans++
                CompletableFuture.completedFuture(null)
            }
            val expectedPlans = if (reply === failed) 0 else 1
            check(image.isDone && image.getNow(null) == null)
            check(attempts == 1 && plans == expectedPlans)
        }

        var attempts = 0
        val image = captureWithRetry<String>(2, { true }, { attempts++; CompletableFuture.completedFuture(Any()) },
            WithdrawnPlan) { _, _ ->
            CompletableFuture<String?>().apply { completeExceptionally(IllegalStateException("Port gone")) }
        }
        check(image.isDone && image.getNow(null) == null && attempts == 1)
    }

    fun stopsWhenTheBudgetOrCurrentDocumentIsLost() {
        for ((retries, allowedAttempts) in listOf(0 to 1, 2 to 3)) {
            var attempts = 0
            var proofs = 0
            val image = captureWithRetry<String>(retries, { true }, {
                attempts++
                CompletableFuture.completedFuture(WithdrawnPlan)
            }, WithdrawnPlan) { _, _ ->
                proofs++
                CompletableFuture.completedFuture(null)
            }
            check(image.isDone && image.getNow(null) == null && attempts == allowedAttempts && proofs == 0)
        }

        val begin = CompletableFuture<Any?>()
        var current = true
        var attempts = 0
        var proofs = 0
        val image = captureWithRetry<String>(2, { current }, { attempts++; begin }, WithdrawnPlan) { _, _ ->
            proofs++
            CompletableFuture.completedFuture(null)
        }
        current = false
        begin.complete(WithdrawnPlan)
        check(image.isDone && image.getNow(null) == null && attempts == 1 && proofs == 0)
    }

    fun sharesTheBudgetWithCaptureEndInvalidation() {
        val invalidatedPlan = Any()
        val freshPlan = Any()
        val replies = listOf(WithdrawnPlan, invalidatedPlan, freshPlan).iterator()
        var attempts = 0
        val provedPlans = mutableListOf<Any?>()
        val image = captureWithRetry(2, { true }, {
            attempts++
            CompletableFuture.completedFuture(replies.next())
        }, WithdrawnPlan) { plan, invalidate ->
            provedPlans += plan
            if (plan === invalidatedPlan) {
                invalidate()
                CompletableFuture.completedFuture(null)
            } else {
                check(plan === freshPlan)
                CompletableFuture.completedFuture("verified crop")
            }
        }
        check(image.getNow(null) == "verified crop")
        check(attempts == 3 && provedPlans == listOf(invalidatedPlan, freshPlan))
    }
}
