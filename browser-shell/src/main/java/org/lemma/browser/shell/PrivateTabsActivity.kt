// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell

import android.annotation.TargetApi
import android.app.Activity
import android.app.ActivityManager
import android.app.Application
import android.content.ActivityNotFoundException
import android.content.Intent
import android.graphics.Color
import android.os.Build
import android.os.Bundle
import android.os.IBinder
import android.os.Process
import android.os.Handler
import android.os.Looper
import android.os.ResultReceiver
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.WindowInsets
import android.view.WindowManager
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.window.OnBackInvokedDispatcher
import org.lemma.browser.shell.features.BrowserSystemActivity
import org.lemma.browser.shell.features.ManualPageFeatures

/** Owns Private sessions in their dedicated task and retains them in memory when the owner leaves it. */
class PrivateTabsActivity : Activity() {
    private lateinit var root: FrameLayout
    private lateinit var lockScreen: ScrollView
    private lateinit var lockTitle: TextView
    private lateinit var lockMessage: TextView
    private lateinit var unlock: Button
    private lateinit var preferences: TabPreferences
    private lateinit var authenticator: PlatformPrivateTabAuthenticator
    private lateinit var lock: PrivateTabLock
    private var tray: ManualTabView? = null
    private var incoming: Launch? = null
    private var resumed = false
    private var topResumed = false
    private var closed = false
    private var pendingSystemRequest: PrivateSystemRequestGate<ManualPageFeatures, Bundle>? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        super.onCreate(null)
        if (!isDedicatedProcess()) {
            finish()
            return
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
        lockScreen = createLockScreen()
        root.addView(lockScreen, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        setContentView(root)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) registerSystemBack()
        handleLaunch(intent)

        preferences = TabPreferences(this)
        authenticator = PlatformPrivateTabAuthenticator(this) { resumed && !closed }
        lock = PrivateTabLock(authenticator, ::render)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleLaunch(intent)
        if (!::lock.isInitialized || closed) dropLaunch() else render()
    }

    private fun handleLaunch(intent: Intent) {
        dropLaunch()
        val endpoint = intent.extras?.getBinder(PrivateTabTransfer.EXTRA)
        incoming = Launch(intent.action, endpoint)
        setIntent(Intent(this, PrivateTabsActivity::class.java))
    }

    override fun onResume() {
        super.onResume()
        resumed = true
        if (::lock.isInitialized) {
            lock.enter(preferences.lockPrivateTabs)
            authenticator.onHostResume()
            refreshForeground()
        }
    }

    override fun onPause() {
        resumed = false
        if (::lock.isInitialized) {
            authenticator.onHostPause()
            lock.leave(preferences.lockPrivateTabs, credentialHandoff = authenticator.waitingForCredential)
        }
        super.onPause()
    }

    override fun onUserLeaveHint() {
        if (::lock.isInitialized) lock.leave(preferences.lockPrivateTabs)
        super.onUserLeaveHint()
    }

    @TargetApi(Build.VERSION_CODES.Q)
    override fun onTopResumedActivityChanged(isTopResumedActivity: Boolean) {
        super.onTopResumedActivityChanged(isTopResumedActivity)
        topResumed = isTopResumedActivity
        if (!::lock.isInitialized || !resumed) return
        if (topResumed) {
            lock.enter(preferences.lockPrivateTabs)
            refreshForeground()
        } else {
            lock.leave(preferences.lockPrivateTabs, credentialHandoff = authenticator.waitingForCredential)
        }
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (::lock.isInitialized) refreshForeground()
    }

    private fun refreshForeground() {
        val foreground = isForeground()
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
        if (::lock.isInitialized) lock.leave(preferences.lockPrivateTabs)
        dropLaunch()
        if (!moveTaskToBack(true)) finish()
    }

    private fun render() {
        if (closed) return
        val surface = privateTabSurface(Build.VERSION.SDK_INT, lock.isLocked)
        if (surface == PrivateTabSurface.LOCKED) {
            tray?.let {
                it.visibility = View.INVISIBLE
                it.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
                it.setPrivateLocked(true, pendingSystemRequest?.takeIf { request -> request.retainsOwner }?.owner)
            }
            val unavailable = preferences.lockPrivateTabsUnavailableReason
            lockTitle.setText(R.string.private_tab_lock_title)
            lockMessage.text = unavailable ?: getString(
                if (lock.authenticationFailed) R.string.private_tab_lock_try_again else R.string.private_tab_lock_description,
            )
            unlock.isEnabled = unavailable == null && !lock.isAuthenticating
            unlock.visibility = View.VISIBLE
            unlock.setText(if (lock.isAuthenticating) R.string.private_tab_lock_unlocking else R.string.private_tab_lock_unlock)
            lockScreen.visibility = View.VISIBLE
            return
        }
        if (!isForeground()) return
        if (surface == PrivateTabSurface.UNSUPPORTED) {
            // Keep the authentication gate reachable on API 26–28 without opening an unsupported runtime.
            lockTitle.setText(R.string.private_tab_unavailable)
            lockMessage.setText(R.string.private_tab_requires_android_10)
            unlock.visibility = View.GONE
            lockScreen.visibility = View.VISIBLE
            dropLaunch()
            return
        }
        tray?.setPrivateLocked(false)
        if (incoming != null || tray == null) showLaunch()
        tray?.let {
            it.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_AUTO
            it.visibility = View.VISIBLE
            lockScreen.visibility = View.GONE
        }
        drainSystemResult()
    }

    private fun showLaunch() {
        val launch = incoming
        incoming = null
        val addresses = launch?.endpoint?.let(PrivateTabTransfer::receive).orEmpty()
        val view = tray ?: ManualTabView.privateTabs(
            this,
            startPage = privateLaunchStartPage(launch?.action != MOVE_TABS, addresses) ?: BLANK,
            leavePrivate = ::leavePrivate,
            showSwitcherInitially = true,
            onSystemOwnerInvalidated = ::invalidateSystemOwner,
            onSystemOwnerReady = ::drainSystemResult,
        ).also {
            tray = it
            root.addView(it, 0, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        }
        privateLaunchStartPage(launch?.action != MOVE_TABS, addresses)?.let(view::setPrivateStartPage)
        when (launch?.action) {
            OPEN_PAGE -> {
                view.openPrivateAddresses(addresses)
                view.showPrivatePage()
            }
            MOVE_TABS -> {
                val accepted = view.openPrivateAddresses(addresses)
                launch.endpoint?.let { PrivateTabTransfer.report(it, accepted) }
                view.openTabSwitcher()
            }
            else -> view.openTabSwitcher()
        }
    }

    private fun createLockScreen(): ScrollView = ScrollView(this).apply {
        setBackgroundColor(Color.rgb(35, 20, 57))
        isFillViewport = true
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            setOnApplyWindowInsetsListener { view, insets ->
                val bars = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
                view.setPadding(bars.left, bars.top, bars.right, bars.bottom)
                insets
            }
        }
        addView(LinearLayout(this@PrivateTabsActivity).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(dp(24), dp(24), dp(24), dp(24))
            lockTitle = TextView(this@PrivateTabsActivity).apply {
                textSize = 26f
                setTextColor(Color.WHITE)
                setText(R.string.private_tabs)
                gravity = Gravity.CENTER
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) isAccessibilityHeading = true
            }
            addView(lockTitle, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
            lockMessage = TextView(this@PrivateTabsActivity).apply {
                textSize = 16f
                setTextColor(Color.rgb(231, 218, 248))
                gravity = Gravity.CENTER
                accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
                setPadding(0, dp(12), 0, dp(20))
            }
            addView(lockMessage, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
            unlock = gateButton(R.string.private_tab_lock_unlock) {
                if (::lock.isInitialized && preferences.lockPrivateTabsUnavailableReason == null) lock.unlock()
            }.apply { isEnabled = false }
            addView(unlock, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT))
            addView(gateButton(R.string.personal_tabs, ::leavePrivate), LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT))
        }, FrameLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
    }

    private fun gateButton(label: Int, action: () -> Unit) = Button(this).apply {
        setText(label)
        isAllCaps = false
        minimumHeight = dp(48)
        minimumWidth = dp(48)
        setOnClickListener { action() }
    }

    private fun dp(value: Int): Int = (resources.displayMetrics.density * value + 0.5f).toInt()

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
        pendingSystemRequest?.cancel()
        dropLaunch()
        if (::authenticator.isInitialized) authenticator.cancel()
        tray?.let {
            it.visibility = View.INVISIBLE
            it.close()
        }
        tray = null
    }

    override fun finish() {
        try {
            closeTabs()
        } finally {
            super.finish()
        }
    }

    override fun onDestroy() {
        try {
            closeTabs()
        } finally {
            super.onDestroy()
        }
    }

    private data class Launch(val action: String?, val endpoint: IBinder?)

    companion object {
        private const val BLANK = "about:blank"
        private const val OPEN_PAGE = "org.lemma.browser.shell.OPEN_PRIVATE_PAGE"
        private const val SHOW_SWITCHER = "org.lemma.browser.shell.SHOW_PRIVATE_SWITCHER"
        private const val MOVE_TABS = "org.lemma.browser.shell.MOVE_TO_PRIVATE"
        private const val MAX_ADDRESS_LENGTH = 8_192
        // BrowserSystemActivity's existing private ResultReceiver extra; never exported to other apps.
        private const val SYSTEM_RECEIVER = "receiver"

        fun open(activity: Activity, startPage: String) =
            launch(activity, OPEN_PAGE, listOfNotNull(privateAddress(startPage)))

        fun openSwitcher(activity: Activity, startPage: String) =
            launch(activity, SHOW_SWITCHER, listOfNotNull(privateAddress(startPage)))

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

        private fun launch(activity: Activity, action: String, addresses: List<String>, onMoved: ((Set<Int>) -> Unit)? = null) {
            if (activity.isFinishing || activity.isDestroyed) {
                onMoved?.invoke(emptySet())
                return
            }
            val request = PrivateTabTransfer(addresses, onMoved)
            val intent = Intent(activity, PrivateTabsActivity::class.java).setAction(action).addFlags(
                Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_EXCLUDE_FROM_RECENTS,
            ).putExtras(Bundle().apply { putBinder(PrivateTabTransfer.EXTRA, request) })
            try {
                activity.startActivity(intent)
            } catch (_: ActivityNotFoundException) {
                request.finish(emptySet())
            } catch (_: SecurityException) {
                request.finish(emptySet())
            }
        }
    }
}
