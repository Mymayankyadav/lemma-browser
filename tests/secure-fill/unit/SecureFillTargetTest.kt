// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.sample

import org.junit.Test
import org.lemma.browser.securefill.SecureFillTargetChecks

class SecureFillTargetTest {
    @Test fun secureFillClassifiesTheScreenedFieldAndFormMetadata() =
        SecureFillTargetChecks.classificationUsesScreenedFieldAndFormEvidence()

    @Test fun secureFillRefusesMissingOrIncompleteClassificationEvidence() =
        SecureFillTargetChecks.missingOrIncompleteClassificationEvidenceRefusesFill()
}
