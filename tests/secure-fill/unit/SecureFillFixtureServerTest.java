// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.securefill;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import java.io.IOException;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.junit.Test;

public final class SecureFillFixtureServerTest {
    private static final String HTML = "<title>Secure-fill fixture</title>";
    private static final String RECEIPT = "/code-consumed-receipt?ok=true";
    private static final String PASSWORD_CHANGE = "/wait-for-password-change";

    @Test
    public void idleAndPartialClientsDoNotDelayACompleteReceipt() throws Exception {
        var routes = new ConcurrentLinkedQueue<String>();
        try (var server = new SecureFillFixtureServer(HTML.getBytes(StandardCharsets.UTF_8), routes::add);
                var idle = connect(server);
                var partial = connect(server)) {
            send(partial, request(PASSWORD_CHANGE));
            try (var completed = connect(server)) {
                send(completed, request(RECEIPT) + "\r\n");
                assertResponse(completed);
            }
            assertEquals(List.of(RECEIPT), List.copyOf(routes));

            send(partial, "\r\n");
            assertResponse(partial);
            send(idle, request("/") + "\r\n");
            assertResponse(idle);
            assertEquals(List.of(RECEIPT, PASSWORD_CHANGE, "/"), List.copyOf(routes));
        }
    }

    @Test
    public void closingSettlesAnAcceptedConnectionWaitingInTheHandler() throws Exception {
        var entered = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var exited = new CountDownLatch(1);
        try (var server = new SecureFillFixtureServer(HTML.getBytes(StandardCharsets.UTF_8), route -> {
            entered.countDown();
            try {
                release.await();
            } finally {
                exited.countDown();
            }
        }); var pending = connect(server)) {
            send(pending, request(PASSWORD_CHANGE) + "\r\n");
            assertTrue("The fixture did not accept the connection", entered.await(2, TimeUnit.SECONDS));
            server.close();
            assertEquals(0L, exited.getCount());
            assertEquals(-1, pending.getInputStream().read());
        } finally {
            release.countDown();
        }
    }

    @Test
    public void unexpectedIoFailureIsReportedToTheFixtureOwner() throws Exception {
        var failure = new IOException("Synthetic receipt failure");
        var server = new SecureFillFixtureServer(HTML.getBytes(StandardCharsets.UTF_8), route -> { throw failure; });
        try (var client = connect(server)) {
            send(client, request(RECEIPT) + "\r\n");
            assertEquals(-1, client.getInputStream().read());
        } finally {
            assertSame(failure, assertThrows(AssertionError.class, server::close).getCause());
        }
    }

    private static Socket connect(SecureFillFixtureServer server) throws IOException {
        var client = new Socket("127.0.0.1", server.getPort());
        client.setSoTimeout(2_000);
        return client;
    }

    private static String request(String path) {
        return "GET " + path + " HTTP/1.1\r\nHost: 127.0.0.1\r\n";
    }

    private static void send(Socket client, String request) throws IOException {
        client.getOutputStream().write(request.getBytes(StandardCharsets.US_ASCII));
    }

    private static void assertResponse(Socket client) throws IOException {
        var response = new String(client.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        assertTrue(response.startsWith("HTTP/1.1 200 OK\r\n"));
        assertTrue(response.endsWith("\r\n\r\n" + HTML));
    }
}
