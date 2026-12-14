// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.companion

/** A validated, local-only share. Preparing it cannot reach CompanionTransport. */
internal data class CompanionHandoffDraft(val text: String, val photo: CaptureDraft) {
    fun install(thread: CompanionThread, drafts: CompanionDrafts) {
        drafts.openHandOff(thread, text, photo)
    }
}

/** The shell's nullable entry makes missing mounts and private tabs fail before reading input. */
internal class CompanionHandoff(
    private val currentPage: () -> CompanionTab?,
    private val access: CompanionAccess,
    private val preparePhoto: (CompanionTab, ByteArray) -> CaptureDraft,
    private val present: (CompanionHandoffDraft) -> Boolean,
) {
    private fun open(text: String, jpeg: ByteArray): Boolean {
        if (!validQuestion(text) || !handoffJpegInput(jpeg)) return false
        val page = currentPage() ?: return false
        if (access.captureRefusal(page) != null) return false
        // The caller retains its array. Neither later mutations nor source metadata enter the draft.
        val owned = jpeg.copyOf()
        if (!handoffJpegInput(owned)) return false
        val photo = try {
            preparePhoto(page, owned)
        } catch (_: Exception) {
            return false
        }
        if (currentPage() != page || access.captureRefusal(page) != null) return false
        return present(CompanionHandoffDraft(text, photo))
    }

    companion object {
        fun open(entry: CompanionHandoff?, privateTab: Boolean, text: String, jpeg: ByteArray): Boolean =
            !privateTab && entry?.open(text, jpeg) == true
    }
}

/** Framing is checked before decoding; the shared photo decoder also verifies JPEG MIME and pixels. */
internal fun handoffJpegInput(bytes: ByteArray): Boolean =
    bytes.size in 4..MAX_FILE_BYTES && bytes[0] == 0xff.toByte() && bytes[1] == 0xd8.toByte() &&
        bytes[bytes.lastIndex - 1] == 0xff.toByte() && bytes.last() == 0xd9.toByte()
