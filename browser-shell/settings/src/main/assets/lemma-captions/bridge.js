// SPDX-License-Identifier: MPL-2.0
"use strict";

const frames = new Set();
let settings = { enabled: false, languages: [] };
browser.runtime.onConnect.addListener(port => {
  if (port.name !== "lemma-captions-frame" || port.sender?.id !== browser.runtime.id) {
    port.disconnect();
    return;
  }
  frames.add(port);
  port.onDisconnect.addListener(() => frames.delete(port));
  port.postMessage(settings);
});

const native = browser.runtime.connectNative("lemma.caption_settings");
native.onMessage.addListener(message => {
  if (message?.handshake === true) {
    native.postMessage({ ready: true });
  } else if (typeof message?.enabled === "boolean" && Array.isArray(message.languages)) {
    if (typeof message.automaticDns === "boolean") {
      browser.lemmaRuntimePolicy.synchronizeDoh(message.automaticDns)
        .catch(() => native.postMessage({ runtimeError: true }));
    }
    settings = { enabled: message.enabled, languages: message.languages.filter(tag => typeof tag === "string") };
    for (const port of frames) {
      try { port.postMessage(settings); } catch { frames.delete(port); }
    }
  }
});
