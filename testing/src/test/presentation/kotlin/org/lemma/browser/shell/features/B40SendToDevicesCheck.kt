// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.features

object B40SendToDevicesCheck {
    private val phone = BrowserHandoffDevice("fixture-phone", "Fixture phone")
    private val tablet = BrowserHandoffDevice("fixture-tablet", "Fixture tablet")

    @JvmStatic
    fun main(args: Array<String>) {
        undoBeforeTheDeadlinePreventsDelivery()
        dispatchUsesTheOriginalDeviceExactlyOnce()
        qrDependsOnTheApprovedCapability()
        failedSendCanBeRetried()
        println("Send-to-devices selection, five-second Undo, delivery, QR and retry checks passed")
    }

    private fun undoBeforeTheDeadlinePreventsDelivery() {
        val state = SendToDevicesState(listOf(phone, tablet), qrAvailable = false)
        state.select("missing-device")
        check(state.selectedId == null && !state.canSend)
        state.select(tablet.id)
        val send = checkNotNull(state.scheduleSend(nowMillis = 100))
        check(send.device == tablet && send.deadlineMillis == 5_100L)
        check(state.phase == SendToDevicesState.Phase.WAITING_TO_SEND && !state.canChoose)
        state.select(phone.id)
        check(send.device == tablet && state.selectedId == tablet.id)
        check(state.scheduleSend(nowMillis = 101) == null)
        check(!state.beginDelivery(send, nowMillis = 5_099))
        check(state.undoSend(send, nowMillis = 5_099))
        check(!state.undoSend(send, nowMillis = 5_099))
        check(!state.beginDelivery(send, nowMillis = 5_100))
        check(!state.finishDelivery(send, accepted = true))
        check(state.phase == SendToDevicesState.Phase.CHOOSING && state.canSend)
    }

    private fun dispatchUsesTheOriginalDeviceExactlyOnce() {
        val state = SendToDevicesState(listOf(phone, tablet), qrAvailable = false)
        state.select(tablet.id)
        val send = checkNotNull(state.scheduleSend(nowMillis = 0))
        val attempts = mutableListOf<BrowserHandoffDevice>()
        fun deliver(nowMillis: Long) {
            if (state.beginDelivery(send, nowMillis)) attempts.add(send.device)
        }

        deliver(nowMillis = 4_999)
        check(attempts.isEmpty())
        check(!state.undoSend(send, nowMillis = 5_000))
        deliver(nowMillis = 5_000)
        deliver(nowMillis = 5_001)
        check(attempts == listOf(tablet))
        check(state.phase == SendToDevicesState.Phase.SENDING && !state.canSend)
        check(!state.undoSend(send, nowMillis = 5_001))
        check(state.finishDelivery(send, accepted = true))
        check(state.phase == SendToDevicesState.Phase.SENT && !state.canSend)
        check(!state.finishDelivery(send, accepted = true))
    }

    private fun qrDependsOnTheApprovedCapability() {
        for (qr in listOf(false, true)) {
            val empty = SendToDevicesState(emptyList(), qrAvailable = qr)
            check(empty.phase == SendToDevicesState.Phase.CHOOSING)
            check(!empty.canSend && empty.canShowQr == qr)

            val available = SendToDevicesState(listOf(phone), qrAvailable = qr)
            check(available.canShowQr == qr)
            val send = checkNotNull(available.scheduleSend(nowMillis = 0))
            check(!available.canShowQr)
            check(available.undoSend(send, nowMillis = 1))
            check(available.canShowQr == qr)
        }
    }

    private fun failedSendCanBeRetried() {
        val state = SendToDevicesState(listOf(phone, phone.copy(name = "Duplicate"), tablet.copy(id = "")), qrAvailable = true)
        check(state.devices == listOf(phone) && state.selectedId == phone.id)
        val first = checkNotNull(state.scheduleSend(nowMillis = 0))
        check(state.beginDelivery(first, nowMillis = 5_000))
        check(state.finishDelivery(first, accepted = false))
        check(state.phase == SendToDevicesState.Phase.SEND_FAILED && state.canShowQr && state.canSend)

        val retry = checkNotNull(state.scheduleSend(nowMillis = 10_000))
        check(retry.device == phone && retry.deadlineMillis == 15_000L)
        check(!state.beginDelivery(first, nowMillis = 15_000))
        check(!state.undoSend(first, nowMillis = 10_001))
        check(!state.finishDelivery(first, accepted = true))
        check(!state.beginDelivery(retry, nowMillis = 14_999))
        check(state.beginDelivery(retry, nowMillis = 15_000))
        check(state.finishDelivery(retry, accepted = true))
    }
}
