// SPDX-License-Identifier: MPL-2.0
// Installed in the top-level Reader source port only. Never listens to messages from the page.
function lineHiddenParts(native) {
  const hidden = new Map();
  let selected, origin, address;
  const body = () => document.body;
  const visible = () => !document.hidden && window.top === window && !!body();
  const validBox = node => !!node && node !== body() && body().contains(node) &&
    node.getBoundingClientRect().width > 0 && node.getBoundingClientRect().height > 0;
  const viewport = () => {
    const view = window.visualViewport;
    return { x: view?.offsetLeft || 0, y: view?.offsetTop || 0,
      w: view?.width || window.innerWidth, h: view?.height || window.innerHeight };
  };

  // A step names only a tag and its position and population. Never serialize attributes,
  // selectors, text, input values, links or class names. A deep tree starts with a body ordinal.
  function pathFor(node) {
    const steps = [];
    while (node && node !== body()) {
      const parent = node.parentElement;
      if (!parent || !/^[A-Z]{1,16}$/.test(node.tagName)) return null;
      const deep = steps.length === 4 && parent !== body();
      const family = deep ? body().getElementsByTagName('*') : parent.children;
      const index = Array.prototype.indexOf.call(family, node);
      if (index < 0 || family.length > 99999) return null;
      steps.unshift((deep ? '@' : '') + node.tagName + ':' + index + ':' + family.length);
      if (deep) break;
      node = parent;
    }
    return steps.length ? steps.join('/') : null;
  }

  function resolve(path) {
    if (typeof path !== 'string' || path.length > 150) return null;
    const steps = path.split('/');
    if (steps.length > 5) return null;
    let box = body();
    for (let i = 0; i < steps.length; i++) {
      const hit = /^(@?)([A-Z]{1,16}):(\d{1,5}):(\d{1,5})$/.exec(steps[i]);
      if (!hit || (hit[1] && (i !== 0 || steps.length !== 5))) return null;
      const family = hit[1] ? box.getElementsByTagName('*') : box.children;
      if (family.length !== Number(hit[4])) return null;
      box = family[Number(hit[3])];
      if (box?.tagName !== hit[2]) return null;
    }
    return box;
  }

  function childOf(node) {
    let child = origin;
    if (!child || node === origin || !node.contains(child)) return null;
    while (child && child.parentElement !== node) child = child.parentElement;
    return child;
  }

  function mark(message) {
    const v = viewport();
    if (message.part === 'choose') {
      if (![message.x, message.y].every(n => Number.isFinite(n) && n >= 0 && n < 1)) return;
      selected = origin = document.elementFromPoint(v.x + message.x * v.w, v.y + message.y * v.h);
    } else if (selected) {
      const next = message.part === 'more' ? selected.parentElement : childOf(selected);
      if (validBox(next)) selected = next;
    }
    const response = {type: 'partBox', id: message.id};
    if (validBox(selected)) {
      const path = pathFor(selected);
      if (path && resolve(path) === selected) {
        const r = selected.getBoundingClientRect();
        response.box = [(r.left - v.x) / v.w, (r.top - v.y) / v.h,
          (r.right - v.x) / v.w, (r.bottom - v.y) / v.h];
        response.path = path;
        response.more = validBox(selected.parentElement);
        response.less = validBox(childOf(selected));
      }
    }
    if (!response.path) selected = origin = null;
    native.postMessage(response);
  }

  function animate(node, back, enabled, finished) {
    if (!enabled || typeof node.animate !== 'function' ||
        window.matchMedia?.('(prefers-reduced-motion: reduce)').matches) {
      finished();
      return;
    }
    const computed = window.getComputedStyle(node);
    const shape = {height: [computed.height, '0px'], minHeight: [computed.minHeight, '0px'],
      paddingTop: [computed.paddingTop, '0px'], paddingBottom: [computed.paddingBottom, '0px'],
      marginTop: [computed.marginTop, '0px'], marginBottom: [computed.marginBottom, '0px'],
      overflow: ['hidden', 'hidden']};
    const direction = back ? 'reverse' : 'normal';
    const fade = node.animate({opacity: [computed.opacity, '0']},
      {direction, duration: back ? 130 : 80, delay: back ? 140 : 0, fill: 'both'});
    const slide = node.animate(shape, {direction, duration: 240, delay: back ? 0 : 40,
      easing: 'cubic-bezier(.3,0,.1,1)', fill: 'both'});
    const end = () => { slide.cancel(); fade.cancel(); };
    (back ? fade : slide).finished.then(() => { finished(); end(); }, () => {});
    return end;
  }

  function hide(path, node, animateIt) {
    if (hidden.has(path)) return;
    const style = node.style;
    const entry = {node, value: style.getPropertyValue('display'), priority: style.getPropertyPriority('display')};
    hidden.set(path, entry);
    entry.cancel = animate(node, false, animateIt, () => {
      if (hidden.get(path) === entry) style.setProperty('display', 'none', 'important');
    });
  }

  function reveal(path, animateIt) {
    const entry = hidden.get(path);
    if (!entry) return;
    hidden.delete(path);
    entry.cancel?.();
    const style = entry.node.style;
    if (style.getPropertyValue('display') === 'none' && style.getPropertyPriority('display') === 'important') {
      if (entry.value) style.setProperty('display', entry.value, entry.priority);
      else style.removeProperty('display');
      animate(entry.node, true, animateIt, () => {});
    }
  }

  function close() {
    for (const path of hidden.keys()) reveal(path, false);
    selected = origin = address = null;
  }

  function receive(message) {
    if (message.part === 'clear') { close(); return; }
    if (!visible() || message.url !== location.href || !message.id) return;
    if (address !== location.href) close();
    address = location.href;
    switch (message.part) {
      case 'apply':
        if (!Array.isArray(message.paths)) return;
        for (const path of hidden.keys()) if (!message.paths.includes(path)) reveal(path, false);
        for (const path of message.paths) {
          const box = resolve(path);
          if (validBox(box)) hide(path, box, false);
        }
        break;
      case 'choose': case 'more': case 'less': mark(message); break;
      case 'cancel': selected = origin = null; break;
      case 'hide': {
        const path = message.path;
        const agreed = validBox(selected) && selected === resolve(path);
        if (agreed) hide(path, selected, message.motion === true);
        selected = origin = null;
        native.postMessage({type: 'partHidden', id: message.id, ok: agreed});
        break;
      }
      case 'reveal': reveal(message.path, message.motion === true); break;
      case 'all':
        for (const path of hidden.keys()) reveal(path, message.motion === true);
        break;
    }
  }
  return {receive, close};
}
