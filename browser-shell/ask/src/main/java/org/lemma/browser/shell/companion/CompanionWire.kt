// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.companion

import org.json.JSONArray
import org.json.JSONObject
import org.lemma.browser.agent.CompanionOutline
import org.lemma.browser.agent.CompanionPixels
import java.time.Instant
import java.time.OffsetDateTime
import java.time.temporal.ChronoUnit
import java.util.Base64
import java.util.UUID

/** The OS-L46 v2 projection. Page data is serialized in fields and cannot supply a wire operation. */
internal object CompanionWire {
    private val opaqueRef = Regex("[A-Za-z0-9][A-Za-z0-9_-]{0,63}")
    private val uuid = Regex("[0-9a-f]{8}(-[0-9a-f]{4}){3}-[0-9a-f]{12}")
    private val code = Regex("[A-Z0-9]{3}-[A-Z0-9]{3}")
    private val timestamp = Regex("[0-9]{4}-[0-9]{2}-[0-9]{2}T[0-9]{2}:[0-9]{2}:[0-9]{2}(?:\\.[0-9]{1,6}0*)?(?:Z|[+-][0-9]{2}:[0-9]{2})")
    private val httpsPage = Regex("https://(?:[A-Za-z0-9][A-Za-z0-9.-]*|\\[[A-Fa-f0-9:.]+])(?::[0-9]{1,5})?(?:[/?#][^\\s\\p{Cntrl}<>\\\\]*)?")
    private val elementId = Regex("pm:[A-Za-z0-9][A-Za-z0-9_.:-]{0,127}")
    private val path = Regex("[A-Za-z0-9][A-Za-z0-9_.-]*(?:/[A-Za-z0-9][A-Za-z0-9_.-]*)*")
    private val kinds = CaptureKind.entries.map(CaptureKind::wire).toSet()
    private val states = setOf("open", "claimed", "answered", "expired")
    private val required = setOf("capture_id", "session_id", "tab_ref", "kind", "url", "title", "created_at", "expires_at", "private")
    private val optional = setOf("text", "outline", "element_ids", "image", "video", "strokes")
    private val reasons = setOf("password", "otp", "pin", "card", "payment")

    data class Turn(val code: String, val question: String, val captureIds: List<String>, val label: PageLabel,
                    val state: String, val expiresAt: Instant)

    fun safePage(value: String) = value.takeIf { httpsPage.matches(it) && webUri(it) != null }
    fun captureUrl(kind: CaptureKind, value: String) = if (kind == CaptureKind.FILE && value.isEmpty()) "" else safePage(value)
    fun validCode(value: String) = code.matches(value)
    fun validTabRef(value: String) = opaqueRef.matches(value)

    data class PreparedCapture(val request: String, val elementIds: List<String>)

    fun capture(authority: CompanionSendAuthority, id: UUID, draft: CaptureDraft, now: Instant): String =
        prepareCapture(authority, id, draft, now).request

    fun prepareCapture(authority: CompanionSendAuthority, id: UUID, draft: CaptureDraft, now: Instant): PreparedCapture {
        val url = captureUrl(draft.kind, draft.safeUrl)
            ?: throw CaptureRefused(CaptureRefusal.UNAVAILABLE)
        val wire = JSONObject().put("capture_id", id.toString()).put("session_id", authority.sessionId.toString())
            .put("tab_ref", draft.page.id).put("kind", draft.kind.wire).put("url", url)
            .put("title", draft.safeTitle.limitCharacters(300)).put("created_at", wireTime(now))
            .put("expires_at", wireTime(now.plus(1, ChronoUnit.DAYS))).put("private", false)
        draft.text?.let { wire.put("text", it) }
        draft.outline?.let { wire.put("outline", it) }
        val meta = JSONObject().put("tab_ref", draft.page.id).put("private", false)
        draft.video?.let { moment ->
            val video = JSONObject().put("time_s", moment.time).apply {
                moment.duration?.let { put("duration_s", it) }
                put("captions", JSONArray())
            }
            wire.put("video", video)
            meta.put("video", video)
        }
        val envelope = envelope(authority, "capture").put("capture", wire)
        draft.jpeg?.let { jpeg ->
            val metadata = JSONArray(jpeg.redactions.map { mask ->
                val box = mask.rect
                JSONObject().put("reason", checkNotNull(mask.reason).wire).put("rect", JSONObject()
                    .put("x", box.left.toInt()).put("y", box.top.toInt())
                    .put("w", (box.right - box.left).toInt()).put("h", (box.bottom - box.top).toInt()))
            })
            val image = JSONObject().put("mime", "image/jpeg").put("width", jpeg.width).put("height", jpeg.height)
                .put("bytes", jpeg.bytes.size).put("redactions", metadata)
            meta.put("image", image)
            wire.put("image", JSONObject(image.toString()).put("blob", "${authority.ownerId}/$id"))
            envelope.put("image_base64", Base64.getEncoder().encodeToString(jpeg.bytes))
        }
        val drawing = draft.drawing?.attachment
        val strokeLabels = JSONArray()
        if (drawing != null) {
            val strokes = JSONObject().put("count", drawing.markCount).put("labels", strokeLabels)
            wire.put("strokes", strokes)
            meta.put("strokes", strokes)
        }
        var available = 8_192 - jsonbBytes(meta)
        if (drawing != null) {
            for (label in drawing.labels) {
                val size = JSONObject.quote(label).toByteArray(Charsets.UTF_8).size + 2
                if (size > available) break
                strokeLabels.put(label)
                available -= size
            }
        }
        val video = meta.optJSONObject("video")
        if (video != null && draft.video != null) {
            val captions = video.getJSONArray("captions")
            for (caption in draft.video.captions.take(60)) {
                val entry = JSONObject().put("t", caption.time).put("text", caption.text)
                val size = jsonbBytes(entry) + 2
                if (size > available) break
                available -= size
                captions.put(entry)
            }
        }
        if (draft.elementIds.isNotEmpty()) {
            val refs = JSONArray()
            available -= 24 // Allow the JSONB field name, brackets and separators.
            for (ref in draft.elementIds.distinct()) {
                val size = JSONObject.quote(ref).toByteArray(Charsets.UTF_8).size + 2
                if (size > available) break
                available -= size
                refs.put(ref)
            }
            if (refs.length() != 0) wire.put("element_ids", refs)
        }
        require(captureIsValid(wire))
        return PreparedCapture(envelope.toString(), wire.optJSONArray("element_ids")?.strings().orEmpty())
    }

    @JvmOverloads
    fun turn(authority: CompanionSendAuthority, id: UUID, question: String, captures: List<UUID>,
             label: PageLabel, now: Instant, tabs: List<CompanionTurnTab>? = null): String {
        require(validQuestion(question) && captures.size <= COMPANION_MAX_ATTACHMENTS)
        val wire = JSONObject().put("turn_id", id.toString()).put("sent_at", wireTime(now)).put("question", question)
            .put("capture_ids", JSONArray(captures.map(UUID::toString))).put("url", label.url).put("title", label.title)
        tabs?.let { wire.put("tabs", wireTabs(it)) }
        return envelope(authority, "handoff_turn").put("turn", wire).toString()
    }

    @JvmOverloads
    fun ownerMessage(question: String, captures: List<UUID>, tabs: List<CompanionTurnTab>? = null,
                     answerTo: String? = null): String {
        require(validQuestion(question) && captures.size <= COMPANION_MAX_ATTACHMENTS)
        val payload = JSONObject().put("text", question).put("capture_ids", JSONArray(captures.map(UUID::toString)))
        tabs?.let { payload.put("tabs", wireTabs(it)) }
        answerTo?.let { require(validTabRef(it)); payload.put("answer_to", it) }
        require(jsonbBytes(payload) <= 8_192)
        return JSONObject().put("kind", "owner_message").put("payload", payload).toString()
    }

    private fun wireTabs(tabs: List<CompanionTurnTab>): JSONArray {
        require(tabs.map(CompanionTurnTab::tabRef).distinct().size == tabs.size && tabs.count(CompanionTurnTab::active) == 1)
        return JSONArray(tabs.map { tab ->
            require(validTabRef(tab.tabRef) && tab.title.characters() <= 300)
            val uri = requireNotNull(webUri(tab.origin))
            require(uri.rawPath.isNullOrEmpty() && uri.rawQuery == null && uri.rawFragment == null)
            JSONObject().put("tab_ref", tab.tabRef).put("title", tab.title).put("origin", tab.origin).put("active", tab.active)
        })
    }

    /** PostgreSQL adds a space after structural commas and colons in JSONB text. */
    private fun jsonbBytes(value: JSONObject): Int {
        val compact = value.toString()
        var inString = false
        var escaped = false
        var punctuation = 0
        for (character in compact) {
            if (escaped) {
                escaped = false
            } else when (character) {
                '"' -> inString = !inString
                '\\' -> if (inString) escaped = true
                ',', ':' -> if (!inString) punctuation++
            }
        }
        return compact.toByteArray(Charsets.UTF_8).size + punctuation
    }

    private fun envelope(authority: CompanionSendAuthority, kind: String): JSONObject =
        JSONObject().put("protocol_version", 2).put("sent", true).put("private", false)
            .put("session_id", authority.sessionId.toString()).put("device_id", authority.deviceId.toString())
            .put("generation", authority.generation).put("attachment_version", authority.attachmentVersion ?: JSONObject.NULL)
            .put("kind", kind)

    fun readSay(value: JSONObject): CompanionSay? {
        if (!value.fields(setOf("kind", "text"), setOf("refs", "links")) || value.opt("kind") != "say") return null
        val text = value.string("text")?.takeIf { it.isNotBlank() && it.characters() <= 4_000 } ?: return null
        val raw = value.optJSONArray("refs")
        if (value.has("refs") && raw == null) return null
        val refs = raw?.objects()?.map { reference ->
            if (!reference.fields(setOf("n", "element_id"), setOf("quote"))) return null
            val n = reference.integer("n")?.takeIf { it > 0 } ?: return null
            val id = reference.string("element_id")?.takeIf(elementId::matches) ?: return null
            val quote = if (reference.has("quote")) reference.string("quote")?.takeIf { it.characters() <= 200 } ?: return null
                else null
            CompanionReference(n, id, quote)
        }
        if (raw != null && refs == null) return null
        val rawLinks = value.optJSONArray("links")
        if (value.has("links") && rawLinks == null) return null
        val links = rawLinks?.objects()?.map { readLink(it) ?: return null }
        if (rawLinks != null && links == null) return null
        return CompanionSay(text, refs.orEmpty(), links.orEmpty())
    }

    /** R20 accepts forward-compatible conversation data without changing the legacy decoder. */
    fun readConversationSay(value: JSONObject): CompanionSay? {
        val kind = value.opt("kind")
        if (kind != "say" && kind != "ask_owner") return null
        val ask = (if (kind == "ask_owner") value else value.optJSONObject("ask_owner"))?.let(::readAsk)
        val text = if (kind == "ask_owner" || !value.has("text") && ask != null) "" else
            value.string("text")?.takeIf { it.characters() <= 4_000 } ?: return null
        if (text.isBlank() && ask == null) return null
        val raw = value.optJSONArray("refs")
        val refs = (0 until (raw?.length() ?: 0)).mapNotNull { index ->
            val reference = raw?.optJSONObject(index) ?: return@mapNotNull null
            val n = reference.integer("n")?.takeIf { it > 0 } ?: return@mapNotNull null
            val id = reference.string("element_id")?.takeIf(elementId::matches) ?: return@mapNotNull null
            val quote = if (reference.has("quote")) reference.string("quote")?.takeIf { it.characters() <= 200 }
                ?: return@mapNotNull null else null
            CompanionReference(n, id, quote)
        }
        val rawLinks = value.optJSONArray("links")
        val links = (0 until (rawLinks?.length() ?: 0)).mapNotNull { index ->
            rawLinks?.optJSONObject(index)?.let { readLink(it, tolerant = true) }
        }
        return CompanionSay(text, refs, links, ask)
    }

    private fun readAsk(value: JSONObject): CompanionAsk? {
        val id = value.string("id") ?: return null
        val question = value.string("question") ?: return null
        val choices = value.optJSONArray("choices")?.strings() ?: return null
        val allowText = value.opt("allow_text") as? Boolean ?: return null
        val expiry = value.string("expires_at")?.let { runCatching { OffsetDateTime.parse(it).toInstant() }.getOrNull() }
            ?: return null
        return CompanionAsk.validated(id, question, choices, allowText, expiry)
    }

    private fun readLink(value: JSONObject, tolerant: Boolean = false): CompanionLink? {
        if (!tolerant && !value.fields(setOf("label"), setOf("tab_ref", "url", "seek_seconds"))) return null
        val label = value.string("label") ?: return null
        val tabRef = if (value.has("tab_ref")) value.string("tab_ref") ?: return null else null
        val url = if (value.has("url")) value.string("url") ?: return null else null
        val seek = if (value.has("seek_seconds")) (value.opt("seek_seconds") as? Number)?.toDouble() ?: return null else null
        return CompanionLink(label, tabRef, url, seek).takeIf(CompanionLink::valid)
    }

    fun readTurn(value: JSONObject): Turn? {
        if (!value.fields(setOf("code", "question", "capture_ids", "url", "title", "state", "expires_at"))) return null
        val turnCode = value.string("code")?.takeIf(::validCode) ?: return null
        val question = value.string("question")?.takeIf(::validQuestion) ?: return null
        val ids = value.optJSONArray("capture_ids")?.strings()?.takeIf { list -> list.all(uuid::matches) } ?: return null
        val url = value.string("url")?.takeIf { it.isEmpty() || safePage(it) != null } ?: return null
        val title = value.string("title") ?: return null
        val state = value.string("state")?.takeIf(states::contains) ?: return null
        val expiry = value.string("expires_at")?.let(::readTime) ?: return null
        return Turn(turnCode, question, ids, PageLabel(url, title), state, expiry)
    }

    fun captureIsValid(value: JSONObject): Boolean {
        if (!value.fields(required, optional) || value.opt("private") != false ||
            value.string("capture_id")?.matches(uuid) != true || value.string("session_id")?.matches(uuid) != true ||
            value.string("tab_ref")?.matches(opaqueRef) != true || value.string("kind") !in kinds ||
            value.string("title")?.characters()?.let { it <= 300 } != true ||
            value.string("created_at")?.let(::readTime) == null || value.string("expires_at")?.let(::readTime) == null
        ) return false
        val url = value.string("url") ?: return false
        if (url.isEmpty() && value.opt("kind") != "file" || url.isNotEmpty() && safePage(url) == null) return false
        if (value.has("text") && value.string("text")?.characters()?.let { it <= SELECTION_LIMIT } != true) return false
        if (value.has("outline") && value.string("outline")?.let(CompanionOutline::isClean) != true) return false
        if (value.has("element_ids") && value.optJSONArray("element_ids")?.strings()?.all(elementId::matches) != true) return false
        if (value.has("video") && value.optJSONObject("video")?.let(::validVideo) != true) return false
        if (value.has("strokes")) {
            val strokes = value.optJSONObject("strokes") ?: return false
            if (!strokes.fields(setOf("count", "labels")) || strokes.integer("count")?.let { it >= 0 } != true ||
                strokes.optJSONArray("labels")?.strings() == null) return false
        }
        return !value.has("image") || value.optJSONObject("image")?.let(::validImage) == true
    }

    private fun validVideo(video: JSONObject): Boolean =
        video.fields(setOf("time_s", "captions"), setOf("duration_s")) && video.nonnegative("time_s") &&
            (!video.has("duration_s") || video.nonnegative("duration_s")) &&
            video.optJSONArray("captions")?.objects()?.let { captions ->
                captions.size <= 60 && captions.all { it.fields(setOf("t", "text")) && it.nonnegative("t") && it.string("text") != null }
            } == true

    private fun validImage(image: JSONObject): Boolean {
        val fields = setOf("blob", "mime", "width", "height", "bytes", "redactions")
        return image.fields(fields) && image.string("blob")?.let { it.length <= 1024 && path.matches(it) } == true &&
            image.string("mime") in setOf("image/jpeg", "image/png") && image.positive("width", CompanionPixels.MAX_EDGE) &&
            image.positive("height", CompanionPixels.MAX_EDGE) && image.positive("bytes", CompanionPixels.MAX_BYTES) &&
            image.optJSONArray("redactions")?.objects()?.all { mask ->
                mask.fields(setOf("rect", "reason")) && mask.string("reason") in reasons &&
                    mask.optJSONObject("rect")?.let { rect ->
                        val edges = setOf("x", "y", "w", "h")
                        rect.fields(edges) && edges.all { rect.nonnegative(it) }
                    } == true
            } == true
    }

    private fun JSONObject.fields(required: Set<String>, optional: Set<String> = emptySet()): Boolean =
        required.all(::has) && keys().asSequence().all { it in required || it in optional }
    private fun JSONObject.string(key: String) = opt(key) as? String
    private fun JSONObject.integer(key: String): Int? = when (val value = opt(key)) {
        is Int -> value
        is Long -> value.takeIf { it in Int.MIN_VALUE..Int.MAX_VALUE }?.toInt()
        else -> null
    }
    private fun JSONObject.nonnegative(key: String) = integer(key)?.let { it >= 0 } == true
    private fun JSONObject.positive(key: String, limit: Int) = integer(key)?.let { it in 1..limit } == true
    private fun JSONArray.objects(): List<JSONObject>? = (0 until length()).map { optJSONObject(it) ?: return null }
    private fun JSONArray.strings(): List<String>? = (0 until length()).map { opt(it) as? String ?: return null }
    private fun String.characters() = codePointCount(0, length)
    private fun wireTime(now: Instant) = now.truncatedTo(ChronoUnit.MICROS).toString()
    private fun readTime(value: String): Instant? = value.takeIf(timestamp::matches)?.let {
        runCatching { OffsetDateTime.parse(it).toInstant() }.getOrNull()
    }
}
