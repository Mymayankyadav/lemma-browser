// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.companion

import org.lemma.browser.agent.CompanionJpeg
import org.lemma.browser.agent.CompanionRect

internal enum class CaptureKind(val wire: String) {
    SELECTION("selection"), ELEMENT("element"), IMAGE("image"), VIDEO_MOMENT("video_moment"),
    AREA("area"), PAGE("page"), FILE("file"),
}

internal data class CaptureVideo(val time: Int, val duration: Int?, val captions: List<Caption>) {
    data class Caption(val time: Int, val text: String)
}

/** In-memory only. No IDs or persistence are assigned while composing. */
internal data class CaptureDraft @JvmOverloads constructor(
    val page: CompanionTab,
    val kind: CaptureKind,
    val safeUrl: String = "",
    val safeTitle: String = "",
    val text: String? = null,
    val outline: String? = null,
    val elementIds: List<String> = emptyList(),
    val jpeg: CompanionJpeg? = null,
    val video: CaptureVideo? = null,
    val selectionCut: Boolean = false,
    val drawing: DrawingChoice? = null,
    val elementNames: Map<String, String> = emptyMap(),
) {
    fun sharesViewTargetsWith(tab: CompanionTab) =
        page == tab && elementIds.isNotEmpty() && (kind == CaptureKind.PAGE || drawing != null)
}

internal data class PickerEntry(val id: String, val name: String, val rect: CompanionRect)
internal data class PickerMap(val width: Float, val height: Float, val entries: List<PickerEntry>)
internal data class PageLabel(val url: String, val title: String)

internal sealed interface CaptureRequest {
    data class Selection(val raw: String? = null) : CaptureRequest
    data class Page(val visibleOnly: Boolean = false, val screenshot: Boolean = false) : CaptureRequest
    data class Element(val id: String) : CaptureRequest
    data class Image(val id: String) : CaptureRequest
    data class Video(val id: String) : CaptureRequest
    /** Coordinates are fractions of the Gecko content viewport. */
    data class Area(val area: CompanionRect) : CaptureRequest
}

/** The local context presented in the sheet. The relay has no reference to it while composing. */
internal class CompanionDrafts(private val sender: CompanionSender?) {
    private val selected = linkedMapOf<CompanionChip, List<CaptureDraft>>()
    val chips: Map<CompanionChip, List<CaptureDraft>> get() = selected
    var open = false
        private set

    fun openSheet() { open = true }

    fun stage(chip: CompanionChip, drafts: List<CaptureDraft>): Boolean {
        if (!open || selected.filterKeys { it != chip }.values.sumOf { it.size } + drafts.size > COMPANION_MAX_ATTACHMENTS) return false
        selected[chip] = drafts.toList()
        return true
    }

    fun remove(chip: CompanionChip) {
        selected.remove(chip)
        sender?.forget()
    }

    fun clear() {
        selected.clear()
        sender?.forget()
    }

    fun closeSheet() {
        open = false
        clear()
    }

    fun send(page: CompanionTab, question: String, attachment: CompanionAttachment?, label: PageLabel, stillAllowed: () -> Boolean) =
        send(page, question, attachment, label, null, stillAllowed)

    fun send(
        page: CompanionTab, question: String, attachment: CompanionAttachment?, label: PageLabel,
        onCapturesSent: ((List<SentCapture>) -> Unit)?, stillAllowed: () -> Boolean,
    ) = checkNotNull(sender).send(page, question, selected.values.flatten(), attachment, label, onCapturesSent) {
        open && stillAllowed()
    }
}
