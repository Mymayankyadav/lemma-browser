// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.features

import java.util.concurrent.CompletableFuture

object B40SendToDevicesCheck {
    private val phone = BrowserHandoffDevice("fixture-phone", "Fixture phone")
    private val tablet = BrowserHandoffDevice("fixture-tablet", "Fixture tablet")

    @JvmStatic fun main(args: Array<String>) {
        selectionBindsTheDeliveryAndUndo()
        qrDependsOnTheApprovedCapability()
        failedSendCanBeRetried()
        println("Send-to-devices selection, QR availability, retry and undo checks passed")
    }

    private fun selectionBindsTheDeliveryAndUndo() {
        val state = SendToDevicesState(qrAvailable = false)
        val recall = BrowserTabDelivery { CompletableFuture.completedFuture(true) }

        check(state.phase == SendToDevicesState.Phase.LOADING)
        check(!state.canSend && !state.canShowQr)
        state.loadFinished(listOf(phone, tablet))
        state.select("missing-device")
        check(state.selectedId == null && !state.canSend)

        state.select(tablet.id)
        check(state.canSend)
        check(state.beginSend() == tablet)
        check(state.phase == SendToDevicesState.Phase.SENDING && !state.canChoose)
        state.select(phone.id)
        check(state.beginSend() == null) { "A duplicate Send may dispatch only once" }
        check(state.takeUndo() == null)

        check(state.sendFinished(recall) == tablet) { "The receipt must belong to the originally selected device" }
        check(state.phase == SendToDevicesState.Phase.SENT && !state.canSend)
        check(state.sendFinished(recall) == null)
        check(state.takeUndo() === recall)
        check(state.takeUndo() == null) { "Undo can consume the receipt once" }
    }

    private fun qrDependsOnTheApprovedCapability() {
        for (qr in listOf(false, true)) {
            val empty = SendToDevicesState(qrAvailable = qr)
            empty.loadFinished(emptyList())
            check(empty.phase == SendToDevicesState.Phase.CHOOSING)
            check(!empty.canSend && empty.canShowQr == qr)

            val unavailable = SendToDevicesState(qrAvailable = qr)
            unavailable.loadFinished(null)
            check(unavailable.phase == SendToDevicesState.Phase.LOAD_FAILED)
            check(!unavailable.canSend && unavailable.canShowQr == qr)
        }
    }

    private fun failedSendCanBeRetried() {
        val state = SendToDevicesState(qrAvailable = true)
        state.loadFinished(listOf(phone, phone.copy(name = "Duplicate"), tablet.copy(id = "")))
        check(state.devices == listOf(phone) && state.selectedId == phone.id)
        check(state.beginSend() == phone && !state.canShowQr)

        check(state.sendFinished(null) == null)
        check(state.phase == SendToDevicesState.Phase.SEND_FAILED)
        check(state.canShowQr && state.canSend)
        check(state.takeUndo() == null)

        check(state.beginSend() == phone)
        val recall = BrowserTabDelivery { CompletableFuture.completedFuture(true) }
        check(state.sendFinished(recall) == phone)
        check(!state.canShowQr && state.takeUndo() === recall)
    }
}
