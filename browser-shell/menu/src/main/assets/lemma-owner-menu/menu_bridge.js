// SPDX-License-Identifier: MPL-2.0
// This isolated transport has no page-world entry point, DOM writes, or code-bearing commands.
(() => {
  let port;
  let shown = true;

  let imagePort;
  let imageToken;

  function rememberImage(token) {
    if (browser.extension.inIncognitoContext || token === imageToken && imagePort) return;
    if (!imagePort) {
      const route = browser.runtime.connect({ name: 'lemma-provenance-image' });
      imagePort = route;
      route.onDisconnect.addListener(() => { if (imagePort === route) imagePort = null; });
      route.onMessage.addListener(command => {
        if (imagePort !== route || command.token !== imageToken) return;
        globalThis.lemmaOwnerMenuCommand?.(JSON.stringify(command), reply => {
          if (imagePort === route && command.token === imageToken) route.postMessage({ token: command.token, reply });
        });
      });
    }
    imageToken = token;
    imagePort.postMessage({ token });
  }

  function retire(current) {
    if (port !== current) return;
    port = null;
    const image = imagePort;
    imagePort = null;
    imageToken = null;
    image?.disconnect();
    globalThis.lemmaOwnerMenuCommand?.('{"operation":"release"}', () => {});
  }

  function connect() {
    const current = browser.runtime.connectNative('lemma.owner_menu');
    port = current;
    current.onMessage.addListener(message => {
      if (port !== current) return;
      if (message?.operation === 'close-port') {
        shown = false;
        retire(current);
        current.disconnect();
        return;
      }
      if (typeof globalThis.lemmaOwnerMenuCommand !== 'function') return;
      globalThis.lemmaOwnerMenuCommand(JSON.stringify(message), value => {
        if (port === current) current.postMessage(value);
      });
    });
    current.onDisconnect.addListener(() => retire(current));
    return current;
  }

  function post(value) {
    if (shown) (port ?? connect()).postMessage(value);
  }

  // Only the isolated actor for a trusted context gesture needs a native port. A document without an address
  // of its own (a srcdoc frame, a scripted pop-up) has no menu here. It only reports that it was edited.
  if (location.protocol !== 'about:') globalThis.lemmaOwnerMenuPost = value => {
    if (!shown || typeof value !== 'string') return;
    post(value);
    let target;
    try { target = JSON.parse(value); } catch { return; }
    if (target?.type === 'context' && target.targetType === 'image' && target.live) rememberImage(target.token);
  };
  // A native profile switch needs only a boolean "unsaved input" signal.
  // Never send a field name or value, and ignore untrusted/scripted edits.
  addEventListener('input', event => {
    if (!event.isTrusted) return;
    const editor = event.composedPath?.()[0] ?? event.target;
    // A closed shadow root exposes only its host. A trusted composed input
    // is enough to protect the draft even when the editor itself is opaque.
    if (editor instanceof HTMLInputElement || editor instanceof HTMLTextAreaElement ||
        editor instanceof HTMLSelectElement || editor?.isContentEditable ||
        (event.composed && editor instanceof Element)) {
      post('{"type":"dirty"}');
    }
  }, true);
  addEventListener('pageshow', () => { shown = true; });
  addEventListener('pagehide', () => {
    shown = false;
    const current = port;
    if (current) {
      retire(current);
      current.disconnect();
    }
  });
})();
