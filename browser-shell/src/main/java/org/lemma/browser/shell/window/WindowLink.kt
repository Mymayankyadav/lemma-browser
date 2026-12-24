// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.window

import android.app.ActivityManager
import android.app.Service
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.Binder
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.Parcel
import android.os.Process
import android.os.RemoteException

private const val ENDPOINT = "org.lemma.browser.shell.window.Endpoint"
private const val SESSION = "org.lemma.browser.shell.window.Session"
private const val CALLBACK = "org.lemma.browser.shell.window.Callback"
private const val HELLO = IBinder.FIRST_CALL_TRANSACTION
private const val EVENT = IBinder.FIRST_CALL_TRANSACTION
private const val SHOW = IBinder.FIRST_CALL_TRANSACTION + 1
private const val CLOSE = IBinder.FIRST_CALL_TRANSACTION + 2
private const val TITLES = IBinder.FIRST_CALL_TRANSACTION + 3
private const val GONE = IBinder.FIRST_CALL_TRANSACTION
private const val TABS = IBinder.FIRST_CALL_TRANSACTION + 1

/** What the window in front tells the hidden one about itself. */
internal enum class WindowEvent { IN_FRONT, SWITCHING, SWITCH_FAILED, LEFT, LOCK_NOW }

/** The hidden window's side of the link. */
internal interface LinkedWindow {
    /** On a Binder thread, in the order the other window sent them. LEFT also stands for a broken link. */
    fun otherWindow(event: WindowEvent) = Unit

    /** On the UI thread. */
    fun show(request: ShowRequest)

    /** On the UI thread. Works while the tabs are locked: a tile can always be closed. */
    fun close(tab: SharedTabKey)

    /** On the UI thread. [titles] is what the other window asked for; a locked window refuses it here. */
    fun sharedTabs(titles: Boolean): SharedTabs
}

/**
 * B60: the window behind serves the window in front, in both directions. Each process has one endpoint, which only
 * the other window's process can open; it hands out one session at a time, and the session ends with its process.
 */
internal object WindowLinkHub {
    private val main = Handler(Looper.getMainLooper())
    private var window: LinkedWindow? = null
    private var session: Session? = null

    @Synchronized
    fun attach(next: LinkedWindow) {
        session?.unwatch()
        session = null
        window = next
    }

    @Synchronized
    fun detach(old: LinkedWindow) {
        if (window !== old) return
        window = null
        session?.end()
        session = null
    }

    /** The tabs, their titles or the lock changed. UI thread; the other window hears it in this same turn. */
    fun changed() {
        val current = synchronized(this) { session } ?: return
        current.publish()
    }

    @Synchronized
    private fun open(callback: IBinder): Session? {
        val owner = window ?: return null
        val next = Session(owner, callback)
        if (!next.watch()) return null
        // A newer session of the same process replaces the old one. It has not left.
        session?.unwatch()
        session = next
        main.post { inUse(next) { next.publish() } }
        return next
    }

    /** Runs [action] only for the session in use; a late call from an old one changes nothing. */
    @Synchronized
    private fun inUse(candidate: Session, action: () -> Unit): Boolean {
        if (session !== candidate) return false
        action()
        return true
    }

    @Synchronized
    private fun lost(old: Session) {
        if (session !== old) return
        session = null
        old.unwatch()
        old.titles = false
        old.owner.otherWindow(WindowEvent.LEFT)
    }

    /** The other window let go of this process, whatever it said before. */
    @Synchronized
    fun unbound() {
        session?.let(::lost)
    }

    /** Created with the first bind in this process; holds no window and no tab. */
    fun endpoint(context: Context): IBinder = Endpoint(context.applicationContext)

    private class Endpoint(private val context: Context) : Binder() {
        override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean {
            if (code != HELLO) return super.onTransact(code, data, reply, flags)
            if (reply == null || !isOtherWindow(Binder.getCallingUid(), Binder.getCallingPid())) return false
            return try {
                data.enforceInterface(ENDPOINT)
                val callback = data.readStrongBinder() ?: return false
                if (data.dataAvail() != 0) return false
                val opened = open(callback)
                reply.writeNoException()
                reply.writeStrongBinder(opened)
                true
            } catch (_: RuntimeException) {
                false
            }
        }

        private fun isOtherWindow(uid: Int, pid: Int): Boolean {
            if (uid != Process.myUid() || pid == Process.myPid()) return false
            val application = context.applicationInfo.processName
            val processes = context.getSystemService(ActivityManager::class.java)?.runningAppProcesses.orEmpty()
            val own = processes.firstOrNull { it.pid == Process.myPid() }?.processName ?: return false
            val other = if (own == application) "$application:lemma_private" else application
            return processes.any { it.pid == pid && it.processName == other }
        }
    }

    /** A capability: only the process that said hello holds it. */
    private class Session(val owner: LinkedWindow, private val callback: IBinder) : Binder(), IBinder.DeathRecipient {
        /** The other window holds a protected list open. Withdrawn at once, before any queued work of this window. */
        @Volatile var titles = false
        private var last: SharedTabs? = null

        fun publish() {
            val next = owner.sharedTabs(titles).let { if (titles) it else it.withoutTitles() }
            if (next.sameAs(last)) return
            last = next
            send(callback, next)
        }

        fun watch(): Boolean = try {
            callback.linkToDeath(this, 0)
            true
        } catch (_: RemoteException) {
            false
        }

        fun unwatch() { runCatching { callback.unlinkToDeath(this, 0) } }

        /** This window closed. The other one is told at once, not when its next request fails. */
        fun end() {
            unwatch()
            post(callback, CALLBACK, GONE) { }
        }

        override fun binderDied() = lost(this)

        override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean {
            if (code !in EVENT..TITLES) return super.onTransact(code, data, reply, flags)
            if (Binder.getCallingUid() != Process.myUid()) return false
            return try {
                data.enforceInterface(SESSION)
                when (code) {
                    EVENT -> {
                        val event = WindowEvent.entries.getOrNull(data.readInt()) ?: return false
                        if (data.dataAvail() != 0) return false
                        if (event == WindowEvent.LEFT || event == WindowEvent.LOCK_NOW) titles = false
                        inUse(this) { owner.otherWindow(event) }
                    }
                    SHOW -> {
                        val request = data.readShowRequest() ?: return false
                        if (data.dataAvail() != 0) return false
                        main.post { inUse(this) { owner.show(request) } }
                    }
                    CLOSE -> {
                        val tab = data.readTabKey() ?: return false
                        if (data.dataAvail() != 0) return false
                        main.post { inUse(this) { owner.close(tab) } }
                    }
                    TITLES -> {
                        val wanted = data.readInt().takeIf { it in 0..1 } ?: return false
                        if (data.dataAvail() != 0) return false
                        titles = wanted == 1
                        main.post { inUse(this) { publish() } }
                    }
                }
                true
            } catch (_: RuntimeException) {
                false
            }
        }
    }

    internal fun hello(endpoint: IBinder, callback: IBinder): IBinder? {
        val data = Parcel.obtain()
        val reply = Parcel.obtain()
        return try {
            data.writeInterfaceToken(ENDPOINT)
            data.writeStrongBinder(callback)
            if (!endpoint.transact(HELLO, data, reply, 0)) return null
            reply.readException()
            reply.readStrongBinder()
        } catch (_: RemoteException) {
            null
        } catch (_: RuntimeException) {
            null
        } finally {
            data.recycle()
            reply.recycle()
        }
    }

    /** One way, so that a busy window can never hold up the one in front. Android keeps the order per session. */
    internal fun send(session: IBinder, event: WindowEvent) = post(session, SESSION, EVENT) { writeInt(event.ordinal) }

    internal fun send(session: IBinder, request: ShowRequest) = post(session, SESSION, SHOW) { writeShowRequest(request) }

    internal fun close(session: IBinder, tab: SharedTabKey) = post(session, SESSION, CLOSE) { writeTabKey(tab) }

    internal fun titles(session: IBinder, wanted: Boolean) =
        post(session, SESSION, TITLES) { writeInt(if (wanted) 1 else 0) }

    /** The only Parcel that can hold a Private title: one live message between Lemma's own two windows. */
    private fun send(callback: IBinder, tabs: SharedTabs) = post(callback, CALLBACK, TABS) { writeSharedTabs(tabs) }

    private fun post(target: IBinder, descriptor: String, code: Int, write: Parcel.() -> Unit): Boolean {
        val data = Parcel.obtain()
        return try {
            data.writeInterfaceToken(descriptor)
            data.write()
            target.transact(code, data, null, IBinder.FLAG_ONEWAY)
        } catch (_: RemoteException) {
            false
        } finally {
            data.recycle()
        }
    }
}

/** Never exported. Android decides the process from the manifest, not from the caller. */
abstract class WindowLinkService internal constructor() : Service() {
    override fun onBind(intent: Intent?): IBinder = WindowLinkHub.endpoint(this)

    override fun onUnbind(intent: Intent?): Boolean {
        WindowLinkHub.unbound()
        return false
    }
}

/** In the application's own process; used by the Private window while it is on screen. */
class PersonalWindowLinkService : WindowLinkService()

/** In `:lemma_private`; used by the Personal window while it is on screen. */
class PrivateWindowLinkService : WindowLinkService()

/** The side of the window in front. UI thread only. */
internal class WindowLinkClient(
    private val context: Context,
    private val service: Class<out WindowLinkService>,
    private val process: String,
    private val listener: Listener,
) {
    interface Listener {
        fun linked()
        /** Also when there is no other window, so nothing was linked. */
        fun unlinked()
        fun received(tabs: SharedTabs)
    }

    private var link: Link? = null

    /** There is another window, or this one is still asking. */
    val mayBeOpen: Boolean get() = link != null

    /** Never starts the other process: a window that does not exist has nothing to say. */
    fun start() {
        if (link != null) return
        if (!OneWindow.processRuns(context, process)) {
            listener.unlinked()
            return
        }
        val next = Link()
        link = next
        val bound = try {
            context.bindService(Intent(context, service), next, Context.BIND_AUTO_CREATE or Context.BIND_NOT_PERCEPTIBLE)
        } catch (_: SecurityException) {
            false
        }
        if (!bound) next.end()
    }

    fun stop() {
        link?.close()
        link = null
    }

    fun send(event: WindowEvent): Boolean = link?.session?.let { WindowLinkHub.send(it, event) } == true

    fun send(request: ShowRequest): Boolean = link?.session?.let { WindowLinkHub.send(it, request) } == true

    fun close(tab: SharedTabKey): Boolean = link?.session?.let { WindowLinkHub.close(it, tab) } == true

    fun titles(wanted: Boolean): Boolean = link?.session?.let { WindowLinkHub.titles(it, wanted) } == true

    private inner class Link : ServiceConnection, IBinder.DeathRecipient {
        private val main = Handler(Looper.getMainLooper())
        private val callback = object : Binder() {
            override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean {
                if (code != GONE && code != TABS) return super.onTransact(code, data, reply, flags)
                if (Binder.getCallingUid() != Process.myUid()) return false
                return try {
                    data.enforceInterface(CALLBACK)
                    val tabs = if (code == TABS) data.readSharedTabs() ?: return false else null
                    if (data.dataAvail() != 0) return false
                    if (tabs == null) main.postAtFrontOfQueue(::end) else {
                        newest = tabs
                        // Titles wait their turn. Their end does not, and nothing older can follow it.
                        if (tabs.named) main.post(::deliver) else main.postAtFrontOfQueue(::deliver)
                    }
                    true
                } catch (_: RuntimeException) {
                    false
                }
            }
        }
        var session: IBinder? = null
            private set
        @Volatile private var newest: SharedTabs? = null

        private fun deliver() {
            val tabs = newest ?: return
            newest = null
            if (link === this && session != null) listener.received(tabs)
        }

        override fun onServiceConnected(name: ComponentName?, endpoint: IBinder) {
            if (link !== this) return
            val opened = WindowLinkHub.hello(endpoint, callback)
            val watched = opened != null && try {
                opened.linkToDeath(this, 0)
                true
            } catch (_: RemoteException) {
                false
            }
            if (!watched) {
                end()
                return
            }
            session = opened
            listener.linked()
        }

        override fun binderDied() { main.postAtFrontOfQueue(::end) }

        // Android would start the service again. The window it belonged to is gone.
        override fun onServiceDisconnected(name: ComponentName?) = end()
        override fun onBindingDied(name: ComponentName?) = end()
        override fun onNullBinding(name: ComponentName?) = end()

        fun close() {
            session?.let { runCatching { it.unlinkToDeath(this, 0) } }
            session = null
            newest = null
            runCatching { context.unbindService(this) }
        }

        fun end() {
            if (link !== this) return
            stop()
            listener.unlinked()
        }
    }
}
