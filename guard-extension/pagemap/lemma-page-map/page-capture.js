// SPDX-License-Identifier: MPL-2.0

const lemmaPageCapture = (() => {
  let active;

  function clear() {
    const previous = active;
    if (!previous) return;
    active = null;
    previous.observer.disconnect();
    previous.listeners.abort();
    clearTimeout(previous.deadline);
    previous.overlay.remove();
  }

  function stable(token) {
    return active === token && token.overlay.isConnected &&
      !document.getAnimations().some(animation => animation.pending || animation.playState === 'running') &&
      JSON.stringify(lemmaPageMap.screenshotMask()) === token.plan;
  }

  async function begin() {
    clear();
    const plan = lemmaPageMap.screenshotMask();
    if (!plan || plan.rectangles.length > 1023 ||
        document.getAnimations().some(animation => animation.pending || animation.playState === 'running')) return null;

    // The opaque covers and the random witness must both appear in the captured pixels.
    // The witness moves with the page, so a compositor scroll also invalidates the frame.
    const { view } = plan;
    if (view.width < 24 || view.height < 24 || !Number.isFinite(view.scale) || view.scale <= 0) return null;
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
      const x = Math.floor(left) - pad;
      const y = Math.floor(top) - pad;
      box.style.cssText = `position:absolute;left:${view.pageLeft + x}px;top:${view.pageTop + y}px;` +
        `width:${Math.ceil(right) + pad - x}px;height:${Math.ceil(bottom) + pad - y}px;` +
        `background:rgb(${color.join(',')});pointer-events:none`;
      root.append(box);
    }
    document.documentElement.append(overlay);
    const observer = new MutationObserver(clear);
    const listeners = new AbortController();
    const token = { id, overlay, observer, listeners, plan: JSON.stringify(plan), deadline: setTimeout(clear, 2_000) };
    active = token;
    const observe = root => {
      observer.observe(root, { attributes: true, childList: true, characterData: true, subtree: true });
      for (const element of root.querySelectorAll('*')) {
        const shadow = pagePrivacy.shadowTree(element);
        if (shadow) observe(shadow);
      }
    };
    observe(document);
    const options = { capture: true, signal: listeners.signal };
    for (const event of ['scroll', 'resize', 'input', 'change', 'pointerdown', 'keydown', 'animationstart', 'transitionrun']) {
      window.addEventListener(event, clear, options);
    }
    window.visualViewport.addEventListener('resize', clear, options);
    window.visualViewport.addEventListener('scroll', clear, options);
    await new Promise(resolve => requestAnimationFrame(() => requestAnimationFrame(resolve)));
    if (!stable(token)) {
      if (active === token) clear();
      return null;
    }
    function checkFrame() {
      if (active !== token) return;
      if (!stable(token)) clear();
      else requestAnimationFrame(checkFrame);
    }
    requestAnimationFrame(checkFrame);
    return { id, color, view, rectangles: [...plan.rectangles, witness] };
  }

  function end(id) {
    const token = active;
    if (token?.id !== id) return false;
    const matched = stable(token);
    clear();
    return matched;
  }

  return { begin, end, clear };
})();
