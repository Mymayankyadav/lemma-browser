// SPDX-License-Identifier: MPL-2.0
"use strict";

const port = browser.runtime.connectNative("lemma.site_data");

port.onMessage.addListener(async ({ handshake, id, origin, contextId, privateMode, operation, sessionId, cameraOff, microphoneOff }) => {
  if (handshake === true) {
    port.postMessage({ ready: true });
    return;
  }
  if (!Number.isSafeInteger(id)) return;
  try {
    if (operation === "revokeCapture") {
      const ok = await browser.lemmaSiteData.revokeCapture(sessionId, origin, contextId, privateMode, cameraOff, microphoneOff);
      port.postMessage({ id, ok });
      return;
    }
    const { bytes, cookies } = await browser.lemmaSiteData.usage(origin, contextId, privateMode);
    port.postMessage({ id, bytes, cookies });
  } catch {
    port.postMessage({ id });
  }
});
