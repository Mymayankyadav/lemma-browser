// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.pagetools

import org.lemma.browser.shell.chrome.V12AlertBuilder
import org.lemma.browser.approvals.look.lineHost
import org.lemma.browser.shell.history.HistoryStore
import android.app.Activity
import android.app.Dialog
import android.content.SharedPreferences
import android.text.format.Formatter
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.Button
import android.widget.CheckBox
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.PopupWindow
import android.widget.TextView
import mozilla.components.concept.engine.manifest.WebAppManifest
import org.json.JSONObject
import org.lemma.browser.shell.PortDrain
import org.lemma.browser.shell.R
import org.lemma.browser.shell.omnibox.BrowserChromePreferences
import org.lemma.browser.shell.chrome.V12Icon
import org.lemma.browser.shell.chrome.V12Sheet
import org.lemma.browser.shell.chrome.V12Tokens
import org.lemma.browser.shell.chrome.v12Text
import org.lemma.browser.shell.features.BrowserDownloads
import org.lemma.browser.shell.settings.BrowserSettingsHost
import org.lemma.browser.shell.settings.BrowserSettingsLink
import org.lemma.browser.shell.settings.ReaderSettings
import org.lemma.browser.shell.settings.TranslationSettings
import org.mozilla.geckoview.GeckoRuntime
import org.mozilla.geckoview.GeckoSession
import org.mozilla.geckoview.GeckoView
import org.mozilla.geckoview.WebExtension
import org.mozilla.geckoview.TranslationsController.RuntimeTranslation
import java.io.InputStream
import java.util.Locale

/** Coordinates tools for the selected foreground document. Browser and lookup core expose no entry point. */
internal class PageTools(
    private val activity: Activity,
    private val privateMode: Boolean,
    private val notification: NarrationNotification,
    private val savePdf: () -> Unit,
    private val shareLink: (String) -> Unit,
    private val copyLink: (String) -> Unit,
    private val notice: (Int) -> Unit,
    private val sendToReader: () -> SendToReader?,
) : AutoCloseable {
    private val line get() = BrowserChromePreferences(activity).lineLook
    var readerChrome: (() -> ReaderChrome?)? = null
    var savePrintedPdf: ((GeckoSession, String, InputStream) -> Unit)? = null
    private var printWindow: PrintWindow? = null
    var desktop: (() -> Pair<Boolean, () -> Unit>?)? = null
    private val settings = PageToolSettings(activity, privateMode)
    private val main = Handler(Looper.getMainLooper())
    private val preferenceRefresh = Runnable { if (!closed) refresh() }
    private val preferences = SharedPreferences.OnSharedPreferenceChangeListener { _, _ ->
        main.removeCallbacks(preferenceRefresh)
        main.post(preferenceRefresh)
    }
    private val style = ReaderStyle()
    private val shortcuts = PageShortcuts(activity)
    private var selected: Document? = null
    private var reading: ReadingProgress? = null

    fun loadedMentions(tabId: String, prefix: String): Int =
        if (closed || privateMode || !line) 0 else reading?.mentions(tabId, prefix) ?: 0

    private val refreshReading = Runnable {
        if (closed || privateMode || !line) {
            reading?.close()
            reading = null
            return@Runnable
        }
        val document = selected
        if (reading == null && document != null && !document.session.settings.usePrivateMode) {
            document.view.lineHost()?.let { host ->
                reading = ReadingProgress(host, HistoryStore.personal(activity), selected = { selected })
            }
        }
        reading?.refresh()
    }
    private var explicitOffer: Document? = null
    private var supported: Boolean? = null
    private var chromeVisible = true
    private var closed = false
    private var reader: ReaderWindow? = null
    private var dialog: Dialog? = null

    // The platform tool button (B43: built directly, so the v12 look can be put on and taken off again).
    private val translateButton = Button(activity).apply {
        setText(R.string.page_translate)
        isAllCaps = false
        minHeight = activity.dp(48)
        minWidth = activity.dp(48)
        setOnClickListener { onTranslate() }
    }
    private val translateMessage = TextView(activity).apply {
        accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
    }
    private val translationOptions = ImageButton(activity).apply {
        contentDescription = activity.getString(R.string.page_translate_options)
        setImageResource(android.R.drawable.ic_menu_more)
        minimumWidth = activity.dp(48)
        minimumHeight = activity.dp(48)
        setOnClickListener { selected?.let(::showTranslationOptions) }
    }
    private val translateRow = LinearLayout(activity).apply {
        gravity = Gravity.CENTER_VERTICAL
        addView(translateButton, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        addView(translationOptions, WRAP_CONTENT, WRAP_CONTENT)
    }
    val translateBar = activity.toolColumn().apply {
        id = R.id.page_translation_bar
        visibility = View.GONE
        addView(translateMessage)
        addView(translateRow)
    }
    private val translateLook = V12TranslateLook(activity, translateBar, translateRow, translateMessage, translateButton,
        translationOptions)
    private var popover: PopupWindow? = null
    val readerIcon = ImageButton(activity).apply {
        id = R.id.page_reader_button
        setImageResource(R.drawable.page_tool_reader)
        contentDescription = activity.getString(R.string.page_reader)
        minimumWidth = activity.dp(48)
        minimumHeight = activity.dp(48)
        visibility = View.GONE
        setOnClickListener { selected?.let { openReader(it, listen = false) } }
    }

    init { settings.shareablePreferences.registerOnSharedPreferenceChangeListener(preferences) }

    /** The active shell supplies B30's ordered registry. Availability is checked when it opens. */
    fun register(register: (id: String, visible: () -> Boolean, run: () -> Unit) -> Unit) {
        register("page.translate", { available()?.translation?.offer?.showRow == true }) {
            explicitOffer = selected
            refresh()
        }
        register("page.reader-view", { available()?.source?.available == true }) {
            available()?.let { openReader(it, listen = false) }
        }
        register("page.listen", { available()?.source?.available == true }) {
            available()?.let { openReader(it, listen = true) }
        }
        register("line.picture", { line && !privateMode && available()?.pictureAccess() != null }) {
            val page = available()
            if (page != null && line && !privateMode) page.pictureAccess()?.let { access ->
                show(PageShot(activity, page, access) { line && available() === page })
            }
        }
        register("line.hidepart", { line && available()?.hiding?.ready == true }) {
            available()?.hiding?.choose()
        }
        register("page.zoom", { available() != null }) { available()?.let(::showZoom) }
        register("page.print", { available()?.loaded == true }) { available()?.let(::showPrint) }
        register("page.add-to-home-screen", { available()?.let { !privateMode && shortcuts.supported } == true }) {
            available()?.let(::showHomeScreen)
        }
        register("page.share", { available() != null }) { available()?.let(::showShare) }
    }

    fun registerSettings(host: BrowserSettingsHost): BrowserSettingsHost {
        val qrPage = available()
        val qrAddress = qrPage?.url
        val models = if (supported == true) BrowserSettingsLink(::modelSummary) {
            show(V12AlertBuilder(activity)
                .setTitle(R.string.b32_settings_downloaded_models)
                .setMessage(modelSummary()).setPositiveButton(android.R.string.ok, null).create())
        } else null
        return host.copy(
            reader = host.reader ?: ReaderSettings(),
            translations = host.translations ?: models?.let(::TranslationSettings),
            qrCodes = host.qrCodes ?: if (qrPage != null && qrAddress != null) {
                BrowserSettingsLink({ qrAddress }) { showQr(qrPage, qrAddress) }
            } else null,
        )
    }

    private fun modelSummary(): String {
        val entries = settings.values(PageToolPreferences.DOWNLOADED_MODELS).sorted().mapNotNull { entry ->
            val size = entry.substringAfter('=', "").toLongOrNull() ?: return@mapNotNull null
            val languages = entry.substringBefore('=').split(':').joinToString(" → ", transform = ::languageName)
            activity.getString(R.string.page_model_size, languages, Formatter.formatFileSize(activity, size))
        }
        return entries.joinToString("\n").ifEmpty { activity.getString(R.string.page_models_empty) }
    }

    fun select(document: Document?) {
        if (selected === document) return
        dismissDocumentTools()
        selected?.hiding?.suspendPage()
        selected?.phoneFill?.close()
        selected = document
        explicitOffer = null
        refresh()
    }

    fun onHostFocus() { refresh() }

    fun pictureOwnsViewport(document: Document?): Boolean =
        (dialog as? PageShot)?.ownsViewport(document) == true

    fun setChromeVisible(visible: Boolean) {
        if (chromeVisible == visible) return
        chromeVisible = visible
        if (!visible) dismissDocumentTools()
        refresh()
    }

    fun createDocument(
        view: GeckoView,
        session: GeckoSession,
        runtime: GeckoRuntime,
        drain: PortDrain<WebExtension.Port>,
    ): Document {
        if (supported == null) {
            supported = false
            RuntimeTranslation.isTranslationsEngineSupported().accept({
                if (!closed) {
                    supported = it == true
                    refresh()
                }
            }, {})
        }
        return Document(view, session, runtime, drain)
    }

    private fun available(): Document? = selected?.takeIf { isCurrent(it) && toolUrl(it.url) != null }

    private fun isCurrent(document: Document): Boolean = !closed && !activity.isFinishing &&
        !activity.isDestroyed && chromeVisible && selected === document && document.session.isOpen

    private fun refresh() {
        selected?.let { document ->
            if (document.loaded && isCurrent(document)) {
                document.appearance.show(line, document.url, document.source.partPort, document.source::applyStyle)
            }
        }
        selected?.phoneFill?.refresh()
        if (line || selected?.hiding?.active == true) selected?.hiding?.refresh()
        if (!privateMode && !closed && (line || reading != null)) {
            // Successful loads enqueue their visit on this UI turn. Attach only after that write.
            main.removeCallbacks(refreshReading)
            main.post(refreshReading)
        }
        translateLook.apply(activity.toolV12(), line)
        val page = available()
        applyZoom(selected)
        readerIcon.visibility = if (page?.source?.available == true && settings.suggestReader) View.VISIBLE else View.GONE
        val translation = page?.translation
        val pair = translation?.pair
        if (page == null || translation == null || pair == null || !translation.offer.showRow ||
            !(translation.offer.showBar || explicitOffer === page || translation.busy || translation.translated || translation.failed)) {
            translateBar.visibility = View.GONE
        } else {
            translateBar.visibility = View.VISIBLE
            translateMessage.text = when {
                translation.busy -> activity.getString(R.string.page_translating)
                translation.failed -> activity.getString(R.string.page_translation_unavailable)
                line && translation.translated -> activity.getString(R.string.line_translated_from, languageName(pair.from))
                else -> activity.getString(R.string.page_translate_pair, languageName(pair.from), languageName(pair.to))
            }
            translateButton.setText(when {
                !translation.translated -> R.string.page_translate
                line -> R.string.line_original
                else -> R.string.page_translation_restore
            })
            translateButton.isEnabled = !translation.busy
        }
        page?.translation?.maybeTranslateAutomatically()
    }

    private fun languageName(code: String): String = Locale.forLanguageTag(code).getDisplayLanguage(Locale.getDefault())
        .ifBlank { code }.replaceFirstChar { it.titlecase(Locale.getDefault()) }

    private fun onTranslate() {
        val page = available() ?: return
        explicitOffer = page
        if (page.translation.translated) page.translation.restore() else page.translation.request()
    }

    private fun showTranslationOptions(page: Document) {
        if (!isCurrent(page) || page.translation.pair == null) return
        if (line) {
            val pair = page.translation.pair ?: return
            val generation = page.generation
            fun current() = isCurrent(page) && page.generation == generation && page.translation.pair == pair
            return show(activity.lineTranslationOptions(languageName(pair.from), page.translation.always, page.translation.never,
                { if (current()) page.translation.setAlways(it) },
                { value ->
                    if (current()) {
                        if (value) explicitOffer = null
                        page.translation.setNever(value)
                    }
                }))
        }
        val v12 = activity.toolV12()
        val palette = V12Tokens.palette(activity)
        val content = activity.toolColumn()
        val always = CheckBox(activity).apply {
            setText(R.string.page_translate_always)
            if (v12) {
                page.translation.pair?.let { pair ->
                    contentDescription = text
                    text = activity.getString(R.string.b47g_translate_always_language, languageName(pair.from))
                }
            }
            minHeight = activity.dp(48)
            isChecked = page.translation.always
            if (v12) v12CheckRow(palette)
        }
        content.addView(always)
        always.setOnCheckedChangeListener { _, enabled -> if (isCurrent(page)) page.translation.setAlways(enabled) }
        content.addView(CheckBox(activity).apply {
            setText(R.string.page_translate_never_site)
            minHeight = activity.dp(48)
            isChecked = page.translation.never
            if (v12) v12CheckRow(palette)
            setOnCheckedChangeListener { _, enabled ->
                if (isCurrent(page)) {
                    if (enabled) explicitOffer = null
                    page.translation.setNever(enabled)
                }
            }
        })
        if (!v12) return show(activity.toolDialog(privateMode, R.string.page_translate_options, content))
        // B43: frame v9-b09: the choices as a popover under the bar's options button, with where translation runs.
        content.addView(v12TranslationNote(activity, palette))
        if (privateMode) return show(activity.toolDialog(privateMode, R.string.page_translate_options, content))
        popover?.dismiss()
        popover = v12Popover(activity, palette, content, translationOptions).also { next ->
            next.setOnDismissListener { if (popover === next) popover = null }
        }
    }

    private fun openReader(page: Document, listen: Boolean) {
        if (!isCurrent(page)) return
        val request = page.source.prepare() ?: return notice(R.string.page_reader_unavailable)
        val url = page.url ?: return
        reader?.close()
        readerIcon.isSelected = true
        val guardedSend = if (privateMode || sendToReader() == null) null else { article: ReaderArticle ->
            if (isCurrent(page)) sendToReader()?.invoke(article)
            Unit
        }
        val next = ReaderWindow(activity, privateMode, page.runtime, request, url, page.title, style,
            guardedSend, listen, notification, if (line) readerChrome?.invoke() else null) {
            reader = null
            readerIcon.isSelected = false
        }
        reader = next
        next.show()
    }

    private fun applyZoom(page: Document?, fromZoomControls: Boolean = false) {
        // Several owner windows can share the same Gecko runtime. Background windows never select its zoom.
        if (!fromZoomControls && !activity.hasWindowFocus()) return
        val runtime = page?.runtime ?: return
        val percent = if (line) page.appearance.at(page.url).zoom else settings.zoom.at(page.url)
        applyPageZoom(runtime, activity, settings, page.url, percent)
    }

    fun gestureSize(page: Document): Int? = if (line && !closed && page === selected &&
        page.loaded && page.session.isOpen && activity.hasWindowFocus()) page.appearance.at(page.url).zoom else null

    fun resizeText(page: Document, percent: Int): Int? {
        if (gestureSize(page) == null) return null
        val applied = SiteZoom.clamp(percent)
        if (!page.appearance.choose(page.url, page.appearance.at(page.url).copy(zoom = applied))) return null
        applyZoom(page)
        return applied
    }

    private fun showZoom(page: Document) {
        val url = page.url ?: return
        if (line) {
            val generation = page.generation
            val source = page.source
            val peer = source.partPort
            val savedSite = siteKey(url)?.takeUnless { privateMode || page.session.settings.usePrivateMode }
            return show(activity.lineZoom(page.appearance.at(url), desktop?.invoke(), savedSite, peer != null) { value ->
                if (!line || !isCurrent(page) || generation != page.generation || page.url != url ||
                    peer !== source.partPort || !page.appearance.choose(url, value)) return@lineZoom false
                page.appearance.show(true, url, peer, source::applyStyle)
                applyZoom(page, fromZoomControls = true)
                true
            })
        }
        val v12 = activity.toolV12()
        val palette = V12Tokens.palette(activity)
        val content = activity.toolColumn()
        val percent = TextView(activity).apply {
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
            if (v12) {
                v12Text(palette.text, V12Sheet.ROW_TITLE_SP, 600)
                gravity = Gravity.CENTER
            }
        }
        var current = settings.zoom.at(url)
        // B43: with the v12 look, zoom out and in are the frames' 44 round sunken steppers around the percentage.
        val minus = if (v12) v12Stepper(activity, palette, V12Icon.MINUS, R.string.page_zoom_out)
            else activity.toolButton(R.string.page_zoom_out) {}
        val plus = if (v12) v12Stepper(activity, palette, V12Icon.PLUS, R.string.page_zoom_in)
            else activity.toolButton(R.string.page_zoom_in) {}
        fun render() {
            percent.text = activity.getString(R.string.page_zoom_percent, current)
            minus.isEnabled = current > SiteZoom.MIN
            plus.isEnabled = current < SiteZoom.MAX
        }
        fun set(value: Int) {
            if (isCurrent(page) && page.url == url) {
                current = settings.zoom.change(url, value) ?: return
                applyZoom(page, fromZoomControls = true)
                render()
            }
        }
        minus.setOnClickListener { set(current - SiteZoom.STEP) }
        plus.setOnClickListener { set(current + SiteZoom.STEP) }
        if (v12) {
            content.addView(LinearLayout(activity).apply {
                gravity = Gravity.CENTER_VERTICAL
                setPaddingRelative(activity.dp(V12Sheet.INSET), activity.dp(4), activity.dp(V12Sheet.INSET), activity.dp(4))
                addView(minus, LinearLayout.LayoutParams(activity.dp(V12Sheet.SLOT), activity.dp(V12Sheet.SLOT)))
                addView(percent, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
                addView(plus, LinearLayout.LayoutParams(activity.dp(V12Sheet.SLOT), activity.dp(V12Sheet.SLOT)))
            })
        } else {
            content.addView(percent)
            content.addView(minus)
            content.addView(plus)
        }
        content.addView(activity.toolButton(R.string.page_zoom_reset) { set(100) })
        render()
        show(activity.toolDialog(privateMode, R.string.page_zoom, content))
    }

    private fun showPrint(page: Document) {
        val generation = page.generation
        val destination = savePrintedPdf
        val url = page.url
        if (line && !privateMode && destination != null && url != null && !page.session.settings.usePrivateMode) {
            fun current() = isCurrent(page) && line && page.generation == generation && page.url == url &&
                savePrintedPdf === destination && !page.session.settings.usePrivateMode
            if (!current()) return
            printWindow?.close()
            lateinit var next: PrintWindow
            next = PrintWindow(activity, readerChrome?.invoke(), toolUrl(url)?.host.orEmpty(), ::current,
                original = { ready ->
                    if (!current()) ready(null)
                    else page.session.saveAsPdf().accept({ input -> activity.runOnUiThread { ready(input) } },
                        { activity.runOnUiThread { ready(null) } })
                },
                send = { input, keep ->
                    if (!current()) BrowserDownloads.discard(input)
                    else if (keep) destination(page.session, url, input)
                    else printDocument(page, input, ::current)
                },
                retired = { if (printWindow === next) printWindow = null },
            )
            printWindow = next
            next.show(page.source, url)
            return
        }
        choices(R.string.page_print_or_pdf, listOf(
            R.string.page_print to { if (isCurrent(page) && page.generation == generation) printPage(page) },
            R.string.page_save_pdf to { if (isCurrent(page) && page.generation == generation) savePdf() },
        ))
    }

    private fun printPage(page: Document) {
        val generation = page.generation
        val url = page.url
        fun ownsPage() = isCurrent(page) && page.generation == generation && page.url == url

        page.session.saveAsPdf().accept({ input ->
            activity.runOnUiThread print@{
                if (input == null || !ownsPage()) {
                    BrowserDownloads.discard(input)
                    if (ownsPage()) notice(R.string.page_print_unavailable)
                    return@print
                }
                printDocument(page, input, ::ownsPage)
            }
        }, { activity.runOnUiThread { if (ownsPage()) notice(R.string.page_print_unavailable) } })
    }

    private fun printDocument(page: Document, input: InputStream, ownsPage: () -> Boolean) {
        val previous = page.view.activityContextDelegate
        try {
            page.view.activityContextDelegate = GeckoView.ActivityContextDelegate { activity }
            val result = page.view.printDelegate?.onPrintWithStatus(input)
            if (result == null) {
                BrowserDownloads.discard(input)
                notice(R.string.page_print_unavailable)
            } else result.accept({}, {
                BrowserDownloads.discard(input)
                activity.runOnUiThread { if (ownsPage()) notice(R.string.page_print_unavailable) }
            })
        } catch (_: RuntimeException) {
            BrowserDownloads.discard(input)
            notice(R.string.page_print_unavailable)
        } finally {
            page.view.activityContextDelegate = previous
        }
    }

    private fun showShare(page: Document) {
        val url = page.url ?: return
        val generation = page.generation
        fun valid() = isCurrent(page) && page.generation == generation
        if (line) {
            val pdf: (() -> Unit)? = if (privateMode || !page.loaded) null else ({ if (valid()) showPrint(page) })
            val host = if (privateMode) null else page.view.lineHost()
            val targets = host?.let { owner ->
                val initial = owner.page ?: return@let null
                val services = owner.services
                fun current(): Boolean {
                    if (!valid() || !line || page.url != url || page.view.lineHost() !== owner ||
                        owner.services !== services) return false
                    val visible = owner.page ?: return false
                    return !visible.isPrivate && visible.id == initial.id && visible.address == url &&
                        visible.session === page.session
                }
                if (current()) SharePageTargets(services, ::current) { work -> main.post { work() } } else null
            }
            return show(activity.lineShare(url, !privateMode,
                { selected -> if (valid()) copyLink(selected) }, { selected -> if (valid()) shareLink(selected) }, pdf,
                page.title, targets) { words, receipt ->
                if (receipt == null) host?.note(words)
                else host?.note(words, activity.getString(R.string.line_menu_undo)) { receipt.undo() }
            })
        }
        choices(R.string.page_share, listOf(
            R.string.page_share_android to { if (valid()) shareLink(url) },
            R.string.page_copy_link to { if (valid()) copyLink(url) },
            R.string.page_qr to { if (valid()) showQr(page, url) },
        ))
    }

    private fun showQr(page: Document, url: String) {
        fun display() {
            if (!isCurrent(page) || page.url != url) return
            val screen = activity.qrScreen(privateMode, url)
            if (screen == null) notice(R.string.page_qr_unavailable) else show(screen)
        }
        if (!privateMode) display()
        else show(V12AlertBuilder(activity)
            .setTitle(R.string.page_qr)
            .setMessage(R.string.page_qr_private_warning)
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton(R.string.page_show_qr) { _, _ -> display() }
            .create())
    }

    private fun showHomeScreen(page: Document) {
        if (privateMode) return
        val url = page.url ?: return
        val version = page.generation
        val installable = page.appManifest()
        fun pin(manifest: WebAppManifest?) {
            if (!isCurrent(page) || version != page.generation) return
            val target = shortcutTarget(url, manifest?.startUrl, privateMode) ?: return
            if (!shortcuts.pin(target, manifest?.shortName ?: manifest?.name ?: page.title, manifest)) {
                notice(R.string.page_shortcut_unavailable)
            }
        }
        val options = buildList {
            add(R.string.page_add_home to { pin(null) })
            if (installable != null) add(R.string.page_install to { pin(installable) })
        }
        choices(R.string.page_add_home, options)
    }

    private fun choices(title: Int, actions: List<Pair<Int, () -> Unit>>) {
        val content = activity.toolColumn()
        val picker = activity.toolDialog(privateMode, title, content)
        actions.forEach { (label, action) ->
            content.addView(activity.toolButton(label) {
                picker.dismiss()
                action()
            }, MATCH_PARENT, WRAP_CONTENT)
        }
        show(picker)
    }

    private fun show(next: Dialog) {
        dialog?.dismiss()
        if (privateMode) next.window?.addFlags(android.view.WindowManager.LayoutParams.FLAG_SECURE)
        dialog = next
        next.setOnDismissListener {
            if (dialog === next) dialog = null
        }
        next.show()
    }

    private fun dismissDocumentTools() {
        printWindow?.close()
        selected?.hiding?.cancel()
        dialog?.dismiss()
        popover?.dismiss()
        reader?.close()
        dialog = null
        popover = null
    }

    override fun close() {
        closed = true
        selected?.phoneFill?.close()
        main.removeCallbacks(refreshReading)
        reading?.close()
        reading = null
        dismissDocumentTools()
        selected = null
        settings.shareablePreferences.unregisterOnSharedPreferenceChangeListener(preferences)
        main.removeCallbacks(preferenceRefresh)
    }

    inner class Document(
        val view: GeckoView,
        val session: GeckoSession,
        val runtime: GeckoRuntime,
        drain: PortDrain<WebExtension.Port>,
    ) : AutoCloseable {
        var url: String? = null
            private set
        var title = ""
        var loaded = false
            private set
        var generation = 0L
            private set
        var secure = false
        var manifest: JSONObject? = null
        val translation = PageTranslation(
            session, GeckoDocumentTranslation(activity, session, runtime, privateMode, ::changed), settings, privateMode,
            url = { url }, supported = { supported == true }, selected = { isCurrent(this) }, changed = ::changed,
        )
        val source = ReaderSource(session, runtime, privateMode, drain, { url }, ::changed)
        val hiding = HidePart(activity, this, privateMode) { line && isCurrent(this) && loaded }
        val appearance = settings.documentStyle(session.settings.usePrivateMode)
        val phoneFill = if (privateMode) null else org.lemma.browser.shell.autofill.PhoneFillReview(
            activity, view, session, source, { url },
        ) { line && isCurrent(this) && loaded && view.session === session }
        val readerReady = source.install()

        fun startNavigation(address: String) {
            appearance.reset()
            generation++
            url = toolUrl(address)?.toASCIIString()
            loaded = false
            secure = false
            manifest = null
            translation.reset(url)
            source.reset()
            if (isCurrent(this)) {
                explicitOffer = null
                dismissDocumentTools()
            }
            changed()
        }

        fun location(address: String?) {
            if (url != address && address?.substringBefore('#') != url?.substringBefore('#')) {
                if (isCurrent(this)) {
                    dismissDocumentTools()
                    explicitOffer = null
                }
            }
            url = address
            source.checkDocument()
            changed()
        }

        fun finishNavigation(success: Boolean) {
            loaded = success
            source.checkDocument()
            changed()
        }

        fun appManifest() = url?.let { installablePage(it, secure, manifest) }

        private fun changed() { if (selected === this) refresh() }

        override fun close() {
            if (selected === this) select(null)
            phoneFill?.close()
            hiding.close()
            translation.close()
            source.close()
        }
    }
}
