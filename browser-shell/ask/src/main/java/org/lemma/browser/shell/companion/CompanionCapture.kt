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
internal data class CaptureDraft(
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
)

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
