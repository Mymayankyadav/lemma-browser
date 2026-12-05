// SPDX-License-Identifier: MPL-2.0

let lemmaNativePort = null;
let shown = true;
let canRetry = true;

function connectLemmaPage() {
  if (!shown || lemmaNativePort) return;
  const port = browser.runtime.connectNative('lemma.page_map');
  lemmaNativePort = port;
  port.onMessage.addListener(async message => {
    if (!shown || lemmaNativePort !== port || !Number.isSafeInteger(message?.request) || message.request < 1) return;
    const { request, operation, options } = message;
    try {
      let data;
      if (operation === 'read') data = lemmaPageMap.read(options);
      else if (operation === 'screenshot-mask') data = lemmaPageMap.screenshotMask();
      else if (operation === 'capture-begin') data = await lemmaPageCapture.begin();
      else if (operation === 'capture-end') data = lemmaPageCapture.end(options.id);
      else if (operation === 'hold-request') data = await browser.runtime.sendMessage({
        type: 'lemma-hold-request', token: options.token, page: location.href,
      });
      else if (operation.startsWith('input-')) data = lemmaPageInput.handle(operation, options, event => {
        if (shown && lemmaNativePort === port) port.postMessage({ ...event, document: location.href });
      });
      else return;
      if (shown && lemmaNativePort === port) port.postMessage({ request, ok: true, data, document: location.href });
    } catch {
      if (shown && lemmaNativePort === port) port.postMessage({ request, ok: false, document: location.href });
    }
  });
  port.onDisconnect.addListener(() => {
    if (lemmaNativePort !== port) return;
    lemmaPageCapture.clear();
    lemmaNativePort = null;
    if (shown && canRetry) {
      canRetry = false;
      setTimeout(connectLemmaPage, 75);
    }
  });
}

window.addEventListener('pagehide', event => {
  if (!event.isTrusted) return;
  shown = false;
  lemmaPageMap.retire();
  lemmaPageCapture.clear();
  lemmaPageInput.retire();
  const port = lemmaNativePort;
  lemmaNativePort = null;
  port?.disconnect();
});

window.addEventListener('pageshow', event => {
  if (!event.isTrusted || !event.persisted) return;
  shown = true;
  canRetry = true;
  connectLemmaPage();
});

connectLemmaPage();
