// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.guard

import android.app.Application
import android.app.Service
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.SharedPreferences
import android.os.Binder
import android.os.Bundle
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.os.Looper
import android.os.Message
import android.os.Messenger
import android.os.Process
import java.io.File
import java.lang.reflect.Proxy
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import org.json.JSONObject
import org.lemma.browser.lookups.AndroidRateStore
import org.lemma.browser.lookups.RateBudget
import org.lemma.browser.lookups.RecipeExtraction
import org.lemma.browser.lookups.RecipeRate
import org.lemma.browser.lookups.SiteRecipe
import org.mozilla.gecko.util.GeckoBundle
import org.mozilla.geckoview.GeckoSession
import org.mozilla.geckoview.GeckoResult
import org.mozilla.geckoview.WebExtension

internal fun bb58Context(base: Context, fixture: String): Context {
    require(Regex("[a-f0-9-]{36}").matches(fixture))
    return object : ContextWrapper(base) {
        override fun getApplicationContext(): Context = this
        override fun getNoBackupFilesDir(): File = bb58Directory(File(base.noBackupFilesDir, "bb58-$fixture"))
        override fun getSharedPreferences(name: String, mode: Int): SharedPreferences =
            base.getSharedPreferences("bb58-$fixture-$name", mode)
    }
}

internal fun bb58Directory(directory: File): File = directory.apply {
    check(isDirectory || mkdir() || isDirectory)
}

internal fun bb58Guard(journal: NativeAuditJournal, channel: AuditChannel): NetworkGuard {
    // Real Gecko identity and native handler; no runtime or browser session is
    // needed to exercise its process IPC or contended local journal.
    val providerType = Class.forName("org.mozilla.geckoview.WebExtension\$DelegateControllerProvider")
    val provider = Proxy.newProxyInstance(providerType.classLoader, arrayOf(providerType)) { _, _, _ -> null }
    val extensionConstructor = WebExtension::class.java.getDeclaredConstructor(providerType, GeckoBundle::class.java)
    extensionConstructor.isAccessible = true
    val extension = extensionConstructor.newInstance(provider, GeckoBundle(1).apply {
        putString("webExtensionId", "network-guard@lemma.invalid")
    }) as WebExtension
    val constructor = NetworkGuard::class.java.declaredConstructors.single { it.parameterCount == 3 }
    constructor.isAccessible = true
    return constructor.newInstance(extension, channel, journal) as NetworkGuard
}

internal fun bb58Denial(guard: NetworkGuard, route: String): GeckoResult<Any> {
    val constructor = WebExtension.MessageSender::class.java.getDeclaredConstructor(
        WebExtension::class.java, GeckoSession::class.java, String::class.java,
        Int::class.javaPrimitiveType, Boolean::class.javaPrimitiveType,
    )
    constructor.isAccessible = true
    val sender = constructor.newInstance(guard.extension, null, null,
        WebExtension.MessageSender.ENV_TYPE_EXTENSION, true) as WebExtension.MessageSender
    val raw = JSONObject().put("type", "audit-denial").put("allow", false)
        .put("epoch", "1").put("id", "1").put("auditRoute", route)
        .put("auditId", "a".repeat(32) + "-1-d").put("method", "POST").put("source", "tab")
        .put("reason", "rule-block").put("elapsedMs", 600)
    return checkNotNull(guard.onMessage("lemma_guard", raw, sender))
}

/** Real separate callers with independent SharedPreferences caches and JVM locks. */
abstract class Bb58RateFixtureService : Service() {
    private lateinit var store: AndroidRateStore
    private val endpoint = Messenger(Handler(Looper.getMainLooper()) { message ->
        if (message.sendingUid == Process.myUid()) {
            val data = message.data
            val origin = checkNotNull(data.getString("origin"))
            val result = Bundle().apply { putInt("pid", Process.myPid()) }
            try {
                if (message.what == TAKE) {
                    val recipe = SiteRecipe("fixture", "ai:fixture", origin, "$origin/read",
                        extraction = RecipeExtraction(publicReadability = true), rate = RecipeRate(3, 3, 1_000))
                    RateBudget(store, Clock.fixed(Instant.ofEpochMilli(data.getLong("now")), ZoneOffset.UTC)).take(recipe, 0)
                    result.putBoolean("taken", true)
                }
            } catch (failure: IllegalStateException) {
                result.putString("failure", failure.message)
            }
            val record = store.read(origin)
            result.putInt("count", record?.count ?: 0)
            result.putLong("last", record?.last ?: 0)
            message.replyTo.send(Message.obtain(null, message.what).apply { this.data = result })
        }
        true
    })

    override fun onBind(intent: Intent): IBinder {
        check(Application.getProcessName().contains(":bb58_rates_"))
        store = AndroidRateStore(bb58Context(applicationContext, checkNotNull(intent.getStringExtra("fixture"))))
        return endpoint.binder
    }

    override fun onDestroy() {
        super.onDestroy()
        Process.killProcess(Process.myPid())
    }

    companion object {
        const val WARM = 1
        const val TAKE = 2
    }
}

class Bb58RateFixtureA : Bb58RateFixtureService()
class Bb58RateFixtureB : Bb58RateFixtureService()

/** Exit in the same main-thread turn as a production denial, before any retry. */
class Bb58AuditFailureService : Service() {
    private lateinit var context: Context
    private val endpoint = Messenger(Handler(Looper.getMainLooper()) { message ->
        if (message.sendingUid != Process.myUid()) return@Handler true
        val data = message.data
        val route = checkNotNull(data.getString("route"))
        val journal = NativeAuditJournal(context, "lemma-drive-audit.sqlite")
        val channel = if (message.what != OWNER_UNAVAILABLE) AuditChannel(checkNotNull(data.getBundle("audit"))) else {
            // No owner writer can accept this message. The profile has not
            // committed anything either; only the native fallback can survive.
            AuditChannel(Bundle().apply {
                putString("route", if (data.getBoolean("otherRoute")) "fixture-other" else route)
                putBinder("record", Binder())
                putBinder("stage", Binder())
            })
        }
        val guard = bb58Guard(journal, channel)
        var handoff = false
        if (message.what != OWNER_UNAVAILABLE) {
            journal.writableDatabase.execSQL("CREATE TRIGGER fail_first_append BEFORE INSERT ON audit_outbox " +
                "BEGIN SELECT RAISE(ABORT, 'synthetic first append failure'); END")
            if (message.what == PAYMENT_FIRST_WRITE) handoff = guard.reportPaymentDenial("payment-gateway")
            else guard.enqueueNativeAudit(channel, navigationDenial("1", "external-navigation"))
        } else {
            bb58Denial(guard, route)
        }
        message.replyTo?.send(Message.obtain(null, message.what).apply {
            this.data = Bundle().apply { putBoolean("handoff", handoff) }
        })
        Process.killProcess(Process.myPid())
        true
    })

    override fun onBind(intent: Intent): IBinder {
        check(Application.getProcessName().endsWith(":bb58_audit_failure"))
        context = bb58Context(applicationContext, checkNotNull(intent.getStringExtra("fixture")))
        return endpoint.binder
    }

    companion object {
        const val FIRST_WRITE = 1
        const val OWNER_UNAVAILABLE = 2
        const val PAYMENT_FIRST_WRITE = 3
    }
}

/** Two resumed processes compete for one route while its first callback is held. */
abstract class Bb58SinkFixtureService : Service() {
    private lateinit var context: Context
    private val gates = ConcurrentLinkedQueue<CountDownLatch>()
    private val controlThread = HandlerThread("BB58 sink control").apply { start() }
    private val endpoint = Messenger(Handler(controlThread.looper) { message ->
        if (message.sendingUid != Process.myUid()) return@Handler true
        val reply = message.replyTo
        when (message.what) {
            REGISTER -> {
                val route = checkNotNull(message.data.getString("route"))
                AuditDestination(route, NetworkAudit { decision ->
                    val gate = CountDownLatch(1)
                    gates.add(gate)
                    reply.send(Message.obtain(null, REGISTER).apply {
                        data = decision.bundle().apply { putString("kind", "delivered"); putInt("pid", Process.myPid()) }
                    })
                    check(gate.await(15, TimeUnit.SECONDS)) { "Fixture did not release the audit callback" }
                    gates.remove(gate)
                }).resume(context)
            }
            RELEASE -> gates.forEach(CountDownLatch::countDown)
        }
        reply.send(Message.obtain(null, message.what).apply {
            data = Bundle().apply { putString("kind", "control"); putInt("pid", Process.myPid()) }
        })
        true
    })

    override fun onBind(intent: Intent): IBinder {
        check(Application.getProcessName().contains(":bb58_sink_"))
        context = bb58Context(applicationContext, checkNotNull(intent.getStringExtra("fixture")))
        return endpoint.binder
    }

    override fun onDestroy() {
        gates.forEach(CountDownLatch::countDown)
        controlThread.quitSafely()
        super.onDestroy()
        Process.killProcess(Process.myPid())
    }

    companion object {
        const val REGISTER = 1
        const val RELEASE = 2
    }
}

class Bb58SinkFixtureA : Bb58SinkFixtureService()
class Bb58SinkFixtureB : Bb58SinkFixtureService()
