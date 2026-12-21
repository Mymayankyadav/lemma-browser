// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.core

import android.app.ActivityManager
import android.app.Application
import android.content.Context
import android.content.pm.ApplicationInfo
import android.os.Build
import android.os.Looper
import android.os.Process
import java.io.File
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.nio.file.SimpleFileVisitor
import java.nio.file.FileVisitResult
import java.nio.file.attribute.BasicFileAttributes
import org.mozilla.geckoview.ContentBlocking
import org.mozilla.geckoview.GeckoRuntime
import org.mozilla.geckoview.GeckoRuntimeSettings
import org.mozilla.geckoview.GeckoSession
import org.mozilla.geckoview.GeckoSessionSettings

/** Sole process owner. Closing a page only closes its session. */
internal object BrowserRuntime {
    const val PRIVATE_PROCESS = ForegroundProcessRole.PRIVATE_SUFFIX
    private var runtime: GeckoRuntime? = null
    private var privateStorage: File? = null

    // GeckoSession.getRuntime() is package-private. The private type is the kit's
    // registration, created on the owning runtime before exposing a session to Drive.
    // Closing the window retires the registration even if the object is reopened.
    private enum class Ownership { DRIVE, RELEASED, RETIRED }

    private class PersonalDriveSession(val engine: GeckoRuntime) :
        GeckoSession(sessionSettings(BrowserProfile.Personal)) {
        var ownership = Ownership.DRIVE
        var state: BrowserPage.PersonalState? = BrowserPage.PersonalState()
        val ordinaryInput = textInput.delegate

        override fun open(runtime: GeckoRuntime) {
            check(runtime === engine)
            super.open(runtime)
        }

        override fun close() {
            requireUiThread()
            ownership = Ownership.RETIRED
            state = null
            super.close()
        }

        fun readyForTransfer(): Boolean =
            engine === runtime && isOpen && !settings.usePrivateMode &&
                settings.contextId == BrowserProfile.Personal.id && textInput.view == null &&
                historyDelegate == null && scrollDelegate == null &&
                promptDelegate == null && permissionDelegate == null && mediaSessionDelegate == null

        fun detached(): Boolean {
            val listener = state ?: return false
            return readyForTransfer() && textInput.delegate === ordinaryInput &&
                navigationDelegate === listener && progressDelegate === listener && contentDelegate === listener
        }
    }

    fun ownsPersonalEngine(context: Context, engine: GeckoRuntime): Boolean {
        requireUiThread()
        return engine === runtime && isPersonalProcess(context)
    }

    fun newPersonalDriveSession(context: Context, engine: GeckoRuntime): GeckoSession {
        check(ownsPersonalEngine(context, engine))
        return PersonalDriveSession(engine)
    }

    /** The recorder receives chrome callbacks only. No page or form data is handed to Drive. */
    fun personalChrome(session: GeckoSession): BrowserPage.PersonalState? =
        (session as? PersonalDriveSession)?.takeIf { it.ownership == Ownership.DRIVE }?.state

    /** After the mapper and view detach, replace the last Drive delegates before releasing ownership. */
    fun releasePersonalDriveSession(session: GeckoSession): Boolean {
        requireUiThread()
        if (session !is PersonalDriveSession || session.ownership != Ownership.DRIVE ||
            !session.readyForTransfer()) return false
        val state = session.state ?: return false
        session.textInput.setDelegate(session.ordinaryInput)
        // GeckoViewProgress.onEnable emits initial about:blank events even on an open window.
        // Keep the module enabled throughout Drive, parking and ordinary page ownership.
        state.observeWhileReleased(session)
        if (!session.detached()) return false
        session.ownership = Ownership.RELEASED
        return true
    }

    fun takePersonalDriveSession(context: Context, session: GeckoSession): BrowserPage.PersonalState? {
        requireUiThread()
        if (session !is PersonalDriveSession || session.ownership != Ownership.RELEASED ||
            !isPersonalProcess(context) || !session.detached()) return null
        // Consume before binding the view, even if an Events getter re-enters adoption.
        session.ownership = Ownership.RETIRED
        return session.state.also { session.state = null }
    }

    /** A failed callback can only close a session no ordinary page has taken. */
    fun discardPersonalDriveSession(session: GeckoSession): Boolean {
        requireUiThread()
        if (session !is PersonalDriveSession || session.ownership == Ownership.RETIRED) return false
        session.ownership = Ownership.RETIRED
        return true
    }

    /** Once per dedicated process, before any tab (including a native blank tab) is admitted. */
    fun preparePrivateProcess(context: Context): File {
        requireProfileHost(context, BrowserProfile.Private)
        return privateStorage ?: resetPrivateProfileStorage(context.noBackupFilesDir).also { privateStorage = it }
    }

    /** The entire Strict Gecko profile belongs to the dead process, not to Personal or Lookup. */
    fun resetPrivateProfileStorage(noBackupFilesDir: File): File {
        val storage = File(noBackupFilesDir, "lemma-b6-foreground-private")
        try {
            val path = storage.toPath()
            if (Files.exists(path, LinkOption.NOFOLLOW_LINKS)) {
                // Never follow a link out of the dedicated profile while sweeping old data.
                Files.walkFileTree(path, object : SimpleFileVisitor<Path>() {
                    override fun visitFile(file: Path, attrs: BasicFileAttributes): FileVisitResult {
                        Files.delete(file)
                        return FileVisitResult.CONTINUE
                    }
                    override fun postVisitDirectory(dir: Path, exc: java.io.IOException?): FileVisitResult {
                        if (exc != null) throw exc
                        Files.delete(dir)
                        return FileVisitResult.CONTINUE
                    }
                })
            }
            Files.createDirectory(path)
        } catch (failure: java.io.IOException) {
            throw IllegalStateException("Could not reset the Strict private Gecko profile", failure)
        }
        return storage
    }

    fun engine(context: Context, profile: BrowserProfile): GeckoRuntime {
        requireProfileHost(context, profile)
        val privatePage = profile.isStrictPrivate
        val engine = runtime ?: create(context.applicationContext, privatePage).also { runtime = it }
        if (privatePage) {
            val settings = engine.settings
            val policy = settings.contentBlocking
            if (policy.enhancedTrackingProtectionCategory != ContentBlocking.EtpCategory.STRICT ||
                !policy.strictSocialTrackingProtection ||
                settings.allowInsecureConnections != GeckoRuntimeSettings.HTTPS_ONLY ||
                settings.remoteDebuggingEnabled
            ) throw StrictPrivatePolicyUnavailable()
        }
        return engine
    }

    private fun sessionSettings(profile: BrowserProfile): GeckoSessionSettings =
        GeckoSessionSettings.Builder()
            .contextId(profile.id)
            .usePrivateMode(profile.isPrivate)
            .useTrackingProtection(profile.isPrivate)
            .build()

    fun newSession(context: Context, profile: BrowserProfile): GeckoSession {
        requireProfileHost(context, profile)
        return GeckoSession(sessionSettings(profile)).apply {
            if (profile.isStrictPrivate && isDebuggable(context)) {
                // Gecko enables its content-blocking log module through this delegate.
                contentBlockingDelegate = object : ContentBlocking.Delegate {}
            }
        }
    }

    fun requireProfileHost(context: Context, profile: BrowserProfile) {
        requireUiThread()
        when {
            profile.isStrictPrivate -> check(isPrivateProcess(context)) {
                "Strict private browsing requires the dedicated host. Use StrictPrivateEntry.openPrivate to launch it."
            }
            profile === BrowserProfile.Personal -> check(isPersonalProcess(context)) { "Personal browsing requires the foreground host" }
            else -> error("Expected a foreground profile")
        }
    }

    fun clearPrivateRoot(context: Context, profile: BrowserProfile) {
        requireProfileHost(context, profile)
        check(profile.isStrictPrivate && profile !== BrowserProfile.Private)
        runtime?.storageController?.clearDataForSessionContext(profile.id)
    }

    fun isPrivateProcess(context: Context): Boolean = processRole(context) == ForegroundProcessRole.STRICT_PRIVATE

    fun isPersonalProcess(context: Context): Boolean = processRole(context) == ForegroundProcessRole.PERSONAL

    private fun processRole(context: Context): ForegroundProcessRole {
        val current = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            Application.getProcessName()
        } else {
            context.getSystemService(ActivityManager::class.java)?.runningAppProcesses?.singleOrNull {
                it.pid == Process.myPid() && it.uid == Process.myUid()
            }?.processName
        }
        return ForegroundProcessRole.resolve(
            context.packageName, context.applicationInfo.processName, current,
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q,
        )
    }

    fun confirmPrivateFixtureBlock(context: Context, session: GeckoSession, origin: String, onResult: (Boolean) -> Unit) {
        requireUiThread()
        check(isPrivateProcess(context) && isDebuggable(context))
        checkNotNull(runtime).confirmSocialBlock(session, origin, onResult)
    }

    internal fun personalFixtureRuntime(context: Context): GeckoRuntime {
        requireProfileHost(context, BrowserProfile.Personal)
        check(isDebuggable(context)) { "The browser fixture requires a debug host" }
        return checkNotNull(runtime) { "The personal browser runtime has not started" }
    }

    fun requireUiThread() {
        check(Looper.myLooper() == Looper.getMainLooper()) { "Browser sessions require the UI thread" }
    }

    private fun create(context: Context, privatePage: Boolean): GeckoRuntime {
        // Android Components Recommended uses the Standard category and strict annotation level.
        val standard = ContentBlocking.Settings.Builder()
            .enhancedTrackingProtectionCategory(ContentBlocking.EtpCategory.STANDARD)
            .enhancedTrackingProtectionLevel(ContentBlocking.EtpLevel.STRICT)
            .antiTracking(
                ContentBlocking.AntiTracking.DEFAULT or ContentBlocking.AntiTracking.STP or
                    ContentBlocking.AntiTracking.CRYPTOMINING or ContentBlocking.AntiTracking.FINGERPRINTING,
            )
            .strictSocialTrackingProtection(false)
            .cookieBehavior(ContentBlocking.CookieBehavior.ACCEPT_FIRST_PARTY_AND_ISOLATE_OTHERS)
            .cookieBehaviorPrivateMode(ContentBlocking.CookieBehavior.ACCEPT_FIRST_PARTY_AND_ISOLATE_OTHERS)
            .cookiePurging(true)
            .bounceTrackingProtectionMode(
                ContentBlocking.BounceTrackingProtectionMode.BOUNCE_TRACKING_PROTECTION_MODE_ENABLED_STANDBY,
            )
            .allowListBaselineTrackingProtection(true)
            .allowListConvenienceTrackingProtection(true)
            .emailTrackerBlockingPrivateMode(true)
            .queryParameterStrippingPrivateBrowsingEnabled(true)
            .build()
        val config = File.createTempFile("browser-prefs-", ".yaml", context.noBackupFilesDir)
        try {
            config.writeText(startupPrefs(privatePage, isDebuggable(context)))
            val builder = GeckoRuntimeSettings.Builder()
                .configFilePath(config.absolutePath)
                .contentBlocking(if (privatePage) strictTrackingSettings() else standard)
                .allowInsecureConnections(
                    if (privatePage) GeckoRuntimeSettings.HTTPS_ONLY else GeckoRuntimeSettings.HTTPS_ONLY_PRIVATE,
                )
                .remoteDebuggingEnabled(false)
                .debugLogging(false)
                .consoleOutput(false)
                .aboutConfigEnabled(false)
            if (privatePage) {
                val storage = preparePrivateProcess(context)
                builder.arguments(arrayOf("-profile", storage.absolutePath)).isolatedProcessEnabled(true)
            }
            return GeckoRuntime.create(context, builder.build()).also { it.notifyTelemetryPrefChanged(false) }
        } finally {
            config.delete()
        }
    }

    private fun isDebuggable(context: Context): Boolean =
        context.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE != 0

    fun startupPrefs(strictPrivate: Boolean, debuggable: Boolean): String = buildString {
        appendLine(STARTUP_PREFS)
        if (strictPrivate) {
            // GeckoView 145 has one app-wide utility service. Use the isolated content
            // decoder in Strict so the service stays available to the Personal runtime.
            appendLine("  media.utility-process.enabled: false")
            // BB113: the GPU service is app-wide too. A child service serves only the runtime that started
            // it and answers any other "busy", and GeckoView's process manager retries a busy start without
            // a pause or a limit. Strict composites in its own process, so the GPU service stays with Personal.
            appendLine("  layers.gpu-process.enabled: false")
            if (debuggable) appendLine("  urlclassifier.features.socialtracking.blacklistHosts: localhost")
        }
    }

    private val STARTUP_PREFS = """
        prefs:
          dom.security.https_first: true
          dom.security.https_first_pbm: true
          privacy.fingerprintingProtection.pbmode: true
          datareporting.healthreport.uploadEnabled: false
          datareporting.policy.dataSubmissionEnabled: false
          toolkit.telemetry.enabled: false
          toolkit.telemetry.unified: false
          toolkit.telemetry.archive.enabled: false
    """.trimIndent()
}

internal class StrictPrivatePolicyUnavailable : IllegalStateException("Strict private policy is unavailable")
