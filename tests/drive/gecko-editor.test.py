# SPDX-License-Identifier: MPL-2.0
"""Drive the shipped content scripts over WebDriver in Firefox 145.0.2."""

from contextlib import ExitStack
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
import json
import os
from pathlib import Path
import shutil
import socket
import subprocess
import tempfile
from threading import Thread
import time
import unittest
from urllib.error import HTTPError, URLError
from urllib.parse import urlsplit
from urllib.request import ProxyHandler, Request, build_opener
from uuid import uuid4
from zipfile import ZipFile


REPO = Path(__file__).resolve().parents[2]
EXTENSION = REPO / "guard-extension/pagemap/lemma-page-map"
FIXTURES = REPO / "testing/fixtures"
LOOPBACK = build_opener(ProxyHandler({}))
TRANSPORT = """
// Replace the Android native port for the loopback fixture only.
const fixtureHandlers = [];
let fixtureOriginVisible = null;
let fixtureCaptureRequest;
Object.defineProperty(browser.runtime, 'connectNative', {
  value() {
    const disconnectHandlers = [];
    return {
      onMessage: { addListener: listener => fixtureHandlers.push(listener) },
      onDisconnect: { addListener: listener => disconnectHandlers.push(listener) },
      disconnect() { for (const listener of disconnectHandlers) listener(); },
      postMessage(wire) {
        const message = JSON.parse(wire);
        if (message.event === 'origin-visibility') {
          fixtureOriginVisible = message.visible;
          document.documentElement.dataset.fixtureReady = 'true';
        }
        if (message.request) {
          const reply = JSON.stringify({ ...message, fixtureOriginVisible });
          if (message.request === fixtureCaptureRequest) {
            fixtureCaptureRequest = null;
            window.dispatchEvent(new CustomEvent('lemma-fixture-capture-reply', { detail: reply }));
          } else document.documentElement.dataset.fixtureReply = reply;
        }
      },
    };
  },
});
// Capture observes the whole DOM. Test transport events avoid tearing down
// the pixel cover while the harness drives a screenshot.
window.addEventListener('lemma-fixture-capture-request', event => {
  const message = JSON.parse(event.detail);
  if (!['capture-begin', 'capture-end'].includes(message.operation)) return;
  fixtureCaptureRequest = message.request;
  for (const listener of fixtureHandlers) void listener(message);
});
// The test transport must survive document.open() to exercise a removed fence.
setInterval(() => {
  const root = document.documentElement;
  const request = root?.dataset.fixtureRequest;
  if (!request) return;
  delete root.dataset.fixtureRequest;
  for (const listener of fixtureHandlers) void listener(JSON.parse(request));
}, 10);
"""
ORDINARY = """
<!doctype html><style>input,textarea { width: 125px; height: 30px } iframe { width: 350px; height: 125px }</style>
<label>Plain editor <input name="SKUValue"></label>
<label>Search editor <input type="search"></label>
<label>Multiline editor <textarea></textarea></label>
<div id="shadow"></div>
<iframe src="/frame.html"></iframe>
<button>Plain button</button>
<label>Plain check <input type="checkbox"></label>
<label>Plain choice <select><option>Red</option><option>Green</option></select></label>
<script>
document.querySelector('#shadow').attachShadow({mode: 'open'}).innerHTML =
  '<input aria-label="Shadow editor" style="width:125px;height:30px">';
window.events = [];
for (const type of ['beforeinput', 'input']) window.addEventListener(type, event => {
  events.push([type, event.isTrusted, event.data]);
}, true);
</script>
"""
FRAME = """
<!doctype html><input aria-label="Framed editor" style="width:125px;height:30px">
<script>
window.events = [];
for (const type of ['beforeinput', 'input']) window.addEventListener(type, event => {
  events.push([type, event.isTrusted, event.data]);
}, true);
</script>
"""
BACKGROUND_COPY = """
<!doctype html><style>
body { margin:0; background:white }
#source { position:absolute; left:20px; top:24px; width:112px; height:42px; background:#f00 }
#target { position:fixed; left:150px; top:80px; width:360px; height:110px; border:0;
  appearance:none; background:white; color:black; text-align:left }
#copy { position:fixed; z-index:1; left:335px; top:101px; width:112px; height:42px; background-repeat:no-repeat }
</style><div id="source" contenteditable>Fixture copy value</div>
<button id="target" aria-label="Review fixture">Review fixture</button><div id="copy"></div>
"""
RECLASSIFY = """
<!doctype html><form><input id="original" aria-label="Fixture editor" value="Original">
<input id="associated" aria-label="Other editor"></form><input id="replacement" hidden>
<script>
window.events = [];
window.reclassified = false;
let original = document.querySelector('#original');
const replacement = document.querySelector('#replacement');
const mode = location.search;
const nested = mode.startsWith('?nested-reopen');
const reopenBeforeDispatch = mode.startsWith('?nested-reopen-before-dispatch');
const enableAfterReopen = reopenBeforeDispatch || mode.startsWith('?nested-reopen-editable');
const legacyShadow = nested || mode.startsWith('?reopen-during-legacy-shadow');
if (mode.endsWith('-textarea') || mode.endsWith('-textarea-passive')) {
  const textarea = document.createElement('textarea');
  textarea.id = original.id;
  textarea.setAttribute('aria-label', original.getAttribute('aria-label'));
  textarea.value = original.value;
  original.replaceWith(textarea);
  original = textarea;
}
let listenerTarget = original;
if (legacyShadow) {
  const host = document.createElement('div');
  document.body.append(host);
  listenerTarget = host.attachShadow({ mode: 'open' });
  listenerTarget.append(original);
}
function reopen() {
  const existing = reopenBeforeDispatch ? document.documentElement : null;
  for (let index = 0; index < (nested ? 2 : 1); index++) {
    document.open();
    document.write('<!doctype html><body></body>');
    document.close();
    if (existing) document.replaceChild(existing, document.documentElement);
    window.fixtureReopens = index + 1;
    if (enableAfterReopen) {
      original.readOnly = false;
      original.disabled = false;
    }
  }
  if (!existing) document.body.append(original, replacement);
  window.addEventListener('input', input => events.push(input.target.id), true);
  if (reopenBeforeDispatch) {
    window.editDispatches = [];
    for (const type of ['beforeinput', 'textInput']) original.addEventListener(type, event => {
      if (event.isTrusted) window.editDispatches.push(type);
    });
  } else original.autocomplete = 'one-time-code';
  original.focus();
  window.readOnlyDuringReopen = original.readOnly;
}
function runReopen() {
  if (nested) {
    window.addEventListener('refresh-fixture-editor', reopen, { once: true });
    window.dispatchEvent(new Event('refresh-fixture-editor'));
  } else reopen();
}
if (reopenBeforeDispatch) window.reopenFixture = () => {
  original.readOnly = true;
  runReopen();
};
listenerTarget.addEventListener(legacyShadow ? 'textInput' : 'beforeinput', event => {
  if (!event.isTrusted) return;
  if (location.search === '?password') original.type = 'password';
  else if (location.search === '?form') document.querySelector('#associated').type = 'password';
  else if (location.search === '?otp-name') original.name = 'OTPValue';
  else if (location.search === '?password-name') original.name = 'passWord';
  else if (mode === '?reopen-during' || legacyShadow) {
    runReopen();
    window.canceledDuringOpen = event.defaultPrevented;
  }
  else throw new Error('Unknown fixture');
  window.reclassified = true;
  event.stopImmediatePropagation();
}, { capture: true, passive: mode.endsWith('-passive') });
window.addEventListener('input', event => events.push(event.target.id), true);
</script>
"""
FAILED_CLICK = """
<!doctype html><button>Fixture click</button><input type="password" hidden>
<script>
window.addEventListener('click', event => {
  if (!event.isTrusted || event.target.localName !== 'button') return;
  document.querySelector('input').value = location.hostname;
  event.stopImmediatePropagation();
}, true);
</script>
"""


class FixtureServer(BaseHTTPRequestHandler):
    def do_GET(self):
        body = {
            "/bf2-input.html": (FIXTURES / "bf2-input.html").read_text(),
            "/bf2-input-frame.html": (FIXTURES / "bf2-input-frame.html").read_text(),
            "/ordinary.html": ORDINARY,
            "/frame.html": FRAME,
            "/background-copy.html": BACKGROUND_COPY,
            "/reclassify.html": RECLASSIFY,
            "/failed-click.html": FAILED_CLICK,
        }.get(urlsplit(self.path).path)
        self.send_response(200 if body else 404)
        self.send_header("Content-Type", "text/html; charset=utf-8")
        self.end_headers()
        self.wfile.write((body or "").encode())

    def log_message(self, *_args):
        pass


def textbox_entry(snapshot, name):
    return next(entry for entry in snapshot["elements"]
                if entry["name"] == name and entry["role"] == "textbox")


class FixtureSelectionTest(unittest.TestCase):
    def test_shared_label_selects_the_textbox_in_either_map_order(self):
        label = {"name": "Plain editor", "role": "text", "ref": "label"}
        editor = {"name": "Plain editor", "role": "textbox", "ref": "editor"}
        for entries in ([label, editor], [editor, label]):
            self.assertIs(textbox_entry({"elements": entries}, "Plain editor"), editor)

    def test_a_label_alone_is_not_an_editor(self):
        with self.assertRaises(StopIteration):
            textbox_entry({"elements": [{"name": "Plain editor", "role": "text"}]}, "Plain editor")


class GeckoEditorTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cleanup = ExitStack()
        cls.addClassCleanup(cleanup.close)
        scratch = Path(cleanup.enter_context(tempfile.TemporaryDirectory(prefix="lemma-gecko-")))
        binaries = [os.environ.get(env) or shutil.which(command) for env, command in
                    [("FIREFOX_BIN", "firefox"), ("GECKODRIVER_BIN", "geckodriver")]]
        if not all(binaries):
            raise RuntimeError("Set FIREFOX_BIN to Firefox 145.0.2 and GECKODRIVER_BIN to a local geckodriver")
        manifest = json.loads((EXTENSION / "manifest.json").read_text())
        idle_scripts = next(script["js"] for script in manifest["content_scripts"] if "bridge.js" in script["js"])
        idle_scripts.insert(idle_scripts.index("bridge.js"), "fixture-transport.js")
        addon = scratch / "editor-test.xpi"
        with ZipFile(addon, "w") as package:
            for script in EXTENSION.iterdir():
                if script.is_file() and script.name != "manifest.json":
                    package.write(script, script.name)
            package.writestr("manifest.json", json.dumps(manifest))
            package.writestr("fixture-transport.js", TRANSPORT)
        server = cleanup.enter_context(ThreadingHTTPServer(("127.0.0.1", 0), FixtureServer))
        Thread(target=server.serve_forever, daemon=True).start()
        cleanup.callback(server.shutdown)
        cls.origin = f"http://127.0.0.1:{server.server_port}"
        with socket.socket() as port_probe:
            port_probe.bind(("127.0.0.1", 0))
            port = port_probe.getsockname()[1]
        cls.driver = f"http://127.0.0.1:{port}"
        cls.log = cleanup.enter_context((scratch / "geckodriver.log").open("w+"))
        driver = subprocess.Popen([binaries[1], "--port", str(port)], stdout=cls.log, stderr=cls.log,
                                  env={**os.environ, "MOZ_DISABLE_NONLOCAL_CONNECTIONS": "1"})

        def stop_driver():
            driver.terminate()
            driver.wait(timeout=10)

        cleanup.callback(stop_driver)
        for _ in range(80):
            try:
                cls.request("GET", "/status")
                break
            except URLError:
                time.sleep(.05)
        else:
            raise RuntimeError("geckodriver failed to start")
        session = cls.request("POST", "/session", {"capabilities": {"alwaysMatch": {
            "browserName": "firefox", "moz:firefoxOptions": {
                "binary": binaries[0], "args": ["-headless"],
                # Release Firefox permits the temporary privileged extension only
                # in Mozilla's automation mode, which requires loopback-only I/O.
                "prefs": {"security.turn_off_all_security_so_that_viruses_can_take_over_this_computer": True,
                          "extensions.experiments.enabled": True,
                          "network.proxy.type": 1, "network.proxy.http": "127.0.0.1",
                          "network.proxy.http_port": 1, "network.proxy.ssl": "127.0.0.1",
                          "network.proxy.ssl_port": 1, "network.proxy.no_proxies_on": "127.0.0.1"},
            },
        }}})
        cls.session = "/session/" + session["sessionId"]
        cleanup.callback(cls.request, "DELETE", cls.session)
        print("Firefox", session["capabilities"]["browserVersion"])
        cls.request("POST", cls.session + "/timeouts", {"script": 15_000, "pageLoad": 20_000})
        cls.request("POST", cls.session + "/moz/addon/install", {"path": str(addon), "temporary": True})

    @classmethod
    def request(cls, method, path, arguments=None):
        body = None if arguments is None else json.dumps(arguments).encode()
        request = Request(cls.driver + path, body, {"Content-Type": "application/json"}, method=method)
        try:
            with LOOPBACK.open(request, timeout=30) as response:
                return json.load(response)["value"]
        except HTTPError as error:
            raise RuntimeError(f"{method} {path}: {json.load(error)['value']['message']}") from error

    def execute(self, script, *args, asynchronous=False):
        operation = "/execute/async" if asynchronous else "/execute/sync"
        return self.request("POST", self.session + operation, {"script": script, "args": args})

    def load(self, path):
        self.request("POST", self.session + "/url", {"url": self.origin + path})
        for _ in range(80):
            if self.execute("return document.documentElement.dataset.fixtureReady === 'true';"):
                return
            time.sleep(.05)
        self.log.seek(0)
        self.fail("The content script could not load\n" + self.log.read()[-4000:])

    def call(self, operation, **options):
        reply = self.execute("""
          const [operation, options, finish] = arguments;
          const root = document.documentElement;
          const request = (Number(JSON.parse(root.dataset.fixtureReply || '{}').request) || 0) + 1;
          if (operation === 'capture-begin' || operation === 'capture-end') {
            window.addEventListener('lemma-fixture-capture-reply', event => finish(JSON.parse(event.detail)), { once:true });
            window.dispatchEvent(new CustomEvent('lemma-fixture-capture-request', {
              detail: JSON.stringify({ request, operation, options }),
            }));
            return;
          }
          const observer = new MutationObserver(() => {
            const reply = JSON.parse(document.documentElement?.dataset.fixtureReply || '{}');
            if (reply.request !== request) return;
            observer.disconnect();
            finish(reply);
          });
          observer.observe(document, { attributes: true, subtree: true, attributeFilter: ['data-fixture-reply'] });
          root.dataset.fixtureRequest = JSON.stringify({ request, operation, options });
        """, operation, options, asynchronous=True)
        self.assertTrue(reply["ok"], reply)
        self.origin_visible = reply["fixtureOriginVisible"]
        return reply["data"]

    def screenshot_has_red(self, rect):
        png = self.request("GET", self.session + "/screenshot")
        return self.execute("""
          const [png, rect, finish] = arguments;
          (async () => {
            const image = new Image();
            image.src = 'data:image/png;base64,' + png;
            await image.decode();
            const canvas = new OffscreenCanvas(image.width, image.height);
            const ctx = canvas.getContext('2d');
            ctx.drawImage(image, 0, 0);
            const scaleX = image.width / window.innerWidth, scaleY = image.height / window.innerHeight;
            const [x, y, width, height] = rect.map((value, index) => Math.round(value * (index % 2 ? scaleY : scaleX)));
            return ctx.getImageData(x, y, width, height).data.some((value, index, rgba) =>
              index % 4 === 0 && value > 230 && rgba[index + 1] < 20 && rgba[index + 2] < 20);
          })().then(finish, error => finish(String(error)));
        """, png, rect, asynchronous=True)

    def prepare_target(self, name, action, option=None, **options):
        snapshot = self.call("read", scope="page")
        entry = next(target for target in snapshot["elements"] if target["name"] == name and target["role"] != "text")
        if option:
            options["option"] = next(choice["ref"] for choice in entry["options"] if choice["name"] == option)
        prepared = self.call("input-prepare", ref=entry["ref"], snapshot=snapshot["id"], action=action, **options)
        self.assertTrue(prepared["eligible"], prepared)
        return prepared["ticket"]

    def tap_target(self, name, action, **options):
        ticket = self.prepare_target(name, action, **options)
        proof = self.call("input-validate", ticket=ticket)
        self.assertIsNotNone(proof, "the browser should arm the verified gesture")
        left, top, right, bottom = proof["rect"]
        self.tap_at((left + right) / 2, (top + bottom) / 2)
        return ticket

    def tap_at(self, x, y):
        self.request("POST", self.session + "/actions", {"actions": [
            {"type": "pointer", "id": "fixture", "parameters": {"pointerType": "mouse"}, "actions": [
                {"type": "pointerMove", "x": int(x), "y": int(y)},
                {"type": "pointerDown", "button": 0}, {"type": "pointerUp", "button": 0},
            ]},
        ]})

    def prove_editor(self, name, text, selection=None):
        ticket = self.tap_target(name, "type", text=text)
        if selection:
            self.execute("""
              const active = document.activeElement.shadowRoot?.activeElement ?? document.activeElement;
              active.setSelectionRange(...arguments);
            """, *selection)
        time.sleep(.425)
        self.assertEqual(self.call("input-editor", ticket=ticket), {"focused": True})
        return ticket

    def commit(self, ticket, text, nonce=None):
        if nonce is None:
            nonce = str(uuid4())
            proof = self.call("input-prove", ticket=ticket, nonce=nonce)
            if proof in (False, "sensitive"):
                return proof
            self.assertEqual(proof, {"ticket": ticket, "nonce": nonce})
        result = self.call("input-commit", ticket=ticket, nonce=nonce, text=text)
        self.assertIs(self.call("input-commit", ticket=ticket, nonce=nonce, text=text), False)
        return result

    def assert_editors_intact(self, value="Seed", selection=None):
        report = self.execute("""
          const root = [...document.querySelectorAll('aside div')].find(el => el.shadowRoot)?.shadowRoot ?? document;
          const original = root.querySelector('#switch-editor');
          const replacement = root.querySelector('#next-editor');
          return { value: original.value, replacement: replacement.value,
            kind: original.getAttribute('autocomplete'),
            selection: [original.selectionStart, original.selectionEnd, original.selectionDirection],
            originalReport: document.querySelector('#original-editor-result').textContent,
            replacementReport: document.querySelector('#replacement-editor-result').textContent };
        """)
        self.assertEqual(report["value"], value)
        self.assertEqual(report["replacement"], "")
        self.assertEqual(report["originalReport"], "Original editor · original value · 0 inputs")
        self.assertEqual(report["replacementReport"], "Replacement editor · 0 characters · 0 inputs")
        if selection:
            self.assertEqual(report["selection"], selection)
        return report["kind"]

    def test_stopped_beforeinput_refuses_without_delivering_to_either_editor(self):
        for query in ("", "?shadow-editors", "?origin-editor"):
            with self.subTest(query=query):
                self.load("/bf2-input.html" + query)
                ticket = self.prove_editor("Switch focused editor", "Change input kind")
                self.assertTrue(self.origin_visible)
                result = self.commit(ticket, "Change input kind")
                self.assertEqual(self.assert_editors_intact("127.0.0.1" if query == "?origin-editor" else "Seed"),
                                 "one-time-code")
                self.assertEqual(result, "sensitive")
                self.assertEqual(self.execute("return document.querySelector('#editor-result').textContent;"),
                                 "Stopped propagation after changing editor classification")
                if query == "?origin-editor":
                    self.assertFalse(self.origin_visible)

    def test_legacy_textinput_reclassification_rolls_back_before_page_capture(self):
        for query in ("", "?shadow-editors"):
            with self.subTest(query=query):
                self.load("/bf2-input.html" + query)
                selection = [1, 3, "backward"]
                ticket = self.prove_editor("Switch focused editor", "Legacy change", selection)
                self.assertEqual(self.commit(ticket, "Legacy change"), "sensitive")
                self.assertEqual(self.assert_editors_intact(selection=selection), "one-time-code")
                self.assertEqual(self.execute("return document.querySelector('#editor-result').textContent;"),
                                 "Stopped legacy text input after changing editor classification")
                self.assertEqual(self.execute("""
                  const original = document.activeElement.shadowRoot?.activeElement ?? document.activeElement;
                  original.removeAttribute('autocomplete');
                  document.execCommand('undo');
                  const afterUndo = original.value;
                  document.execCommand('redo');
                  return [afterUndo, original.value];
                """), ["Seed", "Seed"])

    def test_reopened_document_cannot_commit_without_its_capture_boundary(self):
        self.load("/ordinary.html")
        ticket = self.prove_editor("Plain editor", "Synthetic")
        self.execute("""
          const editor = document.activeElement;
          document.open();
          document.write('<!doctype html><title>Replacement document</title><body></body>');
          document.close();
          document.body.append(editor);
          editor.focus();
          window.events = [];
          window.addEventListener('input', event => events.push(event.data), true);
        """)
        self.assertEqual(self.commit(ticket, "Synthetic"), "sensitive")
        self.assertEqual(self.execute("return [document.activeElement.value, window.events];"), ["", []])
        self.call("input-clear", ticket=ticket)

    def reopen_preserving_document_root(self, framed=False):
        self.execute("""
          const doc = arguments[0] ? document.querySelector('iframe').contentDocument : document;
          const existing = doc.documentElement;
          doc.open();
          doc.write('<!doctype html><body></body>');
          doc.close();
          doc.replaceChild(existing, doc.documentElement);
        """, framed)

    def test_read_publication_requires_the_same_credential_set_and_live_document(self):
        self.load("/ordinary.html")
        detail = "Fixture catalogue detail"
        self.execute("""
          const password = document.createElement('input');
          password.id = 'seal-password';
          password.type = 'password';
          password.value = 'InitialFixtureSecret';
          document.body.append(password);
          document.title = arguments[0];
          const echo = document.createElement('p');
          echo.textContent = arguments[0];
          document.body.append(echo);
        """, detail)

        def validate(page):
            return self.call("read-validate", snapshot=page["id"])

        public = self.call("read", scope="page")
        self.assertEqual(public["title"], detail)
        self.assertEqual(validate(public), {"snapshot": public["id"], "originVisible": True})
        self.execute("document.querySelector('#seal-password').value = arguments[0];", detail)
        self.assertEqual(self.execute("return window.events;"), [])
        self.assertIsNone(validate(public))

        redacted = self.call("read", scope="page")
        self.assertNotIn(detail, json.dumps(redacted))
        self.assertEqual(validate(redacted), {"snapshot": redacted["id"], "originVisible": True})
        self.execute("document.querySelector('#seal-password').value = location.hostname;")
        self.assertIsNone(validate(redacted))

        private_host = self.call("read", scope="page")
        self.assertIsNone(private_host["url"])
        self.assertEqual(validate(private_host), {"snapshot": private_host["id"], "originVisible": False})
        self.reopen_preserving_document_root()
        self.assertIsNone(validate(private_host))

    def test_reopened_document_does_not_arm_or_release_a_gesture(self):
        for name, action, options in (("Plain button", "click", {}),
                                      ("Plain check", "check", {"checked": True}),
                                      ("Plain choice", "select", {"option": "Green"})):
            with self.subTest(action=action):
                self.load("/ordinary.html")
                ticket = self.prepare_target(name, action, **options)
                self.assertIsNotNone(self.call("input-validate", ticket=ticket))
                self.reopen_preserving_document_root()
                self.assertIsNone(self.call("input-hit", ticket=ticket))
                ticket = self.prepare_target(name, action, **options)
                self.assertIsNone(self.call("input-validate", ticket=ticket))

    def test_reopened_child_fails_its_own_capture_attestation(self):
        self.load("/ordinary.html")
        self.reopen_preserving_document_root(framed=True)
        ticket = self.prepare_target("Framed editor", "type", text="Synthetic")
        self.assertIsNone(self.call("input-validate", ticket=ticket))

    def test_native_choice_reproves_the_control_behind_its_own_picker(self):
        for path, name, choice_id in (("/bf2-input.html", "Section", "1"),
                                      ("/bf2-input.html", "Edition", "2"),
                                      ("/bf2-input.html?shadow-controls", "Section", "1")):
            with self.subTest(path=path, name=name):
                self.load(path)
                snapshot = self.call("read", scope="page")
                select = next(entry for entry in snapshot["elements"] if entry["role"] == "combobox" and entry["name"] == name)
                target = {"ref": select["ref"], "snapshot": snapshot["id"]}
                ticket = self.call("input-prepare", **target, action="select", option=select["options"][1]["ref"])["ticket"]
                proof = self.call("input-validate", ticket=ticket)
                self.assertIsNotNone(proof)
                self.assertEqual(proof["choiceId"], choice_id)
                self.assertIsNone(self.call("input-confirm-choice", ticket=ticket))
                left, top, right, bottom = proof["rect"]
                self.tap_at((left + right) / 2, (top + bottom) / 2)
                self.assertTrue(self.execute("""
                  const select = document.activeElement.shadowRoot?.activeElement ?? document.activeElement;
                  window.fixturePicker = select;
                  return select.matches('select:open');
                """))
                self.assertIsNone(self.call("input-locate", **target, describe=True))
                self.assertEqual(self.call("input-confirm-choice", ticket=ticket), {"choiceId": choice_id})
                self.assertIsNone(self.call("input-locate", **target, describe=True))
                self.execute("window.fixturePicker.labels[0].style.color = 'transparent';")
                self.assertIsNone(self.call("input-confirm-choice", ticket=ticket))
                self.execute("window.fixturePicker.labels[0].style.removeProperty('color');")
                self.assertEqual(self.call("input-confirm-choice", ticket=ticket), {"choiceId": choice_id})
                self.execute("Array.from(window.fixturePicker.options).at(-1).value = 'changed';")
                self.assertIsNone(self.call("input-confirm-choice", ticket=ticket))

    def test_another_top_layer_prevents_native_choice_confirmation(self):
        self.load("/bf2-input.html")
        ticket = self.tap_target("Section", "select", option="Green")
        self.assertEqual(self.call("input-confirm-choice", ticket=ticket), {"choiceId": "1"})
        self.execute("""
          const cover = document.createElement('div');
          cover.popover = 'manual';
          document.body.append(cover);
          cover.showPopover();
        """)
        self.assertIsNone(self.call("input-confirm-choice", ticket=ticket))

    def test_shadow_check_and_select_record_trusted_noncomposed_change(self):
        self.load("/bf2-input.html?shadow-controls")
        check = self.prepare_target("Mark fixture", "check", checked=True)
        try:
            proof = self.call("input-validate", ticket=check)
            self.assertIsNotNone(proof)
            self.execute("""
              const checkbox = document.querySelector('#shadow-controls').shadowRoot.querySelector('#check');
              checkbox.checked = true;
              checkbox.dispatchEvent(new Event('change', { bubbles:true }));
            """)
            self.assertEqual(self.call("input-effect", ticket=check), {"effective": False})
            self.execute("document.querySelector('#shadow-controls').shadowRoot.querySelector('#check').checked = false;")
            left, top, right, bottom = proof["rect"]
            self.tap_at((left + right) / 2, (top + bottom) / 2)
            self.assertEqual(self.call("input-effect", ticket=check), {"effective": True})
        finally:
            self.call("input-clear", ticket=check)

        self.execute("document.querySelector('#shadow-controls').shadowRoot.querySelector('#choice').size = 3;")
        choice = self.prepare_target("Section", "select", option="Green")
        try:
            self.assertIsNotNone(self.call("input-validate", ticket=choice))
            x, y = self.execute("""
              const green = document.querySelector('#shadow-controls').shadowRoot.querySelector('#choice').lastElementChild;
              const rect = green.getBoundingClientRect();
              return [rect.left + rect.width / 2, rect.top + rect.height / 2];
            """)
            self.tap_at(x, y)
            self.assertEqual(self.call("input-effect", ticket=choice), {"effective": True})
        finally:
            self.call("input-clear", ticket=choice)
        self.assertEqual(self.execute("return document.querySelector('#shadow-control-report').textContent;"),
                         "Shadow changes 1/1 · checked · Green")

    def test_disconnection_revokes_even_when_the_document_reinserts_the_guard(self):
        self.load("/ordinary.html")
        ticket = self.prove_editor("Plain editor", "Synthetic")
        self.assertTrue(self.execute("""
          const root = document.documentElement;
          const guard = root.firstElementChild;
          root.removeChild(guard);
          root.prepend(guard);
          return root.firstElementChild === guard;
        """))
        self.assertEqual(self.commit(ticket, "Synthetic"), "sensitive")
        self.assertEqual(self.execute("return [document.activeElement.value, window.events];"), ["", []])

    def test_failed_effect_withdraws_newly_private_origin(self):
        self.load("/failed-click.html")
        ticket = self.tap_target("Fixture click", "click")
        self.assertTrue(self.origin_visible)
        self.assertTrue(self.execute("return document.querySelector('input').value === location.hostname;"))
        self.assertEqual(self.call("input-effect", ticket=ticket), {"effective": False})
        self.assertFalse(self.origin_visible)

    def test_pointer_switch_from_reclassified_shadow_editor_requires_exact_focus(self):
        self.load("/bf2-input.html?shadow-editors")
        for text, outcome in (("Science", False), ("Change input kind", "sensitive")):
            ticket = self.prove_editor("Switch focused editor", text)
            self.assertEqual(self.commit(ticket, text), outcome)
            self.call("input-clear", ticket=ticket)
        ticket = self.prepare_target("Replacement editor", "type", text="Shelf A")
        proof = self.call("input-validate", ticket=ticket)
        self.assertTrue(proof["switchingEditor"])
        self.assertEqual(self.call("input-editor", ticket=ticket, traceEditor=True), {"focused": False, "waiting": "pointer"})
        hit = self.call("input-hit", ticket=ticket)
        self.assertEqual(hit["rect"], proof["rect"])
        left, top, right, bottom = hit["rect"]
        self.tap_at((left + right) / 2, (top + bottom) / 2)
        time.sleep(.425)
        self.assertEqual(self.call("input-editor", ticket=ticket), {"focused": True})
        self.assertIs(self.commit(ticket, "Shelf A"), True)
        self.assertEqual(self.execute("return document.querySelector('#replacement-editor-result').textContent;"),
                         "Replacement editor · 7 characters · 1 inputs")
        self.assertEqual(self.execute("return document.querySelector('#original-editor-result').textContent;"),
                         "Original editor · original value · 0 inputs")

    def test_focused_editor_is_reproved_without_a_second_tap(self):
        self.load("/bf2-input.html")
        original = self.prove_editor("Switch focused editor", "Decline")
        self.assertIs(self.commit(original, "Decline"), False)
        ticket = self.prepare_target("Switch focused editor", "type", text="Science")
        self.assertTrue(self.call("input-validate", ticket=ticket)["focusedEditor"])
        time.sleep(.425)
        self.assertEqual(self.call("input-editor", ticket=ticket), {"focused": True})
        self.assertIs(self.commit(ticket, "Science"), False)
        self.assertTrue(self.execute("return document.activeElement.id === 'next-editor'"))
        self.assert_editors_intact()

        ticket = self.prepare_target("Replacement editor", "type", text="Synthetic")
        self.assertTrue(self.call("input-validate", ticket=ticket)["focusedEditor"])
        self.execute("document.querySelector('#switch-editor').focus(); document.querySelector('#next-editor').focus();")
        self.assertIsNone(self.call("input-editor", ticket=ticket))
        self.assertIs(self.commit(ticket, "Synthetic"), False)
        self.assert_editors_intact()

    def test_site_veto_and_focus_switch_remain_generic_failures(self):
        for query in ("", "?shadow-editors"):
            for text in ("Decline", "Science"):
                with self.subTest(query=query, text=text):
                    self.load("/bf2-input.html" + query)
                    self.execute("""
                      const root = [...document.querySelectorAll('aside div')].find(el => el.shadowRoot)?.shadowRoot ?? document;
                      root.querySelector('#next-editor').autocomplete = 'one-time-code';
                    """)
                    ticket = self.prove_editor("Switch focused editor", text)
                    self.assertIs(self.commit(ticket, text), False)
                    self.assert_editors_intact()

    def test_password_otp_name_and_associated_form_reclassifications_are_refused(self):
        for query in ("?password", "?form", "?otp-name", "?password-name", "?reopen-during", "?reopen-during-legacy-shadow"):
            with self.subTest(query=query):
                self.load("/reclassify.html" + query)
                ticket = self.prove_editor("Fixture editor", "Synthetic")
                self.assertEqual(self.commit(ticket, "Synthetic"), "sensitive")
                self.assertEqual(self.execute("""
                  return [window.reclassified, document.querySelector('#original').value,
                    document.querySelector('#replacement').value, window.events];
                """), [True, "Original", "", []])
                if query in ("?reopen-during", "?reopen-during-legacy-shadow"):
                    self.assertTrue(self.execute("return window.canceledDuringOpen;"))
                if query == "?otp-name":
                    self.execute("""
                      document.querySelector('#original').value = 'OnlyFixtureKnowsSensitive';
                      document.body.append(document.createElement('p'));
                      document.body.lastChild.textContent = 'Echo OnlyFixtureKnowsSensitive';
                    """)
                    self.assertNotIn("OnlyFixtureKnowsSensitive", json.dumps(self.call("read", scope="page")))
                self.call("input-clear", ticket=ticket)

    def test_unobservable_legacy_event_keeps_the_editor_read_only_through_reopens(self):
        for query in ("?reopen-during-legacy-shadow-passive", "?nested-reopen-input", "?nested-reopen-textarea-passive"):
            with self.subTest(query=query):
                self.load("/reclassify.html" + query)
                selection = [1, 3, "backward"]
                ticket = self.prove_editor("Fixture editor", "Synthetic", selection)
                self.assertEqual(self.commit(ticket, "Synthetic"), "sensitive")
                self.assertEqual(self.execute("""
                  const editor = document.querySelector('#original');
                  return [window.reclassified, window.canceledDuringOpen, window.readOnlyDuringReopen,
                    editor.readOnly, editor.value, [editor.selectionStart, editor.selectionEnd, editor.selectionDirection],
                    document.querySelector('#replacement').value, window.events];
                """), [True, False, True, False, "Original", selection, "", []])
                self.call("input-clear", ticket=ticket)

    def test_reenabled_editor_after_nested_reopens_receives_no_native_input(self):
        for query in ("?nested-reopen-editable-input", "?nested-reopen-editable-textarea-passive"):
            with self.subTest(query=query):
                self.load("/reclassify.html" + query)
                selection = [1, 3, "backward"]
                ticket = self.prove_editor("Fixture editor", "Synthetic", selection)
                try:
                    self.assertEqual(self.commit(ticket, "Synthetic"), "sensitive")
                    self.assertEqual(self.execute("""
                      const original = document.querySelector('#original');
                      return {
                        reopens: window.fixtureReopens,
                        reclassified: window.reclassified,
                        autocomplete: original.getAttribute('autocomplete'),
                        editable: !original.readOnly && !original.disabled,
                        original: original.value,
                        selection: [original.selectionStart, original.selectionEnd, original.selectionDirection],
                        replacement: document.querySelector('#replacement').value,
                        inputEvents: window.events,
                      };
                    """), {
                        "reopens": 2,
                        "reclassified": True,
                        "autocomplete": "one-time-code",
                        "editable": True,
                        "original": "Original",
                        "selection": selection,
                        "replacement": "",
                        "inputEvents": [],
                    })
                finally:
                    self.call("input-clear", ticket=ticket)

    def test_nested_reopens_before_dispatch_revoke_the_same_editable_editor(self):
        for editor in ("input", "textarea"):
            with self.subTest(editor=editor):
                self.load("/reclassify.html?nested-reopen-before-dispatch-" + editor)
                selection = [1, 3, "backward"]
                ticket = self.prove_editor("Fixture editor", "Synthetic", selection)
                nonce = str(uuid4())
                self.assertEqual(self.call("input-prove", ticket=ticket, nonce=nonce), {"ticket": ticket, "nonce": nonce})
                try:
                    self.assertTrue(self.execute("""
                      const root = document.documentElement;
                      const original = document.activeElement.shadowRoot.activeElement;
                      window.reopenFixture();
                      return window.fixtureReopens === 2 && document.documentElement === root &&
                        document.activeElement.shadowRoot.activeElement === original &&
                        !original.readOnly && !original.disabled;
                    """))
                    self.assertEqual(self.commit(ticket, "Synthetic", nonce), "sensitive")
                    self.assertEqual(self.execute("""
                      const original = document.activeElement.shadowRoot.activeElement;
                      return [original.value, [original.selectionStart, original.selectionEnd, original.selectionDirection],
                        document.querySelector('#replacement').value, window.events, window.editDispatches];
                    """), ["Original", selection, "", [], []])
                finally:
                    self.call("input-clear", ticket=ticket)

    def test_known_page_credential_text_prepares_a_sensitivity_refusal(self):
        self.load("/ordinary.html")
        snapshot = self.call("read", scope="page")
        editor = textbox_entry(snapshot, "Plain editor")
        self.execute("""
          const credentials = document.createElement('div');
          credentials.hidden = true;
          credentials.innerHTML =
            '<input type="password" value="FixtureKnownPassword"><input autocomplete="one-time-code" value="730561">';
          document.body.append(credentials);
        """)
        options = {"action": "type", "snapshot": snapshot["id"], "ref": editor["ref"]}
        for secret in ("FixtureKnownPassword", "730561"):
            with self.subTest(secret=secret):
                prepared = self.call("input-prepare", text=f"Search {secret}", **options)
                self.assertIsNotNone(prepared, "The textbox, rather than its label, must prepare")
                self.assertTrue(prepared["sensitive"])
                self.assertFalse(prepared["eligible"])
                self.assertNotIn(secret, json.dumps(prepared))
                self.assertIsNone(self.call("input-validate", ticket=prepared["ticket"]))
        self.assertTrue(self.call("input-prepare", text="Search catalogue", **options)["eligible"])
        self.execute("""
          for (let index = 0; index < 129; index++) {
            const secret = document.createElement('input');
            secret.type = 'password';
            secret.hidden = true;
            secret.value = 'FixtureSecret-' + index;
            document.body.append(secret);
          }
        """)
        unavailable = self.call("input-prepare", text="Search catalogue", **options)
        self.assertTrue(unavailable["sensitive"])
        self.assertFalse(unavailable["eligible"])
        self.assertEqual(unavailable["name"], "Sensitive field")
        self.assertIsNone(unavailable["displaySource"])
        self.assertEqual(self.execute("return [document.querySelector('[name=SKUValue]').value, window.events];"), ["", []])

    def test_a_newly_known_credential_is_refused_before_any_native_edit_event(self):
        self.load("/ordinary.html")
        text = "FixtureValueAtDispatch"
        ticket = self.prove_editor("Plain editor", text)
        nonce = str(uuid4())
        self.assertEqual(self.call("input-prove", ticket=ticket, nonce=nonce), {"ticket": ticket, "nonce": nonce})
        self.execute("""
          const credential = document.createElement('input');
          credential.type = 'password';
          credential.hidden = true;
          credential.value = arguments[0];
          document.body.append(credential);
        """, text)
        self.assertEqual(self.commit(ticket, text, nonce), "sensitive")
        self.assertEqual(self.execute("return [document.activeElement.value, window.events];"), ["", []])

    def test_credentials_introduced_by_pre_edit_handlers_cancel_before_input(self):
        for event_name, name in (("beforeinput", "Plain editor"), ("textInput", "Shadow editor")):
            with self.subTest(event=event_name):
                self.load("/ordinary.html")
                text = "FixtureValueDuringEdit"
                self.execute("""
                  const [type, value] = arguments;
                  const credential = document.createElement('input');
                  credential.type = 'password';
                  credential.hidden = true;
                  document.body.append(credential);
                  const target = type === 'beforeinput' ? document.querySelector('[name=SKUValue]') :
                    document.querySelector('#shadow').shadowRoot;
                  target.addEventListener(type, event => {
                    if (!event.isTrusted) return;
                    credential.value = value;
                    window.fixtureCredentialAdded = true;
                    event.stopImmediatePropagation();
                  }, { capture: true });
                """, event_name, text)
                ticket = self.prove_editor(name, text)
                self.assertEqual(self.commit(ticket, text), "sensitive")
                self.assertEqual(self.execute("""
                  const node = document.activeElement.shadowRoot?.activeElement ?? document.activeElement;
                  return [window.fixtureCredentialAdded, node.value, window.events.filter(([type]) => type === 'input')];
                """), [True, "", []])

    def test_verified_plain_search_textarea_frame_and_shadow_edits_stay_trusted(self):
        for name in ("Plain editor", "Search editor", "Multiline editor", "Framed editor", "Shadow editor"):
            with self.subTest(name=name):
                self.load("/ordinary.html")
                ticket = self.prove_editor(name, "Verified text")
                self.assertIs(self.commit(ticket, "Verified text"), True)
                self.assertEqual(self.call("input-effect", ticket=ticket, text="Verified text"), {"effective": True})
                self.assertEqual(self.execute("""
                  const active = document.activeElement;
                  const frame = active.contentDocument;
                  return [frame?.activeElement.value ?? active.shadowRoot?.activeElement.value ?? active.value,
                    frame?.defaultView.events ?? window.events];
                """), ["Verified text", [["beforeinput", True, "Verified text"], ["input", True, "Verified text"]]])

    def test_framed_click_counter_requires_contrast_on_every_wrapped_line(self):
        self.load("/bf2-input.html")
        fragments = self.execute("""
          const frame = document.querySelector('#owned-frame');
          const doc = frame.contentDocument;
          frame.style.width = '230px';
          doc.querySelector('button').style.width = '160px';
          doc.querySelector('span').style.font = '16px monospace';
          const range = doc.createRange();
          range.selectNodeContents(doc.querySelector('span'));
          const box = frame.getBoundingClientRect();
          const cover = document.body.appendChild(document.createElement('div'));
          cover.id = 'frame-cover';
          cover.style.cssText = 'position:fixed;width:5px;height:5px;background:black';
          cover.style.left = (box.right - 6) + 'px';
          cover.style.top = (box.bottom - 6) + 'px';
          return Array.from(range.getClientRects(), r => [box.left + r.left, box.top + r.top]);
        """)
        self.assertEqual(len(fragments), 2)
        self.tap_target("Activate framed control", "click")
        for scope in ("viewport", "page"):
            self.assertIn("Frame clicks 1", [e["name"] for e in self.call("read", scope=scope)["elements"]])

        self.execute("""
          const cover = document.querySelector('#frame-cover');
          cover.style.left = (arguments[0] + 1) + 'px';
          cover.style.top = (arguments[1] + 1) + 'px';
        """, *fragments[-1])
        for scope in ("viewport", "page"):
            self.assertNotIn("Frame clicks 1", [e["name"] for e in self.call("read", scope=scope)["elements"]])

    def test_drive_capture_masks_native_selects_and_restores_their_generated_labels(self):
        self.load("/bf2-input.html")
        label = "getComputedStyle(document.querySelector('#edition optgroup'), '::before').content"
        original = self.execute("return " + label)
        self.assertNotIn(original, ("", "none", "normal"))
        page = self.call("read", scope="viewport")
        full = self.call("capture-begin", readSnapshot=page["id"])
        self.assertIsNotNone(full)
        self.assertEqual(self.execute("return " + label), "none")
        self.assertEqual(self.execute("""
          const [rectangles] = arguments;
          return ['#edition', '#secret', '#public-swatch'].map(selector => {
            const { x, y, width, height } = document.querySelector(selector).getBoundingClientRect();
            return rectangles.some(([l, t, r, b]) => l <= x + width/2 && x + width/2 <= r &&
                t <= y + height/2 && y + height/2 <= b);
          });
        """, full["rectangles"]), [True, True, False])
        self.assertIs(self.call("capture-end", id=full["id"]), True)
        self.assertEqual(self.execute("return " + label), original)

        # An author rule that keeps generated ink visible still refuses a full capture.
        self.execute("""
          const style = document.createElement('style');
          style.textContent = '#edition optgroup::before { content: attr(label) !important }';
          document.head.append(style);
        """)
        page = self.call("read", scope="viewport")
        self.assertIsNone(self.call("capture-begin", readSnapshot=page["id"]))

    def test_element_background_copy_is_masked_in_full_and_cropped_pixels(self):
        self.load("/background-copy.html")
        page = self.call("read", scope="viewport")
        target = next(entry for entry in page["elements"] if entry["name"] == "Review fixture")
        crop = {"ref": target["ref"], "snapshot": page["id"], "rect": [150, 80, 510, 190]}
        source_rect = [20, 24, 112, 42]
        copy_rect = [335, 101, 112, 42]
        self.assertIs(self.screenshot_has_red(copy_rect), False)
        self.assertIn("-moz-element", self.execute("""
          const copy = document.querySelector('#copy');
          copy.style.backgroundImage = '-moz-element(#source)';
          return getComputedStyle(copy).backgroundImage;
        """))
        self.assertIs(self.screenshot_has_red(copy_rect), True)

        full = self.call("capture-begin", readSnapshot=page["id"])
        self.assertIsNotNone(full)
        self.assertIs(self.screenshot_has_red(source_rect), False)
        self.assertIs(self.screenshot_has_red(copy_rect), False)
        self.assertIs(self.call("capture-end", id=full["id"]), True)
        self.assertIs(self.screenshot_has_red(copy_rect), True)

        cropped = self.call("capture-begin", crop=crop)
        self.assertIsNotNone(cropped)
        self.assertEqual(cropped["clip"], crop["rect"])
        self.assertIs(self.screenshot_has_red(copy_rect), False)
        self.assertIs(self.call("capture-end", id=cropped["id"]), True)
        self.assertIs(self.screenshot_has_red(copy_rect), True)


if __name__ == "__main__":
    unittest.main(verbosity=2)
