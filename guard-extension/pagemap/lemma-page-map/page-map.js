// SPDX-License-Identifier: MPL-2.0

const lemmaPageMap = (() => {
  const MAX_TOKENS = 6000;
  const MAX_INSPECTED = 12000;
  const MAX_SNAPSHOTS = 8;
  const MAX_SECRET_VALUES = 128;
  const CROP_MOTION_KEYS = new Set(['opacity', 'transform', 'transformOrigin', 'translate', 'rotate', 'scale',
    'offset', 'computedOffset', 'easing', 'composite']);
  const MAX_CREDENTIAL_NODES = 30000;
  const titleAttrRoles = new Set(['button', 'link', 'heading', 'option', 'summary', 'tab', 'menuitem']);
  const nativeRoles = {
    a: 'link', button: 'button', textarea: 'textbox', select: 'combobox', option: 'option',
    summary: 'summary', iframe: 'frame', form: 'form', img: 'img', table: 'table',
    h1: 'heading', h2: 'heading', h3: 'heading', h4: 'heading', h5: 'heading', h6: 'heading',
  };
  const inputRoles = {
    button: 'button', checkbox: 'checkbox', image: 'button', radio: 'radio', range: 'slider',
    reset: 'button', search: 'searchbox', submit: 'button', number: 'spinbutton',
  };
  const knownRoles = new Set([
    ...Object.values(nativeRoles), ...Object.values(inputRoles),
    'alert', 'article', 'dialog', 'grid', 'list', 'listbox', 'listitem', 'main',
    'menu', 'menuitem', 'navigation', 'progressbar', 'region', 'status', 'switch',
    'tab', 'tabpanel', 'textbox', 'tree', 'treeitem',
  ]);
  const encoder = new TextEncoder();
  const nodeRefs = new WeakMap();
  const snapshots = new Map();
  const paintColors = new Map();
  const documentId = crypto.getRandomValues(new Uint32Array(3)).join('-');
  let colorContext;
  let backdropProbes;
  let sequence = 0;
  let refSequence = 0;

  function tokens(serialized) {
    // Charge punctuation and non-ASCII bytes separately. Text is charged in runs of at most three.
    let count = 0;
    for (const match of serialized.matchAll(/[A-Za-z0-9 ]+|[^A-Za-z0-9 ]/gu)) {
      const value = match[0];
      count += /^[A-Za-z0-9 ]/.test(value) ? Math.ceil(value.length / 3) : encoder.encode(value).length;
    }
    return count;
  }

  function isHidden(element, pixels = false) {
    if (element.localName === 'input' && element.type === 'hidden' ||
        element.matches('script, style, template, noscript, head')) return true;
    if (!pixels && (element.hidden || element.getAttribute('aria-hidden')?.toLowerCase() === 'true' ||
        element.hasAttribute('inert'))) return true;
    const style = pagePrivacy.ownerDocument(element).defaultView.getComputedStyle(element);
    const noPaint = style.display === 'none' || style.opacity === '0' || style.contentVisibility === 'hidden';
    // A clipped element, ARIA-hidden element, or visible override under visibility:hidden
    // can still paint pixels. Screenshot masking errs on the side of covering its bounds.
    if (pixels) return noPaint;
    return noPaint || ['hidden', 'collapse'].includes(style.visibility) ||
      style.clip !== 'auto' || style.clipPath !== 'none' ||
      style.overflow === 'hidden' && style.width === '1px' && style.height === '1px';
  }

  function parentOf(node) {
    return node.assignedSlot || node.parentElement || node.parentNode?.host || null;
  }

  function collapsed(element) {
    return element?.localName === 'details' && !element.open;
  }

  function disclosureSummary(element) {
    return element.querySelector(':scope > summary');
  }

  function hiddenAncestry(node, pixels = false) {
    for (let element = node, parent; element; element = parent) {
      parent = parentOf(element);
      if (isHidden(element, pixels) || collapsed(parent) && disclosureSummary(parent) !== element) return true;
    }
    return false;
  }

  function children(element, pixels = false) {
    if (collapsed(element)) {
      const summary = disclosureSummary(element);
      return summary ? [summary] : [];
    }
    if (element.localName === 'iframe') {
      // Firefox returns null for foreign origins and sandboxed opaque documents.
      const document = element.contentDocument;
      return document?.documentElement ? [document.documentElement] : [];
    }
    if (element.localName === 'slot') {
      const assigned = element.assignedNodes({ flatten: true });
      if (assigned.length) return assigned;
    }
    return ((pixels ? pagePrivacy.shadowTree(element) : element.shadowRoot) ?? element).childNodes;
  }

  function scan(root, frames, limit = MAX_INSPECTED, pixels = false) {
    const nodes = [];
    const stack = [{ children: [root][Symbol.iterator](), frames, textOwner: false, privateInk: false }];
    let hiddenTextRemoved = 0;
    let inspected = 0;
    while (stack.length && inspected < limit) {
      const branch = stack.at(-1);
      const next = branch.children.next();
      if (next.done) {
        stack.pop();
        continue;
      }
      inspected++;
      const node = next.value;
      if (node.nodeType === Node.TEXT_NODE) {
        if (!pixels && pagePrivacy.plain(node.data) && boundsFor(node, false) === null) {
          hiddenTextRemoved++;
          continue;
        }
        nodes.push({ node, frames: branch.frames, named: branch.textOwner, privateInk: branch.privateInk });
        continue;
      }
      if (node.nodeType !== Node.ELEMENT_NODE) continue;
      const sensitive = pagePrivacy.sensitive(node);
      if (isHidden(node, pixels)) {
        if (!node.matches('script, style, template, noscript, head') && node.firstChild) hiddenTextRemoved++;
        continue;
      }
      const role = roleOf(node);
      const editable = pagePrivacy.editable(node);
      const privateInk = pixels && (branch.privateInk || sensitive || editable);
      nodes.push({ node, frames: branch.frames, role, sensitive, privateInk });
      if (!pixels && (sensitive || editable && node.localName !== 'select')) continue;
      stack.push({
        children: children(node, pixels)[Symbol.iterator](),
        frames: node.localName === 'iframe' ? [...branch.frames, node] : branch.frames,
        textOwner: branch.textOwner || titleAttrRoles.has(role),
        privateInk,
      });
    }
    return { nodes, hiddenTextRemoved, limited: stack.length > 0 };
  }

  function redactionSecrets() {
    // A credential can be echoed in visible text even when its input lives in a hidden subtree.
    const secrets = new Set();
    const stack = [[document.documentElement][Symbol.iterator]()];
    let inspected = 0;
    while (stack.length && inspected < MAX_CREDENTIAL_NODES) {
      const next = stack.at(-1).next();
      if (next.done) {
        stack.pop();
        continue;
      }
      const node = next.value;
      inspected++;
      if (pagePrivacy.sensitive(node) ||
          node.matches('input[type="hidden" i]') && pagePrivacy.sensitiveMarker(node)) {
        const secret = pagePrivacy.secretValue(node);
        if (secret) secrets.add(secret);
        if (secrets.size > MAX_SECRET_VALUES) return null;
      }
      if (node.childElementCount) stack.push(node.children[Symbol.iterator]());
      const root = pagePrivacy.shadowTree(node);
      if (root?.childElementCount) stack.push(root.children[Symbol.iterator]());
      if (node.localName === 'template' && node.content.childElementCount) {
        stack.push(node.content.children[Symbol.iterator]());
      }
      if (node.localName === 'iframe' && node.contentDocument?.documentElement) {
        stack.push([node.contentDocument.documentElement][Symbol.iterator]());
      }
    }
    if (stack.length) return null;
    return [...secrets].sort((a, b) => b.length - a.length);
  }

  function roleOf(element) {
    const explicit = pagePrivacy.plain(element.getAttribute('role')).split(' ').find(role => knownRoles.has(role));
    if (explicit) return explicit;
    if (element.localName === 'input') return inputRoles[element.type] ?? 'textbox';
    if (element.localName === 'a' && !element.hasAttribute('href')) return null;
    return nativeRoles[element.localName] ?? (element.isContentEditable ? 'textbox' : null);
  }

  function boundsFor(node, pixels) {
    if (node.nodeType === Node.ELEMENT_NODE) return node.getBoundingClientRect();
    const parent = parentOf(node);
    if (!parent) return null;
    const range = pagePrivacy.ownerDocument(node).createRange();
    range.selectNodeContents(node);
    const bounds = range.getBoundingClientRect();
    return !pixels && hiddenTextPaint(parent, bounds) ? null : bounds;
  }

  function hiddenTextPaint(parent, bounds) {
    const doc = pagePrivacy.ownerDocument(parent);
    const win = doc.defaultView;
    const style = win.getComputedStyle(parent);
    if (style.fontSize === '0px') return true;
    if (style.textShadow !== 'none' || Number.parseFloat(style.webkitTextStrokeWidth) > 0) return false;
    const color = paintColor(style.webkitTextFillColor || style.color);
    if (color?.alpha === 0) return true;
    if (color?.alpha !== 255 || win.matchMedia('(forced-colors: active)').matches) return false;

    for (let element = parent; element; element = parentOf(element)) {
      const paint = win.getComputedStyle(element);
      if (paint.backgroundImage !== 'none' || paint.mixBlendMode !== 'normal' || paint.filter !== 'none' ||
          paint.opacity !== '1' || paint.backgroundClip === 'text') return false;
      const backgroundColor = paintColor(paint.backgroundColor);
      if (backgroundColor?.alpha === 0) continue;
      if (backgroundColor?.rgba !== color.rgba || paint.backgroundClip !== 'border-box' || paint.borderRadius !== '0px') return false;
      const background = element.getBoundingClientRect();
      return bounds.left >= background.left && bounds.right <= background.right &&
        bounds.top >= background.top && bounds.bottom <= background.bottom && unobstructedBackdrop(parent, bounds);
    }
    // Only the top-level document has the browser's own light canvas behind it.
    if (doc !== document) return false;
    const scheme = win.getComputedStyle(doc.documentElement).colorScheme;
    return color.rgba === '255,255,255,255' && ['normal', 'light', 'only light'].includes(scheme) &&
      unobstructedBackdrop(parent, bounds);
  }

  function unobstructedBackdrop(parent, bounds) {
    const doc = pagePrivacy.ownerDocument(parent);
    if (!backdropProbes) {
      // Reuse the geometry within one synchronous map read, including its labels.
      backdropProbes = new WeakMap();
      queueMicrotask(() => { backdropProbes = null; });
    }
    if (!backdropProbes.has(doc)) backdropProbes.set(doc, backdropBoxes(doc));
    const boxes = backdropProbes.get(doc);
    if (!boxes) return false;
    const ancestors = new Set();
    for (let element = parent; element; element = parentOf(element)) ancestors.add(element);
    const area = [bounds.left, bounds.top, bounds.right, bounds.bottom];
    // An intersecting box can paint between text and its background, even with pointer events disabled.
    return boxes.every(([element, rect, shadowInterior]) => ancestors.has(element) || rect &&
      (!intersect(area, rect) || shadowInterior && strictlyInside(area, shadowInterior)));
  }

  function strictlyInside(area, box) {
    return area[0] > box[0] && area[1] > box[1] && area[2] < box[2] && area[3] < box[3];
  }

  function backdropBoxes(doc) {
    const stack = [{ nodes: [doc.documentElement][Symbol.iterator](), clip: null, filter: 0, scale: 1, translationOnly: true }];
    const boxes = [];
    const win = doc.defaultView;
    let inspected = 0;
    while (stack.length) {
      const branch = stack.at(-1);
      const next = branch.nodes.next();
      if (next.done) {
        stack.pop();
        continue;
      }
      const element = next.value;
      if (element.nodeType !== Node.ELEMENT_NODE) continue;
      if (++inspected > MAX_INSPECTED) return null;
      if (isHidden(element, true)) continue;
      const style = win.getComputedStyle(element);
      const { left, top, right, bottom, width, height } = element.getBoundingClientRect();
      const box = [left, top, right, bottom];

      const topLayer = element.matches(':modal, :popover-open, :fullscreen') || style.overlay === 'auto';
      const clip = topLayer ? null : branch.clip;
      if (width && height) boxes.push([element, limitPaint(box, 0, clip)]);
      const transform = paintTransform(style, branch);
      const filter = (topLayer ? 0 : branch.filter) + effectOutset(style.filter, transform.scale);
      // A filter also applies to overflowing descendants. Carry its extent down the tree.
      if (filter && width && height) boxes.push([null, limitPaint(box, filter, clip)]);
      if (style.boxShadow !== 'none') addBackdropShadows(boxes, element, style, box, transform, filter, clip);
      const childClip = width && height && containsPaint(style) ? limitPaint(box, filter, clip) : clip;
      const overflowClip = width && height && element !== doc.body && element !== doc.documentElement && clipsOverflow(style)
        ? limitPaint(box, filter, clip) : childClip;
      for (const { kind, style: pseudo } of generatedInkStyles(element, true)) {
        const empty = emptyGeneratedContent(pseudo);
        if (empty && !paintsEmptyBox(pseudo)) continue;
        // Overflow clips in-flow paint and absolute children whose containing
        // block is this element. Fixed children and list markers need a paint clip.
        const local = kind !== '::marker' && pseudo.position !== 'fixed' &&
          (pseudo.position !== 'absolute' || style.position !== 'static');
        const pseudoClip = local ? overflowClip : childClip;
        const positioned = kind !== '::marker' && empty && transform.translationOnly
          ? positionedDecoration(element, style, box, pseudo) : null;
        const outset = filter + effectOutset(pseudo.boxShadow, transform.scale) + effectOutset(pseudo.filter, transform.scale);
        boxes.push([null, positioned ? limitPaint(positioned, outset + 2, pseudoClip) : pseudoClip]);
      }
      if (element.localName !== 'iframe') {
        stack.push({ nodes: children(element, true)[Symbol.iterator](), clip: childClip, filter, ...transform });
      }
    }
    return boxes;
  }

  function paintTransform(style, parent) {
    const matrix = style.transform === 'none' ? null : new DOMMatrixReadOnly(style.transform);
    const zoom = Number(style.zoom && style.zoom !== 'normal' ? style.zoom : 1);
    const separateScale = !style.scale || style.scale === 'none' ? [1] : style.scale.split(' ').map(Number);
    const perspective = matrix && (matrix.m14 !== 0 || matrix.m24 !== 0 || matrix.m34 !== 0 || matrix.m44 !== 1);
    if (perspective || style.perspective !== 'none' || !Number.isFinite(zoom) || separateScale.some(value => !Number.isFinite(value))) {
      return { scale: Infinity, translationOnly: false };
    }
    // The largest absolute row sum bounds paint outsets under an affine transform.
    const affine = matrix ? Math.max(
      Math.abs(matrix.m11) + Math.abs(matrix.m21) + Math.abs(matrix.m31),
      Math.abs(matrix.m12) + Math.abs(matrix.m22) + Math.abs(matrix.m32),
      Math.abs(matrix.m13) + Math.abs(matrix.m23) + Math.abs(matrix.m33),
    ) : 1;
    const rotates = style.rotate && style.rotate !== 'none';
    return {
      scale: parent.scale * Math.max(1, zoom) * Math.max(1, affine) * Math.max(1, ...separateScale.map(Math.abs)) *
        (rotates ? Math.sqrt(3) : 1),
      translationOnly: parent.translationOnly && zoom === 1 && !rotates && separateScale.every(value => value === 1) &&
        (!matrix || matrix.is2D && matrix.a === 1 && matrix.d === 1 && matrix.b === 0 && matrix.c === 0),
    };
  }

  function effectOutset(effect, scale) {
    if (effect === 'none') return 0;
    if (!Number.isFinite(scale) || effect.includes('url(')) return Infinity;
    // Offset, spread, and the support of the browser's blur kernel all fit inside this margin.
    return 2 + scale * [...effect.matchAll(/(-?(?:\d*\.)?\d+)px\b/g)]
      .reduce((outset, match) => outset + 4 * Math.abs(Number(match[1])), 0);
  }

  function addBackdropShadows(boxes, element, style, box, transform, filter, clip) {
    // Computed shadow layers contain a color and lengths. Strip color function
    // arguments before splitting the layers, so commas in RGB stay local.
    const geometry = style.boxShadow.replace(/\([^()]*\)/g, '');
    const layers = geometry.split(',').map(layer => ({
      inset: /\binset\b/.test(layer),
      lengths: [...layer.matchAll(/(-?(?:\d*\.)?\d+)px\b/g)].map(match => Number(match[1])),
    }));
    if (!transform.translationOnly || /[()]/.test(geometry) || layers.some(({ lengths }) => lengths.length < 2 || lengths.length > 4)) {
      boxes.push([null, limitPaint(box, filter + effectOutset(style.boxShadow, transform.scale), clip)]);
      return;
    }
    // Outer shadows are clipped out of the border box. A filter can spread
    // their paint back into it, and rounded corners cut into the interior.
    const interior = filter === 0 && style.borderRadius === '0px' && element.getClientRects().length === 1 ? box : null;
    for (const { inset, lengths: [x, y, blur = 0, spread = 0] } of layers) {
      const extent = inset ? box : [box[0] + x, box[1] + y, box[2] + x, box[3] + y];
      const outset = inset ? filter : filter + 2 + 4 * blur + Math.max(0, spread);
      boxes.push([null, limitPaint(extent, outset, clip), inset ? null : interior]);
    }
  }

  function paintsEmptyBox(style) {
    return style.display === 'list-item' || style.backgroundImage !== 'none' || paintColor(style.backgroundColor)?.alpha !== 0 ||
      style.borderImageSource !== 'none' || style.outlineStyle !== 'none' || style.boxShadow !== 'none' || style.filter !== 'none' ||
      Boolean(style.backdropFilter && style.backdropFilter !== 'none') ||
      [style.borderLeftWidth, style.borderTopWidth, style.borderRightWidth, style.borderBottomWidth].some(value => parseFloat(value) > 0);
  }

  function positionedDecoration(node, origin, box, pseudo) {
    // CSSOM exposes used offsets and dimensions for simple absolute boxes. Use
    // both edges when available, including over-constrained inset placement.
    if (pseudo.position !== 'absolute' || pseudo.display !== 'block' || origin.position === 'static' ||
        !['block', 'inline-block', 'flow-root'].includes(origin.display) || node.getClientRects().length !== 1 ||
        !['visible', 'clip'].includes(origin.overflowX) || !['visible', 'clip'].includes(origin.overflowY) ||
        !paintTransform(pseudo, { scale: 1, translationOnly: true }).translationOnly ||
        [pseudo.translate, pseudo.positionArea, pseudo.positionTryFallbacks].some(value => value && value !== 'none') ||
        pseudo.positionAnchor && !['auto', 'normal'].includes(pseudo.positionAnchor) || pseudo.transform !== 'none' ||
        pseudo.borderImageSource !== 'none' || pseudo.outlineStyle !== 'none' ||
        pseudo.webkitBoxReflect && pseudo.webkitBoxReflect !== 'none') return null;
    const px = value => /^-?(?:\d*\.)?\d+px$/.test(value) ? Number.parseFloat(value) : NaN;
    const axis = (start, end, insetStart, insetEnd, marginStart, marginEnd, size, paddingAndBorder) => {
      const edge = paddingAndBorder.reduce((sum, value) => sum + px(value), 0);
      const dimension = pseudo.boxSizing === 'border-box' ? Math.max(px(size), edge) : px(size) + edge;
      const positions = [start + px(insetStart) + px(marginStart), end - px(insetEnd) - px(marginEnd) - dimension]
        .filter(Number.isFinite);
      return Number.isFinite(dimension) && positions.length ? [Math.min(...positions), Math.max(...positions) + dimension] : null;
    };
    const horizontal = axis(box[0] + px(origin.borderLeftWidth), box[2] - px(origin.borderRightWidth),
      pseudo.left, pseudo.right, pseudo.marginLeft, pseudo.marginRight, pseudo.width,
      [pseudo.paddingLeft, pseudo.paddingRight, pseudo.borderLeftWidth, pseudo.borderRightWidth]);
    const vertical = axis(box[1] + px(origin.borderTopWidth), box[3] - px(origin.borderBottomWidth),
      pseudo.top, pseudo.bottom, pseudo.marginTop, pseudo.marginBottom, pseudo.height,
      [pseudo.paddingTop, pseudo.paddingBottom, pseudo.borderTopWidth, pseudo.borderBottomWidth]);
    return horizontal && vertical ? [horizontal[0], vertical[0], horizontal[1], vertical[1]] : null;
  }

  function limitPaint(box, outset, clip) {
    if (!Number.isFinite(outset)) return clip;
    const rect = [box[0] - outset, box[1] - outset, box[2] + outset, box[3] + outset];
    return clip ? intersect(rect, clip) ?? [0, 0, 0, 0] : rect;
  }

  function paintColor(value) {
    if (paintColors.has(value)) return paintColors.get(value);
    colorContext ??= new OffscreenCanvas(1, 1).getContext('2d', { colorSpace: 'display-p3', willReadFrequently: true });
    if (!colorContext) return null;
    // CSSOM can serialize equal paints differently, such as rgb() and color(srgb ...).
    colorContext.clearRect(0, 0, 1, 1);
    colorContext.fillStyle = 'transparent';
    colorContext.fillStyle = value;
    colorContext.fillRect(0, 0, 1, 1);
    const pixel = colorContext.getImageData(0, 0, 1, 1).data;
    const color = { rgba: pixel.join(','), alpha: pixel[3] };
    if (paintColors.size >= 256) paintColors.clear();
    paintColors.set(value, color);
    return color;
  }

  function intersect(a, b) {
    const result = [Math.max(a[0], b[0]), Math.max(a[1], b[1]), Math.min(a[2], b[2]), Math.min(a[3], b[3])];
    return result[0] < result[2] && result[1] < result[3] ? result : null;
  }

  function clippedBounds(node, frames, viewOnly, pixels = false) {
    const box = boundsFor(node, pixels);
    if (!box || box.width <= 0 || box.height <= 0) return null;
    let rect = [box.left, box.top, box.right, box.bottom];
    let current = node;
    for (let depth = frames.length; depth >= 0; depth--) {
      // Mask clipped overflow and off-canvas text. Scrollable content remains in page-scoped maps.
      for (let ancestor = pixels ? null : parentOf(current); ancestor; ancestor = parentOf(ancestor)) {
        if (ancestor === pagePrivacy.ownerDocument(current).scrollingElement || ancestor.localName === 'body') continue;
        const style = pagePrivacy.ownerDocument(ancestor).defaultView.getComputedStyle(ancestor);
        const clips = axis => axis === 'hidden' || axis === 'clip' || viewOnly && axis !== 'visible';
        if (!clips(style.overflowX) && !clips(style.overflowY)) continue;
        const clip = ancestor.getBoundingClientRect();
        rect = intersect(rect, [
          clips(style.overflowX) ? clip.left : -Infinity, clips(style.overflowY) ? clip.top : -Infinity,
          clips(style.overflowX) ? clip.right : Infinity, clips(style.overflowY) ? clip.bottom : Infinity,
        ]);
        if (!rect) return null;
      }
      if (!depth) break;
      const frame = frames[depth - 1];
      const frameBox = frame.getBoundingClientRect();
      if (viewOnly) {
        rect = intersect(rect, [0, 0, frame.clientWidth, frame.clientHeight]);
        if (!rect) return null;
      }
      const xScale = frameBox.width / frame.offsetWidth;
      const yScale = frameBox.height / frame.offsetHeight;
      if (!Number.isFinite(xScale) || !Number.isFinite(yScale)) return null;
      rect = rect.map((position, index) => index % 2 === 0
        ? frameBox.left + xScale * (frame.clientLeft + position)
        : frameBox.top + yScale * (frame.clientTop + position));
      current = frame;
    }
    return rect;
  }

  function viewport() {
    const { offsetLeft, offsetTop, width, height, pageLeft, pageTop, scale } = window.visualViewport;
    return { left: offsetLeft, top: offsetTop, width, height, pageLeft, pageTop, scale };
  }

  function viewportRect(node, frames, view = viewport(), pixels = false) {
    const rect = clippedBounds(node, frames, true, pixels);
    const visible = rect && intersect(rect, [view.left, view.top, view.left + view.width, view.top + view.height]);
    return visible?.map((position, index) => position - (index % 2 === 0 ? view.left : view.top)) ?? null;
  }

  function textFlow(node, cache) {
    const parent = parentOf(node);
    if (!parent) return null;
    let owner = cache.get(parent);
    if (owner) return owner;
    const walked = [];
    for (owner = parent; owner; owner = parentOf(owner)) {
      const cached = cache.get(owner);
      if (cached) {
        owner = cached;
        break;
      }
      const display = pagePrivacy.ownerDocument(owner).defaultView.getComputedStyle(owner).display;
      if (display !== 'contents' && !display.startsWith('inline')) break;
      walked.push(owner);
    }
    owner ??= parent;
    cache.set(owner, owner);
    for (const element of walked) cache.set(element, owner);
    return owner;
  }

  function visiblePageRect(node, frames, pixels = false) {
    const rect = clippedBounds(node, frames, false, pixels);
    return rect && rect[2] + window.scrollX > 0 && rect[3] + window.scrollY > 0 ? rect : null;
  }

  function redacts(value, secrets) {
    return pagePrivacy.clean(value, secrets, 8192) !== pagePrivacy.plain(value);
  }

  function paintedLineMasks(positioned, secrets, mask) {
    // Flex and grid items can have block display while their glyphs form one
    // reading line. Check actual neighbouring boxes across DOM flows as well.
    positioned.sort((a, b) => a.rect[1] - b.rect[1] || a.rect[0] - b.rect[0]);
    let row = [];
    let anchor;
    const finishRow = () => {
      row.sort((a, b) => a.rect[0] - b.rect[0]);
      let segment = [];
      let previous;
      const finishSegment = () => {
        if (segment.length < 2) return;
        const length = segment.reduce((sum, item) => sum + item.node.data.length, 0);
        if (length > 8192) {
          segment.forEach(item => mask(item.run));
          return;
        }
        const fragments = segment.map(item => item.node.data);
        if (redacts(fragments.join(''), secrets) || redacts(fragments.join(' '), secrets) ||
            redacts(fragments.reverse().join(''), secrets)) {
          segment.forEach(item => mask(item.run));
        }
      };
      for (const item of row) {
        const distance = previous && item.rect[0] - previous.rect[2];
        const tolerance = Math.min(item.rect[3] - item.rect[1], previous ? previous.rect[3] - previous.rect[1] : 0) / 4;
        if (previous && distance > Math.max(2, tolerance)) {
          finishSegment();
          segment = [];
        }
        segment.push(item);
        previous = item;
      }
      finishSegment();
    };
    for (const item of positioned) {
      const [ , top, , bottom] = item.rect;
      const overlaps = anchor && Math.min(anchor[3], bottom) - Math.max(anchor[1], top) >=
        Math.min(anchor[3] - anchor[1], bottom - top) / 2;
      if (!overlaps) {
        finishRow();
        row = [];
        anchor = item.rect;
      }
      row.push(item);
    }
    finishRow();
  }

  function renderedRuns(nodes, secrets, pixels = false, partial = false) {
    const byNode = new WeakMap();
    const maskedElements = new WeakSet();
    const flows = new WeakMap();
    const positioned = [];
    let run;
    const mask = (entry) => {
      if (entry.marked) return;
      entry.masked = true;
      entry.marked = true;
      for (const node of entry.nodes) {
        for (let parent = parentOf(node); parent; parent = parentOf(parent)) {
          maskedElements.add(parent);
          if (parent === entry.flow) break;
        }
      }
    };
    const finish = () => {
      if (run && (run.masked || redacts(run.parts.join(''), secrets))) mask(run);
    };

    for (const item of nodes) {
      const { node, frames } = item;
      if (node.nodeType !== Node.TEXT_NODE) {
        // A block with no text still separates its adjacent inline runs.
        const display = pagePrivacy.ownerDocument(node).defaultView.getComputedStyle(node).display;
        if (run && display !== 'contents' && !display.startsWith('inline') && run.flow !== node) {
          finish();
          run = null;
        } else if (run && node.localName === 'br') {
          run.parts.push(' ');
        }
        continue;
      }
      const box = visiblePageRect(node, frames, pixels);
      if (!box && pagePrivacy.plain(node.data)) continue;
      const flow = textFlow(node, flows);
      if (!run || flow !== run.flow) {
        finish();
        run = { flow, parts: [], nodes: [], length: 0, masked: false };
      }
      run.nodes.push(node);
      byNode.set(node, run);
      if (box && pagePrivacy.plain(node.data)) positioned.push({ node, rect: box, run });
      if (!run.masked) {
        run.length += node.data.length;
        if (run.length > 8192) run.masked = true;
        else run.parts.push(node.data);
      }
    }
    if (partial && run) run.masked = true;
    finish();
    paintedLineMasks(positioned, secrets, mask);
    return { byNode, maskedElements };
  }

  function* mappedItems(nodes, secrets, runs, scope, view) {
    let run;
    let first;
    let parts = [];
    const entry = () => ({
      ...first, text: run.masked ? pagePrivacy.MASK : pagePrivacy.clean(parts.join(''), secrets),
    });
    for (const item of nodes) {
      const { node, frames, named } = item;
      if (node.nodeType === Node.TEXT_NODE) {
        const next = runs.byNode.get(node);
        if (next !== run && first) {
          yield entry();
          first = null;
          parts = [];
        }
        run = next;
        if (!run || named) continue;
        if (!pagePrivacy.plain(node.data)) {
          if (first && !run.masked) parts.push(node.data);
          continue;
        }
        const visible = scope === 'viewport' ? viewportRect(node, frames, view) : visiblePageRect(node, frames);
        if (!visible) continue;
        first ??= item;
        if (!run.masked) parts.push(node.data);
      } else if (item.role) {
        if (first) yield entry();
        first = null;
        parts = [];
        yield item;
      } else {
        yield item;
      }
    }
    if (first) yield entry();
  }

  function visibleLabel(element, runs, pixels = false) {
    if (hiddenAncestry(element, pixels)) return '';
    const stack = [{ siblings: children(element)[Symbol.iterator](), space: false }];
    const parts = [];
    let inspected = 0;
    let remaining = 8192;
    while (stack.length && inspected < 128 && remaining > 0) {
      const branch = stack.at(-1);
      const next = branch.siblings.next();
      if (next.done) {
        stack.pop();
        if (branch.space) parts.push(' ');
        continue;
      }
      const node = next.value;
      inspected++;
      if (node.nodeType === Node.TEXT_NODE) {
        const rect = clippedBounds(node, [], false, pixels);
        const owner = pagePrivacy.ownerDocument(node).defaultView;
        if (rect && rect[2] + owner.scrollX > 0 && rect[3] + owner.scrollY > 0) {
          if (runs.byNode.get(node)?.masked !== false) return pagePrivacy.MASK;
          const text = node.data.slice(0, remaining);
          parts.push(text);
          remaining -= text.length;
        }
        continue;
      }
      if (node.nodeType !== Node.ELEMENT_NODE || isHidden(node, pixels) ||
          pagePrivacy.editable(node) || node.localName === 'iframe') continue;
      if (node.localName === 'br') {
        parts.push(' ');
        continue;
      }
      const display = pagePrivacy.ownerDocument(node).defaultView.getComputedStyle(node).display;
      const space = display !== 'contents' && !display.startsWith('inline') && node.localName !== 'slot';
      if (space) parts.push(' ');
      stack.push({ siblings: children(node)[Symbol.iterator](), space });
    }
    return parts.join('');
  }

  function joinedLabels(labels, runs, secrets) {
    const parts = Array.from(labels ?? [], label => pagePrivacy.plain(visibleLabel(label, runs))).filter(Boolean);
    return parts.includes(pagePrivacy.MASK) || redacts(parts.join(''), secrets)
      ? pagePrivacy.MASK : parts.join(' ');
  }

  function inputButtonLabel(node) {
    return node.localName === 'input' && ['button', 'submit', 'reset'].includes(node.type) ? node.value : '';
  }

  function nameOf(node, role, sensitive, secrets, runs) {
    if (sensitive) return 'Sensitive field';
    const options = [
      node.getAttribute('aria-label'),
      joinedLabels(pagePrivacy.referencedLabels(node), runs, secrets),
      joinedLabels(node.labels, runs, secrets),
      node.getAttribute('alt'), node.getAttribute('placeholder'), inputButtonLabel(node), node.getAttribute('title'),
      titleAttrRoles.has(role) ? visibleLabel(node, runs) : '',
    ];
    return options.map(label => pagePrivacy.clean(label, secrets)).find(Boolean) ?? '';
  }

  function refFor(node) {
    if (!nodeRefs.has(node)) nodeRefs.set(node, 'e' + (++refSequence));
    return nodeRefs.get(node);
  }

  function visibleOptions(select) {
    const options = [];
    for (let index = 0; index < Math.min(select.options.length, 256) && options.length < 24; index++) {
      const option = select.options[index];
      if (!hiddenAncestry(option)) options.push(option);
    }
    return options;
  }

  function describe(item, secrets, runs) {
    const { node, role, sensitive } = item;
    const ref = refFor(node);
    if (!role) return { ref, role: 'text', name: item.text };
    const entry = { ref, role, name: nameOf(node, role, sensitive, secrets, runs) };
    const states = {};
    if (node.matches(':disabled,[aria-disabled="true"]')) states.disabled = true;
    if (node.matches('[readonly],[aria-readonly="true"]')) states.readonly = true;
    if (node.getRootNode().activeElement === node) states.focused = true;
    if ('checked' in node && ['checkbox', 'radio'].includes(node.type)) states.checked = node.checked;
    if (node.localName === 'option') states.selected = node.selected;
    for (const key of ['checked', 'expanded', 'pressed', 'selected', 'required']) {
      const value = node.getAttribute('aria-' + key);
      if (!(key in states) && ['true', 'false', 'mixed'].includes(value)) {
        states[key] = value === 'mixed' ? value : value === 'true';
      }
    }
    if (pagePrivacy.editable(node)) states.filled = Boolean(pagePrivacy.secretValue(node));
    if (Object.keys(states).length) entry.states = states;
    const autocomplete = pagePrivacy.declaredAutocomplete(node).filter(token => !token.startsWith('section-') ||
      !secrets.some(secret => token.includes(secret.toLowerCase()))).join(' ');
    if (autocomplete) entry.autocomplete = autocomplete;
    if (node.localName === 'input' || node.localName === 'button') entry.type = node.type;
    if (sensitive) entry.value = pagePrivacy.MASK;
    if (node.localName === 'select' && !sensitive) {
      entry.options = visibleOptions(node).map(option => ({
        ref: refFor(option), name: pagePrivacy.clean(option.label, secrets, 80),
        selected: option.selected, disabled: option.matches(':disabled'),
      }));
    }
    if (role === 'link') entry.href = pagePrivacy.safeUrl(node.href, node.baseURI, secrets);
    if (node.localName === 'iframe') entry.opaque = !node.contentDocument;
    const form = node.form || (node.localName === 'form' ? node : null);
    if (form) {
      const { action, method } = pagePrivacy.formDetails(form, node);
      entry.form = { action: pagePrivacy.safeUrl(action, node.baseURI, secrets), method };
    }
    return entry;
  }

  function currentTarget(ref, id) {
    const versions = id ? [[id, snapshots.get(id)]] : [...snapshots.entries()].reverse();
    for (const [snapshotId, version] of versions) {
      const item = version?.targets.get(ref);
      if (!item?.node.isConnected || item.node.nodeType !== Node.ELEMENT_NODE || hiddenAncestry(item.node)) continue;
      const select = item.node.localName === 'option' ? item.node.closest('select') : null;
      if (select && pagePrivacy.sensitive(select)) continue;
      let parentDocument = document;
      let valid = true;
      for (const frame of item.frames) {
        if (!frame.isConnected || pagePrivacy.ownerDocument(frame) !== parentDocument || hiddenAncestry(frame)) {
          valid = false;
          break;
        }
        parentDocument = frame.contentDocument;
      }
      if (valid && parentDocument === pagePrivacy.ownerDocument(item.node)) return { ...item, snapshotId };
    }
    return null;
  }

  function read({ scope = 'viewport', element, sinceLast, snapshot } = {}) {
    if (!['viewport', 'page', 'element'].includes(scope)) throw new Error('invalid-scope');
    const anchor = scope === 'element' ? currentTarget(element, snapshot) : null;
    if (scope === 'element' && !anchor) throw new Error('missing-element');
    const secrets = redactionSecrets();
    if (!secrets) throw new Error('page-redaction-limit');
    const { nodes, hiddenTextRemoved, limited } = scan(document.documentElement, []);
    const subtree = anchor && scan(anchor.node, anchor.frames);
    const runs = renderedRuns(nodes, secrets, false, limited);
    const view = viewport();
    const targets = new Map();
    const map = {
      id: documentId + ':' + (++sequence), scope, element: anchor ? element : null,
      sinceLast: null, url: pagePrivacy.safeUrl(location.href, null, secrets),
      title: pagePrivacy.clean(document.title, secrets), untrusted: true, hiddenTextRemoved,
      truncated: limited || Boolean(subtree?.limited), elements: [], removed: [],
    };
    // Reserve space for the false/true truncation change and separators.
    let used = tokens(JSON.stringify(map)) + 2;
    for (const item of mappedItems(subtree?.nodes ?? nodes, secrets, runs, scope, view)) {
      if (item.node.nodeType !== Node.TEXT_NODE && !item.role && item !== anchor && item.node !== anchor?.node) continue;
      const pageRect = clippedBounds(item.node, item.frames, false);
      if (!pageRect || pageRect[2] + window.scrollX <= 0 || pageRect[3] + window.scrollY <= 0 ||
          scope === 'viewport' && !viewportRect(item.node, item.frames, view)) continue;
      const entry = item.role || item.node.nodeType === Node.TEXT_NODE
        ? describe(item, secrets, runs)
        : { ref: refFor(item.node), role: 'region', name: nameOf(item.node, 'region', false, secrets, runs) };
      if (entry.role === 'text' && !entry.name) continue;
      const cost = tokens(JSON.stringify(entry)) + 1;
      if (used + cost > MAX_TOKENS) {
        map.truncated = true;
        break;
      }
      used += cost;
      map.elements.push(entry);
      targets.set(entry.ref, item);
      if (entry.options) {
        for (const option of visibleOptions(item.node)) {
          targets.set(refFor(option), { node: option, frames: item.frames });
        }
      }
    }
    const serialized = new Map(map.elements.map(entry => [entry.ref, JSON.stringify(entry)]));
    const baseline = snapshots.get(sinceLast);
    snapshots.set(map.id, { scope, element: map.element, serialized, targets });
    if (snapshots.size > MAX_SNAPSHOTS) snapshots.delete(snapshots.keys().next().value);
    if (baseline?.scope === scope && baseline.element === map.element) {
      const delta = {
        ...map, sinceLast,
        elements: map.elements.filter(entry => baseline.serialized.get(entry.ref) !== serialized.get(entry.ref)),
        removed: [...baseline.serialized.keys()].filter(ref => !serialized.has(ref)),
      };
      if (tokens(JSON.stringify(delta)) <= MAX_TOKENS) return delta;
    }
    return map;
  }

  function liveNames(secrets) {
    const { nodes, limited } = scan(document.documentElement, []);
    const runs = renderedRuns(nodes, secrets, false, limited);
    return (node, role, sensitive) => nameOf(node, role, sensitive, secrets, runs);
  }

  function labelRedacts(node, role, secrets, runs) {
    if (redacts(inputButtonLabel(node), secrets)) return true;
    if (!titleAttrRoles.has(role)) return false;
    if (runs.maskedElements.has(node)) return true;
    const label = visibleLabel(node, runs, true);
    return label === pagePrivacy.MASK || redacts(label, secrets);
  }

  function emptyGeneratedContent(style) {
    return style.content === '""' || style.content === "''";
  }

  function* generatedInkStyles(node, includingEmptyBoxes = false) {
    const owner = pagePrivacy.ownerDocument(node).defaultView;
    for (const kind of ['::before', '::after', '::marker']) {
      const style = owner.getComputedStyle(node, kind);
      if (style.display === 'none' || style.visibility === 'hidden' || style.opacity === '0') continue;
      if (style.content && !['none', 'normal'].includes(style.content) &&
          (includingEmptyBoxes || !emptyGeneratedContent(style) || style.backgroundImage !== 'none') ||
          kind === '::marker' && (style.listStyleImage !== 'none' && style.listStyleImage ||
          /^["']/.test(style.listStyleType))) yield { kind, style };
    }
  }

  function hasGeneratedInk(node) {
    return !generatedInkStyles(node).next().done;
  }

  function paintContainedOutsideCrop(node, frames, clip, view) {
    if (!clip || frames.length || node.getRootNode() !== document) return false;
    // A paint-contained box clips its generated descendants. Include a margin
    // for the compositor's conversion of the crop to bitmap pixels.
    if (!clipsDescendantPaint(window.getComputedStyle(node))) return false;
    const box = node.getBoundingClientRect();
    const padding = Math.max(2, Math.ceil(2 / view.scale));
    const [left, top, right, bottom] = clip;
    return box.width > 0 && box.height > 0 &&
      !intersect([left - padding, top - padding, right + padding, bottom + padding],
        [box.left - view.left, box.top - view.top, box.right - view.left, box.bottom - view.top]);
  }

  function clipsDescendantPaint(style) {
    return containsPaint(style) && style.overflowX === 'clip' && style.overflowY === 'clip';
  }

  function containsPaint(style) {
    return /\b(?:paint|strict|content)\b/.test(style.contain) && hasClipBox(style);
  }

  function clipsOverflow(style) {
    return [style.overflowX, style.overflowY].every(value => ['clip', 'hidden', 'scroll', 'auto'].includes(value)) && hasClipBox(style);
  }

  function hasClipBox(style) {
    return ['block', 'inline-block', 'flow-root', 'flex', 'grid', 'inline-flex', 'inline-grid'].includes(style.display) &&
      (style.overflowClipMargin || '0px') === '0px';
  }

  function screenshotMask(crop) {
    if (!pagePrivacy.canInspectShadows()) return null;
    const secrets = redactionSecrets();
    if (!secrets) return null;
    const { nodes, limited } = scan(document.documentElement, [], MAX_INSPECTED, true);
    if (limited) return null;
    const view = viewport();
    let clip;
    if (crop) {
      const item = currentTarget(crop.ref, crop.snapshot);
      clip = item && viewportRect(item.node, item.frames, view);
      if (!clip || !Array.isArray(crop.rect) || clip.some((coordinate, index) =>
        Math.fround(coordinate) !== Math.fround(crop.rect[index]))) return null;
    }
    const rectangles = [];
    const runs = renderedRuns(nodes, secrets, true);
    const inkEffects = new WeakMap();
    const unboundedInk = start => {
      for (let element = start; element; element = parentOf(element)) {
        if (!inkEffects.has(element)) {
          const style = pagePrivacy.ownerDocument(element).defaultView.getComputedStyle(element);
          inkEffects.set(element, style.textShadow !== 'none' || style.filter !== 'none' || style.boxShadow !== 'none' ||
            style.outlineStyle !== 'none' && Number.parseFloat(style.outlineWidth) > 0 ||
            Number.parseFloat(style.webkitTextStrokeWidth) > 0 ||
            Boolean(style.webkitBoxReflect && style.webkitBoxReflect !== 'none'));
        }
        if (inkEffects.get(element)) return true;
      }
      return false;
    };
    const animations = document.getAnimations().filter(animation => animation.pending || animation.playState === 'running');
    const moving = new Set(animations.map(animation => animation.effect?.target));
    for (const animation of animations) {
      const effect = animation.effect;
      if (!clip || effect?.target?.nodeType !== Node.ELEMENT_NODE || effect.pseudoElement || !effect.getKeyframes) return null;
      let contained = false;
      let child = effect.target;
      for (let boundary = parentOf(child); boundary; child = boundary, boundary = parentOf(boundary)) {
        if (child.matches(':modal, :popover-open, :fullscreen') || window.getComputedStyle(child).overlay === 'auto') break;
        if (!paintContainedOutsideCrop(boundary, [], clip, view) || unboundedInk(boundary)) continue;
        let staticBoundary = true;
        for (let ancestor = boundary; ancestor; ancestor = parentOf(ancestor)) {
          if (moving.has(ancestor)) {
            staticBoundary = false;
            break;
          }
        }
        if (staticBoundary) {
          contained = true;
          break;
        }
      }
      // Transform and opacity changes stay within the fixed clip and do not resize it.
      if (!contained || !effect.getKeyframes().every(frame =>
        Object.keys(frame).every(key => CROP_MOTION_KEYS.has(key)))) return null;
    }
    for (const { node, frames, role, sensitive, privateInk } of nodes) {
      const text = node.nodeType === Node.TEXT_NODE;
      if (!text && hasGeneratedInk(node) &&
          (unboundedInk(node) || !paintContainedOutsideCrop(node, frames, clip, view))) return null;
      const background = !text && pagePrivacy.ownerDocument(node).defaultView.getComputedStyle(node).backgroundImage;
      const needsMask = privateInk || (text
        ? runs.byNode.get(node)?.masked
        : sensitive || pagePrivacy.editable(node) ||
          node.matches('iframe, img, svg, canvas, video, object, embed, input[type="image" i]') ||
          node.localName.includes('-') || !node.shadowRoot && Boolean(pagePrivacy.shadowTree(node)) ||
          /url\(|image-set\(/i.test(background) || labelRedacts(node, role, secrets, runs));
      if (!needsMask) continue;
      // Layout bounds cannot prove coverage of CSS ink extending beyond the box.
      if (unboundedInk(text ? parentOf(node) : node) || frames.some(unboundedInk)) return null;
      const rect = viewportRect(node, frames, view, true);
      const visible = rect && (clip ? intersect(rect, clip) : rect);
      if (visible) rectangles.push(visible);
    }
    return { view, rectangles, ...(clip && { clip }) };
  }

  function retire() {
    snapshots.clear();
  }

  return { read, screenshotMask, currentTarget, viewport, viewportRect, hiddenAncestry, roleOf, liveNames, redactionSecrets, parentOf, retire };
})();
