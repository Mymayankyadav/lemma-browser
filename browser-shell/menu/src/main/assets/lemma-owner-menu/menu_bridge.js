// SPDX-License-Identifier: MPL-2.0
// This isolated transport has no page-world entry point, DOM writes, or code-bearing commands.
(() => {
  let port;
  function connect() {
    if (port) return;
    const current = browser.runtime.connectNative('lemma.owner_menu');
    port = current;
    globalThis.lemmaOwnerMenuPost = value => {
      if (port === current && typeof value === 'string') current.postMessage(value);
    };
    current.onMessage.addListener(message => {
      if (port !== current || typeof globalThis.lemmaOwnerMenuCommand !== 'function') return;
      globalThis.lemmaOwnerMenuCommand(JSON.stringify(message), value => {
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
    port = null;
    globalThis.lemmaOwnerMenuCommand?.('{"operation":"release"}', () => {});
    current?.disconnect();
  });
  connect();
})();
