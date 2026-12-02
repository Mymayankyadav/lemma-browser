// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.core

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.content.pm.ApplicationInfo
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.Message
import android.os.Messenger
import android.os.RemoteException

internal object LookupPrototypeProtocol {
    const val PROCESS = ":lemma_lookup"
    const val ACTION = "org.lemma.browser.core.BIND_LOOKUP_FIXTURE"
    const val OPEN = 1
    const val FOLLOW = 2
    const val CLOSE = 3
    const val TITLE = 4
    const val PROFILE_ID = "profileId"
    const val DOCUMENT = "document"
    const val MARKER = "marker"
    const val ORIGIN = "http://127.0.0.1:8765/b6/"
    const val CONTROL_TARGET = ORIGIN + "control"
    val documents = setOf(
        ORIGIN + "read", ORIGIN + "seed-alpha", ORIGIN + "seed-beta", ORIGIN + "social",
        "http://localhost:8765/b6/social-reachable",
    )
    val markers = setOf(
        "B6:none", "B6:alpha", "B6:beta", "B6:unexpected",
        "B6:seeded-alpha", "B6:seeded-beta", "B6:social-allowed", "B6:social-blocked",
        "B6:social-reachable", "B6:control-alpha", "B6:control-beta", "B6:control-none",
    )

    fun available(context: Context) =
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q &&
            context.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE != 0
}

internal class LookupPrototypeHost(
    private val context: Context,
    private val gate: LookupPrototypeGate?,
) {
    private val leases = mutableSetOf<LookupPrototypeLease>()
    private var controlling: LookupPrototypeLease? = null
    private var stopped = false

    fun open(profileId: String, uri: String, onTitle: (String) -> Unit): LookupPrototypeSession {
        BrowserRuntime.requireUiThread()
        val profile = BrowserProfile.lookup(profileId)
        if (!allows()) {
            stop()
            error("Lookup prototype is unavailable")
        }
        check(LookupPrototypeProtocol.available(context)) { "Lookup prototype is unavailable" }
        require(uri in LookupPrototypeProtocol.documents) { "Expected a synthetic lookup fixture" }
        val lease = LookupPrototypeLease(context, this, profile.id, uri, onTitle)
        leases.add(lease)
        try {
            lease.bind()
        } catch (failure: Exception) {
            lease.close()
            throw failure
        }
        return lease
    }

    fun allows(): Boolean = !stopped && gate?.allows() == true

    fun claimControl(lease: LookupPrototypeLease): Boolean {
        if (controlling != null) return false
        controlling = lease
        return true
    }

    fun releaseControl(lease: LookupPrototypeLease) {
        if (controlling === lease) controlling = null
    }

    fun remove(lease: LookupPrototypeLease) {
        releaseControl(lease)
        leases.remove(lease)
    }

    fun stop() {
        BrowserRuntime.requireUiThread()
        stopped = true
        leases.toList().forEach { it.close() }
    }
}

internal class LookupPrototypeLease(
    private val context: Context,
    private val host: LookupPrototypeHost,
    private val profileId: String,
    private val document: String,
    private val onTitle: (String) -> Unit,
) : LookupPrototypeSession, ServiceConnection {
    private var bound = false
    private var closed = false
    private var peer: Messenger? = null
    private var control: Control? = null
    private val endpoint = Messenger(Handler(Looper.getMainLooper()) { message ->
        if (!closed && message.what == LookupPrototypeProtocol.TITLE) {
            if (!host.allows()) {
                host.stop()
            } else {
                message.data.getString(LookupPrototypeProtocol.MARKER)
                    ?.takeIf { it in LookupPrototypeProtocol.markers }
                    ?.let(onTitle)
            }
        }
        true
    })

    fun bind() {
        val intent = Intent(LookupPrototypeProtocol.ACTION).setClassName(
            context, "org.lemma.browser.core.LookupPrototypeService",
        )
        bound = context.bindService(intent, this, Context.BIND_AUTO_CREATE)
        check(bound) { "Could not bind lookup prototype" }
    }

    override fun onServiceConnected(name: ComponentName, binder: IBinder) {
        if (closed) return
        if (!host.allows()) {
            host.stop()
            return
        }
        peer = Messenger(binder)
        val data = Bundle().apply {
            putString(LookupPrototypeProtocol.PROFILE_ID, profileId)
            putString(LookupPrototypeProtocol.DOCUMENT, document)
        }
        if (!send(LookupPrototypeProtocol.OPEN, data)) close()
    }

    override fun onServiceDisconnected(name: ComponentName) = close()
    override fun onBindingDied(name: ComponentName) = close()
    override fun onNullBinding(name: ComponentName) = close()

    override fun attachSyntheticControl(gate: LookupPrototypeGate): LookupPrototypeControl? {
        BrowserRuntime.requireUiThread()
        if (closed) return null
        if (!host.allows()) {
            host.stop()
            return null
        }
        if (!gate.allows() || !host.claimControl(this)) return null
        return Control(gate).also { control = it }
    }

    override fun close() {
        BrowserRuntime.requireUiThread()
        if (closed) return
        closed = true
        control = null
        host.remove(this)
        send(LookupPrototypeProtocol.CLOSE)
        peer = null
        if (bound) {
            bound = false
            context.unbindService(this)
        }
    }

    private inner class Control(private val attachmentGate: LookupPrototypeGate) : LookupPrototypeControl {
        override fun followSyntheticTarget(): Boolean {
            BrowserRuntime.requireUiThread()
            if (control !== this) return false
            if (!host.allows()) {
                host.stop()
                return false
            }
            if (!attachmentGate.allows()) {
                close()
                return false
            }
            val accepted = send(LookupPrototypeProtocol.FOLLOW)
            if (!accepted && peer != null) this@LookupPrototypeLease.close()
            return accepted
        }

        override fun close() {
            BrowserRuntime.requireUiThread()
            if (control === this) {
                control = null
                host.releaseControl(this@LookupPrototypeLease)
            }
        }
    }

    private fun send(what: Int, data: Bundle? = null): Boolean {
        val destination = peer ?: return false
        val message = Message.obtain(null, what).apply {
            replyTo = endpoint
            if (data != null) setData(data)
        }
        return try {
            destination.send(message)
            true
        } catch (_: RemoteException) {
            false
        }
    }
}
