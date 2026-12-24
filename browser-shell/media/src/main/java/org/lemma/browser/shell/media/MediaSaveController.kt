// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.media

import org.lemma.browser.approvals.look.*
import org.lemma.browser.shell.omnibox.BrowserChromePreferences
import org.lemma.browser.core.R as Signs
import org.lemma.browser.shell.chrome.V12AlertBuilder
import org.lemma.browser.shell.chrome.V12Icon
import org.lemma.browser.shell.chrome.V12Row
import org.lemma.browser.shell.chrome.v12GroupHeading
import org.lemma.browser.shell.chrome.v12SheetDialog
import org.lemma.browser.shell.chrome.v12Hairline
import org.lemma.browser.shell.chrome.V12Sheet
import org.lemma.browser.shell.chrome.V12Tokens
import org.lemma.browser.shell.chrome.v12DialogContext
import org.lemma.browser.shell.chrome.v12DialogsOn
import org.lemma.browser.shell.chrome.v12Px
import org.lemma.browser.shell.chrome.v12Text
import android.app.Activity
import android.app.Dialog
import android.graphics.BitmapFactory
import android.util.Base64
import android.view.Gravity
import android.view.ViewGroup
import android.widget.ArrayAdapter
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import org.json.JSONObject
import org.lemma.browser.agent.media.MediaSource
import org.lemma.browser.agent.media.resolveMediaApp
import org.lemma.browser.agent.media.webMediaAddress
import org.lemma.browser.rules.ActionClass
import org.lemma.browser.rules.Decision
import org.lemma.browser.rules.Origin
import org.lemma.browser.rules.Preset
import org.lemma.browser.rules.RuleDefaults
import org.lemma.browser.rules.RuleEngine
import org.lemma.browser.rules.RuleRequest
import org.lemma.browser.shell.R
import java.io.File
import java.net.URI
import java.util.Locale
import java.util.concurrent.Executors

internal class MediaSavePage(
    val address: String,
    val title: String,
    val current: () -> Boolean,
    val request: (String, JSONObject, (JSONObject?) -> Unit) -> Unit,
    val download: (JSONObject, MediaDownloadDetails, () -> Boolean, (URI) -> Boolean) -> Unit,
    val question: () -> Pair<Assistant, org.lemma.browser.shell.companion.CopyQuestion>? = { null },
)

private class OwnerMedia(
    val id: String,
    val video: Boolean,
    val title: String,
    val source: String,
    val frame: String,
    val kind: MediaSource,
    val licence: String,
    val links: List<String>,
    val captions: List<String>,
) {
    fun request() = JSONObject().put("id", id).put("source", source)

    companion object {
        fun read(value: JSONObject?): OwnerMedia? {
            value ?: return null
            val id = value.optString("id").takeIf { it.length in 1..64 } ?: return null
            val type = value.optString("type")
            if (type !in setOf("video", "audio")) return null
            val source = value.optString("source")
            val frame = webMediaAddress(value.optString("frame"))?.toASCIIString() ?: return null
            val native = when (value.optString("kind")) {
                "DIRECT_FILE" -> MediaSource.DIRECT
                "PROTECTED" -> MediaSource.PROTECTED
                "STREAM" -> MediaSource.STREAM
                else -> MediaSource.UNKNOWN
            }
            val links = value.optJSONArray("links")
            val tracks = value.optJSONArray("captions")
            return OwnerMedia(id, type == "video", safeMediaLabel(value.optString("title")), source, frame,
                MediaSource.classify(source, native), value.optString("licence"),
                List((links?.length() ?: 0).coerceAtMost(8)) { links!!.optString(it) },
                List((tracks?.length() ?: 0).coerceAtMost(16)) {
                    val track = tracks!!.optJSONObject(it)
                    safeMediaLabel(track?.optString("label").orEmpty()).ifBlank { track?.optString("lang", "und") ?: "und" }
                })
        }
    }
}

private val mediaDisplayControls = Regex("[\\p{Cc}\\p{Cf}]")

internal fun safeMediaLabel(value: String) = value.replace(mediaDisplayControls, " ").trim().take(200)

internal class MediaSaveController(private val activity: Activity, private val hooks: MediaSaveHooks) : AutoCloseable {
    private val defaults = RuleDefaults.bundled()
    private val engine = RuleEngine(defaults)
    private val inbox = MediaCaptureInbox(activity.applicationContext)
    private val audit = File(activity.noBackupFilesDir, "media-save-audit.jsonl")
    private val disk = Executors.newSingleThreadExecutor()
    private var dialog: Dialog? = null
    private var closed = false

    fun show(page: MediaSavePage, momentOnly: Boolean = false) {
        page.request("b36-list", JSONObject()) { reply ->
            if (!page.current() || closed) return@request
            val entries = reply?.optJSONArray("media")
            val media = List((entries?.length() ?: 0).coerceAtMost(16)) {
                OwnerMedia.read(entries?.optJSONObject(it))
            }.filterNotNull()
            if (media.isEmpty()) { notice(R.string.browser_media_unavailable); return@request }
            fun select(entry: OwnerMedia) {
                if (!page.current()) return
                if (momentOnly) saveMoment(page, entry) else showOptions(page, entry)
            }
            if (media.size == 1) select(media.first())
            else showDialog(V12AlertBuilder(activity).setTitle(R.string.browser_media_choose)
                .setItems(media.map { title(page, it) }.toTypedArray()) { _, index ->
                    activity.window.decorView.post { select(media[index]) }
                }.setNegativeButton(android.R.string.cancel, null).create())
        }
    }

    private fun showOptions(page: MediaSavePage, media: OwnerMedia) {
        val app = resolveMediaApp(activity, page.address)
        val options = mediaOptions(media.kind, decision(page, media), siteLinks(page, media).isNotEmpty(), app != null,
            media.captions.isNotEmpty() && (hooks.notes != null || hooks.reader != null), hooks.lookup != null)
        val items = options.map { option ->
            activity.getString(when (option) {
                MediaOption.SITE_DOWNLOAD -> R.string.browser_media_site_download
                MediaOption.SAVE_FILE -> if (media.video) R.string.browser_media_save_video_file else R.string.browser_media_save_audio_file
                MediaOption.APP -> R.string.browser_media_open_offline
                MediaOption.CAPTIONS -> R.string.browser_media_captions
                MediaOption.MOMENT -> R.string.browser_media_save_moment
                MediaOption.LOOKUP -> R.string.browser_media_legitimate_copy
                MediaOption.WHY -> R.string.browser_media_why
            })
        }
        fun select(index: Int) {
            activity.window.decorView.post {
                if (page.current() && !closed) when (options[index]) {
                    MediaOption.SITE_DOWNLOAD -> chooseSiteDownload(page, media)
                    MediaOption.SAVE_FILE -> confirmSave(page, media)
                    MediaOption.APP -> openApp(page, app?.getPackage())
                    MediaOption.CAPTIONS -> chooseCaptions(page, media)
                    MediaOption.MOMENT -> saveMoment(page, media)
                    MediaOption.LOOKUP -> lookup(page, media)
                    MediaOption.WHY -> showDialog(V12AlertBuilder(activity).setTitle(R.string.browser_media_why)
                        .setMessage(R.string.browser_media_stream_explanation)
                        .setPositiveButton(android.R.string.ok, null).create())
                }
            }
        }
        if (BrowserChromePreferences(activity).lineLook) {
            val body = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
            val heading = if (media.video) R.string.line_file_video else R.string.line_file_audio
            val sheet = LineSheet(activity, activity.getString(heading), body)
            var requestSize: (() -> Unit)? = null
            val copy = if (media.video && MediaOption.SAVE_FILE !in options) page.question() else null
            options.indices.filterNot {
                copy != null && (options[it] == MediaOption.WHY || options[it] == MediaOption.LOOKUP)
            }.sortedBy { index ->
                when (options[index]) {
                    MediaOption.MOMENT -> 0
                    MediaOption.CAPTIONS -> 1
                    else -> 2
                }
            }.forEach { index ->
                val option = options[index]
                val label = when (option) {
                    MediaOption.MOMENT -> activity.getString(R.string.line_file_moment)
                    MediaOption.CAPTIONS -> activity.getString(R.string.line_file_caption)
                    MediaOption.SAVE_FILE -> activity.getString(if (media.video) R.string.line_file_source else R.string.line_file_sound)
                    MediaOption.WHY -> if (media.video) activity.getString(R.string.line_file_why) else items[index]
                    else -> items[index]
                }
                val icon = when (option) {
                    MediaOption.MOMENT -> Signs.drawable.line_icon_pin
                    MediaOption.CAPTIONS -> Signs.drawable.line_icon_list
                    MediaOption.SAVE_FILE -> if (media.video) Signs.drawable.line_icon_down2 else Signs.drawable.line_icon_ear
                    MediaOption.SITE_DOWNLOAD -> Signs.drawable.line_icon_down2
                    MediaOption.APP -> Signs.drawable.line_icon_link
                    MediaOption.LOOKUP -> Signs.drawable.line_icon_search
                    MediaOption.WHY -> Signs.drawable.line_icon_info
                }
                val detail = when (option) {
                    MediaOption.SITE_DOWNLOAD, MediaOption.SAVE_FILE -> licenceLabel(page, media)
                    MediaOption.CAPTIONS -> media.captions.joinToString(", ").takeIf(String::isNotBlank)
                    MediaOption.WHY -> activity.getString(R.string.browser_media_stream_explanation)
                    else -> null
                }
                val tap = {
                    if (dialog === sheet && page.current() && !closed) {
                        sheet.dismiss()
                        select(index)
                    }
                }
                val row = LineRows.row(activity, label, detail, icon, onTap = tap)
                body.addView(row)
                if (option == MediaOption.SAVE_FILE) requestSize = {
                    page.request("b36-size", media.request()) { reply ->
                        val size = org.lemma.browser.shell.features.downloadSize(reply)
                        if (size != null && dialog === sheet && page.current() && !closed &&
                            BrowserChromePreferences(activity).lineLook) {
                            val position = body.indexOfChild(row)
                            if (position >= 0) {
                                val words = activity.getString(R.string.line_file_with_size, label,
                                    android.text.format.Formatter.formatShortFileSize(activity, size))
                                body.removeViewAt(position)
                                body.addView(LineRows.row(activity, words, detail, icon, onTap = tap), position)
                            }
                        }
                    }
                }
                if (media.video && option == MediaOption.SAVE_FILE) {
                    body.addView(LineRows.row(activity, activity.getString(R.string.line_file_sound), null,
                        Signs.drawable.line_icon_ear, onTap = {
                            if (dialog === sheet && page.current() && !closed) {
                                sheet.dismiss()
                                activity.window.decorView.post { confirmSave(page, media, soundOnly = true) }
                            }
                        }))
                }
            }
            addCaptionSearch(body, sheet, page, media)
            if (copy != null) {
                val reason = when (media.kind) {
                    MediaSource.PROTECTED -> R.string.line_copy_protected
                    MediaSource.STREAM -> R.string.line_copy_stream
                    MediaSource.DIRECT -> R.string.line_copy_policy
                    MediaSource.UNKNOWN -> R.string.line_copy_missing
                }
                val question = activity.getString(R.string.line_copy_question, activity.getString(reason))
                val detail = activity.getString(R.string.line_copy_detail, copy.first.displayName(activity, inSentence = true))
                body.addView(LineRows.row(activity, activity.getString(R.string.line_file_why), detail,
                    Signs.drawable.line_icon_search, onTap = {
                        if (dialog === sheet && sheet.acceptingInput && page.current() && !closed) {
                            sheet.dismiss()
                            activity.window.decorView.post {
                                if (page.current() && !closed) copy.second.open(question)
                            }
                        }
                    }))
            }
            showDialog(sheet)
            requestSize?.invoke()
            return
        }
        if (v12DialogsOn(activity)) {
            val palette = V12Tokens.palette(activity)
            val body = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
            body.addView(v12GroupHeading(activity, palette, activity.getString(R.string.browser_media_save_options)))
            val sheet = v12SheetDialog(activity, palette, activity.getString(R.string.b46_media_sheet_title),
                activity.getString(android.R.string.cancel), body, secure = false)
            options.forEachIndexed { index, option ->
                val icon = when (option) {
                    MediaOption.SITE_DOWNLOAD -> V12Icon.DOWNLOAD
                    MediaOption.SAVE_FILE -> if (media.video) V12Icon.PREVIEW else V12Icon.LISTEN
                    MediaOption.APP -> V12Icon.EXTERNAL
                    MediaOption.CAPTIONS -> V12Icon.LIST
                    MediaOption.MOMENT -> V12Icon.BOOKMARK
                    MediaOption.LOOKUP -> V12Icon.ASK
                    MediaOption.WHY -> V12Icon.HELP
                }
                val detail = when (option) {
                    MediaOption.SITE_DOWNLOAD, MediaOption.SAVE_FILE -> licenceLabel(page, media)
                    MediaOption.CAPTIONS -> media.captions.joinToString(", ").takeIf(String::isNotBlank)
                    else -> null
                }
                body.addView(V12Row(activity, palette, icon, items[index], detail, V12Sheet.LIST_ROW,
                    iconColor = if (option == MediaOption.LOOKUP) palette.info else palette.muted).apply {
                    iconView?.background = android.graphics.drawable.GradientDrawable().apply {
                        setColor(palette.sunken)
                        cornerRadius = activity.v12Px(9).toFloat()
                    }
                    iconView?.let { tile ->
                        tile.layoutParams = tile.layoutParams.apply {
                            width = activity.v12Px(36)
                            height = activity.v12Px(36)
                        }
                        tile.scaleType = ImageView.ScaleType.CENTER_INSIDE
                    }
                    contentDescription = items[index]
                    if (android.os.Build.VERSION.SDK_INT >= 30) stateDescription = detail
                    titleView.importantForAccessibility = android.view.View.IMPORTANT_FOR_ACCESSIBILITY_NO
                    detailView?.importantForAccessibility = android.view.View.IMPORTANT_FOR_ACCESSIBILITY_NO
                    isFocusable = true
                    setOnClickListener {
                        if (dialog === sheet) {
                            sheet.dismiss()
                            select(index)
                        }
                    }
                })
            }
            licenceLabel(page, media)?.let { licence ->
                body.addView(v12Hairline(activity, palette))
                body.addView(TextView(activity).apply {
                    text = licence
                    v12Text(palette.muted, V12Sheet.ROW_DETAIL_SP)
                    setPaddingRelative(activity.v12Px(16), activity.v12Px(12), activity.v12Px(16), activity.v12Px(12))
                })
            }
            showDialog(sheet)
            return
        }
        val builder = V12AlertBuilder(activity).setCustomTitle(TextView(activity).apply {
            val padding = (24 * resources.displayMetrics.density).toInt()
            setPadding(padding, padding, padding, padding / 2)
            textSize = 20f
            text = listOfNotNull(activity.getString(R.string.browser_media_save_options), licenceLabel(page, media)).joinToString("\n")
        }).setAdapter(ArrayAdapter(v12DialogContext(activity), android.R.layout.simple_list_item_1, items)) { _, index ->
            select(index)
        }.setNegativeButton(android.R.string.cancel, null)
        showDialog(builder.create())
        dialog?.window?.apply {
            setGravity(Gravity.BOTTOM)
            setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        }
    }

    private fun chooseSiteDownload(page: MediaSavePage, media: OwnerMedia) {
        val links = siteLinks(page, media)
        if (links.isEmpty()) return
        if (links.size == 1) confirmSave(page, media, links.single())
        else showDialog(V12AlertBuilder(activity).setTitle(R.string.browser_media_site_download)
            .setItems(links.map { webMediaAddress(media.links[it])?.host.orEmpty() }.toTypedArray()) { _, index ->
                activity.window.decorView.post { confirmSave(page, media, links[index]) }
            }.setNegativeButton(android.R.string.cancel, null).create())
    }

    private fun confirmSave(
        page: MediaSavePage, media: OwnerMedia, siteIndex: Int? = null, soundOnly: Boolean = false,
    ) {
        val policy = decision(page, media)
        fun allowed(item: OwnerMedia, current: Decision): Boolean {
            val permitted = canSave(item, current)
            if (!soundOnly) return permitted
            return SoundOnly.offered(BrowserChromePreferences(activity).lineLook, item.video, permitted, siteIndex != null)
        }
        if (!page.current() || !allowed(media, policy)) return
        fun begin() {
            if (!page.current() || closed || soundOnly && !allowed(media, decision(page, media))) return
            page.request("b36-check", media.request()) { reply ->
                val live = OwnerMedia.read(reply?.optJSONObject("media"))
                val expected = siteIndex?.let { media.links.getOrNull(it) }
                if (!page.current() || live == null || live.source != media.source || live.id != media.id ||
                    soundOnly && live.licence != media.licence || !allowed(live, decision(page, live)) ||
                    siteIndex != null && (live.links.getOrNull(siteIndex) != expected || siteIndex !in siteLinks(page, live))
                ) {
                    if (page.current()) notice(R.string.browser_media_unavailable)
                    return@request
                }
                val authorized = {
                    val latest = decision(page, live)
                    page.current() && !closed && allowed(live, latest) &&
                        (policy == Decision.ASK_EVERY_TIME || latest == Decision.ALLOW) &&
                        (siteIndex == null || siteIndex in siteLinks(page, live))
                }
                recordSave(page, live, siteIndex != null) {
                    if (!authorized()) return@recordSave
                    val origin = webMediaAddress(page.address)?.let(::ruleOrigin)?.value ?: return@recordSave
                    val metadata = MediaDownloadDetails(title(page, live), live.video, origin, licenceLabel(page, live), soundOnly)
                    val request = live.request().put("licence", live.licence)
                    if (siteIndex != null && expected != null) request.put("index", siteIndex).put("address", expected)
                    page.download(request, metadata, authorized) { address ->
                        permittedDestination(page, address)
                    }
                }
            }
        }
        if (policy == Decision.ASK_EVERY_TIME) {
            val details = listOfNotNull(if (soundOnly) activity.getString(R.string.line_file_sound) else null,
                title(page, media), webMediaAddress(page.address)?.host, licenceLabel(page, media))
            if (BrowserChromePreferences(activity).lineLook) {
                lateinit var confirmation: LineSheet
                val save = LineButtons.button(activity, activity.getText(R.string.browser_save)) {
                    if (dialog === confirmation) {
                        confirmation.dismiss()
                        activity.window.decorView.post(::begin)
                    }
                }
                val cancel = LineButtons.button(activity, activity.getText(android.R.string.cancel), LineButtons.Style.SECOND) {
                    confirmation.dismiss()
                }
                confirmation = LineSheet(activity, activity.getText(R.string.browser_media_confirm_save),
                    activity.lineWords(details.joinToString("\n"), LineTypes.read),
                    footer = LineButtons.pair(activity, save, cancel))
                showDialog(confirmation)
                return
            }
            showDialog(V12AlertBuilder(activity).setTitle(R.string.browser_media_confirm_save)
                .setMessage(details.joinToString("\n")).setNegativeButton(android.R.string.cancel, null)
                .setPositiveButton(R.string.browser_save) { _, _ -> activity.window.decorView.post(::begin) }.create())
        } else begin()
    }

    private fun decision(page: MediaSavePage, media: OwnerMedia): Decision {
        val origin = webMediaAddress(page.address)?.let(::ruleOrigin) ?: return Decision.BLOCKED
        val frameAddress = webMediaAddress(media.frame) ?: return Decision.BLOCKED
        val frame = ruleOrigin(frameAddress) ?: return Decision.BLOCKED
        val source = webMediaAddress(media.source) ?: return Decision.BLOCKED
        if (!engine.requestable(origin) || !engine.requestable(frame) ||
            !permittedDestination(page, source) || !permittedDestination(page, frameAddress)) return Decision.BLOCKED
        val hint = media.licence.isNotEmpty() && frame == origin
        val supplied = hooks.rules?.invoke(origin)
        if (supplied != null) {
            if (supplied.request.origin != origin || supplied.request.action != ActionClass.MEDIA_SAVE) return Decision.BLOCKED
            return supplied.engine.evaluate(supplied.request, supplied.site, supplied.session, supplied.relaxation,
                supplied.grants, supplied.revokedGrantIds, hasMediaLicenceHint = hint)
        }
        val request = RuleRequest("local-owner", "browser-phone", "owner-browse", defaults.revision, origin,
            ActionClass.MEDIA_SAVE, Preset.STANDARD)
        return engine.evaluate(request, hasMediaLicenceHint = hint)
    }

    private fun permittedDestination(page: MediaSavePage, address: URI): Boolean {
        val pageOrigin = webMediaAddress(page.address)?.let(::ruleOrigin) ?: return false
        val destination = ruleOrigin(address) ?: return false
        if (!engine.requestable(destination)) return false
        val policy = hooks.rules?.invoke(pageOrigin) ?: return true
        return policy.request.origin == pageOrigin && policy.request.action == ActionClass.MEDIA_SAVE &&
            policy.engine.requestable(destination)
    }

    private fun siteLinks(page: MediaSavePage, media: OwnerMedia): List<Int> = media.links.indices.filter { index ->
        webMediaAddress(media.links[index])?.let { permittedDestination(page, it) } == true
    }

    private fun canSave(media: OwnerMedia, decision: Decision) =
        media.kind == MediaSource.DIRECT && decision in setOf(Decision.ALLOW, Decision.ASK_EVERY_TIME)

    private fun recordSave(page: MediaSavePage, media: OwnerMedia, site: Boolean, recorded: () -> Unit) {
        disk.execute {
            val record = JSONObject().put("action", "media.save").put("time_ms", System.currentTimeMillis())
                .put("site", webMediaAddress(page.address)?.let(::ruleOrigin)?.value)
                .put("source", webMediaAddress(media.source)?.let(::ruleOrigin)?.value)
                .put("title", title(page, media)).put("licence", media.licence).put("option", if (site) "site" else "file")
            val written = runCatching { audit.appendText(record.toString() + "\n") }.isSuccess
            activity.runOnUiThread {
                if (page.current() && !closed) {
                    if (written) recorded() else notice(R.string.browser_media_unavailable)
                }
            }
        }
    }

    private fun saveMoment(page: MediaSavePage, media: OwnerMedia) {
        page.request("b36-moment", media.request()) { reply ->
            if (!page.current() || closed) return@request
            val data = reply?.optJSONObject("moment")
            val frame = data?.optString("frame")
            val seconds = data?.optDouble("position", -1.0) ?: -1.0
            val ordinal = data?.optInt("ordinal", -1) ?: -1
            val identity = data?.optString("sourceId").orEmpty()
            if (frame == null || frame != media.frame || !seconds.isFinite() || seconds < 0 || ordinal < 0 || identity.length != 44) {
                notice(R.string.browser_media_unavailable)
                return@request
            }
            val record = MediaMoment(title(page, media), page.address, frame, seconds,
                checkNotNull(data).optString("thumbnail").take(80_000), if (media.video) "video" else "audio",
                ordinal, data.optString("domId").take(256), identity)
            disk.execute {
                val saved = inbox.store(record)
                activity.runOnUiThread {
                    if (!closed) notice(if (saved) R.string.browser_media_moment_saved else R.string.browser_media_unavailable)
                }
            }
        }
    }

    fun showInbox(current: () -> Boolean, open: (MediaMoment) -> Unit) {
        if (closed) return
        disk.execute {
            val entries = inbox.list()
            activity.runOnUiThread {
                if (closed || !current()) return@runOnUiThread
                val builder = V12AlertBuilder(activity).setTitle(R.string.browser_media_capture_inbox)
                    .setPositiveButton(android.R.string.ok, null)
                if (entries.isEmpty()) builder.setMessage(R.string.browser_media_capture_empty)
                else builder.setView(ScrollView(activity).apply {
                    addView(LinearLayout(activity).apply {
                        orientation = LinearLayout.VERTICAL
                        entries.forEach { moment -> addView(inboxRow(moment) { if (current()) open(it) }) }
                    })
                })
                showDialog(builder.create())
            }
        }
    }

    private fun inboxRow(moment: MediaMoment, open: (MediaMoment) -> Unit) = LinearLayout(activity).apply {
        minimumHeight = (56 * resources.displayMetrics.density).toInt()
        gravity = Gravity.CENTER_VERTICAL
        isFocusable = true
        val image = ImageView(activity).apply {
            val bitmap = runCatching {
                val bytes = Base64.decode(moment.thumbnailJpeg, Base64.NO_WRAP)
                BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
            }.getOrNull()
            if (bitmap != null) setImageBitmap(bitmap) else setImageResource(android.R.drawable.ic_media_play)
            importantForAccessibility = ImageView.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        val size = (48 * resources.displayMetrics.density).toInt()
        addView(image, size, size)
        addView(TextView(activity).apply {
            text = activity.getString(R.string.browser_media_inbox_item, moment.title, timestamp(moment.seconds))
        })
        setOnClickListener { dismiss(); open(moment) }
    }

    private fun addCaptionSearch(body: LinearLayout, sheet: LineSheet, page: MediaSavePage, media: OwnerMedia) {
        if (!media.video || media.captions.isEmpty()) return
        val label = activity.getString(R.string.line_find_moment)
        fun current() = !closed && page.current() && BrowserChromePreferences(activity).lineLook
        fun active(owner: LineSheet) = current() && dialog === owner && owner.acceptingInput
        var loading = false
        fun load(track: Int, owner: LineSheet) {
            if (loading || !active(owner) || track !in media.captions.indices) return
            loading = true
            page.request("b36-captions", media.request().put("index", track).put("findMoment", true)) { answer ->
                loading = false
                if (!active(owner)) return@request
                val search = captionResults(answer) ?: return@request notice(R.string.browser_media_unavailable)
                val review = answer?.opt("review") as? String ?: return@request notice(R.string.browser_media_unavailable)
                lateinit var screen: Dialog
                var chosen = false
                screen = activity.captionSearchWindow(search) choose@{ seconds ->
                    if (chosen || !current() || dialog !== screen || !screen.isShowing) return@choose
                    chosen = true
                    screen.dismiss()
                    page.request("b36-caption-seek", media.request().put("review", review).put("seconds", seconds)) { result ->
                        if (current() && result == null) notice(R.string.browser_media_unavailable)
                    }
                }
                showDialog(screen)
            }
        }
        body.addView(LineRows.row(activity, label, icon = Signs.drawable.line_icon_search) {
            if (active(sheet)) {
                if (media.captions.size == 1) load(0, sheet)
                else {
                    lateinit var chooser: LineSheet
                    val rows = media.captions.mapIndexed { index, name ->
                        LineRows.row(activity, name) { load(index, chooser) }
                    }
                    chooser = LineSheet(activity, label, LineRows.list(activity, rows))
                    showDialog(chooser)
                }
            }
        })
    }

    private fun captionResults(answer: JSONObject?): CaptionSearch? {
        val cues = answer?.optJSONArray("cues") ?: return null
        if (cues.length() !in 1..1000) return null
        val review = answer.opt("review") as? String ?: return null
        if (review.length !in 1..64) return null
        val duration = (answer.opt("duration") as? Number)?.toDouble() ?: return null
        return CaptionSearch.read(duration, List(cues.length()) { position ->
            val value = cues.optJSONObject(position) ?: return null
            val second = (value.opt("t") as? Number)?.toDouble() ?: return null
            CaptionMoment(second, value.opt("text") as? String ?: return null)
        })
    }

    private fun chooseCaptions(page: MediaSavePage, media: OwnerMedia) {
        fun chooseTrack(index: Int) {
            if (!page.current()) return
            val destinations = listOfNotNull(
                hooks.notes?.let { R.string.browser_media_notes to it },
                hooks.reader?.let { R.string.browser_media_reader to it },
            )
            if (destinations.isEmpty()) return
            fun save(sink: (MediaTranscript) -> Boolean) {
                if (!page.current()) return
                page.request("b36-captions", media.request().put("index", index)) { reply ->
                    if (!page.current() || closed) return@request
                    val cues = reply?.optJSONArray("cues")
                    val text = buildString {
                        for (i in 0 until (cues?.length() ?: 0).coerceAtMost(1_000)) {
                            val cue = cues?.optJSONObject(i) ?: continue
                            val line = cue.optString("text").trim()
                            if (line.isNotEmpty()) appendLine("[${timestamp(cue.optDouble("t"))}] $line")
                        }
                    }.trimEnd()
                    if (text.isNotEmpty() && (sink === hooks.notes || sink === hooks.reader) &&
                        runCatching { sink(MediaTranscript(title(page, media), page.address, media.captions[index], text)) }.getOrDefault(false)
                    ) notice(R.string.browser_media_captions_saved)
                    else notice(R.string.browser_media_unavailable)
                }
            }
            if (destinations.size == 1) save(destinations.first().second)
            else showDialog(V12AlertBuilder(activity).setTitle(R.string.browser_media_captions)
                .setItems(destinations.map { activity.getString(it.first) }.toTypedArray()) { _, choice ->
                    activity.window.decorView.post { save(destinations[choice].second) }
                }.setNegativeButton(android.R.string.cancel, null).create())
        }
        if (media.captions.size == 1) chooseTrack(0)
        else showDialog(V12AlertBuilder(activity).setTitle(R.string.browser_media_captions)
            .setItems(media.captions.toTypedArray()) { _, track ->
                activity.window.decorView.post { chooseTrack(track) }
            }.setNegativeButton(android.R.string.cancel, null).create())
    }

    private fun openApp(page: MediaSavePage, packageName: String?) {
        if (packageName == null) return
        showDialog(V12AlertBuilder(activity).setTitle(R.string.browser_open_app)
            .setMessage(activity.getString(R.string.browser_open_app_description, webMediaAddress(page.address)?.host.orEmpty()))
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton(R.string.browser_open) { _, _ ->
                if (page.current()) {
                    val target = resolveMediaApp(activity, page.address)?.takeIf { it.getPackage() == packageName }
                    if (target == null || runCatching { activity.startActivity(target) }.isFailure) {
                        notice(R.string.browser_open_app_failed)
                    }
                }
            }.create())
    }

    private fun lookup(page: MediaSavePage, media: OwnerMedia) {
        val origin = webMediaAddress(page.address)?.let(::ruleOrigin)?.value ?: return
        runCatching { hooks.lookup?.invoke(OfficialMediaLookup(mediaLookupTitle(title(page, media)), origin)) }
    }

    private fun title(page: MediaSavePage, media: OwnerMedia) =
        media.title.ifBlank { safeMediaLabel(page.title) }.ifBlank { webMediaAddress(page.address)?.host.orEmpty() }

    private fun licenceLabel(page: MediaSavePage, media: OwnerMedia): String? {
        val label = when (media.licence) {
            "cc" -> R.string.browser_media_licence_cc
            "public_domain" -> R.string.browser_media_licence_public_domain
            "site" -> R.string.browser_media_licence_site
            else -> if (webMediaAddress(page.address)?.host?.lowercase(Locale.ROOT)?.let(RuleDefaults::isMediaArchiveHost) == true) {
                R.string.browser_media_licence_archive
            } else return null
        }
        return activity.getString(label)
    }

    /** This is still a one-use site response. A generic retry would repeat the owner's request. */
    fun failedWait(title: String) {
        val row = LineRows.row(activity, title, activity.getString(R.string.library_failed))
        val done = LineButtons.button(activity, activity.getText(android.R.string.ok)) { dismiss() }
        showDialog(LineSheet(activity, activity.getText(R.string.browser_download_failed), row, footer = done))
    }

    private fun showDialog(next: Dialog) {
        if (closed || activity.isFinishing || activity.isDestroyed) return
        dismiss()
        dialog = next
        next.setOnDismissListener { if (dialog === next) dialog = null }
        next.show()
    }

    fun dismiss() { dialog?.dismiss(); dialog = null }

    private fun notice(text: Int) = Toast.makeText(activity, text, Toast.LENGTH_SHORT).show()

    override fun close() {
        closed = true
        dismiss()
        disk.shutdown()
    }
}

private fun timestamp(seconds: Double) = android.text.format.DateUtils.formatElapsedTime(seconds.toLong().coerceAtLeast(0))

internal fun ruleOrigin(uri: URI): Origin? {
    if (!uri.scheme.equals("https", true)) return null
    val host = uri.host?.lowercase(Locale.ROOT) ?: return null
    val port = if (uri.port == -1 || uri.port == 443) "" else ":${uri.port}"
    return Origin.parse("https://$host$port")
}
