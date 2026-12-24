// SPDX-License-Identifier: MPL-2.0
// Wrap only the native port in the packaged readerability script. The component calls
// disconnect on pagehide and creates a new port on pageshow.
function readerSourcePort(native) {
  /* PHONE_FIELDS */
  let boxes;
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
  // Read one displayed size beside the active file input. No field values or form text leave the page.
  function fileLimit(message) {
    if (retired || document.hidden || window.top !== window || !message.id || message.url !== location.href) return;
    let bytes = null;
    const input = document.activeElement;
    if (input?.localName === 'input' && input.type === 'file' && input.isConnected && input.form) {
      const form = input.form;
      const one = form.querySelectorAll('input[type="file" i]').length === 1;
      const parts = [];
      let room = 1024;
      const blocked = 'input,textarea,button,select,output,script,style,template,[hidden],[aria-hidden="true"],[contenteditable],[role~="textbox"]';
      const read = (element, depth) => {
        if (depth > 6 || room <= 0 || element.matches(blocked) || element.closest('form') !== form ||
            element.localName === 'label' && element.control !== input) return;
        const style = window.getComputedStyle(element);
        if (style.display === 'none' || style.visibility !== 'visible') return;
        for (const node of element.childNodes) {
          if (room-- <= 0) break;
          if (node.nodeType === 3) {
            const text = node.nodeValue.slice(0, room);
            room -= text.length;
            parts.push(text);
          } else if (node.nodeType === 1) read(node, depth + 1);
        }
      };
      if (one && form.contains(input)) read(form, 0);
      else for (const label of input.labels || []) read(label, 0);
      if (room > 0) {
        const sizes = Array.from(parts.join(' ').matchAll(/(?:^|[^\w.,+-])(\d{1,8}(?:\.\d{1,3})?)\s*(KB|MB)\b/gi));
        if (sizes.length === 1) {
          const value = Math.round(Number(sizes[0][1]) * (sizes[0][2].toUpperCase() === 'MB' ? 1000000 : 1000));
          if (value > 0 && Number.isSafeInteger(value)) bytes = value;
        }
      }
    }
    native.postMessage({type: 'fileLimit', id: message.id, url: message.url, bytes});
  }
  // The native reader selects one temporary, top-level document after Start.
  const groupIgnore = 'form,input,textarea,select,button,output,object,embed,iframe,frame,template,' +
    'script,style,noscript,nav,header,footer,aside,[contenteditable],[hidden],[aria-hidden="true"],' +
    '[role="form"],[role="textbox"],[role="searchbox"],[role="combobox"],[role="spinbutton"]';
  let groupPage;
  function readGroup(message) {
    if (retired || document.hidden || window.top !== window || !message.id || message.url !== location.href) return;
    groupPage = undefined;
    let text = null, signIn = false;
    try {
      const copy = document.cloneNode(true);
      signIn = !!copy.querySelector('input[type="password"]');
      if (!signIn) {
        copy.querySelectorAll(groupIgnore).forEach(node => node.remove());
        const main = copy.querySelector('main,article,[role="main"]')?.textContent;
        let article;
        if (typeof Readability === 'function') article = new Readability(copy, {maxElemsToParse: 25000}).parse();
        const words = (article?.textContent || main || '').trim();
        if (words.length <= 160000) text = words;
      }
    } catch { return; }
    if (!retired && !document.hidden && message.url === location.href) {
      if (text && !signIn) groupPage = {id: message.id, url: message.url};
      native.postMessage({type: 'groupText', id: message.id, url: message.url, text, signIn});
    }
  }
  // Watch requests the bounds of just the matching words. No selections, scrolling or page writes.
  function groupLine(message) {
    if (retired || document.hidden || window.top !== window || !groupPage || message.url !== location.href ||
        message.url !== groupPage.url || message.id !== groupPage.id || typeof message.words !== 'string' ||
        !message.words.length || message.words.length > 96) return;
    groupPage = undefined;
    let line = null;
    try {
      const root = document.querySelector('main,article,[role="main"]') || document.body;
      const nodes = document.createTreeWalker(root, NodeFilter.SHOW_TEXT);
      const width = window.innerWidth, height = window.innerHeight;
      for (let i = 0; i < 25000; ++i) {
        const node = nodes.nextNode();
        if (!node) break;
        if (!node.parentElement || node.parentElement.closest(groupIgnore)) continue;
        const start = node.data.indexOf(message.words);
        if (start < 0) continue;
        const range = document.createRange();
        range.setStart(node, start);
        range.setEnd(node, start + message.words.length);
        const rect = range.getBoundingClientRect();
        if (rect.width > 0 && rect.height > 0 && rect.left >= 0 && rect.right <= width &&
            rect.top >= 0 && rect.bottom < height) {
          line = [rect.left / width, rect.right / width, rect.bottom / height];
          break;
        }
      }
    } catch { /* Still finish the reading if the words have moved. */ }
    if (!retired && !document.hidden && message.url === location.href)
      native.postMessage({type: 'groupLine', id: message.id, url: message.url, line});
  }
  // One explicit owner request. Never load a picture or read form contents to prepare a printout.
  function printArticle(message) {
    if (document.hidden || window.top !== window || !message.id || message.url !== location.href) return;
    const answer = reading => {
      if (!retired && !document.hidden && message.url === location.href) {
        native.postMessage({type: 'printArticle', id: message.id, url: message.url, reading});
      }
    };
    try {
      const copy = document.cloneNode(true);
      const forms = 'form,input,button,select,option,textarea,output,datalist,iframe,frame,object,embed,' +
        'template,script,style,noscript,[contenteditable],[hidden],[aria-hidden="true"],' +
        '[role~="form"],[role~="textbox"],[role~="searchbox"],[role~="combobox"],[role~="spinbutton"],' +
        '[role~="slider"],[role~="listbox"],[role~="option"],[role~="checkbox"],[role~="radio"],' +
        '[role~="radiogroup"],[role~="switch"],[role~="button"],[role~="scrollbar"],[role~="meter"],[role~="progressbar"]';
      copy.querySelectorAll(forms).forEach(node => node.remove());
      const extracted = new Readability(copy, {maxElemsToParse: 25000, serializer: element => element}).parse();
      if (!extracted?.content || !extracted.textContent.trim()) return answer(null);

      const loaded = new Map();
      for (const image of document.images) {
        if (image.complete && image.naturalWidth > 0 && image.naturalHeight > 0 && !image.closest(forms)) {
          loaded.set(image.src, image);
        }
      }
      const items = [];
      const links = [];
      let text = '';
      let letters = 0;
      let photos = 0;
      let bytes = 0;
      function flush() {
        const words = text.replace(/\s+/gu, ' ').trim();
        if (words) {
          letters += words.length;
          if (letters > 120000 || items.length >= 4096) throw new Error('Article too long');
          items.push({words});
        }
        text = '';
      }
      function picture(node) {
        const source = loaded.get(node.src);
        if (!source || photos >= 24 || bytes >= 2000000) return;
        try {
          const canvas = document.createElement('canvas');
          const scale = Math.min(1, 960 / Math.max(source.naturalWidth, source.naturalHeight));
          canvas.width = Math.max(1, Math.round(source.naturalWidth * scale));
          canvas.height = Math.max(1, Math.round(source.naturalHeight * scale));
          const paint = canvas.getContext('2d');
          paint.fillStyle = 'white';
          paint.fillRect(0, 0, canvas.width, canvas.height);
          paint.drawImage(source, 0, 0, canvas.width, canvas.height);
          const encoded = canvas.toDataURL('image/jpeg', .82);
          if (!encoded.startsWith('data:image/jpeg;base64,') || bytes + encoded.length > 2000000) return;
          bytes += encoded.length;
          photos++;
          items.push({jpeg: encoded.substring(encoded.indexOf(',') + 1)});
        } catch (_) { /* The browser can forbid copying a picture from another origin. */ }
      }
      function visit(node) {
        if (node.nodeType === 3) {
          text += node.textContent;
          if (text.length > 160000) throw new Error('Paragraph too long');
          return;
        }
        if (node.localName === 'img') { flush(); picture(node); return; }
        const block = /^(?:article|blockquote|br|dd|div|dl|dt|h[1-6]|li|p|pre|section|table|tr)$/.test(node.localName);
        if (block) flush();
        if (node.localName === 'a' && links.length < 200) {
          const words = node.textContent.replace(/\s+/gu, ' ').trim();
          const href = node.getAttribute('href');
          if (words && words.length <= 500 && href && href.length <= 4096) {
            try {
              const url = new URL(href, location.href);
              if (/^https?:$/.test(url.protocol) && !url.username && !url.password && url.href.length <= 4096) {
                links.push({words, address: url.href});
              }
            } catch (_) { /* A malformed target remains plain words. */ }
          }
        }
        for (const child of node.childNodes) visit(child);
        if (block) flush();
      }
      visit(extracted.content);
      flush();
      answer(letters ? {title: (extracted.title || '').slice(0, 300), items, links} : null);
    } catch (_) { answer(null); }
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
    boxes?.close();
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
          else if (message.action === 'phoneFields') {
            if (message.command === 'observe' || message.command === 'retire') {
              boxes?.close();
              boxes = message.command === 'observe' ? linePhoneFields(native) : null;
            }
            boxes?.receive(message);
          }
          else if (message.action === 'pagePicture') {
            if (!picture && !message.end) picture = linePictureScroll(native);
            picture?.receive(message);
          }
          else if (message.action === 'documentPart') documentPart(message);
          else if (message.action === 'documentStatus') documentStatus(message);
          else if (message.action === 'fileLimit') fileLimit(message);
          else if (message.action === 'readGroup') readGroup(message);
          else if (message.action === 'groupLine') groupLine(message);
          else if (message.action === 'printArticle') printArticle(message);
          else if (message.action === 'readPosition') reading(message);
          else if (message.action === 'forgetReading') { if (forget) forget(); }
          else receive(message);
        });
      },
    },
  };
}
