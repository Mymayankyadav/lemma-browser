// SPDX-License-Identifier: MPL-2.0
'use strict';

const endpoint = 'https://lens.google.com/v3/upload';
let upload;

// Drive also permits ordinary GETs. This extra listener admits only this owner's exact POST while
// the upload is armed. Its actual channel must independently pass BF3's held route and durable audit.
browser.webRequest.onBeforeRequest.addListener(details => {
  if (!upload) return undefined;
  if (upload.id !== null || details.url !== endpoint || details.method !== 'POST' ||
      details.type !== 'xmlhttprequest' || details.tabId !== -1 || typeof details.requestId !== 'string' ||
      ![endpoint, 'https://lens.google.com/'].includes(details.originUrl)) return { cancel: true };
  upload.id = details.requestId;
  return {};
}, { urls: ['<all_urls>'] }, ['blocking']);

function connect() {
  let port;
  try { port = browser.runtime.connectNative('lemma.lens_upload'); }
  catch { setTimeout(connect, 250); return; }
  let retired = false;
  function retire() {
    if (retired) return;
    retired = true;
    upload = null;
    void browser.lemmaLensUpload.stop().finally(() => setTimeout(connect, 250));
  }
  function failed() {
    retire();
    port.disconnect();
  }
  port.onDisconnect.addListener(retire);
  port.onMessage.addListener(async message => {
    if (message.type === 'open' && !upload && Number.isInteger(message.length) &&
        message.length >= 4 && message.length <= 1_000_000) {
      upload = { id: null, length: message.length };
      try {
        await browser.lemmaLensUpload.prepare(message.length);
        port.postMessage({ type: 'staging' });
      } catch { failed(); }
    } else if (message.type === 'grant' && upload) {
      try { port.postMessage({ type: 'granted', ok: await browser.lemmaLensUpload.grant() }); }
      catch { failed(); }
    } else if (message.type === 'pixels' && upload && Number.isInteger(message.offset) &&
        typeof message.data === 'string' && message.data.length <= 32_768) {
      try {
        const current = upload;
        const offset = await browser.lemmaLensUpload.append(message.offset, atob(message.data));
        port.postMessage({ type: 'accepted', offset });
        if (offset === current.length) {
          const location = await browser.lemmaLensUpload.send();
          if (upload === current) port.postMessage({ type: 'result', location });
        }
      } catch { failed(); }
    }
  });
}
connect();
