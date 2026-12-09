// SPDX-License-Identifier: MPL-2.0
const port = browser.runtime.connectNative("lemmaPageTranslations");

port.onMessage.addListener(async request => {
  const { id, action, sessionId, url, privateMode, documentId, source, target, allowDownload } = request;
  let status = "unavailable";
  try {
    if (action === "capture") {
      status = await browser.lemmaPageTranslations.capture(sessionId, url, privateMode);
    } else if (action === "translate") {
      status = await browser.lemmaPageTranslations.translate(sessionId, url, privateMode, documentId, source, target, allowDownload);
    }
  } catch (_) {}
  port.postMessage({ id, status });
});
