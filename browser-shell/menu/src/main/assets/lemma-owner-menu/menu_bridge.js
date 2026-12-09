// SPDX-License-Identifier: MPL-2.0
// This isolated transport has no page-world entry point, DOM writes, or code-bearing commands.
(() => {
  let port;
  let shown = true;

  function retire(current) {
    if (port !== current) return;
    port = null;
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

  // Only the isolated actor for a trusted context gesture needs a native port.
  globalThis.lemmaOwnerMenuPost = value => {
    if (shown && typeof value === 'string') (port ?? connect()).postMessage(value);
  };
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
