// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.features

import java.util.concurrent.CompletionStage

/** A destination from the owner's Lemma device list. */
data class BrowserHandoffDevice(
    val id: String,
    val name: String,
    val detail: String? = null,
    val hasWaitingDriveRequest: Boolean = false,
)

/** A confirmed delivery that the device transport can recall. */
fun interface BrowserTabDelivery {
    /** Resolves to false if the delivery can no longer be recalled. */
    fun undo(): CompletionStage<Boolean>
}

/** The signed-in host provides discovery and the existing cross-device delivery path. */
interface BrowserDeviceHandoff {
    fun devices(): CompletionStage<List<BrowserHandoffDevice>>

    /** Resolve after the transport accepts the tab for this device, with its recall operation. */
    fun send(deviceId: String, address: String): CompletionStage<BrowserTabDelivery>
}

internal class SendToDevicesState(val qrAvailable: Boolean) {
    enum class Phase { LOADING, LOAD_FAILED, CHOOSING, SENDING, SEND_FAILED, SENT }

    var phase = Phase.LOADING
        private set
    var devices = emptyList<BrowserHandoffDevice>()
        private set
    var selectedId: String? = null
        private set
    private var delivery: BrowserTabDelivery? = null

    val canChoose: Boolean get() = phase == Phase.CHOOSING || phase == Phase.SEND_FAILED
    val canSend: Boolean get() = canChoose && selectedId != null
    val canShowQr: Boolean get() = qrAvailable && phase != Phase.SENDING && phase != Phase.SENT

    fun loadFinished(available: List<BrowserHandoffDevice>?) {
        if (phase != Phase.LOADING) return
        devices = available.orEmpty().filter { it.id.isNotBlank() && it.name.isNotBlank() }
            .distinctBy(BrowserHandoffDevice::id)
        selectedId = devices.singleOrNull()?.id
        phase = if (available == null) Phase.LOAD_FAILED else Phase.CHOOSING
    }

    fun select(id: String) {
        if (!canChoose || devices.none { it.id == id }) return
        if (selectedId != id && phase == Phase.SEND_FAILED) phase = Phase.CHOOSING
        selectedId = id
    }

    fun beginSend(): BrowserHandoffDevice? {
        if (!canSend) return null
        val device = devices.first { it.id == selectedId }
        phase = Phase.SENDING
        return device
    }

    fun sendFinished(confirmed: BrowserTabDelivery?): BrowserHandoffDevice? {
        if (phase != Phase.SENDING) return null
        delivery = confirmed
        phase = if (confirmed == null) Phase.SEND_FAILED else Phase.SENT
        return if (confirmed == null) null else devices.first { it.id == selectedId }
    }

    fun takeUndo(): BrowserTabDelivery? = delivery.also { delivery = null }
}
