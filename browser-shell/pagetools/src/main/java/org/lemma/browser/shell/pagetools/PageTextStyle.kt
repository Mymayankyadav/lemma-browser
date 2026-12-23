// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.pagetools

internal enum class PageTone { ORIGINAL, PAPER, DARK }

internal data class PageTextStyle(
    val tone: PageTone = PageTone.ORIGINAL,
    val wider: Boolean = false,
    val zoom: Int,
    val always: Boolean = false,
) {
    fun stored(): String = listOf(tone.name, wider.toString(), zoom.toString()).joinToString("/")

    companion object {
        fun saved(value: String?): PageTextStyle? {
            val fields = value?.split('/')?.takeIf { it.size == 3 } ?: return null
            val tone = PageTone.entries.firstOrNull { it.name == fields[0] } ?: return null
            val wider = fields[1].toBooleanStrictOrNull() ?: return null
            val percent = fields[2].toIntOrNull()?.takeIf { it == SiteZoom.clamp(it) } ?: return null
            return PageTextStyle(tone, wider, percent, always = true)
        }
    }
}

/** One live document owns any unremembered choice. Never consult stored site styles in Private. */
internal class DocumentStyle(
    private val privateMode: Boolean,
    private val zoom: (String?) -> Int,
    private val read: (String) -> String?,
    private val write: (String, String?) -> Unit,
) {
    private var host: String? = null
    private var temporary: PageTextStyle? = null
    private var sentTo: Any? = null
    private var sent: PageTextStyle? = null

    fun reset() {
        host = null
        temporary = null
        sentTo = null
        sent = null
    }

    fun at(url: String?): PageTextStyle {
        val key = siteKey(url)
        if (host != key) {
            reset()
            host = key
        }
        val saved = if (privateMode || key == null) null else PageTextStyle.saved(read(key))
        return temporary ?: saved ?: PageTextStyle(zoom = zoom(url))
    }

    fun choose(url: String?, next: PageTextStyle): Boolean {
        val key = siteKey(url) ?: return false
        if (privateMode && next.always || next.zoom != SiteZoom.clamp(next.zoom)) return false
        val previous = at(url)
        temporary = next.takeUnless { it.always }
        if (!privateMode && (previous.always || next.always)) {
            write(key, if (next.always) next.stored() else null)
        }
        return true
    }

    fun show(enabled: Boolean, url: String?, peer: Any?, update: (Any,PageTextStyle) -> Boolean) {
        if (!enabled && sentTo == null || peer == null) return
        val style = if (enabled) at(url) else PageTextStyle(zoom = 100)
        if (sentTo === peer && style == sent) return
        val plain = style.tone == PageTone.ORIGINAL && !style.wider
        if (plain && sentTo !== peer || update(peer, style)) {
            sentTo = peer.takeUnless { plain }
            sent = style.takeUnless { plain }
        }
    }
}
