// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.lookups

internal object LensUploadPermitCheck {
    fun run() {
        val jpeg = ByteArray(LensUploadPermit.PAGE_BYTES + 7) { (it % 251).toByte() }
        var granted = false
        val permit = LensUploadPermit(jpeg) { granted }
        check(!permit.prepare() && permit.next(0) == null && !permit.release())
        granted = true
        check(permit.prepare() && !permit.prepare())
        check(permit.next(3) == null && !permit.release())
        val first = checkNotNull(permit.next(0))
        check(first.contentEquals(jpeg.copyOfRange(0, LensUploadPermit.PAGE_BYTES)))
        check(permit.next(0) == null && !permit.release())
        check(checkNotNull(permit.next(first.size)).contentEquals(jpeg.copyOfRange(first.size, jpeg.size)))
        check(permit.next(jpeg.size) == null)
        granted = false
        check(!permit.release()) { "BF3 must check the current owner policy after local staging" }
        granted = true
        check(!permit.release()) { "Retrying a failed POST needs a new tap" }
        permit.close()
        check(!permit.permits())

        val once = LensUploadPermit(byteArrayOf(1, 2, 3, 4)) { granted }
        check(once.prepare() && once.next(0) != null && once.release() && !once.release())
        once.close()
        lateinit var stopped: LensUploadPermit
        var beforeVote: () -> Unit = {}
        stopped = LensUploadPermit(jpeg.copyOf(4)) { beforeVote(); true }
        check(stopped.prepare() && stopped.next(0) != null)
        beforeVote = stopped::close
        check(!stopped.release()) { "Stop during the live vote cannot release the staged JPEG" }
        check(LensUploadPermit.receipt("https://lens.google.com/search?p=fixture") != null)
        check(LensUploadPermit.receipt("https://www.google.com/search?udm=26") != null)
        check(LensUploadPermit.receipt("https://lens.google.com/v3/upload") == null)
        check(LensUploadPermit.receipt("https://images.example.com/search") == null)
    }
}
