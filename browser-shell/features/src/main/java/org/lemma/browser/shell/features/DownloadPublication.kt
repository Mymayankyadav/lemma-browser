// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.features

/** Record the allocated final location and return a rollback to run if file publication fails. */
internal typealias BeforeDownloadPublish = (String) -> Runnable

internal fun publishDownload(
    location: String,
    beforePublish: BeforeDownloadPublish?,
    publish: () -> Unit,
) {
    val rollback = beforePublish?.invoke(location)
    try {
        publish()
    } catch (failure: Exception) {
        if (rollback != null) runCatching { rollback.run() }.exceptionOrNull()?.let(failure::addSuppressed)
        throw failure
    }
}
