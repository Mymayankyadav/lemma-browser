// SPDX-License-Identifier: MPL-2.0

const lemmaNativePort = browser.runtime.connectNative('lemma.page_map');

lemmaNativePort.onMessage.addListener(message => {
  if (!Number.isSafeInteger(message?.request) || message.request < 1) return;
  const { request, operation, options } = message;
  try {
    let data;
    if (operation === 'read') data = lemmaPageMap.read(options);
    else if (operation === 'screenshot-mask') data = lemmaPageMap.screenshotMask();
    else if (operation.startsWith('input-')) data = lemmaPageInput.handle(operation, options);
    else return;
    lemmaNativePort.postMessage({ request, ok: true, data });
  } catch {
    lemmaNativePort.postMessage({ request, ok: false });
  }
});
