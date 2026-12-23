// SPDX-License-Identifier: MPL-2.0
// Wrap only the native port in the packaged readerability script. The component calls
// disconnect on pagehide and creates a new port on pageshow.
function readerSourcePort(native) {
  let retired = false;
  let forget;
  function documentStatus(message) {
    if (document.hidden || window.top !== window || !message.id || message.url !== location.href) return;
    // Never fetch a page to check its status. Accept only this top-level network navigation.
    const entry = window.performance?.getEntriesByType('navigation')?.[0];
    if (!entry || entry.name?.split('#')[0] !== location.href.split('#')[0]) return;
    if (entry.responseStatus !== 404 || !document.body) return;
    const text = document.body.innerText;
    if (typeof text !== 'string') return;
    const words = typeof Intl.Segmenter === 'function'
      ? new Intl.Segmenter(undefined, {granularity: 'word'}).segment(text)
      : text.matchAll(/[\p{L}\p{N}]+(?:['’][\p{L}\p{N}]+)*/gu);
    let count = 0;
    for (const word of words) {
      if (word.isWordLike !== false && ++count >= 20) break;
    }
    native.postMessage({type: 'missingPage', id: message.id, short: count < 20});
  }
  function reading(message) {
    if (forget) forget();
    if (document.hidden || message.url !== location.href || !message.id || window.top !== window) return;
    let text;
    try {
      const safe = document.cloneNode(true);
      // Editable controls and their enclosing forms are never reading material.
      safe.querySelectorAll('form,input,select,textarea,button,iframe,object,embed,[contenteditable],[role="textbox"],[role="combobox"]').forEach(node => node.remove());
      const article = new Readability(safe, {maxElemsToParse: 25000}).parse();
      text = article?.textContent?.trim();
      if (!text || text.length > message.limit) return;
    } catch { return; }
    let previous = -1;
    let scrolled = false;
    const report = () => {
      if (retired || document.hidden || message.url !== location.href) return;
      const root = document.scrollingElement || document.documentElement;
      const percent = Math.min(100, Math.max(0, Math.floor((root.scrollTop + root.clientHeight) * 100 / Math.max(1, root.scrollHeight))));
      // A one-pixel move can reveal a line without changing the rounded percentage.
      const moved = root.scrollTop > 0 && root.scrollHeight > root.clientHeight;
      if (percent <= previous && (!moved || scrolled)) return;
      previous = Math.max(previous, percent);
      scrolled = scrolled || moved;
      const data = {type: 'reading', id: message.id, url: location.href, percent: previous, scrolled};
      if (text) data.text = text;
      text = null;
      native.postMessage(data);
    };
    forget = () => {
      window.removeEventListener('scroll', report);
      forget = null;
    };
    window.addEventListener('scroll', report, {passive: true});
    report();
  }
  function disconnect() {
    if (retired) return;
    retired = true;
    if (forget) forget();
    native.disconnect();
  }
  return {
    disconnect,
    postMessage(message) {
      if (!retired) native.postMessage(message);
    },
    onMessage: {
      addListener(receive) {
        native.onMessage.addListener(message => {
          if (retired) return;
          if (message.action === 'close-port') disconnect();
          else if (message.action === 'documentStatus') documentStatus(message);
          else if (message.action === 'readPosition') reading(message);
          else if (message.action === 'forgetReading') { if (forget) forget(); }
          else receive(message);
        });
      },
    },
  };
}
