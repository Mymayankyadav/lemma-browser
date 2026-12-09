// SPDX-License-Identifier: MPL-2.0
// This isolated transport has no page-world entry point, DOM writes, or code-bearing commands.
(() => {
  let port;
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

  function connect() {
    if (port) return;
    const current = browser.runtime.connectNative('lemma.owner_menu');
    port = current;
    globalThis.lemmaOwnerMenuPost = value => {
      if (port !== current || typeof value !== 'string') return;
      current.postMessage(value);
      const target = JSON.parse(value);
      if (target.type === 'context' && target.targetType === 'image' && target.live) rememberImage(target.token);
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
    const image = imagePort;
    imagePort = null;
    imageToken = null;
    image?.disconnect();
  });
  connect();
})();
