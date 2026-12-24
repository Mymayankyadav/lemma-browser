// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.companion.drive

import android.net.Uri
import java.time.Instant

/** Access is explicit; an upload-only file does not grant Main read access. */
enum class FileAccess(val wire: String, val label: String) {
    MAIN_CAN_READ("read", "Main can read"),
    UPLOAD_ONLY("upload", "Upload only"),
}

data class DriveTaskFile @JvmOverloads constructor(
    val uri: Uri,
    val name: String,
    val size: Long,
    val access: FileAccess = FileAccess.UPLOAD_ONLY,
    val mime: String? = null,
) {
    init {
        require(name.isNotBlank() && name.codePointCount(0, name.length) <= 120)
        require(name.none { it.isISOControl() || it in '\u202a'..'\u202e' || it in '\u2066'..'\u2069' })
        require(size in 0..20L * 1024 * 1024)
    }
}

data class StagedFile(
    val ref: String,
    val name: String,
    val version: Int,
    val size: Long,
    val access: FileAccess,
    val savedBy: String,
    val expiresAt: Instant,
)
