// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.companion.drive

import android.content.Context
import android.view.ViewGroup
import java.io.OutputStream

/** Sample-only access to the exact mounted content and local PDF writer. */
object TaskFileTarget {
    fun versions(context: Context, pair: DriveVersionPair, save: () -> Unit): ViewGroup =
        VersionCompare.text(context, pair, compareLines(checkNotNull(pair.before.text), checkNotNull(pair.after.text)), save)

    fun sources(context: Context, lines: List<DriveSourceLine>, save: () -> Unit): ViewGroup =
        SourceListPage.content(context, TaskFileInputs.sources(lines),
            { line -> checkNotNull(line.openSource)({ true }) { it?.close() } }, { save() })

    fun pdf(context: Context, lines: List<DriveSourceLine>, out: OutputStream) =
        SourceListPage.write(context, lines, out)
}
