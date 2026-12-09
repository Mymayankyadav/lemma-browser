// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.features

/** A destination from the owner's Lemma device list. */
data class BrowserHandoffDevice(
    val id: String,
    val name: String,
    val detail: String? = null,
    val hasWaitingDriveRequest: Boolean = false,
)

internal class SendToDevicesState(
    suppliedDevices: List<BrowserHandoffDevice>,
    val qrAvailable: Boolean,
) {
    enum class Phase { CHOOSING, WAITING_TO_SEND, SENDING, SEND_FAILED, SENT }
    class ScheduledSend(val device: BrowserHandoffDevice, val deadlineMillis: Long)

    val devices = suppliedDevices.filter { it.id.isNotBlank() && it.name.isNotBlank() }
        .distinctBy(BrowserHandoffDevice::id)
    var phase = Phase.CHOOSING
        private set
    var selectedId: String? = devices.singleOrNull()?.id
        private set
    private var scheduled: ScheduledSend? = null

    val canChoose: Boolean get() = phase == Phase.CHOOSING || phase == Phase.SEND_FAILED
    val canSend: Boolean get() = canChoose && selectedId != null
    val canShowQr: Boolean get() = qrAvailable && canChoose

    fun select(id: String) {
        if (!canChoose || devices.none { it.id == id }) return
        if (selectedId != id && phase == Phase.SEND_FAILED) phase = Phase.CHOOSING
        selectedId = id
    }

    fun scheduleSend(nowMillis: Long): ScheduledSend? {
        if (!canSend) return null
        val device = devices.first { it.id == selectedId }
        phase = Phase.WAITING_TO_SEND
        return ScheduledSend(device, nowMillis + SEND_DELAY_MILLIS).also { scheduled = it }
    }

    fun undoSend(send: ScheduledSend, nowMillis: Long): Boolean {
        if (scheduled !== send || phase != Phase.WAITING_TO_SEND || nowMillis >= send.deadlineMillis) return false
        scheduled = null
        phase = Phase.CHOOSING
        return true
    }

    fun beginDelivery(send: ScheduledSend, nowMillis: Long): Boolean {
        if (scheduled !== send || phase != Phase.WAITING_TO_SEND || nowMillis < send.deadlineMillis) return false
        phase = Phase.SENDING
        return true
    }

    fun finishDelivery(send: ScheduledSend, accepted: Boolean): Boolean {
        if (scheduled !== send || phase != Phase.SENDING) return false
        scheduled = null
        phase = if (accepted) Phase.SENT else Phase.SEND_FAILED
        return true
    }

    private companion object {
        const val SEND_DELAY_MILLIS = 5_000L
    }
}
