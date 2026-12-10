// SPDX-License-Identifier: MPL-2.0
// Discover Personal players after parsing. Documents without media need no native delegate.
(() => {
  if (browser.extension.inIncognitoContext) return;
  let mediaPort;
  let shown = true;
  let reported;
  let timer;
  const observer = new MutationObserver(schedule);
  const bind = (trace = false) => browser.runtime.sendMessage({ type: 'lemma-bind-owner-media', trace }).catch(() => 'messaging-error');

  function retire(current) {
    if (mediaPort !== current) return;
    mediaPort = null;
    reported = undefined;
    globalThis.lemmaOwnerMediaCommand?.('{"operation":"b36-release"}', () => {});
  }

  function hide() {
    shown = false;
    globalThis.lemmaOwnerMediaRootNeeded = false;
    clearTimeout(timer);
    timer = undefined;
    observer.disconnect();
    const current = mediaPort;
    if (current) {
      retire(current);
      current.disconnect();
    }
  }

  function connectMedia() {
    const current = browser.runtime.connectNative('lemma.media_save');
    mediaPort = current;
    let revision = 0;
    current.onMessage.addListener(async message => {
      if (mediaPort !== current) return;
      const operation = message?.operation;
      if (operation === 'b36-close-port') { hide(); return; }
      if (operation === 'b36-presence') { report(true); return; }
      if (!/^b36-(?:list|check|moment|resume|captions|download|site-download|resource-ack|resource-cancel|resource-redirect|release)$/.test(operation)) return;
      if (operation === 'b36-release') revision++;
      const atRequest = revision;
      let bound;
      let stage, setup, existing;
      if (typeof globalThis.lemmaOwnerMediaCommand !== 'function') {
        // Only a new owner request needs the actor. Navigation can release an unused document.
        if (operation === 'b36-list' || operation === 'b36-resume') {
          const result = await bind(operation === 'b36-list');
          bound = typeof result?.bound === 'boolean' ? result.bound : result;
          stage = result?.stage;
          setup = result?.setup;
          existing = result?.existing;
        }
      }
      if (mediaPort !== current || atRequest !== revision) return;
      const command = globalThis.lemmaOwnerMediaCommand;
      if (stage === 'registration-failed' || typeof command !== 'function') {
        const reason = bound === true ? 'binding-missing-command' : bound === false ? 'binding-declined' :
          bound === 'messaging-error' ? 'binding-messaging-error' : 'binding-no-receiver';
        if (message.request !== undefined) current.postMessage(JSON.stringify({ type: 'reply', request: message.request,
          ok: false, ...(operation === 'b36-list' ? { reason, stage, setup, existing } : {}) }));
        return;
      }
      command(JSON.stringify(message), value => {
        if (mediaPort === current) current.postMessage(value);
      });
    });
    current.onDisconnect.addListener(() => retire(current));
    // Android also needs an authenticated top document for a player that lives in a frame.
    if (window !== window.top) void bind();
    return current;
  }

  function hasPlayer() {
    const roots = [document];
    let inspected = 0;
    for (const root of roots) {
      if (root !== document) observer.observe(root, { childList: true, subtree: true });
      if (root.querySelector('audio,video')) return true;
      for (const element of root.querySelectorAll('*')) {
        if (element.shadowRoot) roots.push(element.shadowRoot);
        if (++inspected >= 12_000) return false;
      }
    }
    return false;
  }

  function report(force = false) {
    if (!shown) return;
    const present = hasPlayer();
    if (!present && !mediaPort && !globalThis.lemmaOwnerMediaRootNeeded) return;
    try {
      const port = mediaPort ?? connectMedia();
      const state = JSON.stringify({ type: 'b36-media-present', present, address: location.href });
      if (force || state !== reported) {
        port.postMessage(state);
        reported = state;
      }
    } catch { /* The document may already be closing. */ }
  }

  function schedule() {
    if (shown && timer === undefined) timer = setTimeout(() => { timer = undefined; report(); }, 80);
  }

  function observe() {
    shown = true;
    observer.observe(document, { childList: true, subtree: true });
    report();
  }

  globalThis.lemmaOwnerMediaRootReady = () => report();
  window.addEventListener('loadedmetadata', () => report(), true);
  window.addEventListener('hashchange', schedule);
  window.addEventListener('popstate', schedule);
  addEventListener('pageshow', observe);
  addEventListener('pagehide', hide);
  observe();
})();
