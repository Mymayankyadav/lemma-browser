// SPDX-License-Identifier: MPL-2.0
// This isolated transport has no page-world entry point, DOM writes, or code-bearing commands.
(() => {
  let port;
  let stopPresence = () => {};
  function connect() {
    if (port) return;
    const current = browser.runtime.connectNative('lemma.owner_menu');
    port = current;
    if (!browser.extension.inIncognitoContext) {
      let reported;
      const report = () => {
        if (port !== current) return;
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
        if (present !== reported) {
          reported = present;
          current.postMessage(JSON.stringify({ type: 'b36-media-present', present }));
        }
      };
      stopPresence();
      const observer = new MutationObserver(report);
      observer.observe(document, { childList: true, subtree: true });
      window.addEventListener('loadedmetadata', report, { capture: true });
      stopPresence = () => {
        observer.disconnect();
        window.removeEventListener('loadedmetadata', report, { capture: true });
      };
      report();
    }
    globalThis.lemmaOwnerMenuPost = value => {
      if (port === current && typeof value === 'string') current.postMessage(value);
    };
    current.onMessage.addListener(async message => {
      if (port !== current) return;
      const media = typeof message?.operation === 'string' && message.operation.startsWith('b36-');
      if (message?.operation === 'release') {
        globalThis.lemmaOwnerMediaCommand?.('{"operation":"b36-release"}', () => {});
      }
      if (media && typeof globalThis.lemmaOwnerMediaCommand !== 'function') {
        await browser.runtime.sendMessage({ type: 'lemma-bind-owner-media' }).catch(() => false);
      }
      if (port !== current) return;
      const command = media ? globalThis.lemmaOwnerMediaCommand : globalThis.lemmaOwnerMenuCommand;
      if (typeof command !== 'function') {
        if (media) current.postMessage(JSON.stringify({ type: 'reply', request: message.request, ok: false }));
        return;
      }
      command(JSON.stringify(message), value => {
        if (port === current) current.postMessage(value);
      });
    });
    current.onDisconnect.addListener(() => {
      if (port !== current) return;
      port = null;
      stopPresence();
      globalThis.lemmaOwnerMenuCommand?.('{"operation":"release"}', () => {});
      globalThis.lemmaOwnerMediaCommand?.('{"operation":"b36-release"}', () => {});
    });
  }
  addEventListener('pageshow', connect);
  addEventListener('pagehide', () => {
    const current = port;
    port = null;
    stopPresence();
    globalThis.lemmaOwnerMenuCommand?.('{"operation":"release"}', () => {});
    globalThis.lemmaOwnerMediaCommand?.('{"operation":"b36-release"}', () => {});
    current?.disconnect();
  });
  connect();
})();
