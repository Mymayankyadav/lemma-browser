// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell

import android.app.Application
import android.app.Service
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.Binder
import android.os.Build
import android.os.IBinder
import android.os.Parcel
import android.os.Process
import android.os.RemoteException
import org.lemma.browser.rules.RuleDefaults
import org.lemma.browser.rules.RuleEngine
import org.lemma.browser.shell.companion.PrivateCompanionLiveSession
import org.lemma.browser.shell.companion.PrivateReply
import org.lemma.browser.shell.companion.PrivateCompanionRelay
import org.lemma.browser.shell.companion.policyOrigin
import org.lemma.browser.shell.companion.webUri

/** Main-process, bound-only service. No store, notification, logging or Personal Companion path. */
class PrivateCompanionService : Service() {
    private val sessions = mutableMapOf<String, Endpoint>()
    // Protected by the sessions lock. Only one preparation per calling process.
    private val preparing = mutableMapOf<IBinder, Preparation>()
    private var accepting = false
    private val rules by lazy { RuleEngine(RuleDefaults.bundled()) }

    private val root = object : Binder() {
        override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean {
            if (code !in PrivateCompanionWire.OPEN..PrivateCompanionWire.CANCEL) return super.onTransact(code, data, reply, flags)
            if (reply == null || Binder.getCallingUid() != Process.myUid() || Binder.getCallingPid() == Process.myPid()) return false
            return try {
                data.enforceInterface(PrivateCompanionWire.SERVICE)
                val pid = Binder.getCallingPid()
                if (pid <= 0) return false
                if (code == PrivateCompanionWire.PREPARE || code == PrivateCompanionWire.CANCEL) {
                    val token = data.readStrongBinder() ?: return false
                    if (data.dataAvail() != 0) return false
                    reply.writeNoException()
                    if (code == PrivateCompanionWire.PREPARE) {
                        reply.writeInt(if (prepare(token, pid)) 1 else 0)
                    } else synchronized(sessions) {
                        preparing[token]?.takeIf { it.pid == pid }?.finish()
                    }
                    return true
                }
                val tab = PrivateCompanionWire.readTab(data) ?: return false
                val client = data.readStrongBinder() ?: return false
                if (data.dataAvail() != 0) return false
                val endpoint = open(tab, client, pid)
                reply.writeNoException()
                reply.writeStrongBinder(endpoint)
                reply.writeInt(if (endpoint?.canStartTask == true) 1 else 0)
                true
            } catch (_: RuntimeException) {
                false
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        instance = this
    }

    override fun onBind(intent: Intent?): IBinder = synchronized(sessions) {
        accepting = true
        root
    }

    override fun onUnbind(intent: Intent?): Boolean {
        clear()
        return false
    }

    override fun onDestroy() {
        clear()
        if (instance === this) instance = null
        super.onDestroy()
    }

    /** Short-lived reverse binding. READY conveys no authority. A fresh token can
     * ask to prepare, but cannot open without the trusted UI's one-use approval. */
    private inner class Preparation(
        val client: IBinder,
        val pid: Int,
        val owner: Registration,
    ) : ServiceConnection, IBinder.DeathRecipient {
        private var bound = false
        private var verifier: IBinder? = null

        fun bind(): Boolean {
            try {
                client.linkToDeath(this, 0)
                bound = bindService(Intent(this@PrivateCompanionService, PrivateCompanionVisibilityService::class.java),
                    this, Context.BIND_AUTO_CREATE)
            } catch (_: RemoteException) {
                return false
            } catch (_: RuntimeException) {
                return false
            }
            return bound
        }

        override fun onServiceConnected(name: ComponentName, service: IBinder) {
            synchronized(sessions) {
                if (preparing[client] !== this) return
                verifier = service
            }
            // Never call client code while holding the sessions lock.
            val ready = Parcel.obtain()
            val sent = try {
                ready.writeInterfaceToken(PrivateCompanionWire.CLIENT)
                client.transact(PrivateCompanionWire.READY, ready, null, IBinder.FLAG_ONEWAY)
            } catch (_: RemoteException) {
                false
            } catch (_: RuntimeException) {
                false
            } finally {
                ready.recycle()
            }
            if (!sent) finish()
        }

        fun consume(tab: PrivateCompanionTab): Boolean {
            val trusted = verifier ?: return false
            return PrivateCompanionWire.exchange(trusted, PrivateCompanionWire.VISIBILITY, PrivateCompanionWire.CONSUME,
                { data ->
                    data.writeInt(pid)
                    PrivateCompanionWire.writeTab(data, tab)
                    data.writeStrongBinder(client)
                }, { it.readInt() == 1 }) == true
        }

        override fun onServiceDisconnected(name: ComponentName) = finish()
        override fun onBindingDied(name: ComponentName) = finish()
        override fun onNullBinding(name: ComponentName) = finish()
        override fun binderDied() = finish()

        fun finish() = synchronized(sessions) {
            if (preparing[client] !== this) return@synchronized
            preparing.remove(client)
            verifier = null
            runCatching { client.unlinkToDeath(this, 0) }
            if (bound) runCatching { unbindService(this) }
            bound = false
        }
    }

    private fun prepare(client: IBinder, pid: Int): Boolean = synchronized(sessions) {
        val registered = registration ?: return false
        if (!accepting || client in preparing || preparing.values.any { it.pid == pid }) return false
        val request = Preparation(client, pid, registered)
        preparing[client] = request
        val bound = request.bind()
        if (!bound) request.finish()
        bound
    }

    private fun open(tab: PrivateCompanionTab, client: IBinder, pid: Int): Endpoint? = synchronized(sessions) {
        val registered = registration ?: return null
        val request = preparing[client]?.takeIf { it.pid == pid } ?: return null
        val admitted = try {
            accepting && registered === request.owner && client.isBinderAlive && request.consume(tab)
        } finally {
            request.finish()
        }
        if (!admitted || registration !== registered) return null
        val previous = sessions[tab.ref]
        if (previous != null && previous.lease.tab.version > tab.version) return null
        val endpoint = Endpoint(PrivateCompanionLease(Process.myUid(), tab), client, pid, registered)
        try {
            client.linkToDeath(endpoint.death, 0)
        } catch (_: RemoteException) {
            endpoint.lease.revoke()
            return null
        }
        if (!client.isBinderAlive || !endpoint.connect() || registration !== registered || !accepting || !client.isBinderAlive) {
            endpoint.revoke()
            return null
        }
        // One native visible Private page per dedicated activity; do not leave an old
        // endpoint usable after a switch, even if its explicit CLOSE was lost.
        sessions.values.filter { it.pid == pid || it.lease.tab.ref == tab.ref }.forEach { retire(it) }
        sessions[tab.ref] = endpoint
        endpoint
    }

    private fun retire(endpoint: Endpoint) = synchronized(sessions) {
        if (sessions[endpoint.lease.tab.ref] === endpoint) sessions.remove(endpoint.lease.tab.ref)
        endpoint.revoke()
    }

    private fun clear() = synchronized(sessions) {
        accepting = false
        preparing.values.toList().forEach { it.finish() }
        val active = sessions.values.toList()
        sessions.clear()
        active.forEach { it.revoke() }
    }

    private fun revokeInactive() = synchronized(sessions) {
        preparing.values.filter { it.owner !== registration }.forEach { it.finish() }
        sessions.values.filter { it.registered !== registration }.forEach { retire(it) }
    }

    private inner class Endpoint(
        val lease: PrivateCompanionLease,
        private val client: IBinder,
        val pid: Int,
        val registered: Registration,
    ) : Binder() {
        val death = IBinder.DeathRecipient { retire(this) }
        private var live: PrivateCompanionLiveSession? = null
        val canStartTask: Boolean get() = runCatching { live?.canStartTask == true }.getOrDefault(false)

        fun connect(): Boolean {
            live = runCatching {
                registered.relay.open(lease.tab) { text ->
                    synchronized(sessions) {
                        if (sessions[lease.tab.ref] === this && registered === registration && client.isBinderAlive &&
                            PrivateReply.acceptsAnswer(live, text)) {
                            lease.append(Process.myUid(), lease.tab,
                                PrivateCompanionEvent(PrivateCompanionEventKind.ANSWER, text, transient = true))
                        }
                    }
                }
            }.getOrNull()
            return live != null
        }

        private fun allowedOrigin(origin: String?): Boolean {
            val value = origin ?: return false
            val uri = webUri(value) ?: return false
            if (!uri.rawPath.isNullOrEmpty() || uri.rawQuery != null || uri.rawFragment != null || value.length > 512) return false
            val policy = policyOrigin(uri)
            if (policy != null && !rules.requestable(policy)) return false
            return runCatching { !registered.askOffForSite(value) && live?.canReadPage(value) == true }.getOrDefault(false)
        }

        fun revoke() {
            lease.revoke()
            val previous = live
            live = null
            runCatching { previous?.close() }
            try {
                client.unlinkToDeath(death, 0)
            } catch (_: NoSuchElementException) {
                // Already unlinked by client death or a previous close.
            }
        }

        override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean {
            if (code !in PrivateCompanionWire.SEND..PrivateCompanionWire.LIVE_VIEW) {
                return super.onTransact(code, data, reply, flags)
            }
            val uid = Binder.getCallingUid()
            if (reply == null || uid != Process.myUid() || Binder.getCallingPid() != pid) return false
            return try {
                data.enforceInterface(PrivateCompanionWire.TAB)
                val tab = PrivateCompanionWire.readTab(data) ?: return false
                synchronized(sessions) {
                    if (sessions[tab.ref] !== this || registered !== registration ||
                        !client.isBinderAlive || !lease.accepts(uid, tab)) return false
                    when (code) {
                        PrivateCompanionWire.SEND -> {
                            val event = PrivateCompanionWire.readEvent(data) ?: return false
                            if (data.dataAvail() != 0 || event.kind == PrivateCompanionEventKind.ANSWER) return false
                            val pageEvent = event.kind == PrivateCompanionEventKind.ASK_PAGE || event.kind == PrivateCompanionEventKind.SELECTION
                            val permitted = (!pageEvent || allowedOrigin(event.origin)) &&
                                (event.kind != PrivateCompanionEventKind.NEW_TASK || canStartTask)
                            val appended = permitted && lease.append(uid, tab, event)
                            val accepted = appended && runCatching { live?.send(event) == true }.getOrDefault(false)
                            // A relay refusal must never appear in the thread as a successful send.
                            if (appended && !accepted) retire(this)
                            reply.writeNoException()
                            reply.writeInt(if (accepted) 1 else 0)
                        }
                        PrivateCompanionWire.CLOSE -> {
                            if (data.dataAvail() != 0) return false
                            retire(this)
                            reply.writeNoException()
                        }
                        PrivateCompanionWire.SNAPSHOT, PrivateCompanionWire.LIVE_VIEW -> {
                            if (data.dataAvail() != 0) return false
                            val events = lease.snapshot(uid, tab) ?: return false
                            reply.writeNoException()
                            reply.writeInt(events.size)
                            events.forEach { PrivateCompanionWire.writeEvent(reply, it) }
                            if (code == PrivateCompanionWire.LIVE_VIEW) {
                                val pending = events.lastOrNull()?.kind in setOf(PrivateCompanionEventKind.MESSAGE,
                                    PrivateCompanionEventKind.SELECTION, PrivateCompanionEventKind.ASK_PAGE)
                                val state = PrivateReply.current(live, pending)
                                reply.writeString(state.code)
                                reply.writeInt(if (state.answersHere) 1 else 0)
                            }
                        }
                        PrivateCompanionWire.AUTHORIZE -> {
                            val origin = data.readString()
                            if (data.dataAvail() != 0) return false
                            reply.writeNoException()
                            reply.writeInt(if (allowedOrigin(origin)) 1 else 0)
                        }
                    }
                    true
                }
            } catch (_: RuntimeException) {
                false
            }
        }
    }

    private class Registration(val relay: PrivateCompanionRelay, val askOffForSite: (String) -> Boolean)

    companion object {
        @Volatile private var registration: Registration? = null
        @Volatile private var instance: PrivateCompanionService? = null
        private val registrationLock = Any()

        /** A39 or a synthetic fixture installs an authenticated, live-only relay in the main process. */
        @JvmStatic
        @JvmOverloads
        fun installRelay(context: Context, relay: PrivateCompanionRelay, askOffForSite: (String) -> Boolean = { false }): AutoCloseable {
            require(Build.VERSION.SDK_INT >= Build.VERSION_CODES.P && Application.getProcessName() == context.packageName)
            val installed = Registration(relay, askOffForSite)
            synchronized(registrationLock) { registration = installed }
            instance?.revokeInactive()
            return AutoCloseable {
                synchronized(registrationLock) {
                    if (registration === installed) registration = null
                }
                instance?.revokeInactive()
            }
        }

        internal fun stopAll() { instance?.clear() }
    }
}
