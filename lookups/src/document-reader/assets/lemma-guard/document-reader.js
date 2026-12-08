// SPDX-License-Identifier: MPL-2.0
(() => {
  const NATIVE_APP = 'lemma_reader';
  const EXCLUDED = 'script, style, noscript, template, input, textarea, select, iframe, form, ' +
    '[hidden], [inert], [aria-hidden=true], [contenteditable=true]';
  const CHROME = 'nav, header, footer, aside, [role=navigation], [role=banner], [role=contentinfo]';
  const MAX_TEXT_NODES = 6000;
  const send = message => browser.runtime.sendNativeMessage(NATIVE_APP, message);

  function visible(node, publicPage) {
    for (let element = node; element; element = element.parentElement) {
      if (element.matches(EXCLUDED) || (publicPage && element.matches(CHROME))) return false;
      const style = getComputedStyle(element);
      if (style.display === 'none' || style.visibility !== 'visible' || Number(style.opacity) === 0) return false;
    }
    return true;
  }

  function text(root, limit, publicPage = false) {
    const reader = document.createTreeWalker(root, NodeFilter.SHOW_TEXT);
    const words = [];
    let remaining = limit;
    for (let count = 0; count < MAX_TEXT_NODES && remaining > 0; count += 1) {
      const node = reader.nextNode();
      if (!node) break;
      if (!visible(node.parentElement, publicPage)) continue;
      const value = node.data.slice(0, limit * 2)
        .replace(/[\u0000-\u001f\u007f\u200b-\u200f\u202a-\u202e\u2066-\u2069\ufeff]/g, ' ')
        .replace(/\s+/g, ' ').trim().slice(0, remaining);
      if (value) {
        words.push(value);
        remaining -= value.length + 1;
      }
    }
    return words.join(' ');
  }

  function link(element) {
    const href = element.getAttribute('href');
    if (!element.matches('a[href]') || element.hasAttribute('download') || !href) return null;
    try {
      // Page-supplied <base> has no effect on either extraction or navigation.
      const url = new URL(href, location.href);
      if (url.origin === location.origin && url.protocol === 'https:' && !url.hash &&
          !url.username && !url.password && url.href.length <= 2048) return url.href;
    } catch {
      // Malformed links are excluded from the result.
    }
    return null;
  }

  function waitFor(selector, timeoutMs) {
    const ready = () => (!selector || document.querySelector(selector)) && document.readyState !== 'loading';
    if (ready()) return Promise.resolve(true);
    return new Promise(resolve => {
      const check = () => { if (ready()) finish(true); };
      const observer = new MutationObserver(check);
      const timer = setTimeout(() => finish(false), timeoutMs);
      function finish(ready) {
        observer.disconnect();
        document.removeEventListener('DOMContentLoaded', check);
        clearTimeout(timer);
        resolve(ready);
      }
      observer.observe(document, { childList: true, subtree: true, attributes: true });
      document.addEventListener('DOMContentLoaded', check);
    });
  }

  // Only role, name and form metadata go to the native BF4 classifier. Field values stay in the DOM.
  function reviewElements() {
    const result = [];
    const selector = 'input[type=password], input[autocomplete], form[action], iframe, ' +
      'h1, h2, h3, h4, h5, h6, [role=heading], button, [role=button], a[href]';
    for (const element of document.querySelectorAll(selector)) {
      if (result.length >= 128) break;
      const type = element.matches('input') ? element.type : '';
      const role = element.matches('input') ? 'textbox' :
        element.matches('iframe') ? 'frame' :
        element.matches('h1, h2, h3, h4, h5, h6, [role=heading]') ? 'heading' :
        element.matches('a') ? 'link' : element.matches('form') ? 'form' : 'button';
      const name = role === 'textbox' || role === 'form' ? '' :
        (element.getAttribute('aria-label') || text(element, 240)).slice(0, 240);
      const metadata = {
        role, name, type, autocomplete: (element.getAttribute('autocomplete') || '').slice(0, 100),
      };
      if (role === 'form') {
        try {
          const target = new URL(element.getAttribute('action'), location.href);
          if (target.protocol === 'https:' && !target.username && !target.password) {
            metadata.formAction = (target.origin + target.pathname).slice(0, 2048);
          }
        } catch {
          // A malformed destination contributes no evidence.
        }
      }
      result.push(metadata);
    }
    return result;
  }

  function extract(config) {
    if (config.publicReadability) {
      const landmark = document.querySelector('main, article, [role=main]');
      const preferred = landmark && visible(landmark, true) ? text(landmark, 4000, true) : '';
      const publicText = preferred || (document.body ? text(document.body, 4000, true) : '');
      if (config.research === true) return { publicText, title: document.title.slice(0, 500), review: reviewElements() };
      return { publicText, rows: [] };
    }
    const rows = [];
    for (const row of document.querySelectorAll(config.rowSelector)) {
      if (rows.length >= config.maxRows) break;
      if (!visible(row, false)) continue;
      const fields = {};
      for (const field of config.fields) {
        const node = row.querySelector(field.selector);
        if (!node || !visible(node, false)) continue;
        const value = field.kind === 'link' ? link(node) : text(node, field.maxLength);
        if (value) fields[field.name] = value;
      }
      if (Object.keys(fields).length) rows.push(fields);
    }
    return { rows };
  }

  async function read() {
    const config = await send({ type: 'ready' });
    if (config?.type !== 'read') return;
    try {
      if (await waitFor(config.readySelector, config.timeoutMs)) {
        await send({ type: 'result', ...extract(config) });
        return;
      }
    } catch {
      // A malformed selector or unavailable DOM is a failed read.
    }
    await send({ type: 'failed' });
  }

  // The delegate exists only in the dedicated reader session. Unavailable providers receive no DOM data.
  read().catch(() => {});
})();
