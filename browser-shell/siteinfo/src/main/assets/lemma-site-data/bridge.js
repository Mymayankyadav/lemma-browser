// SPDX-License-Identifier: MPL-2.0
"use strict";

const port = browser.runtime.connectNative("lemma.site_data");

port.onMessage.addListener(async ({ handshake, id, origin, contextId, privateMode }) => {
  if (handshake === true) {
    port.postMessage({ ready: true });
    return;
  }
  if (!Number.isSafeInteger(id)) return;
  try {
    const { bytes, cookies } = await browser.lemmaSiteData.usage(origin, contextId, privateMode);
    port.postMessage({ id, bytes, cookies });
  } catch {
    port.postMessage({ id });
  }
});
