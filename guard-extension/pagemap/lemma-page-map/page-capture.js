// SPDX-License-Identifier: MPL-2.0

const lemmaPageCapture = (() => {
  let active;
  let retired;
  let beginFailure = 'not-started';

  function clear(reason = 'cleared') {
    const previous = active;
    if (!previous) return;
    active = null;
    retired = { id: previous.id, reason };
    if (reason !== 'ended' && reason !== 'cleared') console.warn('B48: capture invalidated:', reason);
    previous.observer.disconnect();
    previous.listeners.abort();
    clearTimeout(previous.deadline);
    previous.overlay.remove();
    previous.styles.forEach(style => style.remove());
  }

  function stable(token) {
    return active === token && token.overlay.isConnected &&
      JSON.stringify(lemmaPageMap.screenshotMask(token.crop, token.readSnapshot)) === token.plan;
  }

  function prepareCaptureStyles(crop) {
    // Gecko paints option labels with ::before. Like list markers, they have
    // no DOM text box. Suppress them and let screenshotMask verify the cascade.
    const labels = '*::marker, select optgroup::before, select option[label]::before {content:none!important}';
    const rules = crop ? `${labels}
      *::before, *::after {visibility:hidden!important}
      *, *::before, *::after, *::first-line, *::first-letter, *::marker {
         backdrop-filter:none!important;-webkit-backdrop-filter:none!important;text-transform:none!important}
      :root, :root > body, *::first-line, *::first-letter {background-image:none!important}
      svg {overflow:hidden!important}
      *, *::first-line, *::first-letter {text-shadow:none!important;filter:none!important;box-shadow:none!important;
         outline-style:none!important;-webkit-text-stroke-width:0!important;-webkit-box-reflect:none!important;
         border-image-source:none!important;border-image-outset:0!important}` : labels;
    const styles = [];
    const roots = [document];
    while (roots.length) {
      const root = roots.pop();
      const owner = root.nodeType === Node.DOCUMENT_NODE ? root : pagePrivacy.ownerDocument(root);
      const style = owner.createElement('style');
      style.textContent = rules;
      const target = root.nodeType === Node.DOCUMENT_NODE ? root.documentElement : root;
      target.append(style);
      styles.push(style);
      for (const element of root.querySelectorAll('*')) {
        const shadow = pagePrivacy.shadowTree(element);
        if (shadow && !element.matches('input, textarea, select, video, audio, img, details')) roots.push(shadow);
        if (element.localName === 'iframe' && element.contentDocument?.documentElement) roots.push(element.contentDocument);
      }
    }
    return styles;
  }

  async function begin(crop, readSnapshot) {
    clear();
    const styles = prepareCaptureStyles(crop);
    const plan = lemmaPageMap.screenshotMask(crop, readSnapshot);
    beginFailure = plan ? 'region-limit' : lemmaPageMap.maskFailureReason();
    if (!plan || plan.rectangles.length > 1023) {
      console.warn(plan ? 'B48: capture mask exceeds region limit' : 'B48: capture mask plan unavailable');
      styles.forEach(style => style.remove());
      return null;
    }

    // The opaque covers and the random witness must both appear in the captured pixels.
    // The witness moves with the page, so a compositor scroll also invalidates the frame.
    const { view } = plan;
    if (view.width < 24 || view.height < 24 || !Number.isFinite(view.scale) || view.scale <= 0) {
      beginFailure = 'viewport';
      console.warn('B48: capture viewport dimensions or scale invalid');
      styles.forEach(style => style.remove());
      return null;
    }
    const pad = Math.max(1, Math.ceil(2 / view.scale));
    const color = Array.from(crypto.getRandomValues(new Uint8Array(3)), byte => 32 + byte % 192);
    const id = Array.from(crypto.getRandomValues(new Uint32Array(4))).join('-');
    const witness = [2, 2, 18, 18];
    const overlay = document.createElement('div');
    overlay.setAttribute('aria-hidden', 'true');
    overlay.style.cssText = 'all:initial!important;position:absolute!important;left:0!important;top:0!important;' +
      'width:0!important;height:0!important;pointer-events:none!important;z-index:2147483647!important';
    const root = overlay.attachShadow({ mode: 'closed' });
    for (const [left, top, right, bottom] of [...plan.rectangles, witness]) {
      const box = document.createElement('div');
      // Padding an edge-to-edge frame past the viewport creates new
      // scrollable overflow and can resize Gecko's visual viewport. Limit
      // only the off-screen padding. The original rectangles are still
      // independently checked in the composited pixels and covered natively.
      const x = Math.max(0, Math.floor(left) - pad);
      const y = Math.max(0, Math.floor(top) - pad);
      const x2 = Math.min(view.width, Math.ceil(right) + pad);
      const y2 = Math.min(view.height, Math.ceil(bottom) + pad);
      box.style.cssText = `position:absolute;left:${view.pageLeft + x}px;top:${view.pageTop + y}px;` +
        `width:${x2 - x}px;height:${y2 - y}px;` +
        `background:rgb(${color.join(',')});pointer-events:none`;
      root.append(box);
    }
    document.documentElement.append(overlay);
    const observer = new MutationObserver(() => clear('mutation'));
    const listeners = new AbortController();
    const token = { id, overlay, observer, listeners, crop, readSnapshot, styles, plan: JSON.stringify(plan),
      deadline: setTimeout(() => clear('deadline'), 2_000) };
    active = token;
    const options = { capture: true, signal: listeners.signal };
    const invalidate = event => clear(event.type);
    const observe = root => {
      observer.observe(root, { attributes: true, childList: true, characterData: true, subtree: true });
      for (const event of ['beforetoggle', 'fullscreenchange', 'selectionchange']) root.addEventListener(event, invalidate, options);
      for (const element of root.querySelectorAll('*')) {
        const shadow = pagePrivacy.shadowTree(element);
        if (shadow) observe(shadow);
        if (element.matches('iframe,frame') && element.contentDocument?.documentElement) observe(element.contentDocument);
      }
    };
    observe(document);
    for (const event of ['scroll', 'resize', 'input', 'change', 'pointerdown', 'keydown']) {
      window.addEventListener(event, invalidate, options);
    }
    const checkMotion = () => { if (!stable(token)) clear('plan'); };
    window.addEventListener('animationstart', checkMotion, options);
    window.addEventListener('transitionrun', checkMotion, options);
    window.visualViewport.addEventListener('resize', invalidate, options);
    window.visualViewport.addEventListener('scroll', invalidate, options);
    await new Promise(resolve => requestAnimationFrame(() => requestAnimationFrame(resolve)));
    if (!stable(token)) {
      beginFailure = retired?.id === id ? retired.reason : 'unstable-after-paint';
      console.warn('B48: capture plan unstable after paint');
      if (active === token) clear('plan');
      return null;
    }
    function checkFrame() {
      if (active !== token) return;
      if (!stable(token)) clear('plan');
      else requestAnimationFrame(checkFrame);
    }
    requestAnimationFrame(checkFrame);
    beginFailure = 'proved';
    return { id, color, view, clip: plan.clip, rectangles: [...plan.rectangles, witness] };
  }

  function end(id) {
    const token = active;
    if (token?.id !== id) {
      console.warn('B48: capture end has no matching active witness');
      return false;
    }
    const matched = stable(token);
    clear(matched ? 'ended' : 'plan');
    return matched;
  }

  function endReason(id) { return retired?.id === id ? retired.reason : 'replaced'; }
  return { begin, end, clear, endReason, beginReason: () => beginFailure };
})();
