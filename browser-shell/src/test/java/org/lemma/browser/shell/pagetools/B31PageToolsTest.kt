// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.pagetools

import com.google.zxing.BinaryBitmap
import com.google.zxing.RGBLuminanceSource
import com.google.zxing.common.HybridBinarizer
import com.google.zxing.qrcode.QRCodeReader
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Locale

class B31PageToolsTest {
    private val hindi = checkNotNull(LanguagePair.detected("hi-IN", "en-US"))

    private fun policy(
        support: Boolean = true, pair: LanguagePair? = hindi, offer: Boolean = true,
        always: Set<String> = emptySet(), neverLanguages: Set<String> = emptySet(),
        neverSites: Set<String> = emptySet(), allowed: Set<String> = emptySet(), privateMode: Boolean = false,
    ) = translationOffer(support, pair, "book.example", offer, always, neverLanguages, neverSites, allowed, privateMode)

    @Test fun translationRequiresEngineSupportAndADistinctPair() {
        assertEquals(TranslationOffer.HIDDEN, policy(support = false))
        assertEquals(TranslationOffer.HIDDEN, policy(pair = null))
        assertNull(LanguagePair.detected("hi-IN", "hi"))
        assertNull(LanguagePair.detected("und", "en"))
        assertEquals(TranslationOffer.OFFER, policy())
        assertEquals(TranslationOffer.MANUAL, policy(offer = false))
    }

    @Test fun alwaysAndNeverChooseTheOfferWithoutImplicitDownloads() {
        val always = setOf("hi")
        val approved = setOf("hi:en")
        assertEquals(TranslationOffer.OFFER, policy(always = always))
        assertEquals(TranslationOffer.OFFER, policy(always = always, allowed = setOf("hi:de")))
        assertEquals(TranslationOffer.AUTOMATIC, policy(always = always, allowed = approved))
        assertEquals(TranslationOffer.MANUAL, policy(always = always, allowed = approved, neverLanguages = always))
        assertEquals(TranslationOffer.MANUAL, policy(always = always, allowed = approved, neverSites = setOf("book.example")))
        assertEquals(TranslationOffer.HIDDEN, policy(privateMode = true, always = always, allowed = approved))
    }

    @Test fun onlyATranslateTapCanDispatchAModelDownload() {
        val sizeChecks = mutableListOf<LanguagePair>()
        val requests = mutableListOf<Pair<LanguagePair, Boolean>>()
        val results = mutableListOf<CachedTranslation>()
        var complete: (Long?) -> Unit = {}
        var selected = true
        val dispatch = TranslationDispatch(
            downloadSize = { pair, reply -> sizeChecks += pair; complete = reply },
            start = { pair, download -> requests += pair to download },
        )
        val always = setOf("hi")
        dispatch.automatic(policy(always = always), hindi, { selected }, results::add)
        dispatch.tapped(policy(privateMode = true), hindi)
        assertTrue(sizeChecks.isEmpty())
        assertTrue(requests.isEmpty())

        dispatch.tapped(policy(always = always), hindi)
        assertEquals(listOf(hindi to true), requests)
        val allowed = policy(always = always, allowed = setOf(hindi.key))
        dispatch.automatic(allowed, hindi, { selected }, results::add)
        selected = false
        complete(0)
        assertEquals(listOf(CachedTranslation.STALE), results)
        assertEquals(listOf(hindi to true), requests)
        selected = true
        dispatch.automatic(allowed, hindi, { selected }, results::add)
        complete(1024L)
        assertEquals(CachedTranslation.NEEDS_MODEL, results.last())
        assertEquals(listOf(hindi to true), requests)
        dispatch.automatic(allowed, hindi, { selected }, results::add)
        complete(0)
        assertEquals(listOf(hindi to true, hindi to false), requests)
        assertEquals(CachedTranslation.STARTED, results.last())
    }

    @Test fun aDownloadedDirectionSurvivesAnEmptyFullLanguageInventory() {
        val models = mergeDownloadedModels(emptySet(), null, hindi, 24_100_000L)
        assertEquals(setOf("hi:en=24100000"), models)
        assertEquals(models, mergeDownloadedModels(models + "fr=40000000", emptySet()))
        assertEquals(models + "es=38000000", mergeDownloadedModels(models, setOf("es=38000000")))
        assertEquals(models, mergeDownloadedModels(models, null, hindi, 0L))
    }

    @Test fun pageToolsPreferTheCanonicalSettingsValueOverTheLegacyValue() {
        val key = "browser.preference.textSizePercent"
        val values = mapOf(key to 170, "textSizePercent" to 90, "forceEnableZoom" to true)
        assertEquals(170, readBrowserPreference<Int>(values, key, 100))
        assertTrue(readBrowserPreference(values, "browser.preference.forceEnableZoom", false))
        assertEquals("OFFER", readBrowserPreference(values, "browser.preference.translatePages", "OFFER"))
    }

    @Test fun zoomClampsAndRestoresBySiteAcrossTabsAndPaths() {
        val saved = mutableMapOf<String, Int>()
        val zoom = SiteZoom(saved::get, { host, percent -> saved[host] = percent }, { 100 })
        assertEquals(100, zoom.at("https://book.example/"))
        assertEquals(50, zoom.change("https://BOOK.example/a", Int.MIN_VALUE))
        assertEquals(300, zoom.change("https://notes.example/a", Int.MAX_VALUE))
        assertEquals(50, zoom.at("https://book.example/chapter?item=1"))
        assertEquals(300, zoom.at("https://notes.example/next"))
        assertEquals(100, zoom.at("https://other.example/"))
        assertEquals(110, zoom.change("https://book.example/", 106))
        assertNull(zoom.change("about:blank", 150))
        assertNull(zoom.change("https://user@book.example", 150))
        assertEquals(mapOf("book.example" to 110, "notes.example" to 300), saved)
    }

    @Test fun speechMapsSentencesWithoutSplittingUnicode() {
        val text = "The first chapter includes an emoji 📚.\n\nThe second chapter has several words. The last chapter closes the book."
        val sentences = speechSentences(text, Locale.ENGLISH)
        assertEquals(listOf(
            "The first chapter includes an emoji 📚.", "The second chapter has several words.",
            "The last chapter closes the book.",
        ), sentences.map { text.substring(it.start, it.end) })
        val long = "a".repeat(2999) + "📚" + "b".repeat(3001)
        val chunks = speechSentences(long, Locale.ENGLISH)
        assertEquals(long, chunks.joinToString("") { long.substring(it.start, it.end) })
        assertTrue(chunks.none { Character.isLowSurrogate(long[it.start]) })
    }

    @Test fun listenPausesAndSeeksThroughMeasuredAudioAtAnySpeed() {
        val cursor = ListenCursor(4)
        cursor.play()
        assertTrue(cursor.playing)
        cursor.rendered(4500L)
        cursor.rendered(8000L)
        cursor.seek(15)
        assertEquals(15_000L, cursor.positionMillis)
        assertNull(cursor.point())
        cursor.rendered(3000L)
        assertEquals(SpeechPosition(2, 2500L), cursor.point())
        cursor.pause()
        assertFalse(cursor.playing)
        cursor.rate(10f)
        assertEquals(2f, cursor.speed)
        cursor.seek(-15)
        assertEquals(0L, cursor.positionMillis)
        cursor.seek(15)
        assertEquals(SpeechPosition(2, 2500L), cursor.point())
        cursor.rendered(1700L)
        cursor.seek(15)
        assertEquals(cursor.renderedMillis, cursor.positionMillis)
        cursor.rate(0f)
        assertEquals(0.8f, cursor.speed)
        cursor.play()
        assertEquals(SpeechPosition(0, 0L), cursor.point())
    }

    @Test fun readsAudioDurationFromTheSynthesizerHeader() {
        val header = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN)
        header.put(0, "RIFF".toByteArray()).put(36, "data".toByteArray())
        header.putInt(28, 44100).putInt(40, 155232)
        assertEquals(3520L, renderedSpeechMillis(header.array()))
        header.putInt(28, 0)
        assertNull(renderedSpeechMillis(header.array()))
        assertNull(renderedSpeechMillis(ByteArray(43)))
    }

    @Test fun qrRoundTripsTheExactUrlAndKeepsItsQuietZone() {
        val url = "https://book.example/पुस्तक?lesson=Δ&from=chapter#résumé"
        val qr = pageQr(url)
        assertTrue((0 until qr.width).all { x -> (0..3).none { y -> qr[x, y] } })
        val scale = 4
        val width = qr.width * scale
        val height = qr.height * scale
        val pixels = IntArray(width * height) { i ->
            if (qr[(i % width) / scale, (i / width) / scale]) 0xff000000.toInt() else 0xffffffff.toInt()
        }
        val decoded = QRCodeReader().decode(BinaryBitmap(HybridBinarizer(RGBLuminanceSource(width, height, pixels))))
        assertEquals(url, decoded.text)
    }

    @Test fun shortcutIntentsKeepEachDestinationInThePersonalBrowser() {
        val page = "https://book.example/library?k=a%26b#chapter"
        val start = "https://book.example:443/app/start"
        assertEquals(ShortcutTarget(OPEN_SITE_SHORTCUT, page), shortcutTarget(page, null, privateMode = false))
        assertEquals(ShortcutTarget(OPEN_INSTALLED_WEB_APP, start), shortcutTarget(page, start, privateMode = false))
        assertNull(shortcutTarget(page, start, privateMode = true))
        assertNull(shortcutTarget(page, null, privateMode = true))
        assertNull(shortcutTarget(page, "https://other.example", privateMode = false))
        assertNull(shortcutTarget(page, "https://book.example:8080/app", privateMode = false))
        assertNull(shortcutTarget("javascript:alert(1)", null, privateMode = false))
        assertNull(shortcutTarget("https://owner:credential@book.example", null, privateMode = false))
    }
}
