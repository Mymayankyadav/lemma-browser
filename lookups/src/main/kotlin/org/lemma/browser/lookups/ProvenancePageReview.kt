// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.lookups

import java.net.URI
import org.lemma.browser.agent.DriveStep
import org.lemma.browser.agent.ElementRef
import org.lemma.browser.agent.StepContext
import org.lemma.browser.agent.StepTarget
import org.lemma.browser.agent.TargetRect
import org.lemma.browser.agent.classify.ClassifiedAction
import org.lemma.browser.agent.classify.DriveClassifier
import org.lemma.browser.agent.classify.ReviewElement

/** Reuse the BF4 classifier on bounded signals. These targets are never sent to a runner. */
internal object ProvenancePageReview {
    private val classifier = DriveClassifier()
    private val ref = ElementRef("123-456:1", "e1")
    private val boundaryActions = setOf(
        ClassifiedAction.ORDER, ClassifiedAction.PAYMENT, ClassifiedAction.CREDENTIALS, ClassifiedAction.SIGN_IN,
        ClassifiedAction.SEND, ClassifiedAction.ACCOUNT_CREATE, ClassifiedAction.ACCOUNT_CHANGE,
        ClassifiedAction.DELETE, ClassifiedAction.UPLOAD, ClassifiedAction.CART,
    )

    fun quarantined(page: URI, elements: List<ReviewElement>): Boolean {
        if (classifier.review(page, elements) != null) return true
        return elements.filter { it.role == "button" }.any { element ->
            val target = StepTarget(ref, element.role, element.name, element.type, false, null, null,
                emptyList(), true, TargetRect(0f, 0f, 0f, 0f))
            classifier.classify(StepContext(DriveStep.Click(ref), "image-provenance", page, target = target)) in boundaryActions
        }
    }
}
