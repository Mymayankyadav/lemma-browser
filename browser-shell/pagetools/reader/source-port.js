// SPDX-License-Identifier: MPL-2.0
// Wrap only the native port in the packaged readerability script. The component calls
// disconnect on pagehide and creates a new port on pageshow.
function readerSourcePort(native) {
  /* PAGE_PICTURE */
  let picture;
  /* DOCUMENT_PARTS */
  let styleSheet;
  function clearStyle() {
    styleSheet?.remove();
    styleSheet = undefined;
  }
  function pageStyle(message) {
    if (window.top !== window || message.url !== location.href ||
        !['ORIGINAL','PAPER','DARK'].includes(message.tone) || typeof message.wider !== 'boolean') return;
    clearStyle();
    const rules = [];
    // Change text and backgrounds only. Do not replace image sources, paint filters or media.
    if (message.tone !== 'ORIGINAL') {
      const dark = message.tone === 'DARK';
      const ground = dark ? '#15191B' : '#F6EEDC';
      const ink = dark ? '#E6E9E7' : '#3B3222';
      const boxes = 'html,body,main,article,section,aside,header,footer,div,p,blockquote,ul,ol,li,dl,dd,dt,table,td,th,h1,h2,h3,h4,h5,h6,pre,code';
      rules.push(boxes + '{background-color:' + ground + ' !important;color:' + ink + ' !important}');
      rules.push(':is(span,b,strong,small,em,i,time,label,figcaption):not(svg *,math *){color:' + ink + ' !important}');
      rules.push(':is(a,a *):not(svg,svg *,img,video,picture,canvas){color:' + (dark ? '#9DB8FF' : '#28528A') + ' !important}');
    }
    if (message.wider) rules.push('p,li,dd,dt,blockquote,article,main{line-height:1.7 !important}');
    if (!rules.length) return;
    styleSheet = document.createElement('style');
    styleSheet.textContent = rules.join(' ');
    (document.head || document.documentElement).appendChild(styleSheet);
  }
  let parts;
  let retired = false;
  let forget;
  function documentPart(message) {
    if (document.hidden || window.top !== window || !message.id || message.url !== location.href) return;
    const points = message.points;
    if (!Array.isArray(points) || ![2, 4].includes(points.length) ||
        !points.every(n => Number.isFinite(n) && n >= 0 && n <= 1)) return;
    const view = window.visualViewport;
    const x = n => (view?.offsetLeft || 0) + n * (view?.width || window.innerWidth);
    const y = n => (view?.offsetTop || 0) + n * (view?.height || window.innerHeight);
    const hit = (a, b) => document.elementFromPoint(x(a), y(b));
    const media = 'iframe,object,embed,svg,canvas,video,picture,img,map,area,input,textarea,select,' +
      '[contenteditable],[role="slider"],[role="img"],[role="application"],[role="textbox"]';
    const safe = node => node && !node.closest(media) &&
      !/(?:^|[-_. ])map(?:s|[-_. ]|$)/i.test(node.className);
    let target = hit(points[0], points[1]);
    let allowed = Boolean(safe(target));
    if (points.length === 2) {
      const root = document.scrollingElement || document.documentElement;
      if (root.scrollTop > 0 || window.scrollY > 0 || view?.offsetTop > 0) allowed = false;
      for (let node = target; node; node = node.parentElement) {
        if (node.scrollTop > 0) allowed = false;
      }
    } else {
      const other = hit(points[2], points[3]);
      const middle = hit((points[0] + points[2]) / 2, (points[1] + points[3]) / 2);
      allowed = Boolean(allowed && safe(other) && safe(middle) &&
        [target, middle, other].some(node => node.closest('p,article,h1,h2,h3,h4,h5,h6,li,blockquote,pre,td') ||
          Array.from(node.childNodes).some(child => child.nodeType === 3 && /\S/.test(child.nodeValue))));
    }
    native.postMessage({type: 'documentPart', id: message.id, allowed});
  }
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
      if (retired || picture?.moving || document.hidden || message.url !== location.href) return;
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
    picture?.close();
    parts?.close();
    clearStyle();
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
          else if (message.action === 'pageStyle') pageStyle(message);
          else if (message.action === 'hidePart') {
            if (!parts && message.part !== 'clear') parts = lineHiddenParts(native);
            parts?.receive(message);
          }
          else if (message.action === 'pagePicture') {
            if (!picture && !message.end) picture = linePictureScroll(native);
            picture?.receive(message);
          }
          else if (message.action === 'documentPart') documentPart(message);
          else if (message.action === 'documentStatus') documentStatus(message);
          else if (message.action === 'readPosition') reading(message);
          else if (message.action === 'forgetReading') { if (forget) forget(); }
          else receive(message);
        });
      },
    },
  };
}
