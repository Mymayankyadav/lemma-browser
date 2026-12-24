// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.sample

import java.io.IOException
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.URLDecoder
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.concurrent.thread

/** Serves a synthetic camera request and verifies a cookie through actual HTTP requests. */
internal class B32SiteFixture : AutoCloseable {
    private val listener = ServerSocket(0, 8, InetAddress.getByName("127.0.0.1"))
    val origin = "http://localhost:${listener.localPort}"
    val childOrigin = "http://child.localhost:${listener.localPort}"
    val otherOrigin = "http://127.0.0.1:${listener.localPort}"
    @Volatile var captureLoads = 0
        private set
    val captureEvents = CopyOnWriteArrayList<Map<String, String>>()
    @Volatile var autoplayLoads = 0
        private set
    @Volatile var lastAcceptLanguage: String = ""
        private set

    @Volatile private var client: Socket? = null
    private val worker = thread(name = "B32 loopback fixture", isDaemon = true) {
        while (!listener.isClosed) {
            try {
                listener.accept().use { connection ->
                    client = connection
                    if (!listener.isClosed) serve(connection)
                }
            } catch (_: IOException) {
                // A speculative connection can close or time out before sending a request.
            } finally {
                client = null
            }
        }
    }

    private fun serve(connection: Socket) {
        connection.soTimeout = 2_000
        val input = connection.getInputStream().bufferedReader(Charsets.US_ASCII)
        val request = input.readLine()?.split(' ') ?: return
        if (request.size != 3 || request[0] != "GET") return
        val headers = generateSequence(input::readLine).take(64).takeWhile(String::isNotEmpty).toList().asSequence()
        val cookiePresent = headers.filter { it.startsWith("Cookie:", ignoreCase = true) }
            .flatMap { it.substringAfter(':').split(';').asSequence() }
            .any { it.trim() == COOKIE }
        val path = request[1].substringBefore('?')
        if (path == "/b32/capture-event") {
            captureEvents.add(request[1].substringAfter('?').split('&').associate {
                it.substringBefore('=') to URLDecoder.decode(it.substringAfter('='), "UTF-8")
            })
            connection.getOutputStream().write("HTTP/1.1 204 No Content\r\nConnection: close\r\n\r\n".toByteArray(Charsets.US_ASCII))
            return
        }
        if (path == "/b32/languages") lastAcceptLanguage = headers
            .firstOrNull { it.startsWith("Accept-Language:", ignoreCase = true) }?.substringAfter(':')?.trim().orEmpty()
        val stage = request[1].substringAfter('?', "fixture").takeIf { SAFE_STAGE.matches(it) } ?: "fixture"
        val html = when (path) {
            "/b32/camera", "/b32/microphone" -> { captureLoads++; capturePage(path.substringAfterLast('/')) }
            "/b32/autoplay" -> { autoplayLoads++; autoplayPage(stage) }
            "/b32/messages" -> """<!doctype html><title>B32 messages</title>
                <button id="open">Open messages</button><script>
                document.querySelector('button').onclick = () => {
                  alert('First message'); alert('Second message'); alert('Third message');
                  document.title = 'B32 three messages finished';
                };
                </script>"""
            "/b32/notices" -> """<!doctype html><title>B32 notices</title>
                <button id="send">Send fixture notice</button><script>
                document.querySelector('button').onclick = async () => {
                  try {
                    const permission = await Notification.requestPermission();
                    if (permission !== 'granted') { document.title = 'B32 ' + permission; return; }
                    window.notice = new Notification('Fixture notice', {tag:'b32-only', body:'For this tab'});
                    window.notice.onclick = () => { document.title = 'B32 notice clicked'; };
                  } catch (error) { document.title = 'B32 ' + error.name; }
                };
                </script>"""
            "/b32/sound" -> SOUND_PAGE
            "/b32/clipboard" -> clipboardPage(stage)
            "/b32/clipboard-frame" -> """<!doctype html><title>B32 clipboard frame fixture</title>
                <iframe src="$otherOrigin/b32/clipboard?frame" allow="clipboard-read" title="Fixture embedded page"></iframe>
                <script>addEventListener('message', event => {
                  if(event.origin === '$otherOrigin' && typeof event.data?.b32Clipboard === 'string') document.title=event.data.b32Clipboard;
                });</script>""".trimIndent()
            "/b32/captions" -> CAPTIONS_PAGE
            "/b32/captions.vtt" -> "WEBVTT\n\n00:00:00.000 --> 01:00:00.000\nB32 visible fixture caption\n"
            "/b32/languages" -> "<!doctype html><title>B32 language fixture</title>"
            "/b32/script" -> "<!doctype html><title>B32 script fixture</title><script>document.title='B32 script ran';</script>"
            "/b32/seed" -> "<!doctype html><title>B32 cookie $stage seeded</title>"
            "/b32/read" -> "<!doctype html><title>B32 cookie $stage ${if (cookiePresent) "present" else "absent"}</title>"
            "/b32/storage/seed", "/b32/storage/read" -> storagePage(path.endsWith("seed"), stage)
            else -> "<!doctype html><title>Fixture route unavailable</title>"
        }
        val status = if (path in setOf("/b32/messages", "/b32/notices", "/b32/camera", "/b32/microphone", "/b32/autoplay", "/b32/tone.wav", "/b32/clipboard", "/b32/seed", "/b32/read",
                "/b32/storage/seed", "/b32/storage/read", "/b32/clipboard-frame", "/b32/captions", "/b32/captions.vtt",
                "/b32/languages", "/b32/script", "/b32/sound", "/b32/fixture.pdf")) "200 OK" else "404 Not Found"
        val body = when (path) { "/b32/fixture.pdf" -> PDF_DOCUMENT; "/b32/tone.wav" -> SILENT_WAV; else -> html.toByteArray(Charsets.UTF_8) }
        val type = when (path) {
            "/b32/tone.wav" -> "audio/wav"
            "/b32/fixture.pdf" -> "application/pdf"
            "/b32/captions.vtt" -> "text/vtt; charset=utf-8"
            else -> "text/html; charset=utf-8"
        }
        val cookieHeader = if (path == "/b32/seed") "Set-Cookie: $COOKIE; Path=/b32; HttpOnly; SameSite=Lax\r\n" else ""
        val captureConnection = if (path == "/b32/camera" || path == "/b32/microphone") "connect-src 'self'; " else ""
        connection.getOutputStream().apply {
            write(("HTTP/1.1 $status\r\nContent-Type: $type\r\n" +
                "Content-Security-Policy: default-src 'none'; ${captureConnection}script-src 'unsafe-inline'; media-src 'self' blob:; frame-src http://127.0.0.1:*\r\n" +
                "Cache-Control: no-store\r\n$cookieHeader" +
                "Connection: close\r\nContent-Length: ${body.size}\r\n\r\n").toByteArray(Charsets.US_ASCII))
            write(body)
            flush()
        }
    }

    override fun close() {
        listener.close()
        client?.close()
        worker.join(3_000)
        check(!worker.isAlive) { "The B32 HTTP fixture did not close" }
    }

    private companion object {
        const val COOKIE = "b32_fixture=seeded"
        val SAFE_STAGE = Regex("[a-z-]{1,32}")
        fun storagePage(seed: Boolean, stage: String) = """
            <!doctype html><title>B32 storage loading</title><script>
            const opening = indexedDB.open('b32-site-data', 1);
            opening.onupgradeneeded = () => opening.result.createObjectStore('fixture');
            opening.onerror = () => { document.title='B32 storage error'; };
            opening.onsuccess = () => {
              const database=opening.result;
              const transaction=database.transaction('fixture', '${if (seed) "readwrite" else "readonly"}');
              const store=transaction.objectStore('fixture');
              ${if (seed) """
              store.put('seeded', 'b32-fixture');
              localStorage.setItem('b32-fixture', 'seeded');
              transaction.oncomplete = () => { database.close(); document.title='B32 storage $stage seeded'; };
              """ else """
              const reading=store.get('b32-fixture');
              reading.onsuccess = () => {
                const quotaPresent=reading.result === 'seeded';
                const localPresent=localStorage.getItem('b32-fixture') === 'seeded';
                document.title='B32 storage $stage ' +
                  (quotaPresent !== localPresent ? 'partial' : quotaPresent ? 'present' : 'absent');
              };
              transaction.oncomplete = () => database.close();
              """}
              transaction.onerror = () => { database.close(); document.title='B32 storage error'; };
            };
            </script>
        """.trimIndent()
        fun clipboardPage(stage: String) = """
            <!doctype html>
            <html lang="en">
            <meta name="viewport" content="width=device-width, initial-scale=1">
            <title>B32 clipboard $stage ready</title>
            <button type="button" id="request">Read fixture clipboard</button>
            <script>
            function report(outcome) {
                const value = "B32 clipboard $stage " + outcome;
                document.title = value;
                if (parent !== window) parent.postMessage({b32Clipboard: value}, '*');
            }
            document.getElementById("request").addEventListener("click", async () => {
                report("pending");
                try {
                    const text = await navigator.clipboard.readText();
                    report(text === "B32 synthetic clipboard" ? "read" : "mismatch");
                } catch (error) {
                    report(error.name);
                }
            });
            </script>
            </html>
        """.trimIndent()
        val CAPTIONS_PAGE = """
            <!doctype html><html lang="en">
            <meta name="viewport" content="width=device-width, initial-scale=1">
            <title>B32 caption fixture</title>
            <video controls muted playsinline width="320" height="180">
              <track kind="captions" src="/b32/captions.vtt" srclang="en" label="Fixture English">
            </video>
            <canvas hidden width="320" height="180"></canvas>
            <button id="play">Start caption fixture video</button>
            <script>
            const video = document.querySelector('video');
            const canvas = document.querySelector('canvas');
            const context = canvas.getContext('2d');
            document.querySelector('#play').onclick = async () => {
              context.fillStyle='#315a7f'; context.fillRect(0,0,320,180);
              video.srcObject=canvas.captureStream(10);
              setInterval(() => {
                context.fillRect(0,0,320,180);
                const track=video.textTracks[0];
                document.title=track?.mode==='showing' && track.activeCues?.length > 0
                  ? 'B32 captions showing' : 'B32 captions off';
              }, 100);
              await video.play();
            };
            </script></html>
        """.trimIndent()
        val PDF_DOCUMENT: ByteArray = run {
            val stream = "BT /F1 18 Tf 36 100 Td (B32 fixture PDF) Tj ET\n"
            val objects = listOf(
                "<< /Type /Catalog /Pages 2 0 R >>",
                "<< /Type /Pages /Kids [3 0 R] /Count 1 >>",
                "<< /Type /Page /Parent 2 0 R /MediaBox [0 0 320 180] /Resources << /Font << /F1 5 0 R >> >> /Contents 4 0 R >>",
                "<< /Length ${stream.length} >>\nstream\n${stream}endstream",
                "<< /Type /Font /Subtype /Type1 /BaseFont /Helvetica >>",
            )
            val document = StringBuilder("%PDF-1.4\n")
            val offsets = objects.mapIndexed { index, value ->
                val offset = document.length
                document.append("${index + 1} 0 obj\n$value\nendobj\n")
                offset
            }
            val xref = document.length
            document.append("xref\n0 6\n0000000000 65535 f \n")
            offsets.forEach { document.append(it.toString().padStart(10, '0')).append(" 00000 n \n") }
            document.append("trailer\n<< /Size 6 /Root 1 0 R >>\nstartxref\n$xref\n%%EOF\n")
            document.toString().toByteArray(Charsets.US_ASCII)
        }
        val SILENT_WAV = java.nio.ByteBuffer.allocate(44 + 1600).order(java.nio.ByteOrder.LITTLE_ENDIAN).apply {
            put("RIFF".toByteArray()); putInt(36 + 1600); put("WAVEfmt ".toByteArray()); putInt(16)
            putShort(1); putShort(1); putInt(8000); putInt(8000); putShort(1); putShort(8)
            put("data".toByteArray()); putInt(1600); repeat(1600) { put(128.toByte()) }
        }.array()
        fun autoplayPage(stage: String) = """
            <!doctype html><title>B32 autoplay $stage starting</title>
            <audio id="muted" muted preload="none" src="/b32/tone.wav"></audio>
            <audio id="audible" preload="none" src="/b32/tone.wav"></audio>
            <script>
            const outcome = { muted: 'starting', audible: 'starting' };
            function report(kind, state) {
              outcome[kind] = state;
              document.title = 'B32 autoplay $stage ' + outcome.muted + ' ' + outcome.audible;
            }
            for (const media of document.querySelectorAll('audio')) {
              let denied = 0;
              async function attempt() {
                try {
                  await media.play();
                  report(media.id, 'playing');
                } catch (error) {
                  if (error.name !== 'NotAllowedError') {
                    report(media.id, error.name);
                    return;
                  }
                  // Gecko 145 rejects play() while native permission is still pending.
                  // Probe without a web gesture until it accepts play or stays blocked.
                  if (++denied === 8) report(media.id, 'blocked');
                  setTimeout(attempt, 250);
                }
              }
              attempt();
            }
            </script>
        """.trimIndent()
        val SOUND_PAGE = """
            <!doctype html><title>B32 sound fixture</title>
            <audio src="/b32/tone.wav"></audio><button id="play">Play short fixture audio</button>
            <script>document.getElementById('play').onclick=() => document.querySelector('audio').play()
              .then(() => { document.title='B32 sound played'; });</script>
        """.trimIndent()
        fun capturePage(kind: String) = """
            <!doctype html><html lang="en">
            <meta name="viewport" content="width=device-width, initial-scale=1">
            <title>B32 $kind fixture</title>
            <body bgcolor="#d1eac8">
            <div><input id="note" aria-label="Unsaved fixture note"></div>
            <button type="button" id="request" aria-label="Request fixture $kind">Request fixture $kind</button>
            <p id="outcome" role="status"></p>
            <script>
            let attempts = 0;
            function report(attempt, outcome) {
              const status = document.getElementById('outcome').getBoundingClientRect();
              const details = new URLSearchParams({
                page: location.href, attempt, outcome, focused: document.hasFocus(), visibility: document.visibilityState,
                viewport: innerWidth + 'x' + innerHeight, statusY: status.top + '..' + status.bottom
              });
              fetch('/b32/capture-event?' + details).catch(() => {});
            }
            document.getElementById('request').addEventListener('click', async () => {
              const attempt = ++attempts;
              report(attempt, 'started');
              try {
                const stream=await navigator.mediaDevices.getUserMedia({${if (kind == "camera") "video" else "audio"}:true});
                window.fixtureStream=stream;
                const note=document.getElementById('note'); note.value='B32 unsaved owner note';
                for (const track of stream.getTracks()) track.onended = () => {
                  document.title=stream.getTracks().every(item => item.readyState==='ended') && note.value==='B32 unsaved owner note'
                    ? 'B32 $kind stopped with note intact' : 'B32 $kind capture remains';
                };
                document.title=stream.getTracks().some(track => track.readyState==='live') ? 'B32 $kind granted' : 'B32 $kind inactive';
                report(attempt, document.title);
              } catch(error) {
                document.title='B32 $kind '+error.name;
                const message='B32 $kind request '+attempt+' '+error.name;
                const outcome=document.getElementById('outcome');
                outcome.textContent=message;
                outcome.setAttribute('aria-label', message);
                report(attempt, error.name);
              }
            });
            </script></html>
        """.trimIndent()
    }
}
