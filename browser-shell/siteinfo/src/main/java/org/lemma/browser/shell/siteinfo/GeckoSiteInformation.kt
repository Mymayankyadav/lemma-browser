// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.siteinfo

import org.lemma.browser.shell.chrome.V12AlertBuilder
import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.app.Dialog
import android.widget.Toast
import android.widget.LinearLayout
import org.lemma.browser.approvals.look.*
import org.lemma.browser.shell.R
import org.lemma.browser.shell.history.HistoryStore
import org.lemma.browser.shell.features.LineQuestions
import org.lemma.browser.shell.features.BrowserSystemActivity
import org.lemma.browser.shell.features.SiteNotices
import org.lemma.browser.shell.features.PageMessages
import org.lemma.browser.shell.features.askSite
import org.lemma.browser.shell.omnibox.BrowserChromePreferences
import org.lemma.browser.shell.features.OwnerInteraction
import org.lemma.browser.shell.settings.BrowserOrigin
import org.lemma.browser.shell.settings.BrowserPreferenceChange
import org.lemma.browser.shell.settings.BrowserPreferences
import org.lemma.browser.shell.settings.PermissionState
import org.lemma.browser.shell.settings.SitePermission
import org.lemma.browser.shell.settings.SiteSettingsBinding
import org.lemma.browser.shell.settings.TrackingProtectionMode
import org.mozilla.geckoview.AllowOrDeny
import org.mozilla.geckoview.BasicSelectionActionDelegate
import org.mozilla.geckoview.ContentBlocking
import org.mozilla.geckoview.GeckoResult
import org.mozilla.geckoview.GeckoSession
import org.mozilla.geckoview.GeckoSession.MediaDelegate.RecordingDevice
import org.mozilla.geckoview.GeckoSession.NavigationDelegate
import org.mozilla.geckoview.GeckoSession.PermissionDelegate
import org.mozilla.geckoview.GeckoSession.PermissionDelegate.ContentPermission
import org.mozilla.geckoview.GeckoSession.PermissionDelegate.MediaSource
import org.mozilla.geckoview.GeckoSession.ProgressDelegate
import org.mozilla.geckoview.GeckoSession.ProgressDelegate.SecurityInformation
import org.mozilla.geckoview.GeckoSession.PromptDelegate
import org.mozilla.geckoview.GeckoSession.SelectionActionDelegate
import org.mozilla.geckoview.LemmaSessionRuntime
import org.mozilla.geckoview.MediaSession
import org.mozilla.geckoview.StorageController
import java.lang.ref.WeakReference
import java.util.WeakHashMap

/** UI-thread adapter for one manual Gecko session. Private overrides live only in its process. */
internal class GeckoSiteInformation(
    private val fullActivity: Activity,
    private val session: GeckoSession,
    private val preferences: BrowserPreferences,
    private val cancelFullInteraction: () -> Unit,
    private val fullForeground: () -> Boolean,
) : SiteSettingsBinding, AutoCloseable {
    private var mini: MiniSurface? = null
    private val activity get() = mini?.activity ?: fullActivity
    private fun isForeground() = mini?.isForeground?.invoke() ?: fullForeground()

    val privateMode = session.settings.usePrivateMode
    private val line = BrowserChromePreferences(fullActivity).lineLook
    private val lineHistory = if (line && !privateMode) HistoryStore.personal(fullActivity) else null
    private val activityLog = lineHistory?.let(::SitePermissionLog)
    var messages = PageMessages()
        private set
    private var takingBack = false
    private var rightsEpoch = 0L
    private val temporary = OpenPageRights()
    private val locationType = PermissionDelegate.PERMISSION_GEOLOCATION
    private var locationRecipient: BrowserOrigin? = null
    val shield = if (line) ShieldPage(session, lineHistory) else null
    private val storage get() = LemmaSessionRuntime.forSession(session)?.storageController
    private val contextId = session.settings.contextId
    private var currentOrigin: BrowserOrigin? = null
    private var security: SecurityInformation? = null
    private var closed = false
    private var sheet: Dialog? = null
    private var presentation: SiteInformationSheet? = null
    private var autoplaySnapshot: Pair<PermissionState, PermissionState>? = null
    private var autoplayApproval: GeckoResult<Int>? = null
    private var pendingPolicyReload: Pair<BrowserOrigin, Long>? = null
    private var policyReloadOrigin: BrowserOrigin? = null
    private val owner = OwnerInteraction(privateMode) {
        !closed && isForeground() && hasOwnedWindowFocus() &&
            !activity.isFinishing && !activity.isInPictureInPictureMode
    }
    private val audio = object : MediaSession(session) {}
    private var allowSoundForPage = false
    private var soundPrompted = false
    private var appliedTracking: Set<BrowserOrigin>? = null
    private var documentGeneration = 0L
    private var playbackSubscription: AutoCloseable? = null

    private fun hasOwnedWindowFocus(): Boolean = activity.hasWindowFocus() ||
        (sheet?.isShowing == true && sheet?.window?.decorView?.hasWindowFocus() == true)

    private val previousNavigation = session.navigationDelegate
    private val navigation = object : ForwardingGeckoDelegates.Navigation(previousNavigation) {
        override fun onLoadRequest(session: GeckoSession, request: NavigationDelegate.LoadRequest): GeckoResult<AllowOrDeny>? {
            val decision = previousNavigation?.onLoadRequest(session, request)
            if (request.target != NavigationDelegate.TARGET_WINDOW_CURRENT) return decision
            if (decision == null) {
                applyPolicy(BrowserOrigin.parse(request.uri))
                return null
            }
            return decision.map { value ->
                if (!closed && value != AllowOrDeny.DENY) applyPolicy(BrowserOrigin.parse(request.uri))
                value
            }
        }

        override fun onLocationChange(
            session: GeckoSession,
            url: String?,
            perms: List<ContentPermission>,
            hasUserGesture: Boolean,
        ) {
            updateLocation(BrowserOrigin.parse(url))
            previousNavigation?.onLocationChange(session, url, perms, hasUserGesture)
        }
    }

    private val previousProgress = session.progressDelegate
    private val progress = object : ForwardingGeckoDelegates.Progress(previousProgress) {
        override fun onPageStart(session: GeckoSession, url: String) {
            val origin = BrowserOrigin.parse(url)
            messages = PageMessages()
            activityLog?.finishPage()
            shield?.counts?.clear()
            shield?.rejectCookies()
            val preserveSheet = origin != null && origin == policyReloadOrigin
            policyReloadOrigin = null
            pendingPolicyReload = null
            cancelClipboard()
            if (!preserveSheet) sheet?.dismiss()
            autoplayApproval = null
            owner.cancel()
            security = null
            allowSoundForPage = false
            soundPrompted = false
            updateLocation(origin)
            autoplaySnapshot = autoplayPolicy(origin)
            if (preserveSheet) presentation?.refreshConnection()
            previousProgress?.onPageStart(session, url)
        }

        override fun onPageStop(session: GeckoSession, success: Boolean) {
            shield?.counts?.flush()
            previousProgress?.onPageStop(session, success)
        }

        override fun onSecurityChange(session: GeckoSession, securityInfo: SecurityInformation) {
            security = securityInfo
            presentation?.refreshConnection()
            previousProgress?.onSecurityChange(session, securityInfo)
        }
    }

    private val previousPermissions = session.permissionDelegate
    private val surfacePermissions get() = mini?.permissions ?: previousPermissions
    private val permissions = object : PermissionDelegate {
        override fun onAndroidPermissionsRequest(
            session: GeckoSession,
            permissions: Array<out String>?,
            callback: PermissionDelegate.Callback,
        ) {
            val blocked = takingBack || permissions.orEmpty().any { permission ->
                val kind = when (permission) {
                    Manifest.permission.CAMERA -> SitePermission.CAMERA
                    Manifest.permission.RECORD_AUDIO -> SitePermission.MICROPHONE
                    Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION ->
                        SitePermission.LOCATION
                    else -> null
                }
                kind != null && configuredState(currentOrigin, kind) == PermissionState.OFF
            }
            val fallback = surfacePermissions
            if (blocked || !isForeground() || fallback == null) callback.reject()
            else fallback.onAndroidPermissionsRequest(session, permissions, callback)
        }

        override fun onContentPermissionRequest(session: GeckoSession, permission: ContentPermission): GeckoResult<Int>? {
            if (takingBack) return GeckoResult.fromValue(ContentPermission.VALUE_DENY)
            if (line && permission.permission == locationType) {
                return placeRequest(permission)
            }
            if (permission.permission == PermissionDelegate.PERMISSION_DESKTOP_NOTIFICATION) {
                return noticeRequest(permission)
            }
            val fallback = surfacePermissions
            val kind = StoredSitePermission.ofType(permission.permission)
                ?: return fallback?.onContentPermissionRequest(session, permission)
            val origin = BrowserOrigin.parse(permission.uri)
            val requestingOrigin = permission.thirdPartyOrigin?.let { BrowserOrigin.parse(it.substringBefore('^')) }
            if (origin == null || !matches(origin) || (permission.thirdPartyOrigin != null && origin != requestingOrigin)) {
                return GeckoResult.fromValue(ContentPermission.VALUE_PROMPT)
            }
            val generation = documentGeneration
            val epoch = rightsEpoch
            val state = effectiveRequestState(origin, kind)
            val reused = kind.sitePermission == SitePermission.AUTOPLAY && autoplayApproval != null
            val answer = when (state) {
                PermissionState.ON, PermissionState.OFF -> GeckoResult.fromValue(state.toGeckoPermissionValue())
                PermissionState.ASK -> {
                    if (kind.sitePermission == SitePermission.AUTOPLAY) {
                        requestAutoplayApproval(origin)
                    } else if (kind.sitePermission == SitePermission.LOCATION && fallback != null) {
                        fallback.onContentPermissionRequest(session, permission)
                    } else {
                        val response = GeckoResult<Int>()
                        prompt(origin, kind.sitePermission.label) { allow ->
                            response.complete(if (allow) ContentPermission.VALUE_ALLOW else ContentPermission.VALUE_PROMPT)
                        }
                        response
                    }
                }
            }
            if (activityLog != null && logOwnerQuestion(state, reused)) answer?.accept({ value ->
                if (generation == documentGeneration && matches(origin)) {
                    activityLog.record(origin, kind.sitePermission, value?.let(::geckoPermissionState) ?: PermissionState.ASK)
                }
            }, { })
            if (activityLog == null) return answer
            return answer?.map { value ->
                if (epoch == rightsEpoch) value ?: ContentPermission.VALUE_PROMPT else ContentPermission.VALUE_DENY
            }
        }

        override fun onMediaPermissionRequest(
            session: GeckoSession,
            uri: String,
            video: Array<out MediaSource>?,
            audio: Array<out MediaSource>?,
            callback: PermissionDelegate.MediaCallback,
        ) {
            if (takingBack) return callback.reject()
            val origin = BrowserOrigin.parse(uri)
            val topOrigin = currentOrigin
            val generation = documentGeneration
            val epoch = rightsEpoch
            fun needsQuestion(permission: SitePermission) = logOwnerQuestion(configuredState(topOrigin, permission)) &&
                (!line || topOrigin == null || !temporary.allows(topOrigin, permission))
            val askForCamera = video != null && needsQuestion(SitePermission.CAMERA)
            val askForMic = audio != null && needsQuestion(SitePermission.MICROPHONE)
            fun mediaAnswer(camera: Boolean, microphone: Boolean) {
                if (activityLog == null || topOrigin == null || topOrigin != origin ||
                    generation != documentGeneration || !matches(topOrigin)) return
                fun response(on: Boolean) = if (on) PermissionState.ON else PermissionState.OFF
                if (askForCamera) activityLog.record(topOrigin, SitePermission.CAMERA, response(camera))
                if (askForMic) activityLog.record(topOrigin, SitePermission.MICROPHONE, response(microphone))
            }
            val guardedCallback = object : PermissionDelegate.MediaCallback {
                private fun valid() = !closed && !takingBack && epoch == rightsEpoch && isForeground() && topOrigin == currentOrigin &&
                    generation == documentGeneration &&
                    (video == null || configuredState(topOrigin, SitePermission.CAMERA) != PermissionState.OFF) &&
                    (audio == null || configuredState(topOrigin, SitePermission.MICROPHONE) != PermissionState.OFF)
                override fun grant(video: String?, audio: String?) {
                    if (valid()) {
                        mediaAnswer(video != null, audio != null)
                        callback.grant(video, audio)
                    } else callback.reject()
                }
                override fun grant(video: MediaSource?, audio: MediaSource?) {
                    if (valid()) {
                        mediaAnswer(video != null, audio != null)
                        callback.grant(video, audio)
                    } else callback.reject()
                }
                override fun reject() {
                    mediaAnswer(false, false)
                    callback.reject()
                }
            }
            val camera = video?.firstOrNull { it.source == MediaSource.SOURCE_CAMERA }
            val microphone = audio?.firstOrNull { it.source == MediaSource.SOURCE_MICROPHONE }
            val states = listOfNotNull(
                video?.let { configuredState(currentOrigin, SitePermission.CAMERA) },
                audio?.let { configuredState(currentOrigin, SitePermission.MICROPHONE) },
            )
            val fallback = surfacePermissions
            if (PermissionState.OFF in states || states.isEmpty() || (video != null && camera == null) ||
                (audio != null && microphone == null) || origin == null || !isForeground()
            ) {
                callback.reject()
            } else if (line && !matches(origin)) {
                // A frame cannot obtain or persist a grant in the top-level site's name.
                callback.reject()
            } else if (line && (askForCamera || askForMic)) {
                val requested = buildSet {
                    if (askForCamera) add(SitePermission.CAMERA)
                    if (askForMic) add(SitePermission.MICROPHONE)
                }
                val title = when {
                    askForCamera && askForMic -> R.string.line_camera_mic_question
                    askForCamera -> R.string.line_camera_question
                    else -> R.string.line_mic_question
                }
                askSite(activity, owner, origin, title, {
                    epoch == rightsEpoch && generation == documentGeneration && matches(origin) &&
                        requested.none { configuredState(origin, it) == PermissionState.OFF }
                }) { choice ->
                    when (choice) {
                        null -> callback.reject()
                        SiteAnswer.NEVER -> {
                            refuse(origin, requested)
                            guardedCallback.reject()
                        }
                        else -> {
                            temporary.answer(origin, requested, choice)
                            guardedCallback.grant(camera, microphone)
                        }
                    }
                }
            } else if ((line || states.all { it == PermissionState.ON }) && matches(origin) && activity.hasWindowFocus()) {
                guardedCallback.grant(camera, microphone)
            } else if (!line && fallback != null) {
                fallback.onMediaPermissionRequest(session, uri, video, audio, guardedCallback)
            } else callback.reject()
        }
    }

    private fun refuse(origin: BrowserOrigin, requested: Set<SitePermission>) {
        temporary.answer(origin, requested, SiteAnswer.NEVER)
        for (permission in requested) {
            if (privateMode) setPrivateOverride(origin, permission, PermissionState.OFF)
            else editPreference(origin, permission, PermissionState.OFF)
        }
    }

    private var notices: SiteNotices? = null
    private val noticeType = PermissionDelegate.PERMISSION_DESKTOP_NOTIFICATION
    var openNoticePage: (() -> Boolean)? = null

    private fun closeNotices() {
        val old = notices ?: return
        notices = null
        old.close()
        temporary.forget(SitePermission.NOTIFICATIONS)
        forgetEngineGrant(old.site, noticeType)
    }

    private fun noticeRequest(permission: ContentPermission): GeckoResult<Int> {
        val origin = BrowserOrigin.parse(permission.uri)
        val kind = SitePermission.NOTIFICATIONS
        if (privateMode || !line) return GeckoResult.fromValue(ContentPermission.VALUE_DENY)
        if (origin == null || !matches(origin) ||
            permission.thirdPartyOrigin?.let { BrowserOrigin.parse(it.substringBefore('^')) != origin } == true
        ) return GeckoResult.fromValue(ContentPermission.VALUE_PROMPT)
        if (configuredState(origin, kind) == PermissionState.OFF) return GeckoResult.fromValue(ContentPermission.VALUE_DENY)
        val epoch = rightsEpoch
        val generation = documentGeneration
        fun active() = !closed && !takingBack && epoch == rightsEpoch && origin == currentOrigin && session.isOpen &&
            configuredState(origin, kind) != PermissionState.OFF
        fun current() = active() && generation == documentGeneration && matches(origin)
        if (notices != null && temporary.allows(origin, kind) && activity.hasWindowFocus()) {
            return GeckoResult.fromValue(ContentPermission.VALUE_ALLOW)
        }
        val result = GeckoResult<Int>()
        askSite(activity, owner, origin, R.string.line_notice_question, ::current) { decision ->
            if (decision == null || !current()) {
                result.complete(ContentPermission.VALUE_PROMPT)
                return@askSite
            }
            if (decision == SiteAnswer.NEVER) {
                closeNotices()
                refuse(origin, setOf(kind))
                activityLog?.record(origin, kind, PermissionState.OFF)
                result.complete(ContentPermission.VALUE_DENY)
                return@askSite
            }
            fun answer(permitted: Boolean) {
                val runtime = if (permitted && current()) LemmaSessionRuntime.forSession(session) else null
                if (runtime == null) {
                    result.complete(ContentPermission.VALUE_PROMPT)
                    return
                }
                closeNotices()
                notices = SiteNotices.open(fullActivity, runtime, origin, LemmaSessionRuntime.storageContextId(session),
                    privateMode, decision == SiteAnswer.ONCE, ::active, { forgetEngineGrant(origin, noticeType) }) {
                    openNoticePage?.invoke() ?: matches(origin)
                }
                if (notices == null) {
                    result.complete(ContentPermission.VALUE_PROMPT)
                    return
                }
                temporary.answer(origin, setOf(kind), decision)
                activityLog?.record(origin, kind, PermissionState.ON)
                result.complete(ContentPermission.VALUE_ALLOW)
            }
            if (android.os.Build.VERSION.SDK_INT >= 33) {
                BrowserSystemActivity.permit(activity, arrayOf(Manifest.permission.POST_NOTIFICATIONS), result = ::answer)
            } else answer(true)
        }
        return result
    }


    private fun placeRequest(permission: ContentPermission): GeckoResult<Int> {
        val origin = BrowserOrigin.parse(permission.uri)
        val type = SitePermission.LOCATION
        if (origin == null || !matches(origin) ||
            permission.thirdPartyOrigin?.let { BrowserOrigin.parse(it.substringBefore('^')) != origin } == true
        ) return GeckoResult.fromValue(ContentPermission.VALUE_PROMPT)
        if (configuredState(origin, type) == PermissionState.OFF) return GeckoResult.fromValue(ContentPermission.VALUE_DENY)
        val generation = documentGeneration
        val epoch = rightsEpoch
        fun current() = epoch == rightsEpoch && !takingBack && matches(origin) && generation == documentGeneration &&
            configuredState(origin, type) != PermissionState.OFF
        val result = GeckoResult<Int>()
        fun answer(choice: SiteAnswer?, asked: Boolean) {
            if (!current() || choice == null) {
                result.complete(ContentPermission.VALUE_PROMPT)
                return
            }
            if (choice == SiteAnswer.NEVER) {
                refuse(origin, setOf(type))
                activityLog?.record(origin, type, PermissionState.OFF)
                result.complete(ContentPermission.VALUE_DENY)
                return
            }
            // Resolve Android first. A refused platform request must not become a permanent site denial.
            BrowserSystemActivity.permit(activity, arrayOf(Manifest.permission.ACCESS_COARSE_LOCATION,
                Manifest.permission.ACCESS_FINE_LOCATION)) { granted ->
                if (!granted || !current()) {
                    result.complete(ContentPermission.VALUE_PROMPT)
                    return@permit
                }
                if (asked) {
                    temporary.answer(origin, setOf(type), choice)
                    activityLog?.record(origin, type, PermissionState.ON)
                }
                locationRecipient = origin
                result.complete(ContentPermission.VALUE_ALLOW)
                forgetEngineGrant(origin, locationType)
            }
        }
        if (temporary.allows(origin, type) && activity.hasWindowFocus()) answer(SiteAnswer.OPEN, false)
        else askSite(activity, owner, origin, R.string.line_location_question, ::current) { answer(it, true) }
        return result
    }

    // Gecko 145 stores an ALLOW after resolving the content callback. Keep the lease here,
    // never as a profile-wide exception. Only matching ALLOWs can be retired.
    private fun forgetEngineGrant(origin: BrowserOrigin, type: Int) {
        val controller = storage ?: return
        val handler = android.os.Handler(android.os.Looper.getMainLooper())
        fun inspect(left: Int) {
            controller.getPermissions(origin.value, contextId, privateMode).accept({ records ->
                val allowed = records.orEmpty().filter { record ->
                    recordInSession(record) && record.permission == type &&
                        record.value == ContentPermission.VALUE_ALLOW && BrowserOrigin.parse(record.uri) == origin
                }
                allowed.forEach { controller.setPermission(it, ContentPermission.VALUE_PROMPT) }
                if (allowed.isEmpty() && left > 0) handler.postDelayed({ inspect(left - 1) }, 150L)
            }, { })
        }
        handler.post { inspect(8) }
    }

    /** Called at logical close, even while the tab is retained for an Undo. */
    fun endPageAccess(stopCapture: Boolean = false) {
        if (!line) return
        rightsEpoch++
        closeNotices()
        messages = PageMessages()
        if (stopCapture) stopCaptureForReset { }
        temporary.clear()
        owner.cancel()
        locationRecipient?.let { forgetEngineGrant(it, locationType) }
        locationRecipient = null
    }

    private val previousRecording = session.mediaDelegate
    private val recording = object : GeckoSession.MediaDelegate {
        override fun onRecordingStatusChanged(session: GeckoSession, devices: Array<out GeckoSession.MediaDelegate.RecordingDevice>) {
            if (activityLog != null && !closed) currentOrigin?.let { origin ->
                val running = devices.filter { it.status == RecordingDevice.Status.RECORDING }
                activityLog.recording(origin, buildSet {
                    if (running.any { it.type == RecordingDevice.Type.CAMERA }) add(SitePermission.CAMERA)
                    if (running.any { it.type == RecordingDevice.Type.MICROPHONE }) add(SitePermission.MICROPHONE)
                })
            }
            // A grant that was already in flight when Off was selected must also be stopped.
            revokeDisabledCapture()
            previousRecording?.onRecordingStatusChanged(session, devices)
        }
    }

    private val previousPrompts = session.promptDelegate
    private val prompts = object : ForwardingGeckoDelegates.Prompts(previousPrompts) {
        override fun onPopupPrompt(session: GeckoSession, prompt: PromptDelegate.PopupPrompt): GeckoResult<PromptDelegate.PromptResponse> =
            popupOrRedirect(prompt, prompt::confirm)

        override fun onRedirectPrompt(
            session: GeckoSession,
            prompt: PromptDelegate.RedirectPrompt,
        ): GeckoResult<PromptDelegate.PromptResponse> = popupOrRedirect(prompt, prompt::confirm)
    }

    private val previousSelection = session.selectionActionDelegate
    private val selectionActions = previousSelection ?: BasicSelectionActionDelegate(activity)
    private val selection = object : ForwardingGeckoDelegates.Selection(selectionActions) {
        override fun onShowClipboardPermissionRequest(
            session: GeckoSession,
            permission: SelectionActionDelegate.ClipboardPermission,
        ): GeckoResult<AllowOrDeny> {
            if (takingBack || permission.type != SelectionActionDelegate.PERMISSION_CLIPBOARD_READ) return GeckoResult.deny()
            val origin = currentOrigin ?: return GeckoResult.deny()
            val generation = documentGeneration
            val state = clipboardRequestState(origin, BrowserOrigin.parse(permission.uri),
                configuredState(origin, SitePermission.CLIPBOARD), matches(origin) && activity.hasWindowFocus())
            val response = when (state) {
                PermissionState.ON -> GeckoResult.allow()
                PermissionState.OFF -> GeckoResult.deny()
                PermissionState.ASK -> selectionActions.onShowClipboardPermissionRequest(session, permission)
                    ?.map {
                        if (matches(origin) && documentGeneration == generation && activity.hasWindowFocus() &&
                            configuredState(origin, SitePermission.CLIPBOARD) != PermissionState.OFF &&
                            it == AllowOrDeny.ALLOW
                        ) {
                            AllowOrDeny.ALLOW
                        } else AllowOrDeny.DENY
                    }
                    ?: GeckoResult.deny()
            }
            if (activityLog != null && logOwnerQuestion(state) && origin == BrowserOrigin.parse(permission.uri)) {
                response.accept({ result ->
                    if (generation == documentGeneration && matches(origin)) activityLog.record(origin,
                        SitePermission.CLIPBOARD, if (result == AllowOrDeny.ALLOW) PermissionState.ON else PermissionState.OFF)
                }, { })
            }
            return response
        }
    }

    private val previousMedia = session.mediaSessionDelegate
    private val media = object : ForwardingGeckoDelegates.Media(previousMedia) {
        override fun onPlay(session: GeckoSession, mediaSession: MediaSession) {
            promptForSound()
            previousMedia?.onPlay(session, mediaSession)
        }
    }

    private val preferenceObserver = if (privateMode) null else preferences.observe {
        activity.runOnUiThread { refreshPolicy() }
    }

    init {
        if (line && !privateMode) SiteNotices.clearAfterRestart(fullActivity)
        if (privateMode) openPrivateSessions++
        watchPlayback()
        session.navigationDelegate = navigation
        session.progressDelegate = progress
        session.permissionDelegate = permissions
        session.promptDelegate = prompts
        session.selectionActionDelegate = selection
        session.mediaSessionDelegate = media
        session.mediaDelegate = recording
        sessions[session] = WeakReference(this)
    }

    private fun watchPlayback() {
        if (playbackSubscription != null) return
        val runtime = LemmaSessionRuntime.forSession(session) ?: return
        playbackSubscription = GeckoSiteData.observePlayback(runtime, LemmaSessionRuntime.sessionId(session)) { event ->
            if (matches(event.origin) && event.privateMode == privateMode &&
                event.contextId == LemmaSessionRuntime.storageContextId(session).orEmpty()) promptForSound()
        }
    }

    fun show(
        location: String?,
        claudeHost: ClaudeSiteAccessHost? = null,
        onDismiss: () -> Unit = {},
    ): Dialog {
        sheet?.dismiss()
        owner.cancel()
        cancelClipboard()
        val origin = BrowserOrigin.parse(location)
        val presenter = SiteInformationSheet(activity, this, origin, claudeHost.takeUnless { privateMode })
        presentation = presenter
        val next = presenter.dialog
        sheet = next
        presenter.show {
            if (presentation === presenter) presentation = null
            if (sheet === next) sheet = null
            onDismiss()
        }
        return next
    }

    fun unselect() {
        if (mini == null) dismissInteractions()
    }

    private fun dismissInteractions() {
        sheet?.dismiss()
        owner.cancel()
        cancelClipboard()
    }

    /** Keep the live document's policy and send interactive requests to its current window. */
    fun attachMini(
        activity: Activity,
        isForeground: () -> Boolean,
        permissions: PermissionDelegate,
        prompts: PromptDelegate,
    ): MiniSurface {
        mini?.close()
        cancelFullInteraction()
        dismissInteractions()
        return MiniSurface(activity, isForeground, permissions).also {
            mini = it
            this.prompts.setDelegate(prompts)
        }
    }

    inner class MiniSurface internal constructor(
        val activity: Activity,
        val isForeground: () -> Boolean,
        val permissions: PermissionDelegate,
    ) : AutoCloseable {
        fun cancelInteraction() {
            if (mini === this) dismissInteractions()
        }

        override fun close() {
            if (mini !== this) return
            dismissInteractions()
            mini = null
            prompts.setDelegate(previousPrompts)
        }
    }

    private fun cancelClipboard() {
        documentGeneration++
        selectionActions.onDismissClipboardPermissionRequest(session)
    }

    fun refreshPolicy(location: String? = null) {
        if (!closed) {
            val origin = location?.let(BrowserOrigin::parse) ?: currentOrigin
            if (line && origin != null && origin == currentOrigin) {
                if (notices != null && configuredState(origin, SitePermission.NOTIFICATIONS) == PermissionState.OFF) closeNotices()
                for (kind in listOf(SitePermission.CAMERA, SitePermission.MICROPHONE, SitePermission.LOCATION)) {
                    if (configuredState(origin, kind) == PermissionState.OFF) temporary.forget(kind)
                }
            }
            applyPolicy(origin)
            revokeDisabledCapture()
            val next = autoplayPolicy(origin)
            val previous = autoplaySnapshot
            autoplaySnapshot = next
            if (!takingBack && origin != null && origin == currentOrigin && previous != null && previous != next) {
                // The settings editor obtains owner approval before an autoplay edit. Gecko 145
                // caches its answer for a document; a reload is the supported cache reset.
                pendingPolicyReload = origin to documentGeneration
                activity.window.decorView.post {
                    val pending = pendingPolicyReload
                    pendingPolicyReload = null
                    if (!closed && session.isOpen && pending != null && pending.first == currentOrigin &&
                        pending.second == documentGeneration) {
                        policyReloadOrigin = pending.first
                        session.reload()
                    }
                }
            }
        }
    }

    private fun autoplayPolicy(origin: BrowserOrigin?): Pair<PermissionState, PermissionState> {
        val override = siteOverride(origin, SitePermission.AUTOPLAY)
        return (override ?: engineDefault(StoredSitePermission.AUDIBLE_AUTOPLAY)) to
            (override ?: engineDefault(StoredSitePermission.SILENT_AUTOPLAY))
    }

    private fun requestAutoplayApproval(origin: BrowserOrigin): GeckoResult<Int> {
        // Gecko creates separate audible and inaudible requests for the same document.
        // Both must receive the decision from the single owner dialog.
        autoplayApproval?.let { return it }
        val result = GeckoResult<Int>()
        autoplayApproval = result
        prompt(origin, SitePermission.AUTOPLAY.label) { allow ->
            val stillAsking = siteOverride(origin, SitePermission.AUTOPLAY) == PermissionState.ASK
            result.complete(if (allow && autoplayApproval === result && matches(origin) && stillAsking) {
                ContentPermission.VALUE_ALLOW
            } else ContentPermission.VALUE_DENY)
        }
        return result
    }

    fun autoplayChangeNeedsReload(origin: BrowserOrigin, state: PermissionState?): Boolean {
        val next = (state ?: engineDefault(StoredSitePermission.AUDIBLE_AUTOPLAY)) to
            (state ?: engineDefault(StoredSitePermission.SILENT_AUTOPLAY))
        return origin == currentOrigin && autoplayPolicy(origin) != next
    }

    private fun revokeDisabledCapture() {
        val origin = currentOrigin ?: return
        if (closed || !session.isOpen) return
        val cameraOff = configuredState(origin, SitePermission.CAMERA) == PermissionState.OFF
        val microphoneOff = configuredState(origin, SitePermission.MICROPHONE) == PermissionState.OFF
        if (!cameraOff && !microphoneOff) return
        val runtime = LemmaSessionRuntime.forSession(session) ?: return
        val generation = documentGeneration
        GeckoSiteData.revokeCapture(runtime, LemmaSessionRuntime.sessionId(session), origin,
            LemmaSessionRuntime.storageContextId(session), privateMode, cameraOff, microphoneOff) { stopped ->
            if (!stopped && !closed && generation == documentGeneration && matches(origin)) {
                Toast.makeText(activity, R.string.b32_siteinfo_capture_stop_failed, Toast.LENGTH_LONG).show()
            }
        }
    }

    private fun updateLocation(origin: BrowserOrigin?) {
        if (origin != currentOrigin) {
            if (currentOrigin != null) endPageAccess()
            cancelClipboard()
            sheet?.dismiss()
            autoplayApproval = null
            owner.cancel()
            allowSoundForPage = false
            soundPrompted = false
            autoplaySnapshot = autoplayPolicy(origin)
        }
        currentOrigin = origin
        applyPolicy(origin)
    }

    private fun applyPolicy(origin: BrowserOrigin?) {
        // A new popup is handed to Gecko closed and acquires its runtime before loading.
        watchPlayback()
        val sound = configuredState(origin, SitePermission.SOUND)
        val soundAllowed = origin == currentOrigin && allowSoundForPage
        audio.muteAudio(sound == PermissionState.OFF || (sound == PermissionState.ASK && !soundAllowed))
        session.settings.allowJavascript = configuredState(origin, SitePermission.JAVASCRIPT) != PermissionState.OFF
        if (privateMode) return
        val requested = trackingExceptions()
        session.settings.useTrackingProtection = origin?.let(::trackingSite) !in requested
        val controller = storage ?: return
        val previous = appliedTracking
        if (previous == requested) return
        appliedTracking = requested
        (requested - previous.orEmpty()).forEach { writeTracking(it, true) }
        (previous.orEmpty() - requested).forEach { writeTracking(it, false) }
        if (previous == null) {
            // Reconcile legacy Gecko entries after a restart against the current typed preference.
            controller.allPermissions.accept({ records ->
                if (!closed) records.orEmpty().filter { record ->
                    recordInSession(record) && record.permission == PermissionDelegate.PERMISSION_TRACKING
                }.forEach { record ->
                    val saved = BrowserOrigin.parse(record.uri)
                    if (saved != null && saved !in trackingExceptions()) writeTracking(saved, false)
                }
            }, { _ -> })
        }
    }

    // Gecko keys content blocking exceptions by HTTPS plus the document's host and explicit port.
    private fun trackingSite(origin: BrowserOrigin): BrowserOrigin =
        BrowserOrigin.parse("https://" + origin.value.substringAfter("://")) ?: origin

    private fun trackingExceptions(): Set<BrowserOrigin> =
        preferences[BrowserPreferences.TrackingExceptions].origins.mapTo(linkedSetOf(), ::trackingSite)

    private fun writeTracking(site: BrowserOrigin, excepted: Boolean) {
        LemmaSessionRuntime.setSitePermission(session, site.value, LemmaSessionRuntime.Permission.TRACKING,
            if (excepted) ContentPermission.VALUE_ALLOW else 0)
    }

    private fun siteOverride(origin: BrowserOrigin?, permission: SitePermission): PermissionState? {
        if (origin == null) return null
        return if (privateMode) privatePermissions[origin to permission]
            else preferences[BrowserPreferences.permissionExceptions(permission)].entries[origin]
    }

    private fun defaultState(permission: SitePermission): PermissionState = if (privateMode) {
        when (permission) {
            SitePermission.POP_UPS, SitePermission.NOTIFICATIONS -> PermissionState.OFF
            SitePermission.SOUND, SitePermission.JAVASCRIPT -> PermissionState.ON
            else -> PermissionState.ASK
        }
    } else preferences[BrowserPreferences.permissionDefault(permission)]

    private fun configuredState(origin: BrowserOrigin?, permission: SitePermission): PermissionState =
        if (line && permission == SitePermission.NOTIFICATIONS) {
            noticeQuestionState(line, privateMode, preferences[BrowserPreferences.LineNoticeDefault], siteOverride(origin, permission))
        } else siteOverride(origin, permission) ?: defaultState(permission)

    private fun engineDefault(kind: StoredSitePermission): PermissionState {
        if (kind.sitePermission != SitePermission.AUTOPLAY) return defaultState(kind.sitePermission)
        val audible = kind == StoredSitePermission.AUDIBLE_AUTOPLAY
        return if (privateMode) {
            if (audible) PermissionState.OFF else PermissionState.ON
        } else preferences[BrowserPreferences.Autoplay].permissionState(audible)
    }

    private fun effectiveRequestState(origin: BrowserOrigin, kind: StoredSitePermission): PermissionState =
        siteOverride(origin, kind.sitePermission) ?: engineDefault(kind)

    fun matches(origin: BrowserOrigin): Boolean = !closed && isForeground() && session.isOpen && origin == currentOrigin

    fun securityInfo(origin: BrowserOrigin?): SecurityInformation? =
        security?.takeIf { origin != null && origin == BrowserOrigin.parse(it.origin) }

    fun trackingMode(): TrackingProtectionMode {
        if (privateMode) return TrackingProtectionMode.STRICT
        val policy = LemmaSessionRuntime.forSession(session)?.settings?.contentBlocking
            ?: return preferences[BrowserPreferences.TrackingProtection]
        return if (policy.enhancedTrackingProtectionCategory == ContentBlocking.EtpCategory.STRICT)
            TrackingProtectionMode.STRICT else TrackingProtectionMode.STANDARD
    }

    fun trackingOff(origin: BrowserOrigin): Boolean =
        !privateMode && trackingSite(origin) in trackingExceptions()

    fun shieldDetails(origin: BrowserOrigin): LineSheet? =
        if (matches(origin)) shield?.sheet(activity, origin, this, preferences) else null

    fun changeShield(origin: BrowserOrigin, off: Boolean): Boolean {
        if (!line || setTracking(origin, off) == null) return false
        if (matches(origin)) session.reload()
        return true
    }

    fun setTracking(origin: BrowserOrigin, off: Boolean): (() -> Unit)? {
        if (privateMode || !matches(origin)) return null
        val change = preferences.update(BrowserPreferences.TrackingExceptions) { exceptions ->
            val site = trackingSite(origin)
            if (off) exceptions.add(site)
            else exceptions.origins.filter { trackingSite(it) == site }
                .fold(exceptions) { remaining, entry -> remaining.remove(entry) }
        } ?: return null
        refreshPolicy()
        return undoWhenCurrent(origin, listOf(change))
    }

    fun permissionStates(origin: BrowserOrigin, onResult: (Map<SitePermission, PermissionState>?) -> Unit) {
        if (!matches(origin)) return onResult(null)
        storedPermissions(origin) { stored ->
            onResult(stored?.let { permissions ->
                val values = siteInformationPermissions.associateWith { permission ->
                    permissionState(origin, permission, permissions)
                }
                if (!line || privateMode) values else {
                    val denied = permissions.any { it.permission == noticeType && it.value == ContentPermission.VALUE_DENY }
                    val state = when {
                        denied -> PermissionState.OFF
                        temporary.allows(origin, SitePermission.NOTIFICATIONS) && notices != null -> PermissionState.ON
                        else -> configuredState(origin, SitePermission.NOTIFICATIONS)
                    }
                    values + (SitePermission.NOTIFICATIONS to state)
                }
            })
        }
    }

    private fun permissionState(
        origin: BrowserOrigin,
        permission: SitePermission,
        stored: List<ContentPermission>,
    ): PermissionState {
        siteOverride(origin, permission)?.let { return it }
        fun state(kind: StoredSitePermission): PermissionState =
            stored.firstOrNull { it.permission == kind.type }?.let { geckoPermissionState(it.value) }
                ?: engineDefault(kind)
        return if (permission == SitePermission.AUTOPLAY) {
            autoplayPermissionState(state(StoredSitePermission.AUDIBLE_AUTOPLAY), state(StoredSitePermission.SILENT_AUTOPLAY))
        } else StoredSitePermission.entries.firstOrNull { it.sitePermission == permission }?.let(::state)
            ?: defaultState(permission)
    }

    fun changePermissions(
        origin: BrowserOrigin,
        changes: Map<SitePermission, PermissionState?>,
        onResult: (Boolean, (() -> Unit)?) -> Unit,
    ) {
        if (!matches(origin)) return onResult(false, null)
        storedPermissions(origin) { stored ->
            if (stored == null || !matches(origin)) return@storedPermissions onResult(false, null)
            val storeChanges = mutableListOf<BrowserPreferenceChange>()
            val previousStates = changes.keys.associateWith { siteOverride(origin, it) }
            changes.forEach { (permission, state) ->
                temporary.forget(permission)
                if (permission == SitePermission.NOTIFICATIONS) closeNotices()
                if (privateMode) setPrivateOverride(origin, permission, state)
                else editPreference(origin, permission, state)?.let(storeChanges::add)
                applyStoredChange(origin, permission, state, stored)
            }
            val oldSoundAllowed = allowSoundForPage
            val oldSoundPrompted = soundPrompted
            if (SitePermission.SOUND in changes) {
                allowSoundForPage = false
                soundPrompted = false
            }
            refreshPolicy()
            onResult(true) {
                if (matches(origin)) {
                    storeChanges.asReversed().forEach { it.undo() }
                    if (privateMode) previousStates.forEach { (permission, state) ->
                        if (siteOverride(origin, permission) == changes[permission]) setPrivateOverride(origin, permission, state)
                    }
                    changes.keys.forEach { permission ->
                        if (siteOverride(origin, permission) == previousStates[permission]) {
                            restoreStored(origin, permission, stored)
                            if (permission == SitePermission.SOUND) {
                                allowSoundForPage = oldSoundAllowed
                                soundPrompted = oldSoundPrompted
                            }
                        }
                    }
                    refreshPolicy()
                }
            }
        }
    }

    private fun editPreference(origin: BrowserOrigin, permission: SitePermission, state: PermissionState?) =
        preferences.update(BrowserPreferences.permissionExceptions(permission)) { rules ->
            if (state == null) rules.remove(origin) else rules.set(origin, state)
        }

    private fun setPrivateOverride(origin: BrowserOrigin, permission: SitePermission, state: PermissionState?) {
        val key = origin to permission
        if (state == null) privatePermissions.remove(key) else privatePermissions[key] = state
    }

    private fun applyStoredChange(
        origin: BrowserOrigin,
        permission: SitePermission,
        state: PermissionState?,
        stored: List<ContentPermission>,
    ) {
        if (line && !privateMode && permission == SitePermission.NOTIFICATIONS) {
            val answer = if (state == PermissionState.OFF) ContentPermission.VALUE_DENY else ContentPermission.VALUE_PROMPT
            LemmaSessionRuntime.setSitePermission(session, origin.value, LemmaSessionRuntime.Permission.NOTICES, answer)
            return
        }
        StoredSitePermission.entries.filter { it.sitePermission == permission }.forEach { kind ->
            val existing = stored.firstOrNull { it.permission == kind.type }
            if (existing != null && state != null) storage?.setPermission(existing, state.toGeckoPermissionValue())
            else {
                LemmaSessionRuntime.setSitePermission(session, origin.value, kind.enginePermission,
                    state?.toGeckoPermissionValue() ?: 0)
            }
        }
    }

    private fun restoreStored(origin: BrowserOrigin, permission: SitePermission, stored: List<ContentPermission>) {
        if (line && !privateMode && permission == SitePermission.NOTIFICATIONS) {
            val refused = stored.any { it.permission == noticeType && it.value == ContentPermission.VALUE_DENY }
            LemmaSessionRuntime.setSitePermission(session, origin.value, LemmaSessionRuntime.Permission.NOTICES,
                if (refused) ContentPermission.VALUE_DENY else ContentPermission.VALUE_PROMPT)
            return
        }
        StoredSitePermission.entries.filter { it.sitePermission == permission }.forEach { kind ->
            val value = stored.firstOrNull { it.permission == kind.type }?.value ?: 0
            LemmaSessionRuntime.setSitePermission(session, origin.value, kind.enginePermission, value)
        }
    }

    private fun undoWhenCurrent(origin: BrowserOrigin, changes: List<BrowserPreferenceChange>): () -> Unit = {
        if (matches(origin)) {
            changes.asReversed().forEach { it.undo() }
            refreshPolicy()
        }
    }

    private fun storedPermissions(origin: BrowserOrigin, onResult: (List<ContentPermission>?) -> Unit) {
        val controller = storage ?: return onResult(null)
        controller.getPermissions(origin.value, contextId, privateMode).accept({ records ->
            onResult(records.orEmpty().filter { record ->
                recordInSession(record) && origin == BrowserOrigin.parse(record.uri) && record.thirdPartyOrigin == null
            })
        }, { onResult(null) })
    }

    /** Revoke across this Personal store. Pending grants and existing captures end before success. */
    fun takeBackAll(done: (Boolean) -> Unit) {
        val history = lineHistory ?: return done(false)
        val controller = storage ?: return done(false)
        val pages = sessions.values.mapNotNull { it.get() }.filter {
            !it.closed && !it.privateMode && it.contextId == contextId && it.preferences === preferences
        }
        if (closed || privateMode || this !in pages || pages.any { it.takingBack }) return done(false)
        for (page in pages) {
            page.takingBack = true
            page.rightsEpoch++
            page.closeNotices()
            page.temporary.clear()
            page.owner.cancel()
            page.cancelClipboard()
            page.activityLog?.finishPage()
            page.allowSoundForPage = false
            page.soundPrompted = false
        }
        var pending = pages.size + 2
        var complete = true
        fun finish(success: Boolean) {
            complete = complete && success
            if (--pending != 0) return
            if (!complete) {
                pages.forEach { it.takingBack = false }
                done(false)
                return
            }
            history.query({ eraseRequests() }) { result ->
                pages.forEach { it.takingBack = false }
                done(result.isSuccess)
            }
        }
        for (page in pages) page.stopCaptureForReset(::finish)
        finish(runCatching { takeBackSiteRights(preferences) }.isSuccess)
        controller.allPermissions.accept({ all ->
            val cleared = runCatching {
                checkNotNull(all).filter {
                    recordInSession(it) && it.value == ContentPermission.VALUE_ALLOW &&
                        (StoredSitePermission.ofType(it.permission) != null || it.permission == noticeType)
                }.forEach { controller.setPermission(it, ContentPermission.VALUE_PROMPT) }
            }
            finish(cleared.isSuccess)
        }, { finish(false) })
    }

    private fun stopCaptureForReset(done: (Boolean) -> Unit) {
        val origin = currentOrigin ?: return done(true)
        if (closed || !session.isOpen) return done(true)
        val runtime = LemmaSessionRuntime.forSession(session) ?: return done(false)
        val generation = documentGeneration
        GeckoSiteData.revokeCapture(runtime, LemmaSessionRuntime.sessionId(session), origin,
            LemmaSessionRuntime.storageContextId(session), privateMode, true, true) { stopped ->
            done(stopped || closed || !session.isOpen || generation != documentGeneration)
        }
    }

    override fun existingExceptions(permission: SitePermission, onResult: (Map<BrowserOrigin, PermissionState>) -> Unit) {
        val controller = storage
        if (privateMode || closed || controller == null) return onResult(emptyMap())
        controller.allPermissions.accept({ records ->
            val byOrigin = records.orEmpty().filter { record ->
                recordInSession(record) && record.thirdPartyOrigin == null &&
                    (StoredSitePermission.ofType(record.permission)?.sitePermission == permission ||
                        (line && permission == SitePermission.NOTIFICATIONS && record.permission == noticeType))
            }.groupBy { BrowserOrigin.parse(it.uri) }
            onResult(buildMap {
                byOrigin.forEach { (origin, records) ->
                    if (origin != null && records.any { it.value != ContentPermission.VALUE_PROMPT }) {
                        if (line && permission == SitePermission.NOTIFICATIONS) {
                            if (records.any { it.value == ContentPermission.VALUE_DENY }) put(origin, PermissionState.OFF)
                        } else put(origin, permissionState(origin, permission, records))
                    }
                }
            })
        }, { onResult(emptyMap()) })
    }

    override fun setExistingException(
        permission: SitePermission,
        origin: BrowserOrigin,
        state: PermissionState?,
        onResult: (undo: (() -> Unit)?) -> Unit,
    ) {
        if (privateMode || closed || storage == null) return onResult(null)
        storedPermissions(origin) { stored ->
            if (closed || stored == null) return@storedPermissions onResult(null)
            applyStoredChange(origin, permission, state, stored)
            refreshPolicy()
            onResult {
                if (!closed) {
                    restoreStored(origin, permission, stored)
                    refreshPolicy()
                }
            }
        }
    }

    private fun recordInSession(record: ContentPermission): Boolean =
        record.contextId == contextId && record.privateMode == privateMode

    fun readSiteData(origin: BrowserOrigin, onResult: (SiteDataUsage?) -> Unit) {
        val runtime = LemmaSessionRuntime.forSession(session)
        if (runtime == null || !matches(origin)) return onResult(null)
        GeckoSiteData.read(runtime, origin, LemmaSessionRuntime.storageContextId(session), privateMode, onResult)
    }

    fun clearSiteData(origin: BrowserOrigin, onResult: (Boolean) -> Unit) {
        val controller = storage
        if (controller == null || !matches(origin)) return onResult(false)
        controller.clearDataFromHost(origin.host, StorageController.ClearFlags.COOKIES or StorageController.ClearFlags.DOM_STORAGES)
            .accept({ onResult(true) }, { onResult(false) })
    }

    private var linePopups: LinePopups? = null

    private fun askAboutPopups(origin: BrowserOrigin, current: () -> Boolean, complete: (Boolean) -> Unit) {
        val earlier = linePopups
        if (earlier?.generation == documentGeneration) return earlier.add(current, complete)
        val batch = LinePopups(documentGeneration)
        batch.add(current, complete)
        if (batch.count == 0) return
        linePopups = batch
        fun finish(show: Boolean, displayed: Int = batch.count) {
            if (linePopups === batch) linePopups = null
            batch.finish(show, displayed)
        }
        LineQuestions.ask(activity, owner, { finish(false) }) { request ->
            if (batch.generation != documentGeneration || !matches(origin)) return@ask null
            val column = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
            val dialog = LineSheet(activity, activity.getText(R.string.line_popup), column)
            fun render(count: Int) {
                val plural = count > 1
                val heading = when (count) {
                    1 -> activity.getString(R.string.line_popup)
                    2 -> activity.getString(R.string.line_popup_two)
                    else -> activity.getString(R.string.line_popup_many, count)
                }
                dialog.replaceTitle(heading)
                column.removeAllViews()
                val message = if (plural) R.string.line_popup_bodies else R.string.line_popup_body
                column.addView(activity.lineWords(activity.getString(message, origin.host), LineType(19f, 25f, 460)))
                val show = if (plural) R.string.line_popup_show_many else R.string.line_popup_show
                val allow = LineButtons.button(activity, activity.getText(show), LineButtons.Style.SECOND) {
                    request.finish { finish(true, count) }
                }
                val deny = LineButtons.button(activity, activity.getText(R.string.line_popup_fine)) {
                    request.finish { finish(false) }
                }
                column.addView(LineButtons.pair(activity, allow, deny), LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT,
                ).apply { topMargin = activity.lineDp(18) })
            }
            batch.changed = ::render
            render(batch.count)
            dialog
        }
    }

    private fun popupOrRedirect(
        popup: PromptDelegate.BasePrompt,
        confirm: (AllowOrDeny) -> PromptDelegate.PromptResponse,
    ): GeckoResult<PromptDelegate.PromptResponse> {
        val origin = currentOrigin
        val result = GeckoResult<PromptDelegate.PromptResponse>()
        val decision = configuredState(origin, SitePermission.POP_UPS)
        fun complete(allow: Boolean) {
            if (activityLog != null && origin != null && logOwnerQuestion(decision) &&
                matches(origin) && !popup.isComplete) {
                activityLog.record(origin, SitePermission.POP_UPS, if (allow) PermissionState.ON else PermissionState.OFF)
            }
            result.complete(if (popup.isComplete) null else confirm(if (allow) AllowOrDeny.ALLOW else AllowOrDeny.DENY))
        }
        if (origin == null || !matches(origin)) {
            complete(false)
            return result
        }
        when (decision) {
            PermissionState.ON -> complete(activity.hasWindowFocus())
            PermissionState.OFF -> complete(false)
            PermissionState.ASK -> if (popup is PromptDelegate.PopupPrompt && BrowserChromePreferences(activity).lineLook) {
                val generation = documentGeneration
                fun current() = generation == documentGeneration && matches(origin) && !popup.isComplete &&
                    configuredState(origin, SitePermission.POP_UPS) == PermissionState.ASK
                askAboutPopups(origin, ::current, ::complete)
            } else prompt(origin, SitePermission.POP_UPS.label, ::complete)
        }
        return result
    }

    private fun prompt(origin: BrowserOrigin, label: Int, resolve: (Boolean) -> Unit): OwnerInteraction.Request? {
        if (!matches(origin)) {
            resolve(false)
            return null
        }
        val request = owner.begin { resolve(false) } ?: return null
        request.show(V12AlertBuilder(activity)
            .setTitle(label)
            .setMessage(activity.getString(R.string.b32_siteinfo_permission_request, origin.host, activity.getString(label)))
            .setNegativeButton(R.string.browser_deny) { _, _ -> request.finish { resolve(false) } }
            .setPositiveButton(R.string.browser_allow) { _, _ -> request.finish { resolve(matches(origin)) } }
            .create())
        return request
    }

    private fun promptForSound() {
        val origin = currentOrigin ?: return
        if (soundPrompted || !matches(origin) || !hasOwnedWindowFocus() ||
            configuredState(origin, SitePermission.SOUND) != PermissionState.ASK) return
        val generation = documentGeneration
        val request = prompt(origin, SitePermission.SOUND.label) { allow ->
            if (matches(origin) && generation == documentGeneration &&
                configuredState(origin, SitePermission.SOUND) == PermissionState.ASK) {
                activityLog?.record(origin, SitePermission.SOUND, if (allow) PermissionState.ON else PermissionState.OFF)
                allowSoundForPage = allow
                audio.muteAudio(!allow)
            }
        }
        soundPrompted = request?.pending == true
    }

    override fun close() {
        if (closed) return
        endPageAccess()
        closed = true
        if (forSession(session) === this) sessions.remove(session)
        mini?.close()
        unselect()
        activityLog?.finishPage()
        shield?.close()
        playbackSubscription?.close()
        preferenceObserver?.close()
        if (session.navigationDelegate === navigation) session.navigationDelegate = previousNavigation
        if (session.progressDelegate === progress) session.progressDelegate = previousProgress
        if (session.permissionDelegate === permissions) session.permissionDelegate = previousPermissions
        if (session.promptDelegate === prompts) session.promptDelegate = previousPrompts
        if (session.selectionActionDelegate === selection) session.selectionActionDelegate = previousSelection
        if (session.mediaSessionDelegate === media) session.mediaSessionDelegate = previousMedia
        if (session.mediaDelegate === recording) session.mediaDelegate = previousRecording
        if (privateMode && --openPrivateSessions == 0) privatePermissions.clear()
    }

    companion object {
        // Other features may wrap the session's delegates after the policy is installed.
        private val sessions = WeakHashMap<GeckoSession, WeakReference<GeckoSiteInformation>>()
        fun forSession(session: GeckoSession): GeckoSiteInformation? = sessions[session]?.get()

        // The Strict host runs in its own PID, and Gecko expires Private permissions with the session.
        private val privatePermissions = mutableMapOf<Pair<BrowserOrigin, SitePermission>, PermissionState>()
        private var openPrivateSessions = 0
    }
}
