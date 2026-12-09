// SPDX-License-Identifier: MPL-2.0
// This isolated transport has no page-world entry point, DOM writes, or code-bearing commands.
(() => {
  let port;
  let mediaPort;
  let stopPresence = () => {};
  function connectMedia() {
    if (mediaPort || browser.extension.inIncognitoContext) return;
    const current = browser.runtime.connectNative('lemma.media_save');
    mediaPort = current;
    current.onMessage.addListener(async message => {
      if (mediaPort !== current) return;
      if (message?.operation === 'b36-presence') { report(true); return; }
      if (!/^b36-(?:list|check|moment|resume|captions|download|site-download|resource-ack|resource-cancel|resource-redirect|release)$/.test(message?.operation)) return;
      if (typeof globalThis.lemmaOwnerMediaCommand !== 'function') {
        await browser.runtime.sendMessage({ type: 'lemma-bind-owner-media' }).catch(() => false);
      }
      if (mediaPort !== current) return;
      const command = globalThis.lemmaOwnerMediaCommand;
      if (typeof command !== 'function') {
        current.postMessage(JSON.stringify({ type: 'reply', request: message.request, ok: false }));
        return;
      }
      command(JSON.stringify(message), value => {
        if (mediaPort === current) current.postMessage(value);
      });
    });
    current.onDisconnect.addListener(() => {
      if (mediaPort !== current) return;
      mediaPort = null;
      stopPresence();
      globalThis.lemmaOwnerMediaCommand?.('{"operation":"b36-release"}', () => {});
    });

    let reported;
    let timer;
    const observer = new MutationObserver(schedule);
    function report(force = false) {
      if (mediaPort !== current) return;
      try {
        const roots = [document];
        let present = false;
        let inspected = 0;
        for (const root of roots) {
          if (root !== document) observer.observe(root, { childList: true, subtree: true });
          if (root.querySelector('audio,video')) { present = true; break; }
          for (const element of root.querySelectorAll('*')) {
            if (element.shadowRoot) roots.push(element.shadowRoot);
            if (++inspected === 12_000) break;
          }
          if (inspected >= 12_000) break;
        }
        const state = JSON.stringify({ type: 'b36-media-present', present, address: location.href });
        if (force || state !== reported) {
          current.postMessage(state);
          reported = state;
        }
      } catch { /* Gecko can close the port while the document is going away. */ }
    }
    function schedule() {
      if (timer !== undefined) return;
      timer = setTimeout(() => { timer = undefined; report(); }, 80);
    }
    observer.observe(document, { childList: true, subtree: true });
    window.addEventListener('loadedmetadata', schedule, true);
    window.addEventListener('hashchange', schedule);
    window.addEventListener('popstate', schedule);
    stopPresence = () => {
      clearTimeout(timer);
      observer.disconnect();
      window.removeEventListener('loadedmetadata', schedule, true);
      window.removeEventListener('hashchange', schedule);
      window.removeEventListener('popstate', schedule);
    };
    report();
  }

  function connect() {
    connectMedia();
    if (port) return;
    const current = browser.runtime.connectNative('lemma.owner_menu');
    port = current;
    globalThis.lemmaOwnerMenuPost = value => {
      if (port === current && typeof value === 'string') current.postMessage(value);
    };
    current.onMessage.addListener(message => {
      if (port !== current) return;
      globalThis.lemmaOwnerMenuCommand?.(JSON.stringify(message), value => {
        if (port === current) current.postMessage(value);
      });
    });
    current.onDisconnect.addListener(() => {
      if (port !== current) return;
      port = null;
      globalThis.lemmaOwnerMenuCommand?.('{"operation":"release"}', () => {});
    });
  }
  addEventListener('pageshow', connect);
  addEventListener('pagehide', () => {
    const current = port;
    const media = mediaPort;
    port = null;
    mediaPort = null;
    stopPresence();
    globalThis.lemmaOwnerMenuCommand?.('{"operation":"release"}', () => {});
    globalThis.lemmaOwnerMediaCommand?.('{"operation":"b36-release"}', () => {});
    current?.disconnect();
    media?.disconnect();
  });
  connect();
})();
