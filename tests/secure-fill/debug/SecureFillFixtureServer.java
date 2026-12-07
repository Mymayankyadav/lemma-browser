// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.securefill;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.SocketException;
import java.net.SocketTimeoutException;
import java.nio.charset.StandardCharsets;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.SynchronousQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

/** Loopback HTTP server for synthetic secure-fill pages and their receipts. */
public final class SecureFillFixtureServer implements AutoCloseable {
    private static final int READ_TIMEOUT_MS = 3_000;
    private static final int MAX_CONNECTIONS = 16;

    @FunctionalInterface
    public interface RequestHandler {
        void onRequest(String route) throws IOException, InterruptedException;
    }

    private final ServerSocket listener;
    private final byte[] html;
    private final byte[] headers;
    private final RequestHandler handler;
    private final Set<Socket> connections = ConcurrentHashMap.newKeySet();
    private final AtomicReference<Exception> failure = new AtomicReference<>();
    private final ThreadPoolExecutor workers = new ThreadPoolExecutor(
        0, MAX_CONNECTIONS, 1, TimeUnit.MINUTES, new SynchronousQueue<>(),
        task -> daemon(task, "B23 synthetic fixture connection")
    );
    private final Thread acceptor;

    public SecureFillFixtureServer(byte[] html, RequestHandler handler) throws IOException {
        this.html = html;
        this.handler = handler;
        headers = ("HTTP/1.1 200 OK\r\nContent-Type: text/html; charset=utf-8\r\nConnection: close\r\n"
            + "Content-Length: " + html.length + "\r\n\r\n").getBytes(StandardCharsets.US_ASCII);
        listener = new ServerSocket(0, 10, InetAddress.getByName("127.0.0.1"));
        acceptor = daemon(this::accept, "B23 synthetic fixture listener");
        acceptor.start();
    }

    public int getPort() {
        return listener.getLocalPort();
    }

    private static Thread daemon(Runnable action, String name) {
        var thread = new Thread(action, name);
        thread.setDaemon(true);
        return thread;
    }

    private void accept() {
        try {
            while (!listener.isClosed()) {
                var client = listener.accept();
                connections.add(client);
                try {
                    workers.execute(() -> respond(client));
                } catch (RejectedExecutionException error) {
                    failure.compareAndSet(null, new IllegalStateException("Secure-fill fixture connection limit reached", error));
                    closeClient(client);
                    connections.remove(client);
                }
            }
        } catch (IOException error) {
            if (!listener.isClosed()) failure.compareAndSet(null, error);
        }
    }

    private void respond(Socket client) {
        try (client) {
            client.setSoTimeout(READ_TIMEOUT_MS);
            var request = new BufferedReader(new InputStreamReader(client.getInputStream(), StandardCharsets.US_ASCII));
            var firstLine = request.readLine();
            if (firstLine == null) return;
            var parts = firstLine.split(" ", 3);
            if (parts.length < 2) return;
            String header;
            do {
                header = request.readLine();
                if (header == null) return;
            } while (!header.isEmpty());

            handler.onRequest(parts[1]);
            var out = client.getOutputStream();
            out.write(headers);
            out.write(html);
        } catch (SocketTimeoutException | SocketException ignored) {
            // Gecko may leave a speculative socket idle, retire it, or disconnect on cleanup.
        } catch (InterruptedException error) {
            Thread.currentThread().interrupt();
            if (!listener.isClosed()) failure.compareAndSet(null, error);
        } catch (IOException | RuntimeException error) {
            failure.compareAndSet(null, error);
        } finally {
            connections.remove(client);
        }
    }

    private void closeClient(Socket client) {
        try {
            client.close();
        } catch (IOException error) {
            failure.compareAndSet(null, error);
        }
    }

    @Override
    public void close() throws IOException, InterruptedException {
        try {
            listener.close();
            acceptor.join(READ_TIMEOUT_MS);
        } finally {
            connections.forEach(this::closeClient);
            workers.shutdownNow();
        }
        if (acceptor.isAlive() || !workers.awaitTermination(READ_TIMEOUT_MS, TimeUnit.MILLISECONDS)) {
            throw new AssertionError("Secure-fill fixture connections did not stop");
        }
        var error = failure.get();
        if (error != null) throw new AssertionError("Secure-fill fixture server failed", error);
    }
}
