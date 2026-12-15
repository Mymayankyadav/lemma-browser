// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.companion.drive

import org.lemma.browser.shell.companion.DriveTaskHeaderState

/** The embedding app supplies the task snapshot from its authenticated task channel.
 * Do not construct it from Companion messages or infer it from a page.
 */
data class DriveTaskSnapshot(
    val task: DriveTaskRef,
    val title: String,
    val state: DriveTaskHeaderState,
    val files: List<StagedFile> = emptyList(),
    val reports: List<ResearchReport> = emptyList(),
)

/** The public, opt-in boundary between the existing Companion and the task host.
 * Stop must retire the task and stop its browser session, not just dismiss the pane.
 * snapshot() is a local, non-blocking read on the UI thread.
 */
class DriveTaskCompanionHost(
    val operations: DriveTaskHost,
    val snapshot: () -> DriveTaskSnapshot?,
    val stopTask: (DriveTaskRef) -> Unit,
    val pickFile: ((DriveTaskFile?) -> Unit) -> Unit,
    val viewSettings: () -> Unit,
    val enabled: Boolean = false,
)
