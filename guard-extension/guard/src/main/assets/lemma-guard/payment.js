// SPDX-License-Identifier: MPL-2.0
(() => {
  const app = 'lemma.payment';
  const schemes = new Set(['upi', 'tez', 'gpay', 'phonepe', 'paytmmp', 'bhim']);
  const controls = 'a, area, button, [role=button], input[type=button], input[type=submit]';
  const payWords = /^(?:pay(?: now| securely)?(?: (?:by|with|using|via)\b.*| [₹$€£].*| (?:inr|usd|eur|gbp|rs\.?)\s+.*)?|make (?:a )?payment|complete payment|submit payment|open (?:your |a )?upi app|भुगतान करें)$/i;
  const paymentText = /\b(?:payment (?:method|details|information)|pay(?:ment)? (?:by|with|via|using) (?:any )?(?:upi|card|net banking)|pay using a qr code|scan (?:the |this )?(?:upi )?qr(?: code)? to pay|upi (?:payment|collect(?: request)?|qr(?: code)?)|collect request|enter (?:your )?upi (?:id|pin))\b/i;
  const receiptText = /\b(?:payment (?:successful|completed?|received|confirmed)|paid\s+(?:₹|[$€£]|inr|usd|eur|gbp|rs\.?)[\s\d,.]+\s+(?:via|using|with))\b/i;
  const fieldText = /\b(?:card (?:number|no|holder|expiry|expiration|security code)|(?:credit|debit) card|cc (?:number|name|csc|exp)|cvv|cvc|upi (?:id|pin)|vpa)\b/i;
  const paymentPath = /\/(?:checkout\/pay(?:ment)?|pay|payments?)(?:\/|$)/i;
  const currency = /(?:₹|[$€£]|(?:INR|USD|EUR|GBP|Rs\.?)[ \u00a0]+)[ \u00a0]*(?:[0-9]{1,3}(?:,[0-9]{2,3})+|[0-9]{1,10})(?:\.[0-9]{1,2})?(?![0-9]|[.,][0-9])/gi;
  const standaloneCurrency = new RegExp('^' + currency.source + '$', 'i');
  const leadingCurrency = new RegExp('^' + currency.source, 'i');
  const totalLabel = /^(?:payment amount|amount (?:due|payable|to pay)|(?:grand |order )?total(?: due| payable)?|to pay)(?=$|[ \t:])[ \t]*:?[ \t]*/i;
  const otherTotals = /\b(?:balance|sub ?total|discount|refund|savings|shipping|tax(?:es)?|fees?)\b/i;
  const transparentColor = /^transparent$|^rgba\([^)]*,\s*0(?:\.0+)?\)$|\/\s*0(?:\.0+)?%?\)$/;
  const zeroOpacityFilter = /(?:^|\)\s*)opacity\(\s*(?:0+(?:\.0*)?|\.0+)%?\s*\)/;
  const label = element => (element.getAttribute('aria-label') || element.innerText ||
    element.getAttribute('alt') || (element.matches('input[type=button], input[type=submit]') ? element.value : '') ||
    '').replace(/\s+/g, ' ').trim().slice(0, 180);
  const parentElement = element => element.parentElement ?? element.getRootNode().host;
  function opaque(element) {
    for (let current = element; current; current = parentElement(current)) {
      if (getComputedStyle(current).opacity === '0') return false;
    }
    return true;
  }
  function visible(element) {
    const style = getComputedStyle(element);
    const textVisible = !['hidden', 'collapse'].includes(style.visibility);
    if (style.display !== 'contents') return textVisible && element.getClientRects().length > 0 && opaque(element);
    if (!opaque(element)) return false;
    // A contents-only anchor or shadow host can still paint a clickable label.
    const children = element.assignedNodes?.({ flatten: true }) ?? (shadowTree(element) ?? element).childNodes;
    return Array.from(children).some(node => {
      if (node.nodeType === Node.ELEMENT_NODE) return visible(node);
      if (!textVisible || node.nodeType !== Node.TEXT_NODE || !node.data.trim()) return false;
      const range = element.ownerDocument.createRange();
      range.selectNode(node);
      const { width, height } = range.getBoundingClientRect();
      return width > 0 && height > 0;
    });
  }
  const mutationOptions = { subtree: true, childList: true, attributes: true, characterData: true };
  const inputEvents = ['pointerdown', 'pointerup', 'mousedown', 'mouseup', 'touchstart', 'touchend', 'click', 'beforeinput', 'submit'];
  const getShadowRoot = Object.getOwnPropertyDescriptor(Element.prototype, 'openOrClosedShadowRoot')?.get;
  const shadowTree = element => getShadowRoot ? getShadowRoot.call(element) :
    (browser.dom?.openOrClosedShadowRoot?.(element) ?? element.shadowRoot);
  let observedRoots = new WeakSet();
  const watchedShadows = new WeakSet();
  const maskCovers = new WeakSet();
  const captureStyles = new WeakMap();
  const captureLabelRules = '*::marker, select optgroup::before, select option[label]::before {content:none!important}';
  let captureLabelRule;
  const maskStyle = {
    position: 'absolute', left: '0px', top: '0px', width: '0px', height: '0px',
    'pointer-events': 'none', 'z-index': '2147483647',
  };

  function emptyPaintMask(element) {
    if (!(element instanceof HTMLDivElement) || element.attributes.length !== 2 ||
        element.getAttribute('aria-hidden') !== 'true' || element.childNodes.length !== 0 ||
        element.style.length !== Object.keys(maskStyle).length + 1 ||
        element.style.getPropertyPriority('all') !== 'important' ||
        ![element.style.getPropertyValue('all'), element.style.display].includes('initial') ||
        !Object.entries(maskStyle).every(([key, value]) => element.style.getPropertyValue(key) === value &&
          element.style.getPropertyPriority(key) === 'important')) return false;
    const root = shadowTree(element);
    if (!root || root.mode !== 'closed' || root.childNodes.length === 0 ||
        !Array.from(root.childNodes).every(box => box instanceof HTMLDivElement && box.childNodes.length === 0 &&
          box.attributes.length === 1 && box.style.position === 'absolute' && box.style.pointerEvents === 'none' &&
          /^rgb\(\d+, \d+, \d+\)$/.test(box.style.background) &&
          Array.from(box.style).every(key => key.startsWith('background') ||
            ['position', 'left', 'top', 'width', 'height', 'pointer-events'].includes(key)))) return false;
    observer.observe(root, mutationOptions);
    maskCovers.add(element);
    return true;
  }

  function isCaptureStyle(element, target) {
    const captureRoot = target === target.ownerDocument?.documentElement ||
      target.nodeType === Node.DOCUMENT_FRAGMENT_NODE && target.host;
    if (!captureRoot || element.localName !== 'style' || element.namespaceURI !== 'http://www.w3.org/1999/xhtml' ||
        element.attributes.length !== 0 || element.childNodes.length !== 1 ||
        element.firstChild.nodeType !== Node.TEXT_NODE || element.textContent !== captureLabelRules) return false;
    // The page mapper installs this rule while capturing an ordinary page read.
    if (element.sheet) {
      if (captureLabelRule === undefined) {
        const template = new CSSStyleSheet();
        template.replaceSync(captureLabelRules);
        captureLabelRule = template.cssRules[0]?.cssText;
      }
      const rules = element.sheet.cssRules;
      if (rules.length !== 1 || rules[0].cssText !== captureLabelRule) return false;
    }
    captureStyles.set(element, target);
    return true;
  }

  function recordMutations(records) {
    let changed = false;
    for (const record of records) {
      const target = record.target;
      const overlay = target === document.documentElement;
      if (record.type !== 'childList' ||
          !Array.from(record.addedNodes).every(element => overlay && emptyPaintMask(element) || isCaptureStyle(element, target)) ||
          !Array.from(record.removedNodes).every(element => overlay && maskCovers.has(element) || captureStyles.get(element) === target)) {
        changed = true;
      }
    }
    if (changed) revision++;
    return changed;
  }

  function linkHref(element) {
    const raw = element?.getAttribute('href');
    // Apply the URL parser's ASCII padding and line-break normalization to literal links.
    return raw == null ? raw : raw.replace(/^[\x00-\x20]+|[\x00-\x20]+$|[\t\n\r]/g, '');
  }

  function paymentLink(raw) {
    const schemeEnd = raw?.indexOf(':') ?? -1;
    if (schemeEnd < 1) return false;
    const scheme = raw.slice(0, schemeEnd).toLowerCase();
    if (schemes.has(scheme)) return true;
    if (scheme !== 'intent' || !raw.endsWith(';end')) return false;
    const fields = raw.split('#Intent;')[1]?.split(';').filter(field => field.startsWith('scheme='));
    return fields?.length === 1 && schemes.has(fields[0].slice(7).toLowerCase());
  }

  function absolutePaymentHref(raw) {
    try {
      return new URL(raw).href;
    } catch {
      return null;
    }
  }

  function gatewayUrl(raw, base) {
    try {
      const url = new URL(raw, base);
      const host = url.hostname.replace(/\.$/, '');
      return ['http:', 'https:'].includes(url.protocol) && gatewayHosts.some(domain =>
        host === domain || host.endsWith('.' + domain));
    } catch {
      return false;
    }
  }

  function paymentField(field) {
    const autocomplete = field.getAttribute('autocomplete') ?? '';
    const names = [field.name, field.id, field.placeholder, label(field),
      ...Array.from(field.labels ?? [], label)];
    return /\b(?:cc-(?:number|name|given-name|family-name|additional-name|csc|exp|exp-month|exp-year|type)|transaction-(?:amount|currency))\b/i.test(autocomplete)
      || fieldText.test(names.filter(Boolean).join(' ').replace(/([a-z])([A-Z])/g, '$1 $2').replace(/[_-]/g, ' '));
  }

  function visibleAmounts(text, visibleText = text) {
    const values = new Map();
    for (const match of text.matchAll(currency)) {
      const raw = match[0];
      if (visibleText.slice(match.index, match.index + raw.length) !== raw) continue;
      const amount = raw.replace(/\u00a0/g, ' ').replace(/^(₹|[$€£]) +/, '$1').replace(/ +/g, ' ').toUpperCase()
        .replace(/^RS\.? /, 'Rs. ');
      const digits = amount.search(/[0-9]/);
      const prefix = amount.slice(0, digits).trim();
      const unit = ['₹', 'INR', 'Rs.'].includes(prefix) ? 'INR' : prefix;
      const [whole, fraction = ''] = amount.slice(digits).replaceAll(',', '').split('.');
      const key = unit + whole.replace(/^0+(?=\d)/, '') + '.' + fraction.padEnd(2, '0');
      if (!values.has(key)) values.set(key, amount);
    }
    return [...values.values()];
  }

  function hasAmountText(element, style, bounds) {
    const fill = style.webkitTextFillColor;
    const color = fill && fill !== 'currentcolor' ? fill : style.color;
    if (transparentColor.test(color)) return false;
    if (!color.startsWith('rgb(') || style.textShadow !== 'none' || parseFloat(style.webkitTextStrokeWidth) > 0) return true;
    return !matchesAmountBackdrop(element, style, bounds, color);
  }

  function matchesAmountBackdrop(element, style, bounds, color) {
    // A solid matching fill hides the glyphs only where it covers their bounds.
    for (let ancestor = element; ancestor; ancestor = parentElement(ancestor)) {
      const paint = ancestor === element ? style : getComputedStyle(ancestor);
      if (paint.display === 'contents' || paint.visibility !== 'visible') continue;
      if (paint.backgroundImage !== 'none' || paint.appearance !== 'none' || paint.mixBlendMode !== 'normal') return false;
      if (transparentColor.test(paint.backgroundColor)) continue;
      if (paint.backgroundColor !== color || paint.backgroundClip !== 'border-box' || paint.borderRadius !== '0px' ||
          ancestor.getClientRects().length !== 1) return false;
      const box = ancestor.getBoundingClientRect();
      return bounds.left >= box.left && bounds.right <= box.right && bounds.top >= box.top && bounds.bottom <= box.bottom;
    }
    const doc = element.ownerDocument;
    const win = doc.defaultView;
    if (!win) return false;
    // A transparent same-origin frame can show the embedding page through its canvas.
    const frame = win.frameElement;
    if (frame) return matchesAmountBackdrop(frame, getComputedStyle(frame), frame.getBoundingClientRect(), color);
    const scheme = win.getComputedStyle(doc.documentElement).colorScheme;
    return win === win.top && color === 'rgb(255, 255, 255)' && ['normal', 'light', 'only light'].includes(scheme) &&
      !win.matchMedia('(forced-colors: active)').matches &&
      !(scheme === 'normal' && win.matchMedia('(prefers-color-scheme: dark)').matches);
  }

  function renderedLines(root) {
    const owner = root.ownerDocument;
    const walker = owner.createTreeWalker(root, NodeFilter.SHOW_TEXT);
    const range = owner.createRange();
    const lines = [];
    let previousBlock;
    for (let node = walker.nextNode(); node; node = walker.nextNode()) {
      const parent = node.parentElement;
      if (!parent || !node.data.trim() || !opaque(parent)) continue;
      const style = getComputedStyle(parent);
      if (['hidden', 'collapse'].includes(style.visibility)) continue;
      range.selectNode(node);
      const bounds = range.getBoundingClientRect();
      if (bounds.width <= 0 || bounds.height <= 0 ||
          !hasAmountText(parent, style, bounds) || !insideAmountClip(bounds, parent, false)) continue;
      // Keep character offsets aligned while withholding every offscreen currency character.
      const visibleText = insideAmountClip(bounds, parent) ? node.data : node.data.replace(/\S/g, '\ufffc');
      let block = parent;
      while (block.parentElement && getComputedStyle(block).display.startsWith('inline')) block = block.parentElement;
      if (block === previousBlock) {
        lines[lines.length - 1].text += node.data;
        lines[lines.length - 1].visibleText += visibleText;
      } else lines.push({ text: node.data, visibleText });
      previousBlock = block;
    }
    // Preserve labels and empty-root boundaries as context, without exposing hidden amounts.
    if (lines.length === 0) lines.push({ text: '', visibleText: '' });
    return lines.map(line => ({ text: line.text.replace(/\s+/g, ' ').trim(),
      visibleText: line.visibleText.replace(/\s+/g, ' ').trim() }));
  }

  function insideAmountClip(bounds, element, checkViewport = true) {
    if (checkViewport) {
      const view = element.ownerDocument.defaultView;
      if (!view) return false;
      // Layout bounds also exist offscreen, including beyond a zoomed visual viewport.
      const viewport = view.visualViewport;
      const left = viewport?.offsetLeft ?? 0;
      const top = viewport?.offsetTop ?? 0;
      if (bounds.right <= left || bounds.bottom <= top ||
          bounds.left >= left + (viewport?.width ?? view.innerWidth) ||
          bounds.top >= top + (viewport?.height ?? view.innerHeight)) return false;
    }
    for (let ancestor = element; ancestor; ancestor = parentElement(ancestor)) {
      const style = getComputedStyle(ancestor);
      if (style.display === 'contents') continue;
      if (style.clip !== 'auto' || style.clipPath !== 'none' || style.maskImage !== 'none' ||
          zeroOpacityFilter.test(style.filter)) return false;
      if (style.display === 'inline') continue;
      if (style.overflowX === 'visible' && style.overflowY === 'visible') continue;
      const clip = ancestor.getBoundingClientRect();
      if (style.overflowX !== 'visible' && (bounds.left < clip.left || bounds.right > clip.right) ||
          style.overflowY !== 'visible' && (bounds.top < clip.top || bounds.bottom > clip.bottom)) return false;
    }
    // A reachable iframe can lay out text even if its embedding box is clipped.
    const frame = element.ownerDocument.defaultView?.frameElement;
    if (!frame) return true;
    const frameBounds = frame.getBoundingClientRect();
    return frameBounds.width > 0 && frameBounds.height > 0 && visible(frame) && insideAmountClip(frameBounds, frame, checkViewport);
  }

  function scan(force = false, reader = false) {
    const body = document.body;
    if (!body) return { payment: force, amount: null, private: true };
    const roots = [body];
    const hiddenRoots = new Set();
    const addRoot = (root, observed, hidden) => {
      if (!root || roots.includes(root)) return;
      roots.push(root);
      if (hidden) hiddenRoots.add(root);
      if (mode && !observedRoots.has(observed)) {
        observedRoots.add(observed);
        observer.observe(observed, mutationOptions);
        watchGeometry(observed);
        watchViewport(observed.defaultView);
        revision++;
      }
    };
    for (const root of roots) {
      for (const element of root.querySelectorAll('*')) {
        const hidden = hiddenRoots.has(root);
        const shadow = shadowTree(element);
        if (shadow) {
          addRoot(shadow, shadow, hidden || !visible(element));
          if (shadow.mode === 'closed' && shadow.ownerDocument === document && !watchedShadows.has(shadow)) {
            // The window's composed path cannot see controls inside a closed root.
            watchedShadows.add(shadow);
            watchInput(shadow);
          }
        }
        if (element.matches('iframe, frame')) {
          const embedded = element.contentDocument;
          if (embedded?.body) addRoot(embedded.body, embedded, hidden || !visible(element));
        }
      }
    }
    const within = (selector, includeHidden = false) => roots
      .filter(root => includeHidden || !hiddenRoots.has(root)).flatMap(root => Array.from(root.querySelectorAll(selector)));
    const buttons = within(controls);
    const payButtons = buttons.filter(element => visible(element) && payWords.test(label(element)));
    const fields = within('input, select, textarea');
    const hints = within('img[alt], iframe[title], [role=img], [role=heading], h1, h2, h3');
    const embeddedText = roots.slice(1).filter(root => !hiddenRoots.has(root))
      .flatMap(root => Array.from(root.children).filter(visible).map(element => element.innerText));
    const text = [body.innerText, ...embeddedText].join('\n').slice(0, 24000);
    const receipt = receiptText.test(text);
    const checkout = !receipt && (paymentPath.test(location.pathname) || paymentText.test(text)) ||
      payButtons.length > 0 || buttons.some(element => {
        const href = linkHref(element);
        return visible(element) && (paymentLink(href) || href && gatewayUrl(href, element.baseURI));
      }) ||
      fields.some(field => visible(field) && paymentField(field)) ||
      hints.some(element => visible(element) && paymentText.test(label(element) || element.title)) ||
      within('form[action]').some(form => {
        try {
          return visible(form) && (paymentPath.test(new URL(form.action).pathname) || gatewayUrl(form.action, form.baseURI));
        } catch {
          return false;
        }
      });
    const payment = force || checkout || gatewayCheckout;
    if (!payment) {
      // A hidden payment control can become visible during a screenshot through CSS alone.
      const hiddenPayment = reader && (within(controls, true)
        .some(element => paymentLink(linkHref(element)) || payWords.test(label(element))) ||
        within('input, select, textarea', true).some(paymentField) ||
        roots.some(root => paymentText.test(root.textContent.slice(0, 24000))));
      return { payment, amount: null, private: receipt || hiddenPayment, receipt };
    }
    const lines = frameShown ? roots.filter(root => !hiddenRoots.has(root)).flatMap(renderedLines) : [];
    const totals = lines.flatMap((line, index) => {
      const prefix = line.text.match(totalLabel)?.[0];
      if (!prefix) return [];
      const inlineValue = line.text.slice(prefix.length);
      const amountLine = inlineValue ? line : lines[index + 1];
      const value = inlineValue || amountLine?.text;
      return value && leadingCurrency.test(value) ? [{ text: value,
        visibleText: inlineValue ? line.visibleText.slice(prefix.length) : amountLine.visibleText }] : [];
    });
    const paymentLabels = payButtons.map(element => {
      if (element.localName !== 'input') {
        const lines = renderedLines(element);
        return { text: lines.map(line => line.text).join('\n'), visibleText: lines.map(line => line.visibleText).join('\n') };
      }
      const bounds = element.getBoundingClientRect();
      const value = hasAmountText(element, getComputedStyle(element), bounds) && insideAmountClip(bounds, element) ? element.value : '';
      return { text: value, visibleText: value };
    });
    const candidates = [...totals, ...paymentLabels];
    const amounts = frameShown ? visibleAmounts(candidates.map(line => line.text).join(' '),
      candidates.map(line => line.visibleText).join(' ')) : [];
    if ((checkout || gatewayCheckout) && amounts.length === 0) {
      const standalone = lines.filter((line, index) =>
        standaloneCurrency.test(line.text) && !otherTotals.test(lines[index - 1]?.text ?? ''));
      amounts.push(...visibleAmounts(standalone.map(line => line.text).join(' '),
        standalone.map(line => line.visibleText).join(' ')));
    }
    return { payment, amount: amounts.length === 1 ? amounts[0] : null, ambiguous: amounts.length > 1, private: true, receipt };
  }

  let port;
  let mode;
  let reportTimer;
  let lastReport;
  let pressed = new WeakMap();
  let retry;
  let revision = 0;
  let gatewayHosts = [];
  let gatewayCheckout = false;
  let frameShown = window === top;
  let frameVisibility;

  function report(knownPayment = false) {
    if (!mode || !port) return;
    const { payment, amount, ambiguous, receipt } = scan(knownPayment);
    const info = { payment, amount, ambiguous, receipt };
    const key = JSON.stringify(info);
    if (lastReport === key) return;
    lastReport = key;
    port.postMessage({ type: 'page', ...info });
  }

  function scheduleReport() {
    if (reportTimer != null || !mode) return;
    reportTimer = setTimeout(() => {
      reportTimer = undefined;
      report();
    }, 40);
  }

  function connect() {
    if (port) return;
    const owner = browser.runtime.connectNative(app);
    port = owner;
    identifyTab(owner);
    owner.onMessage.addListener(message => {
      if (port !== owner) return;
      if (message.type === 'mode' && ['observing', 'driving', 'owner'].includes(message.mode)) {
        if (!mode) scheduleStartup();
        gatewayHosts = Array.isArray(message.gatewayHosts) ? message.gatewayHosts : [];
        if (mode !== message.mode) {
          pressed = new WeakMap();
          lastReport = undefined;
        }
        mode = message.mode;
        gatewayCheckout = mode === 'owner' && message.gatewayCheckout === true;
        scheduleReport();
      } else if (message.type === 'scan' && Number.isSafeInteger(message.id)) {
        recordMutations(observer.takeRecords());
        const info = scan(false, message.reader === true);
        port.postMessage({ type: 'scan', id: message.id, revision, ...info });
      }
    });
    owner.onDisconnect.addListener(() => {
      if (port !== owner) return;
      port = undefined;
      mode = undefined;
      pressed = new WeakMap();
      gatewayCheckout = false;
      lastReport = undefined;
      observer.disconnect();
      frameVisibility?.disconnect();
    });
  }

  async function identifyTab(owner) {
    try {
      const tabId = await browser.runtime.sendMessage({ type: 'lemma-payment-tab' });
      if (port === owner && Number.isSafeInteger(tabId) && tabId >= 0) owner.postMessage({ type: 'tab', tabId });
    } catch {
      // Requests from an unregistered tab are still refused and audited by the network guard.
    }
  }

  const observer = new MutationObserver(records => {
    if (recordMutations(records)) scheduleReport();
  });
  function scheduleStartup() {
    observedRoots = new WeakSet();
    observer.observe(document, mutationOptions);
  }

  function watchGeometry(target) {
    for (const type of ['scroll', 'input', 'change', 'animationend', 'animationcancel', 'transitionend', 'transitioncancel']) {
      target.addEventListener(type, scheduleReport, { capture: true, passive: true });
    }
  }

  function watchViewport(view) {
    if (!view) return;
    watchGeometry(view);
    view.addEventListener('resize', scheduleReport);
    view.visualViewport?.addEventListener('scroll', scheduleReport);
    view.visualViewport?.addEventListener('resize', scheduleReport);
  }
  watchViewport(window);

  window.addEventListener('load', event => {
    if (event.target?.localName === 'iframe' || event.target?.localName === 'frame') {
      revision++;
      scheduleReport();
    }
  }, true);
  function observeFrame() {
    if (window === top || !document.documentElement) return;
    frameVisibility?.disconnect();
    frameVisibility = new IntersectionObserver(([entry]) => {
      const { width, height } = entry.intersectionRect;
      frameShown = entry.isIntersecting && width > 0 && height > 0;
      scheduleReport();
    });
    frameVisibility.observe(document.documentElement);
  }

  function guardInput(event) {
    if (!mode || !port) return;
    const control = event.composedPath().find(node => node instanceof Element && node.matches(controls));
    const href = linkHref(control);
    const external = paymentLink(href);
    const ownerOption = external || Boolean(control && payWords.test(label(control)));
    // A handover can begin on a checkout whose scripted payment control is labeled Continue.
    const checkedOwnerControl = () => ownerOption || Boolean(control && (window === top || scan().payment));
    if (event.type === 'pointerdown') {
      if (event.currentTarget === window) pressed = new WeakMap();
      if (control && mode === 'owner' && event.isTrusted && event.isPrimary && event.button === 0 && checkedOwnerControl()) {
        pressed.set(control, href);
      }
    }
    const clicked = event.type === 'click';
    const matched = clicked && control && pressed.get(control) === href;
    if (clicked && control) pressed.delete(control);
    if (matched && event.isTrusted && event.button === 0 && mode === 'owner' && checkedOwnerControl()) {
      // Screen coordinates are relative to the native window even inside a cross-origin frame.
      const scale = window.devicePixelRatio;
      port.postMessage({
        type: external ? 'owner-tap' : 'owner-activation',
        href: external ? absolutePaymentHref(href) : null,
        document: location.href,
        x: event.clientX, y: event.clientY,
        screenX: event.screenX * scale, screenY: event.screenY * scale,
      });
    }
    if (clicked) {
      if (external) {
        // A literal link is relayed only by the authenticated native gesture path.
        event.preventDefault();
        event.stopImmediatePropagation();
        if (mode === 'driving') report(true);
        return;
      }
    }
    if (mode === 'driving' && (ownerOption || scan().payment)) {
      event.preventDefault();
      event.stopImmediatePropagation();
      report(ownerOption);
    }
  }

  function watchInput(target) {
    for (const type of inputEvents) target.addEventListener(type, guardInput, { capture: true, passive: false });
    target.addEventListener('pointercancel', () => { pressed = new WeakMap(); }, true);
  }

  watchInput(window);
  window.addEventListener('pageshow', event => {
    if (event.isTrusted && event.persisted) {
      observeFrame();
      connect();
    }
  });
  window.addEventListener('pagehide', event => {
    if (!event.isTrusted) return;
    clearTimeout(retry);
    port?.disconnect();
    port = undefined;
    mode = undefined;
    pressed = new WeakMap();
    gatewayCheckout = false;
    lastReport = undefined;
    observer.disconnect();
    frameVisibility?.disconnect();
  });
  if (typeof browser !== 'undefined') {
    connect();
    if (document.documentElement) observeFrame();
    else window.addEventListener('DOMContentLoaded', observeFrame, { once: true });
    // Gecko may attach native delegates just after the content script starts.
    retry = setTimeout(() => { if (!port) connect(); }, 100);
  }
})();
