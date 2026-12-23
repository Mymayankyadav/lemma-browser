// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell

import android.annotation.TargetApi
import android.app.Activity
import android.app.ActivityManager
import android.app.Application
import android.content.ActivityNotFoundException
import android.content.BroadcastReceiver
import android.content.Context
import android.content.ComponentName
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.os.IBinder
import android.os.Process
import android.os.Handler
import android.os.Looper
import android.os.ResultReceiver
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.WindowManager
import android.widget.FrameLayout
import android.window.OnBackInvokedDispatcher
import org.lemma.browser.core.ProfileManager
import org.lemma.browser.shell.features.BrowserSystemActivity
import org.lemma.browser.shell.features.ManualPageFeatures
import org.lemma.browser.shell.omnibox.BrowserChromePreferences
import org.lemma.browser.approvals.look.LineServices
import org.lemma.browser.shell.omnibox.OneWindowHolder
import org.lemma.browser.shell.profiles.HoldSource
import org.lemma.browser.shell.profiles.PersonalHandoff
import org.lemma.browser.shell.profiles.PersonalProfileRecords
import org.lemma.browser.shell.profiles.PrivateProfileRefs
import org.lemma.browser.shell.profiles.TabTransferOrigin
import org.lemma.browser.shell.window.OneWindow
import org.lemma.browser.shell.window.PrivateWindow
import org.lemma.browser.shell.window.SharedTabKey
import org.lemma.browser.shell.window.SharedTabs
import org.lemma.browser.shell.window.ShowRequest
import org.lemma.browser.shell.window.WindowPair
import java.lang.ref.WeakReference

/** Owns Private sessions in their dedicated task and retains them in memory when the owner leaves it. */
open class PrivateTabsActivity : Activity(), OneWindowHolder {
    /** B60: true only for [PrivateWindowActivity], which shares the browser's task with the Personal window. */
    override val oneWindow: Boolean get() = false

    // The private PID can outlive a tray. SharedPreferences caches are process-local.
    internal var launchLineLook: Boolean? = null
        private set
    internal var launchLook: Boolean? = null
        private set
    internal var launchPrivateByDefault: Boolean? = null
        private set
    private lateinit var root: FrameLayout
    private lateinit var lockScreen: PrivateTabLockView
    private lateinit var preferences: TabPreferences
    private lateinit var authenticator: PlatformPrivateTabAuthenticator
    private lateinit var lock: PrivateTabLock
    private var tray: ManualTabView? = null
    private var incoming: Launch? = null
    private var personalHost: ComponentName? = null
    private var resumed = false
    private var topResumed = false
    private var closed = false
    private var pendingSystemRequest: PrivateSystemRequestGate<ManualPageFeatures, Bundle>? = null
    private var together: PrivateWindow? = null
    private var restored = false

    override fun onCreate(savedInstanceState: Bundle?) {
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        // The manifest theme only withholds a start-up picture. The host's own theme draws the window.
        if (oneWindow && applicationInfo.theme != 0) setTheme(applicationInfo.theme)
        super.onCreate(null)
        if (!isDedicatedProcess()) {
            finish()
            return
        }
        if (joinExistingWindow()) return
        restored = oneWindow && savedInstanceState != null && !recreating
        recreating = false
        // Never admit a tab if the previous Strict process's storage cannot be removed.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            try {
                ProfileManager(this).preparePrivateProcess(this)
            } catch (_: IllegalStateException) {
                finish()
                return
            }
        }
        activeHost = WeakReference(this)
        if (intent.hasExtra(EXTRA_LINE_LOOK)) launchLineLook = intent.getBooleanExtra(EXTRA_LINE_LOOK, false)
        if (intent.hasExtra(EXTRA_LOOK)) launchLook = intent.getBooleanExtra(EXTRA_LOOK, false)
        if (intent.hasExtra(EXTRA_PRIVATE_DEFAULT)) {
            launchPrivateByDefault = intent.getBooleanExtra(EXTRA_PRIVATE_DEFAULT, false)
        }
        title = getText(R.string.private_tabs)
        root = FrameLayout(this).apply {
            isSaveFromParentEnabled = false
            isSaveEnabled = false
            importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                importantForContentCapture = View.IMPORTANT_FOR_CONTENT_CAPTURE_NO_EXCLUDE_DESCENDANTS
            }
        }
        lockScreen = PrivateTabLockView(this, {
            if (::lock.isInitialized && preferences.lockPrivateTabsUnavailableReason == null) lock.unlock()
        }, ::leavePrivate)
        root.addView(lockScreen, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        setContentView(root)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) registerSystemBack()
        (this as? PrivateWindowActivity)?.takeIf { Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q }?.let {
            OneWindow.removeOwnMotion(it)
            together = PrivateWindow(it, pairHost)
        }
        handleLaunch(intent)

        preferences = TabPreferences(this)
        authenticator = PlatformPrivateTabAuthenticator(this) { resumed && !closed }
        lock = PrivateTabLock(authenticator, ::render)
    }

    /** B60: one Private window per browser. A second one hands its request over and closes itself. */
    private fun joinExistingWindow(): Boolean {
        val existing = activeHost?.get()?.takeIf {
            it !== this && !it.closed && !it.isFinishing && !it.isDestroyed && (oneWindow || it.oneWindow)
        } ?: return false
        val request = Intent(intent)
        setIntent(Intent(this, javaClass))
        existing.onNewIntent(request)
        if (existing.taskId != taskId && Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            getSystemService(ActivityManager::class.java)?.appTasks
                ?.firstOrNull { it.taskInfo?.taskId == existing.taskId }?.moveToFront()
        }
        finish()
        return true
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleLaunch(intent)
        if (!::lock.isInitialized || closed) dropLaunch() else render()
    }

    @Suppress("DEPRECATION")
    private fun handleLaunch(intent: Intent) {
        dropLaunch()
        // Apply the Personal allocation bound before constructing even the tray's seed tab.
        PrivateProfileRefs.process.advanceTo(intent.getLongExtra(EXTRA_REF_FLOOR, 2L))
        val endpoint = intent.extras?.getBinder(PrivateTabTransfer.EXTRA)
        val host = intent.getParcelableExtra<ComponentName>(PERSONAL_HOST)
        if (host != null) personalHost = host.takeIf { PersonalHandoff.isHost(this, it) }
        together?.launched()
        // A window that Android rebuilds after its process ended has no request of its own. Its old one is spent.
        if (!restored || ::lock.isInitialized) incoming = Launch(intent.action, endpoint)
        setIntent(Intent(this, javaClass))
    }

    override fun onResume() {
        super.onResume()
        resumed = true
        if (::lock.isInitialized) {
            if (restored && incoming == null) {
                // The tabs ended with the process. Do not present an empty Private window nobody asked for.
                finish()
                return
            }
            restored = false
            val uncovered = together?.uncovered() == true
            enterLock()
            authenticator.onHostResume()
            refreshForeground()
            if (uncovered) moveTaskToBack(true)
        }
    }

    private fun enterLock() {
        if (together?.inFront() == false && tray != null && !lock.isLocked) lock.leave(preferences.lockPrivateTabs)
        lock.enter(preferences.lockPrivateTabs)
    }

    /** B60: a change to the Personal window is not leaving Lemma's browser. Pages and thumbnails still stop at once. */
    private fun leaveLock(credentialHandoff: Boolean = false) {
        val held = together?.left() == true
        if (held && !lock.isLocked) lock.setForeground(false)
        else lock.leave(preferences.lockPrivateTabs, credentialHandoff)
    }

    private val ready: Boolean get() = !closed && ::lock.isInitialized

    private val pairHost = object : PrivateWindow.Host {
        override val unlocked: Boolean get() = ready && !lock.isLocked

        override fun lock() {
            if (!ready) return
            lock.leave(preferences.lockPrivateTabs)
            if (resumed) {
                enterLock()
                refreshForeground()
            }
        }

        override fun showNow(request: ShowRequest): Boolean = unlocked && tray?.showShared(request) == true

        override fun closeTab(tab: SharedTabKey) { tray?.closeShared(tab) }

        override fun sharedTabs(titles: Boolean): SharedTabs =
            tray?.sharedTabs(locked = !unlocked, titles) ?: SharedTabs(!unlocked, emptyList(), emptyList())
    }

    /** B60: the tray's link to the Personal window. */
    internal val windowPair: WindowPair? get() = together?.pair

    override fun onStop() {
        together?.stopped()
        super.onStop()
    }

    override fun onPause() {
        resumed = false
        tray?.setPrivateCompanionVisible(false)
        if (::lock.isInitialized) {
            authenticator.onHostPause()
            leaveLock(credentialHandoff = authenticator.waitingForCredential)
        }
        super.onPause()
    }

    override fun onUserLeaveHint() {
        tray?.setPrivateCompanionVisible(false)
        together?.end()
        if (::lock.isInitialized) lock.leave(preferences.lockPrivateTabs)
        super.onUserLeaveHint()
    }

    @TargetApi(Build.VERSION_CODES.Q)
    override fun onTopResumedActivityChanged(isTopResumedActivity: Boolean) {
        super.onTopResumedActivityChanged(isTopResumedActivity)
        topResumed = isTopResumedActivity
        together?.pair?.setTopResumed(isTopResumedActivity)
        if (!::lock.isInitialized || !resumed) return
        if (topResumed) {
            enterLock()
            refreshForeground()
        } else {
            tray?.setPrivateCompanionVisible(false)
            leaveLock(credentialHandoff = authenticator.waitingForCredential)
        }
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (::lock.isInitialized) refreshForeground()
    }

    private fun refreshForeground() {
        val foreground = isForeground()
        // A same-activity popup may briefly own window focus while the Private tab
        // remains top-resumed and visible. Actual backgrounding or top-resumed loss
        // revokes the lease; onPause and onTopResumedActivityChanged do so directly.
        if (!foreground && (!resumed || (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && !topResumed))) {
            tray?.setPrivateCompanionVisible(false)
        }
        if (foreground) authenticator.onHostFocus()
        lock.setForeground(foreground)
    }

    private fun isForeground(): Boolean = !closed && resumed && hasWindowFocus() &&
        (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q || topResumed)

    @Suppress("DEPRECATION")
    override fun startActivity(intent: Intent) {
        // Keep the existing picker/permission broker and its upload cleanup. Only gate its reply.
        val recipient = if (intent.component?.className == BrowserSystemActivity::class.java.name) {
            intent.getParcelableExtra<ResultReceiver>(SYSTEM_RECEIVER)
        } else null
        if (recipient == null) {
            super.startActivity(intent)
            return
        }
        val owner = tray?.currentPrivateSystemOwner()
        // A just-dismissed owner dialog can still own window focus during this click callback.
        // The existing OwnerInteraction verified focus when it began; do not reject that handoff.
        if (owner == null || !::lock.isInitialized || lock.isLocked || closed || !resumed ||
            (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && !topResumed)) {
            recipient.send(RESULT_CANCELED, null)
            return
        }
        pendingSystemRequest?.cancel()
        val request = PrivateSystemRequestGate<ManualPageFeatures, Bundle>(owner) { accepted, data ->
            recipient.send(if (accepted) RESULT_OK else RESULT_CANCELED, data)
        }
        pendingSystemRequest = request
        val receiver = object : ResultReceiver(Handler(Looper.getMainLooper())) {
            override fun onReceiveResult(resultCode: Int, data: Bundle?) {
                request.receive(resultCode == RESULT_OK, data)
                drainSystemResult()
            }
        }
        try {
            super.startActivity(Intent(intent).putExtra(SYSTEM_RECEIVER, receiver))
        } catch (error: RuntimeException) {
            request.cancel()
            throw error
        }
    }

    private fun invalidateSystemOwner(owner: ManualPageFeatures) {
        pendingSystemRequest?.takeIf { it.owner === owner }?.cancel()
    }

    private fun drainSystemResult() {
        pendingSystemRequest?.release(
            tray?.currentPrivateSystemOwner(),
            ::lock.isInitialized && !lock.isLocked && isForeground() && tray?.isShown == true,
        )
    }

    @Suppress("DEPRECATION")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (::authenticator.isInitialized) authenticator.onActivityResult(requestCode, resultCode)
    }

    @TargetApi(Build.VERSION_CODES.TIRAMISU)
    private fun registerSystemBack() {
        onBackInvokedDispatcher.registerOnBackInvokedCallback(
            OnBackInvokedDispatcher.PRIORITY_DEFAULT,
            ::handleBack,
        )
    }

    @Suppress("DEPRECATION")
    override fun onBackPressed() = handleBack()

    private fun handleBack() {
        if (::lock.isInitialized && !lock.isLocked && tray?.onBackPressed() == true) return
        leavePrivate()
    }

    private fun leavePrivate() {
        tray?.setPrivateCompanionVisible(false)
        if (showPersonal(ShowRequest())) {
            dropLaunch()
            return
        }
        putPrivateAside()
    }

    private fun putPrivateAside() {
        tray?.setPrivateCompanionVisible(false)
        together?.end()
        if (::lock.isInitialized) lock.leave(preferences.lockPrivateTabs)
        dropLaunch()
        if (onLeave?.invoke(this) == true) return
        if (!moveTaskToBack(true)) finish()
    }

    private fun render() {
        if (closed) return
        val surface = privateTabSurface(Build.VERSION.SDK_INT, lock.isLocked)
        if (surface == PrivateTabSurface.LOCKED) {
            // First of all: the Personal window may still show names.
            together?.pair?.ownLocked()
            tray?.setPrivateCompanionVisible(false)
            tray?.let {
                it.visibility = View.INVISIBLE
                it.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
                it.setPrivateLocked(true, pendingSystemRequest?.takeIf { request -> request.retainsOwner }?.owner)
            }
            val unavailable = preferences.lockPrivateTabsUnavailableReason
            lockScreen.pageCount = tray?.privatePageCount() ?: 0
            lockScreen.showLocked(unavailable, lock.isAuthenticating, lock.authenticationFailed)
            lockScreen.visibility = View.VISIBLE
            return
        }
        if (!isForeground()) return
        if (surface == PrivateTabSurface.UNSUPPORTED) {
            // Keep the authentication gate reachable on API 26–28 without opening an unsupported runtime.
            lockScreen.showUnavailable()
            lockScreen.visibility = View.VISIBLE
            dropLaunch()
            return
        }
        tray?.setPrivateLocked(false)
        if (incoming != null || tray == null) showLaunch()
        if (closed) return
        together?.takeRequest()?.let { tray?.showShared(it) }
        tray?.let {
            it.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_AUTO
            it.visibility = View.VISIBLE
            it.refreshPrivateThumbnails()
            lockScreen.visibility = View.GONE
            it.setPrivateCompanionVisible(true)
        }
        drainSystemResult()
    }

    private fun showLaunch() {
        val launch = incoming
        incoming = null
        if (launch?.action == SHOW_WINDOW && tray == null) {
            // The tabs behind the tile ended before this window came forward.
            finish()
            return
        }
        val opening = launch?.endpoint?.let(PrivateTabTransfer::receiveOpening)
        val addresses = opening?.urls.orEmpty()
        val origin = opening?.origin
        val creatingTray = tray == null
        val view = tray ?: ManualTabView.privateTabs(
            this,
            startPage = privateLaunchStartPage(launch?.action != MOVE_TABS, addresses) ?: BLANK,
            canRenderThumbnails = { lock.canRenderThumbnails },
            leavePrivate = ::leavePrivate,
            showSwitcherInitially = true,
            onSystemOwnerInvalidated = ::invalidateSystemOwner,
            onSystemOwnerReady = ::drainSystemResult,
        ).also {
            tray = it
            if (onLeave != null && BrowserChromePreferences(this).lineLook) {
                it.services = LineServices(putAside = ::putPrivateAside)
            }
            root.addView(it, 0, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        }
        privateLaunchStartPage(launch?.action != MOVE_TABS, addresses)?.let(view::setPrivateStartPage)
        when (launch?.action) {
            NEW_TAB -> view.openNewTab(reusePrivateSeed = creatingTray)
            SWITCH_TAB -> {
                val ready = opening?.destination?.let { destination ->
                    destination.admit { deadline ->
                        if (addresses == listOf(BLANK) && origin?.switching == true) {
                            view.stageProfileSwitch(origin, deadline, destination::isCurrent, reuseSeed = creatingTray)
                        } else null
                    }
                } == true
                if (!ready && creatingTray && !closed) finish()
            }
            OPEN_PAGE -> {
                view.openPrivateAddresses(addresses, origin)
                view.showPrivatePage()
            }
            SHOW_WINDOW -> Unit
            MOVE_TABS -> {
                val accepted = view.openPrivateAddresses(addresses)
                launch.endpoint?.let { PrivateTabTransfer.report(it, accepted) }
                view.openTabSwitcher()
            }
            else -> view.openTabSwitcher()
        }
        if (!closed) {
            if (view.hasPrivateRoots) PrivateTabsNotification.show(this)
            else PrivateTabsNotification.remove(this)
        }
    }

    internal fun canOpenPersonal(): Boolean = personalHost?.let { PersonalHandoff.isHost(this, it) } == true

    internal fun openPersonal(url: String, onOpened: HoldSource? = null,
        origin: TabTransferOrigin? = null): Boolean {
        if (closed || !resumed || !::lock.isInitialized || lock.isLocked ||
            (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && !topResumed)) return false
        val open = { PersonalHandoff.open(this, personalHost, url, onOpened, origin) }
        return together?.startPersonal(open) ?: open()
    }

    /** B60: brings the Personal window of the same browser forward. It works from the lock screen too. */
    internal fun showPersonal(request: ShowRequest): Boolean {
        if (closed || !resumed) return false
        return together?.startPersonal { PersonalHandoff.show(this, personalHost, request) } == true
    }

    private fun isDedicatedProcess(): Boolean {
        val processName = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            Application.getProcessName()
        } else {
            getSystemService(ActivityManager::class.java)?.runningAppProcesses?.singleOrNull {
                it.pid == Process.myPid() && it.uid == Process.myUid()
            }?.processName
        }
        return processName == "$packageName:lemma_private"
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.clear()
    }

    override fun onRestoreInstanceState(savedInstanceState: Bundle) {
        super.onRestoreInstanceState(Bundle())
    }

    private fun dropLaunch() {
        val launch = incoming
        incoming = null
        launch?.endpoint?.let { PrivateTabTransfer.report(it, emptySet()) }
    }

    private fun closeTabs() {
        if (closed) return
        closed = true
        together?.close()
        together = null
        pendingSystemRequest?.cancel()
        dropLaunch()
        if (::authenticator.isInitialized) authenticator.cancel()
        tray?.let {
            it.setPrivateCompanionVisible(false)
            it.visibility = View.INVISIBLE
            it.close()
        }
        tray = null
    }

    // A new singleTask launch must not reach a closed host. Publish notification
    // removal only once Android knows the old activity is finishing.
    private fun releaseHost() {
        if (activeHost?.get() === this) {
            activeHost = null
            PrivateTabsNotification.remove(this)
        }
    }

    override fun finish() {
        try {
            closeTabs()
        } finally {
            super.finish()
            releaseHost()
        }
    }

    override fun onDestroy() {
        if (isChangingConfigurations && activeHost?.get() === this) recreating = true
        try {
            closeTabs()
        } finally {
            super.onDestroy()
            releaseHost()
        }
    }

    private data class Launch(val action: String?, val endpoint: IBinder?)

    companion object {
        /** Called after leaving the private session. Return true if the host brought its own window forward. */
        @JvmStatic var onLeave: ((Activity) -> Boolean)? = null

        private var activeHost: WeakReference<PrivateTabsActivity>? = null
        // Set only between the two halves of a configuration change in this same process.
        private var recreating = false
        internal const val STOP = "org.lemma.browser.shell.STOP_PRIVATE_TABS"

        internal fun admitsCompanion(candidate: PrivateCompanionBridge): Boolean {
            if (Looper.myLooper() !== Looper.getMainLooper()) return false
            val host = activeHost?.get() ?: return false
            return !host.closed && !host.isFinishing && !host.isDestroyed && host.resumed &&
                (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q || host.topResumed) &&
                !host.lock.isLocked && host.tray?.admitsPrivateCompanion(candidate) == true
        }

        /** Host entry point for the owner's Private notification or a Drive holding Private tabs.
         * Does not launch a browser window, and is delivered only to the dedicated same-app receiver. */
        @JvmStatic
        fun stop(context: Context) {
            PrivateCompanionService.stopAll()
            context.sendBroadcast(stopIntent(context))
        }

        internal fun stopIntent(context: Context): Intent =
            Intent(context, PrivateTabsStopReceiver::class.java).setAction(STOP)

        /** Use only for the owner's explicit global Drive Stop, not Take over or ordinary Drive end.
         * The existing Drive owner still stops its runner synchronously; the dedicated host
         * receives its own Stop even if that runner reports an error. */
        @JvmStatic
        fun stopDrive(context: Context, stopRunner: () -> Unit) {
            stopDriveAndPrivate(stopRunner) { stop(context) }
        }

        internal fun stopInPrivateProcess(context: Context) {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return
            try {
                // A receiver started after process death must sweep the old profile too.
                ProfileManager(context).preparePrivateProcess(context)
            } finally {
                activeHost?.get()?.finish() ?: PrivateTabsNotification.remove(context)
            }
        }

        private const val EXTRA_REF_FLOOR = "org.lemma.browser.shell.PRIVATE_REF_FLOOR"
        private const val EXTRA_LINE_LOOK = "org.lemma.browser.shell.PRIVATE_LINE_LOOK"
        private const val EXTRA_LOOK = "org.lemma.browser.shell.PRIVATE_V12_LOOK"
        private const val EXTRA_PRIVATE_DEFAULT = "org.lemma.browser.shell.PRIVATE_BY_DEFAULT"
        private const val BLANK = "about:blank"
        private const val NEW_TAB = "org.lemma.browser.shell.NEW_PRIVATE_TAB"
        private const val SWITCH_TAB = "org.lemma.browser.shell.SWITCH_PRIVATE_TAB"
        private const val OPEN_PAGE = "org.lemma.browser.shell.OPEN_PRIVATE_PAGE"
        private const val SHOW_SWITCHER = "org.lemma.browser.shell.SHOW_PRIVATE_SWITCHER"
        private const val SHOW_WINDOW = "org.lemma.browser.shell.SHOW_PRIVATE_WINDOW"
        private const val MOVE_TABS = "org.lemma.browser.shell.MOVE_TO_PRIVATE"
        private const val MAX_ADDRESS_LENGTH = 8_192
        // BrowserSystemActivity's existing private ResultReceiver extra; never exported to other apps.
        private const val SYSTEM_RECEIVER = "receiver"
        private const val PERSONAL_HOST = "org.lemma.browser.shell.personalHost"

        internal fun openNewTab(activity: Activity) { launch(activity, NEW_TAB) }

        /** B60: brings the live Private window forward. False if there is none, or if the two windows are not a pair. */
        internal fun show(activity: Activity, request: ShowRequest): Boolean =
            OneWindow.on(activity) && WindowPair.of(activity)?.show(request) == true && launch(activity, SHOW_WINDOW)

        @JvmOverloads
        fun open(activity: Activity, startPage: String, personalHost: ComponentName? = PersonalHandoff.hostFor(activity),
            origin: TabTransferOrigin? = null) {
            if (startPage == BLANK) launch(activity, NEW_TAB, personalHost = personalHost, origin = origin)
            else launch(activity, OPEN_PAGE, listOfNotNull(privateAddress(startPage)), personalHost = personalHost, origin = origin)
        }

        /** A profile switch carries only a blank marker and waits for admission by the destination. */
        internal fun open(activity: Activity, startPage: String, onOpened: HoldSource,
            origin: TabTransferOrigin? = null): Boolean {
            if (startPage != BLANK || origin?.switching != true || Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return false
            return launch(activity, SWITCH_TAB, listOf(BLANK), origin = origin, onSwitch = onOpened)
        }

        fun openSwitcher(activity: Activity, startPage: String) {
            launch(activity, SHOW_SWITCHER, listOfNotNull(privateAddress(startPage)))
        }

        /** Reports only indices imported into Private. The Personal host retains the remaining tabs. */
        fun move(activity: Activity, addresses: List<String>, onMoved: (Set<Int>) -> Unit) {
            val targets = addresses.take(MAX_TABS).map { privateAddress(it).orEmpty() }
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q || targets.none { it.isNotEmpty() }) {
                onMoved(emptySet())
                return
            }
            launch(activity, MOVE_TABS, targets, onMoved)
        }

        private fun privateAddress(address: String): String? = address.takeIf { it.length <= MAX_ADDRESS_LENGTH }
            ?.let(::webAddress)?.toASCIIString()?.takeIf { it.length <= MAX_ADDRESS_LENGTH }

        private fun launch(
            activity: Activity,
            action: String,
            addresses: List<String>? = null,
            onMoved: ((Set<Int>) -> Unit)? = null,
            personalHost: ComponentName? = PersonalHandoff.hostFor(activity),
            origin: TabTransferOrigin? = null,
            onSwitch: HoldSource? = null,
        ): Boolean {
            if (activity.isFinishing || activity.isDestroyed) {
                onMoved?.invoke(emptySet())
                return false
            }
            val request = addresses?.let { PrivateTabTransfer(it, onMoved, origin) }
            if (onSwitch != null) checkNotNull(request).bindSwitch(onSwitch)
            val together = OneWindow.on(activity)
            val intent = Intent(activity, if (together) PrivateWindowActivity::class.java else PrivateTabsActivity::class.java)
                .setAction(action).addFlags(if (together) OneWindow.FLAGS else
                    Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_EXCLUDE_FROM_RECENTS)
            val chrome = BrowserChromePreferences(activity)
            intent.putExtra(EXTRA_LOOK, chrome.v12Look)
            intent.putExtra(EXTRA_LINE_LOOK, chrome.lineLook)
            intent.putExtra(EXTRA_PRIVATE_DEFAULT, chrome.privateByDefault)
            if (chrome.profileRoutingEnabled() && Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q &&
                Application.getProcessName() == activity.applicationInfo.processName) {
                // The Private process must not open the Personal store. Only a numeric
                // allocation bound crosses here. Tab lineage still uses the one-use Binder.
                intent.putExtra(EXTRA_REF_FLOOR, PersonalProfileRecords(activity).privateRefFloor())
            }
            if (request != null) intent.putExtras(Bundle().apply { putBinder(PrivateTabTransfer.EXTRA, request) })
            personalHost?.takeIf { PersonalHandoff.isHost(activity, it) }?.let { intent.putExtra(PERSONAL_HOST, it) }
            val pair = if (together) WindowPair.of(activity) else null
            pair?.startSwitch()
            return try {
                activity.startActivity(intent)
                if (together) OneWindow.withoutMotion(activity)
                true
            } catch (_: ActivityNotFoundException) {
                request?.finish(emptySet())
                pair?.switchFailed()
                false
            } catch (_: SecurityException) {
                request?.finish(emptySet())
                pair?.switchFailed()
                false
            }
        }
    }
}

/** The owner's Stop must work even while the Private task is locked or in the background. */
class PrivateTabsStopReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action == PrivateTabsActivity.STOP) PrivateTabsActivity.stopInPrivateProcess(context)
    }
}
