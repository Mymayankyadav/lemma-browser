// SPDX-License-Identifier: MPL-2.0
// This read-only operation is bundled inside BF2's page map. Its IDs, sanitised labels,
// frame transforms and pixel classification therefore belong to the same document as B34 Send.
let drawingObservation;
let drawingLayout = 0;
const drawingShapes = new Map();
let lastDrawingViewport;

function observeDrawingDocument(invalidated) {
  if (drawingObservation) {
    drawingObservation.invalidate = invalidated;
    drawingObservation.renew();
    return drawingObservation;
  }
  const scope = new AbortController();
  const observed = { scope, revision: 0, invalidate: invalidated };
  const dirty = () => {
    observed.revision++;
    const notify = observed.invalidate;
    observed.invalidate = null;
    notify?.();
  };
  const changes = new MutationObserver(records => {
    // A new frame or shadow root needs its own event and mutation subscriptions.
    if (records.some(record => record.type === 'childList')) stop();
    dirty();
  });
  const stop = () => {
    clearTimeout(observed.timer);
    scope.abort();
    changes.disconnect();
    if (drawingObservation === observed) drawingObservation = null;
  };
  const options = { capture: true, signal: scope.signal };
  const roots = [document];
  const windows = new Set();
  let inspected = 0;
  for (const root of roots) {
    changes.observe(root, { subtree: true, childList: true, characterData: true, attributes: true });
    const win = (root.ownerDocument ?? root).defaultView;
    if (!windows.has(win)) {
      windows.add(win);
      for (const event of ['scroll', 'resize', 'focusin', 'focusout', 'input', 'change', 'load', 'toggle',
        'transitionrun', 'transitionend', 'animationstart', 'animationend', 'visibilitychange']) {
        win.addEventListener(event, dirty, options);
      }
      win.visualViewport?.addEventListener('scroll', dirty, options);
      win.visualViewport?.addEventListener('resize', dirty, options);
      win.document.fonts?.addEventListener('loading', dirty, options);
      win.document.fonts?.addEventListener('loadingdone', dirty, options);
    }
    for (const node of root.querySelectorAll('*')) {
      if (++inspected > MAX_INSPECTED) { stop(); return null; }
      const shadow = pagePrivacy.shadowTree(node);
      if (shadow) roots.push(shadow);
      if (node.matches('iframe,frame') && node.contentDocument) roots.push(node.contentDocument);
    }
  }
  window.addEventListener('pagehide', () => { stop(); dirty(); }, options);
  observed.windows = windows;
  // The owner may close or switch the Companion without another read on this document.
  observed.renew = () => {
    clearTimeout(observed.timer);
    observed.timer = setTimeout(stop, 5_000);
  };
  observed.renew();
  drawingObservation = observed;
  return observed;
}

async function drawingGeometry(invalidated) {
  const observation = observeDrawingDocument(invalidated);
  if (!observation || document.visibilityState !== 'visible') return null;
  const revision = observation.revision;
  const stable = () => drawingObservation === observation && observation.revision === revision &&
    [...observation.windows].every(win => win.document.fonts.status === 'loaded' &&
      !win.document.getAnimations().some(animation => animation.pending || animation.playState === 'running'));
  if (!stable()) return null;
  const data = await read({ scope: 'page', secureFill: true, companion: true });
  if (!stable() || !validateRead(data.id)) return null;
  // Public thumbnails can be pointed at or hidden with their result card. Their pixels
  // still pass through B34's regular screenshot preflight and opaque covers on capture.
  const plan = companionPlan({}, true);
  if (!plan) return null;
  const { pageLeft, pageTop, left, top, width, height } = plan.view;
  const viewport = [pageLeft, pageTop, pageLeft + width, pageTop + height];
  const offset = (box, x, y) => [box[0] + x, box[1] + y, box[2] + x, box[3] + y];
  const entries = [];
  const shape = new Map();
  // The docked Companion temporarily narrows Gecko between Draw and Hide. Reuse an
  // earlier layout only after comparing the actual element geometry at that viewport.
  const viewportSize = [width, height].join(',');
  const drawingShape = drawingShapes.get(viewportSize);
  const size = [document.documentElement.scrollWidth, document.documentElement.scrollHeight, width, height].join(',');
  const scrolled = lastDrawingViewport === viewportSize && drawingShape && (drawingShape.x !== pageLeft || drawingShape.y !== pageTop);
  let moved = !drawingShape || drawingShape.size !== size;
  const snapshot = snapshots.get(data.id);
  for (const entry of data.elements) {
    const item = snapshot.targets.get(entry.ref);
    if (!item) continue;
    const { node, frames } = item;
    const control = node.nodeType === Node.ELEMENT_NODE;
    if (control && (node.localName === 'option' || isNativeButtonInput(node))) continue;
    const secure = control && (pagePrivacy.editable(node) || pagePrivacy.sensitive(node) || Boolean(companionFieldReason(node)));
    const id = secure ? 'pm:' + documentId + ':' + entry.ref : rememberCompanion(item);
    if (!secure && !companionTarget(id, true)) continue;
    const rect = clippedBounds(node, frames, false);
    if (!rect) continue;
    // clippedBounds is relative to the layout viewport. BF2's visible rectangles and
    // its masks are relative to the visual viewport, including after pinch or pan.
    const bounds = offset(rect, pageLeft - left, pageTop - top);
    const signature = bounds.join(',') + '\n' + (secure ? '' : entry.name);
    shape.set(id, signature);
    const previous = drawingShape?.boxes.get(id);
    if (!moved && signature !== previous) {
      // A fixed/sticky item can move in page coordinates during a pure scroll. BF2's paint
      // proof can also reveal new text on scroll. Neither moves an ordinary frozen anchor.
      const pinned = () => [node.nodeType === Node.TEXT_NODE ? parentOf(node) : node, ...frames].some(start => {
        for (let element = start; element; element = parentOf(element)) {
          const win = pagePrivacy.ownerDocument(element).defaultView;
          if (['fixed', 'sticky'].includes(win.getComputedStyle(element).position)) return true;
        }
        return false;
      });
      moved = !scrolled || (previous !== undefined && !pinned());
    }
    const visible = viewportRect(node, frames, plan.view);
    if (!visible && intersect(bounds, viewport)) continue;
    entries.push({ id, bounds: visible ? offset(visible, pageLeft, pageTop) : bounds,
      name: secure ? '' : entry.name, secure });
  }
  if (!stable() || !validateRead(data.id)) return null;
  const layoutId = moved || !scrolled && drawingShape.boxes.size !== shape.size ? String(++drawingLayout) : drawingShape.id;
  drawingShapes.delete(viewportSize);
  drawingShapes.set(viewportSize, { id: layoutId, boxes: shape, size, x: pageLeft, y: pageTop });
  if (drawingShapes.size > 4) drawingShapes.delete(drawingShapes.keys().next().value);
  lastDrawingViewport = viewportSize;
  return { documentId, layoutId, viewport, entries,
    secureRegions: plan.rectangles.map(box => offset(box, pageLeft, pageTop)) };
}
