// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.pagetools

import android.os.Handler
import android.os.Looper
import org.mozilla.geckoview.GeckoSession
import org.mozilla.geckoview.TranslationsController.RuntimeTranslation
import org.mozilla.geckoview.TranslationsController.SessionTranslation
import org.mozilla.geckoview.TranslationsController.SessionTranslation.TranslationState

internal class PageTranslation(
    private val session: GeckoSession,
    private val engine: GeckoDocumentTranslation,
    private val settings: PageToolSettings,
    private val privateMode: Boolean,
    private val url: () -> String?,
    private val supported: () -> Boolean,
    private val selected: () -> Boolean,
    private val changed: () -> Unit,
) : SessionTranslation.Delegate, AutoCloseable {
    private val previous = session.translationsSessionDelegate
    private val handler = Handler(Looper.getMainLooper())
    private var generation = 0
    private var autoAttempt: LanguagePair? = null
    private var autoCheck: LanguagePair? = null
    private var originalUrl: String? = null
    private var attempt = 0L
    private var ownerPair: LanguagePair? = null
    private var ownerDownloadBytes: Long? = null
    private var closed = false
    var pair: LanguagePair? = null
        private set
    var busy = false
        private set
    var translated = false
        private set
    var failed = false
        private set

    private val dispatch = TranslationDispatch(
        downloadSize = { pair, received ->
            RuntimeTranslation.checkPairDownloadSize(pair.from, pair.to).accept({ received(it) }, { received(null) })
        },
        start = ::translate,
    )

    init { session.translationsSessionDelegate = this }

    val offer: TranslationOffer
        get() = translationOffer(
            supported() && engine.ready, pair, siteKey(url()), settings.offerTranslation,
            settings.autoLanguages(pair),
            settings.values(PageToolPreferences.NEVER_TRANSLATE_LANGUAGES),
            settings.values(PageToolPreferences.NEVER_TRANSLATE_SITES),
            settings.values(PageToolPreferences.ALLOWED_PAIRS),
        )

    val always get() = pair?.from in settings.values(PageToolPreferences.ALWAYS_TRANSLATE)
    val never get() = siteKey(url()) in settings.values(PageToolPreferences.NEVER_TRANSLATE_SITES)

    override fun onTranslationStateChange(session: GeckoSession, translationState: TranslationState?) {
        previous?.onTranslationStateChange(session, translationState)
        if (closed || translationState == null) return
        val detected = translationState.detectedLanguages
        if (detected?.isDocLangTagSupported == true) {
            pair = LanguagePair.detected(detected.docLangTag, detected.userLangTag)
        } else if (detected != null) {
            pair = null
        }
        translated = translationState.hasVisibleChange
        if (translated || translationState.error != null) {
            busy = false
            failed = !translated
        }
        if (translated && ownerPair != null && !privateMode) recordDownloadedModels()
        changed()
        maybeTranslateAutomatically()
    }

    fun reset(nextUrl: String? = null) {
        generation++
        if (nextUrl != originalUrl) originalUrl = null
        pair = null
        busy = false
        translated = false
        failed = false
        autoAttempt = null
        autoCheck = null
        ownerPair = null
        ownerDownloadBytes = null
        handler.removeCallbacksAndMessages(null)
    }

    fun setAlways(enabled: Boolean) {
        val language = pair?.from ?: return
        if (!selected()) return
        val values = settings.values(PageToolPreferences.ALWAYS_TRANSLATE)
        settings.store(PageToolPreferences.ALWAYS_TRANSLATE, if (enabled) values + language else values - language)
        if (enabled) {
            originalUrl = null
            autoAttempt = null
            settings.store(PageToolPreferences.NEVER_TRANSLATE_LANGUAGES,
                settings.values(PageToolPreferences.NEVER_TRANSLATE_LANGUAGES) - language)
        }
        changed()
        maybeTranslateAutomatically()
    }

    fun setNever(enabled: Boolean) {
        val site = siteKey(url()) ?: return
        if (!selected()) return
        val values = settings.values(PageToolPreferences.NEVER_TRANSLATE_SITES)
        settings.store(PageToolPreferences.NEVER_TRANSLATE_SITES, if (enabled) values + site else values - site)
        changed()
        maybeTranslateAutomatically()
    }

    fun request() {
        val pair = pair ?: return
        if (!selected() || !offer.showRow || busy || translated) return
        originalUrl = null
        dispatch.tapped(offer, pair)
        settings.add(PageToolPreferences.ALLOWED_PAIRS, pair.key)
    }

    fun restore() {
        if (!selected() || busy || !translated) return
        val translator = session.sessionTranslation ?: return
        val document = generation
        autoAttempt = pair
        originalUrl = url()
        translator.restoreOriginalPage().accept({
            if (document == generation && !closed) {
                translated = false
                changed()
            }
        }, {
            if (document == generation && !closed) {
                failed = true
                changed()
            }
        })
    }

    fun maybeTranslateAutomatically() {
        val pair = pair ?: return
        if (!selected() || busy || translated || pair == autoAttempt || pair == autoCheck ||
            url() == originalUrl || offer != TranslationOffer.AUTOMATIC) return
        autoCheck = pair
        val document = generation
        dispatch.automatic(offer, pair, current = {
            !closed && document == generation && selected() && pair == this.pair && !busy && !translated &&
                url() != originalUrl && offer == TranslationOffer.AUTOMATIC
        }) { result ->
            if (document == generation && autoCheck == pair) {
                autoCheck = null
                if (result != CachedTranslation.STALE) {
                    autoAttempt = pair
                    failed = result == CachedTranslation.NEEDS_MODEL
                    changed()
                }
            }
        }
    }

    private fun translate(pair: LanguagePair, allowDownload: Boolean) {
        val pageUrl = url() ?: return
        val document = generation
        val token = ++attempt
        busy = true
        failed = false
        changed()
        handler.postDelayed({
            if (document == generation && token == attempt && busy) {
                busy = false
                failed = true
                changed()
            }
        }, TIMEOUT_MILLIS)

        fun finish(result: GeckoDocumentTranslation.Result) {
            if (closed || document != generation || token != attempt || result == GeckoDocumentTranslation.Result.STARTED) return
            ownerPair = null
            ownerDownloadBytes = null
            busy = false
            failed = result != GeckoDocumentTranslation.Result.STALE
            changed()
        }

        fun begin(bound: GeckoDocumentTranslation.Document, bytes: Long?) {
            if (closed || document != generation || token != attempt || !busy) return
            if (!selected() || pair != this.pair || pageUrl != url() ||
                (!allowDownload && offer != TranslationOffer.AUTOMATIC)) {
                finish(GeckoDocumentTranslation.Result.STALE)
                return
            }
            if (allowDownload) {
                ownerPair = pair
                ownerDownloadBytes = bytes
            }
            engine.translate(bound, pair, allowDownload, ::finish)
        }

        engine.capture(pageUrl) { bound ->
            if (bound == null) {
                finish(GeckoDocumentTranslation.Result.STALE)
                return@capture
            }
            if (allowDownload && !privateMode) {
                RuntimeTranslation.checkPairDownloadSize(pair.from, pair.to)
                    .accept({ begin(bound, it) }, { begin(bound, null) })
            } else begin(bound, null)
        }
    }

    private fun recordDownloadedModels() {
        val modelKey = PageToolPreferences.DOWNLOADED_MODELS
        settings.store(modelKey, mergeDownloadedModels(settings.values(modelKey), null, ownerPair, ownerDownloadBytes))
        ownerPair = null
        ownerDownloadBytes = null
        RuntimeTranslation.listModelDownloadStates().accept({ models ->
            if (!closed && models != null) {
                val installed = models.mapNotNull {
                    val code = it.language?.code
                    if (code != null && it.isDownloaded && it.size >= 0) "$code=${it.size}" else null
                }.toSet()
                settings.store(modelKey, mergeDownloadedModels(settings.values(modelKey), installed))
            }
        }, {})
    }

    override fun close() {
        closed = true
        reset()
        if (session.translationsSessionDelegate === this) session.translationsSessionDelegate = previous
        engine.close()
    }

    private companion object { const val TIMEOUT_MILLIS = 120_000L }
}
