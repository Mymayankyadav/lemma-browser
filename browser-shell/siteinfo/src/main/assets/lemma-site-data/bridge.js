// SPDX-License-Identifier: MPL-2.0
"use strict";

const port = browser.runtime.connectNative("lemma.site_data");
const initialized = browser.lemmaSiteData.initialize().catch(() => {});
browser.lemmaSiteData.onMediaStarted.addListener(event => port.postMessage({ event: "mediaStarted", ...event }));
browser.lemmaSiteData.onAudibilityChanged.addListener(event => port.postMessage({ event: "audibilityChanged", ...event }));

port.onMessage.addListener(async ({ handshake, id, origin, contextId, privateMode, operation, sessionId, cameraOff, microphoneOff, enabled, documentId, picker }) => {
  if (handshake === true) {
    await initialized;
    port.postMessage({ ready: true });
    return;
  }
  if (!Number.isSafeInteger(id)) return;
  try {
    if (operation === "pickerStepBase") {
      const base = await browser.lemmaSiteData.pickerStepBase(sessionId, picker.type, picker.value, picker.min, picker.max, picker.step);
      port.postMessage({ id, base });
      return;
    }
    if (operation === "watchAudibility") {
      await initialized;
      await browser.lemmaSiteData.watchAudibility(sessionId, enabled);
      port.postMessage({ id, ok: true });
      return;
    }
    if (operation === "audibility") {
      const audible = await browser.lemmaSiteData.audibility(sessionId);
      port.postMessage({ id, audible });
      return;
    }
    if (operation === "safeBrowsingStatus") {
      const status = await browser.lemmaSiteData.safeBrowsingStatus();
      port.postMessage({ id, status });
      return;
    }
    if (operation === "watchMedia") {
      await browser.lemmaSiteData.watchMedia(sessionId, enabled);
      port.postMessage({ id, ok: true });
      return;
    }
    if (operation === "validateMedia") {
      const ok = await browser.lemmaSiteData.validateMedia(sessionId, origin, contextId, privateMode, documentId);
      port.postMessage({ id, ok });
      return;
    }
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
