// SPDX-License-Identifier: MPL-2.0
// Runs only in the component's isolated reader document. The source page uses Mozilla's unchanged
// readerability script, and the cached document is read locally without reloading its URL.
"use strict";

const request = new URLSearchParams(location.search);
const cacheId = request.get("id");
const sourceUrl = request.get("url");
const native = browser.runtime.connectNative("lemmaReaderView");
const article = document.getElementById("article");
let articleText = "";
let retired = false;
let leftPattern = "";
let totalWords = null;
let seen = 0;

// This isolated view can be read without a history record. Keep its estimate in this document only.
function readerMinutes() {
  if (retired || !leftPattern || !articleText) return;
  const site = document.getElementById("reader-site");
  if (!site) return;
  totalWords ??= (articleText.match(/[\p{L}\p{N}][\p{L}\p{M}\p{N}'’]*/gu) || []).length;
  const root = document.scrollingElement || document.documentElement;
  const reached = Math.floor((root.scrollTop + root.clientHeight) * 100 / Math.max(1, root.scrollHeight));
  if (!Number.isFinite(reached)) return;
  seen = Math.max(seen, Math.min(100, reached));
  const minutes = Math.max(1, Math.ceil(totalWords * (100 - seen) / 20000));
  const left = totalWords < 150 || seen >= 90 ? "" : leftPattern.replace("%1$d", minutes.toLocaleString());
  const text = site.dataset.host + (left ? " · " + left : "");
  if (site.textContent !== text) site.textContent = text;
}

function retireMinutes() {
  leftPattern = "";
  globalThis.window?.removeEventListener("scroll", readerMinutes);
  globalThis.window?.removeEventListener("resize", readerMinutes);
}


function disconnect() {
  if (retired) return;
  retired = true;
  retireMinutes();
  native.disconnect();
}

globalThis.window?.addEventListener("pagehide", disconnect);
native.onDisconnect?.addListener(() => { retired = true; retireMinutes(); });

const excluded = new Set([
  "form", "input", "button", "select", "option", "textarea", "output", "datalist",
  "iframe", "frame", "object", "embed", "template", "script", "style", "noscript",
]);
const fieldRoles = new Set([
  "form", "textbox", "searchbox", "combobox", "spinbutton", "slider", "listbox", "option",
  "checkbox", "radio", "radiogroup", "switch", "button", "scrollbar", "meter", "progressbar",
]);
const block = new Set([
  "article", "blockquote", "dd", "div", "dl", "dt", "h1", "h2", "h3", "h4", "h5", "h6",
  "li", "p", "pre", "section", "table", "tr",
]);
const MAX_TEXT = 120000;

function excludeFields(doc) {
  for (const node of doc.getElementsByTagName("*")) {
    const roles = (node.getAttribute("role") || "").toLowerCase().split(/\s+/);
    if (excluded.has(node.localName) || node.getAttribute("contenteditable") != null ||
        node.getAttribute("hidden") != null || node.getAttribute("aria-hidden") === "true" ||
        roles.some(role => fieldRoles.has(role))) {
      node.parentNode?.removeChild(node);
    }
  }
}

function readingText(root) {
  let text = "";
  const addBreak = () => {
    text = text.trimEnd();
    if (text) text += "\n\n";
  };
  function visit(node) {
    if (text.length >= MAX_TEXT) return;
    if (node.nodeType === 3) {
      text += node.textContent.replace(/\s+/gu, " ").slice(0, MAX_TEXT - text.length);
      return;
    }
    if (block.has(node.localName)) addBreak();
    if (node.localName === "br") text += "\n";
    for (const child of node.childNodes) visit(child);
    if (block.has(node.localName)) addBreak();
  }
  visit(root);
  return text.trim().replace(/[\t ]*\n[\t ]*/g, "\n").replace(/\n{3,}/g, "\n\n");
}

async function render() {
  try {
    let serialized;
    // The component writes the cache on a separate extension port from the reader startup.
    for (let attempt = 0; attempt < 30 && !serialized; attempt++) {
      if (retired) return;
      serialized = await browser.runtime.sendMessage({ action: "getSerializedDoc", id: cacheId });
      if (retired) return;
      if (!serialized) await new Promise(resolve => setTimeout(resolve, 50));
    }
    if (!serialized) throw new Error("Reader cache unavailable");
    const source = new URL(sourceUrl);
    if (!["https:", "http:"].includes(source.protocol)) throw new Error("Invalid document URL");
    const parsed = new JSDOMParser().parse(serialized, source.href);
    excludeFields(parsed);
    const language = parsed.documentElement?.getAttribute("lang") || "";
    const result = new Readability(parsed, { serializer: element => element }).parse();
    if (!result) throw new Error("No readable text");
    articleText = readingText(result.content);
    if (!articleText) throw new Error("Empty readable text");

    document.documentElement.lang = language;
    document.documentElement.dir = result.dir === "rtl" ? "rtl" : "auto";
    document.getElementById("title").textContent = (result.title || "").slice(0, 300);
    article.textContent = articleText;
    readerMinutes();
    native.postMessage({ type: "article", title: result.title?.slice(0, 300), text: articleText, language });
  } catch (_failure) {
    if (!retired) native.postMessage({ type: "unavailable" });
  }
}

function highlight(start, end) {
  if (!Number.isInteger(start) || !Number.isInteger(end) ||
      start < 0 || end <= start || end > articleText.length) {
    article.textContent = articleText;
    return;
  }
  const marked = document.createElement("mark");
  marked.textContent = articleText.slice(start, end);
  article.replaceChildren(articleText.slice(0, start), marked, articleText.slice(end));
  const rect = marked.getBoundingClientRect();
  if (rect.top < 0 || rect.bottom > innerHeight) marked.scrollIntoView({ block: "center" });
}

native.onMessage.addListener(message => {
  if (retired) return;
  if (message.action === "close-port") return disconnect();
  const settings = document.documentElement.dataset;
  if (message.type === "style") {
    if (message.line === true) {
      settings.line = message.night === true ? "night" : "day";
      if (!document.getElementById("reader-site")) {
        const site = document.createElement("div");
        site.id = "reader-site";
        try { site.textContent = new URL(sourceUrl).hostname; } catch { return; }
        site.dataset.host = site.textContent;
        article.before(site);
      }
    } else {
      retireMinutes();
      document.getElementById("reader-site")?.remove();
      delete settings.line;
    }
    settings.theme = message.theme;
    settings.size = message.size;
    settings.spacing = message.spacing;
    if (message.line === true && typeof message.left === "string") {
      leftPattern = message.left;
      window.addEventListener("scroll", readerMinutes, { passive: true });
      window.addEventListener("resize", readerMinutes);
      readerMinutes();
    }
  } else if (message.type === "highlight") {
    highlight(message.start, message.end);
  }
});

render();
