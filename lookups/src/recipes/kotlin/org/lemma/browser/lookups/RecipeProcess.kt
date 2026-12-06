// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.lookups

internal fun isDedicatedRecipeProcess(
    packageName: String,
    applicationProcess: String?,
    currentProcess: String?,
): Boolean {
    if (applicationProcess.isNullOrBlank()) return false
    val appProcess = if (applicationProcess.startsWith(":")) packageName + applicationProcess else applicationProcess
    val recipeProcess = "$packageName:lemma_recipe"
    return currentProcess == recipeProcess && appProcess != recipeProcess
}
