// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.guard.fixture

import java.net.InetSocketAddress
import java.net.Socket
import java.net.URI

internal object LoopbackFixtureCheck {
    @JvmStatic
    fun main(args: Array<String>) {
        incompleteClientsDoNotBlockOtherRequests()
        idleTimeoutDoesNotStopTheFixture()
        println("Guard loopback fixture checks passed")
    }

    fun incompleteClientsDoNotBlockOtherRequests() {
        LoopbackFixture().use { fixture ->
            connect(fixture).use { idle ->
                connect(fixture).use { partial ->
                    partial.send("POST /owner-submit HTTP/1.1\r\nHost: 127.0.0.1\r\nContent-Length: 0\r\n")
                    checkOwnerResponse(requestOwner(fixture))
                    check(fixture.ownerSubmission.isEmpty()) { "Incomplete headers recorded a submission" }

                    // Both earlier sockets must still be usable after the separate request got a response.
                    idle.send(OWNER_REQUEST)
                    partial.send("\r\n")
                    checkOwnerResponse(idle.response())
                    check(partial.response().startsWith("HTTP/1.1 200 OK\r\n"))
                    check(fixture.ownerSubmission.poll() == "POST /owner-submit")
                }
            }
        }
    }

    fun idleTimeoutDoesNotStopTheFixture() {
        LoopbackFixture().use { fixture ->
            connect(fixture).use { idle ->
                check(idle.getInputStream().read() == -1) { "Idle connection did not close" }
            }
            checkOwnerResponse(requestOwner(fixture))
        }
    }

    private fun connect(fixture: LoopbackFixture) = Socket().apply {
        soTimeout = 6_000
        connect(InetSocketAddress("127.0.0.1", URI(fixture.origin).port), 2_000)
    }

    private fun requestOwner(fixture: LoopbackFixture) = connect(fixture).use { socket ->
        socket.send(OWNER_REQUEST)
        socket.response()
    }

    private fun Socket.send(request: String) {
        getOutputStream().write(request.toByteArray())
    }

    private fun Socket.response() = getInputStream().reader().readText()

    private fun checkOwnerResponse(response: String) {
        check(response.startsWith("HTTP/1.1 200 OK\r\n") && "Owner guard fixture" in response) {
            "The fixture did not serve the owner document"
        }
    }

    private const val OWNER_REQUEST = "GET /owner HTTP/1.1\r\nHost: 127.0.0.1\r\n\r\n"
}
