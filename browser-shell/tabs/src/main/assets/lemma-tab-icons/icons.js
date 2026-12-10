// SPDX-License-Identifier: MPL-2.0
(() => {
  "use strict";
  const MAX_BYTES = 64 * 1024;
  let request = null;
  let port = null;

  function cancel() {
    if (request) request.abort();
    request = null;
  }

  function candidates(preferred) {
    const page = new URL(location.href);
    const links = [...(document.head?.querySelectorAll("link[rel][href]") || [])]
      .filter(link => link.rel.toLowerCase().split(/\s+/).includes("icon"))
      .slice(0, 8).map(link => link.getAttribute("href"));
    if (preferred) links.unshift(preferred);
    links.push(new URL("/favicon.ico", page).href);
    const found = [];
    for (const href of links) {
      try {
        const icon = new URL(href, document.baseURI);
        // Never replay the document or send a request outside its origin/privacy context.
        if (icon.origin !== page.origin || icon.username || icon.password || icon.pathname === page.pathname) continue;
        icon.hash = "";
        if (!found.includes(icon.href)) found.push(icon.href);
      } catch (_) { /* Malformed page metadata is ignored. */ }
    }
    return found;
  }

  async function read(epoch, preferred) {
    cancel();
    const controller = new AbortController();
    request = controller;
    const timeout = setTimeout(() => controller.abort(), 4000);
    try {
      for (const icon of candidates(preferred)) {
        if (controller.signal.aborted) break;
        try {
          // Firefox MV2's content.fetch uses the actual page principal, including Private mode.
          const response = await content.fetch(icon, {
            mode: "same-origin", credentials: "omit", cache: "no-store", redirect: "error",
            referrerPolicy: "no-referrer", signal: controller.signal,
          });
          if (!response.ok || Number(response.headers.get("Content-Length")) > MAX_BYTES ||
              !/^image\/(png|x-icon|vnd\.microsoft\.icon|jpeg|gif|webp|bmp)(;|$)/i.test(response.headers.get("Content-Type") || "")) {
            await response.body?.cancel();
            continue;
          }
          const reader = response.body?.getReader();
          if (!reader) continue;
          const chunks = [];
          let size = 0;
          try {
            while (true) {
              const { value, done } = await reader.read();
              if (done) break;
              size += value.length;
              if (size > MAX_BYTES || controller.signal.aborted) break;
              chunks.push(value);
            }
          } finally { await reader.cancel(); }
          if (!size || size > MAX_BYTES || controller.signal.aborted || request !== controller) continue;
          let binary = "";
          for (const chunk of chunks) for (const byte of chunk) binary += String.fromCharCode(byte);
          port.postMessage(JSON.stringify({ type: "icon", epoch, document: location.href, data: btoa(binary) }));
          return;
        } catch (_) { /* Try the next declared icon, then the conventional fallback. */ }
      }
    } finally {
      clearTimeout(timeout);
      if (request === controller) request = null;
    }
  }

  function connect() {
    cancel();
    if (port) { try { port.disconnect(); } catch (_) {} }
    const next = browser.runtime.connectNative("lemma.tab_icons");
    port = next;
    next.onMessage.addListener(message => {
      if (port !== next) return;
      if (message?.type === "read" && Number.isSafeInteger(message.epoch)) {
        const preferred = typeof message.preferred === "string" && message.preferred.length <= 2048 &&
          message.document === location.href.split("#")[0] ? message.preferred : null;
        void read(message.epoch, preferred);
      }
      else if (message?.type === "cancel") cancel();
      else if (message?.type === "close-port") { cancel(); next.disconnect(); }
    });
    next.onDisconnect.addListener(() => { if (port === next) cancel(); });
  }
  connect();
  addEventListener("pageshow", event => { if (event.persisted) connect(); });
  addEventListener("pagehide", cancel);
})();
