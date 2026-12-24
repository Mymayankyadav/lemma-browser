// SPDX-License-Identifier: MPL-2.0

const lemmaPageMap = (() => {
  const MAX_TOKENS = 6000;
  const MAX_INSPECTED = 12000;
  const MAX_SNAPSHOTS = 8;
  const MAX_SECRET_VALUES = 128;
  const HTML_NAMESPACE = 'http://www.w3.org/1999/xhtml';
  const SVG_NAMESPACE = 'http://www.w3.org/2000/svg';
  const CROP_MOTION_KEYS = new Set(['opacity', 'transform', 'transformOrigin', 'translate', 'rotate', 'scale',
    'offset', 'computedOffset', 'easing', 'composite']);
  const MAX_CREDENTIAL_NODES = 30000;
  const hasOverlayStyle = CSS.supports('overlay', 'auto');
  const authorTopLayers = ':modal, :popover-open, :fullscreen';
  const detectsOpenSelect = CSS.supports('selector(select:open)');
  const topLayerSelector = authorTopLayers + (detectsOpenSelect ? ', select:open' : '');
  const formattingPseudos = ['::first-line', '::first-letter'];
  // Selection and custom highlights are detectable as ranges. The browser's
  // other highlights need ink checks even when their ranges aren't exposed.
  const highlightPseudos = ['::target-text', '::spelling-error', '::grammar-error', '::search-text',
    '::search-text:current'].filter(pseudo => CSS.supports(`selector(${pseudo})`));
  const fixedListMarkers = new Set(['none', 'disc', 'circle', 'square', 'disclosure-open', 'disclosure-closed']);
  const titleAttrRoles = new Set(['button', 'link', 'heading', 'option', 'summary', 'tab', 'menuitem', 'clickable']);
  const captionRoles = new Set([...titleAttrRoles, 'switch', 'checkbox', 'radio', 'slider', 'img']);
  // DriveClassifier uses these labels as evidence of a human check or
  // order. An unreadable control may be beside the current key recipient.
  const dialogReviewRoles = new Set([
    'button', 'link', 'menuitem', 'img', 'tab', 'switch', 'checkbox', 'textbox', 'searchbox',
    'spinbutton', 'combobox', 'clickable', 'radio', 'slider', 'frame', 'region', 'heading',
  ]);
  const nativeRoles = {
    a: 'link', button: 'button', textarea: 'textbox', select: 'combobox', option: 'option',
    summary: 'summary', iframe: 'frame', form: 'form', img: 'img', table: 'table',
    h1: 'heading', h2: 'heading', h3: 'heading', h4: 'heading', h5: 'heading', h6: 'heading',
  };
  const inputRoles = {
    button: 'button', checkbox: 'checkbox', image: 'button', radio: 'radio', range: 'slider',
    reset: 'button', search: 'searchbox', submit: 'button', number: 'spinbutton',
  };
  const nativeContainerRoles = { article: 'article', li: 'listitem', ol: 'list', ul: 'list' };
  const knownRoles = new Set([
    ...Object.values(nativeRoles), ...Object.values(inputRoles), ...Object.values(nativeContainerRoles),
    'alert', 'dialog', 'grid', 'listbox', 'main',
    'menu', 'menuitem', 'navigation', 'progressbar', 'region', 'status', 'switch',
    'tab', 'tabpanel', 'textbox', 'tree', 'treeitem',
  ]);
  // B48 Part D · these roles say what an element is, not what it does. One that answers a tap by itself is a
  // `clickable`, and its entry keeps the role it had in `container`.
  const structuralRoles = new Set(['article', 'listitem', 'heading', 'region', 'img', 'status', 'alert']);
  const NESTED_CONTROL = 'a[href],button,input,select,textarea,summary,label,form,iframe,frame,object,embed,' +
    '[contenteditable],[onclick],[tabindex]:not([tabindex^="-"])';
  const nestedRoles = new Set(['article', 'listitem', 'button', 'link', 'checkbox', 'radio', 'summary', 'switch', 'tab',
    'menuitem', 'option', 'slider', 'textbox', 'searchbox', 'spinbutton', 'combobox', 'listbox', 'treeitem', 'frame',
    'form', 'clickable']);
  const encoder = new TextEncoder();
  const nodeRefs = new WeakMap();
  const snapshots = new Map();
  let publishedSnapshot = null;
  const paintColors = new Map();
  const documentId = crypto.getRandomValues(new Uint32Array(3)).join('-');
  let colorContext;
  const inkContexts = new WeakMap();
  const glyphInk = new Map();
  let inkContextSequence = 0;
  let backdropProbes;
  let canvasProbes;
  let dialogScope;
  let visibleFaces;
  let screenshotFailure = 'not-called';
  const knownSecrets = new Set();
  let historyOverflow = false;
  let liveSecrets = new Set();
  let liveRevision = 0;
  let sequence = 0;
  let refSequence = 0;
  const companionRefs = new Map();
  const companionValues = new Set();
  let companionValueOverflow = false;
  const companionTags = new Set('h1 h2 h3 h4 h5 h6 p ul ol li table thead tbody tr th td a code pre figure figcaption img'.split(' '));
  let recentCompanionSelection = null;

  function tokens(serialized) {
    // Charge punctuation and non-ASCII bytes separately. Text is charged in runs of at most three.
    let count = 0;
    for (const match of serialized.matchAll(/[A-Za-z0-9 ]+|[^A-Za-z0-9 ]/gu)) {
      const value = match[0];
      count += /^[A-Za-z0-9 ]/.test(value) ? Math.ceil(value.length / 3) : encoder.encode(value).length;
    }
    return count;
  }

  function isHidden(element, pixels = false, boxOnly = false) {
    if (element.localName === 'input' && element.type === 'hidden' ||
        element.matches('script, style, template, noscript, head')) return true;
    if (!pixels && (element.hidden || element.getAttribute('aria-hidden')?.toLowerCase() === 'true' ||
        element.hasAttribute('inert'))) return true;
    const style = pagePrivacy.ownerDocument(element).defaultView.getComputedStyle(element);
    const noPaint = style.display === 'none' || style.opacity === '0' || !boxOnly && style.contentVisibility === 'hidden';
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
      if (isHidden(element, pixels, pixels && element === node) ||
          collapsed(parent) && disclosureSummary(parent) !== element) return true;
    }
    return false;
  }

  function children(element, pixels = false) {
    // The shell of a skipped box can paint its background and border.
    if (pixels && pagePrivacy.ownerDocument(element).defaultView.getComputedStyle(element).contentVisibility === 'hidden') return [];
    if (collapsed(element)) {
      const summary = disclosureSummary(element);
      return summary ? [summary] : [];
    }
    if (!pixels && routedFrame(element)) return [];
    if (element.localName === 'iframe') {
      // Firefox returns null for foreign origins and sandboxed opaque documents.
      const document = element.contentDocument;
      return document?.documentElement ? [document.documentElement] : [];
    }
    if (element.localName === 'slot') {
      const assigned = element.assignedNodes({ flatten: true });
      if (assigned.length) return assigned;
    }
    // Pixel and credential scans always see the complete shadow tree. Public
    // maps must not disclose even the presence or metadata of a closed editor.
    const shadow = pagePrivacy.shadowTree(element);
    if (!pixels && shadow && !element.shadowRoot) {
      if (!element.localName.includes('-') ||
          shadow.querySelector('input, textarea, select, [contenteditable], [role="textbox"], [role="searchbox"]')) return [];
    }
    return (shadow ?? element).childNodes;
  }

  // The browser binds input to one frame at a time. A frame of the page therefore reports only its own document,
  // and a web frame inside it answers for itself, readable or not. The top document maps readable frames itself.
  function routedFrame(node) {
    if (!window.top || window === window.top || !node.matches('iframe,frame')) return false;
    let child = null;
    try { child = node.contentDocument; } catch { /* Cross-origin. */ }
    return !child || /^https?:$/.test(child.location.protocol);
  }

  // The outermost document around this frame that it can read. Its secrets can be repeated here.
  function ancestorDocument() {
    let found = null;
    for (let win = window; win.top && win !== win.top;) {
      win = win.parent;
      let outer = null;
      try { outer = win.document; } catch { /* Cross-origin. */ }
      if (!outer?.documentElement) break;
      found = outer;
    }
    return found;
  }

  function scan(root, frames, limit = MAX_INSPECTED, pixels = false, discoverClickables = false) {
    const nodes = [];
    // Siblings share ancestors. Reuse their foreground style checks only during this synchronous scan.
    const ordinaryForeground = new WeakSet();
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
        const hasText = !pixels && pagePrivacy.plain(node.data);
        const pageRect = hasText ? visiblePageRect(node, branch.frames, nodeRect(node, false, ordinaryForeground)) : null;
        if (hasText && !pageRect) {
          hiddenTextRemoved++;
          continue;
        }
        nodes.push({ node, frames: branch.frames, named: branch.textOwner, privateInk: branch.privateInk, pageRect });
        continue;
      }
      if (node.nodeType !== Node.ELEMENT_NODE) continue;
      const sensitive = pagePrivacy.sensitive(node);
      if (isHidden(node, pixels, pixels)) {
        if (!node.matches('script, style, template, noscript, head') && node.firstChild) hiddenTextRemoved++;
        continue;
      }
      const role = roleOf(node, discoverClickables && !pixels);
      const container = role === 'clickable' ? containerOf(node) : null;
      const editable = pagePrivacy.editable(node);
      const privateInk = pixels && (branch.privateInk || sensitive || editable);
      nodes.push({ node, frames: branch.frames, role, sensitive, privateInk, ...(container && { container }) });
      if (!pixels && (sensitive || editable && node.localName !== 'select')) continue;
      stack.push({
        children: children(node, pixels)[Symbol.iterator](),
        frames: node.localName === 'iframe' ? [...branch.frames, node] : branch.frames,
        // A result that answers a tap still publishes its own text, as any other result does.
        textOwner: branch.textOwner || titleAttrRoles.has(container ?? role),
        privateInk,
      });
    }
    return { nodes, hiddenTextRemoved, limited: stack.length > 0 };
  }

  function selectionPaints(root) {
    const selection = root.getSelection?.();
    return selection?.isCollapsed === false;
  }

  function documentPaintIsOrdinary(doc) {
    return !selectionPaints(doc) && !doc.defaultView?.CSS?.highlights?.size;
  }

  // Only a single ordinary, opaque dialog in this top document has a paint
  // order we can separate from the inert page. Never use this for pixels.
  function ordinaryDialog(node, style) {
    if (window !== window.top || node.getRootNode() !== document || node.namespaceURI !== HTML_NAMESPACE ||
        !node.matches('dialog[open]:modal') || node.matches(':fullscreen, :popover-open') ||
        !node.contains(document.activeElement) || hiddenAncestry(node) ||
        !style || uncertainPaint(style) || paintColor(style.backgroundColor)?.alpha !== 255 ||
        style.backgroundImage !== 'none' || node.getClientRects().length !== 1 ||
        node.getAnimations({ subtree: true }).length) return false;
    for (let ancestor = node; ancestor; ancestor = parentOf(ancestor)) {
      if (pagePrivacy.editable(ancestor) || pagePrivacy.shadowTree(ancestor)) return false;
    }
    return true;
  }

  function credentialState(paint, nativePicker) {
    if (historyOverflow) return null;
    if (paint && !pagePrivacy.canInspectShadows()) return null;
    // A refused proof must still remember the credentials it can inspect.
    // Otherwise removing a private control could reveal its echo on the next
    // public read. Finish the same bounded walk, without accepting any paint.
    let blockedPaint = paint && !documentPaintIsOrdinary(document);
    // Local retention needs a complete top-level walk, including every possible editor.
    let localPicture = window === window.top && !!paint;
    // A credential can be echoed in visible text even when its input lives in a hidden subtree.
    const secrets = new Set();
    let dialog;
    const stack = [[document.documentElement][Symbol.iterator]()];
    let inspected = 0;
    // The paint of a document around this one is not this document's to prove. Only its secrets are read.
    let around = ancestorDocument(), outside = false;
    while (stack.length && inspected < MAX_CREDENTIAL_NODES) {
      const next = stack.at(-1).next();
      if (next.done) {
        stack.pop();
        if (!stack.length && around) {
          stack.push([around.documentElement][Symbol.iterator]());
          around = null;
          outside = true;
        }
        continue;
      }
      const node = next.value;
      inspected++;
      if (localPicture && node.matches('iframe,frame,object,embed')) localPicture = false;
      // Top-layer paint can escape hidden DOM ancestors. This walk visits
      // every connected author tree independently of the visible paint walk.
      if (paint && !outside && !blockedPaint && node.isConnected) {
        const win = pagePrivacy.ownerDocument(node).defaultView;
        const topLayer = node.matches(node === nativePicker ? authorTopLayers : topLayerSelector);
        const style = (hasOverlayStyle || paint === 'pixels' || topLayer) && win?.getComputedStyle(node);
        if (topLayer || style?.overlay === 'auto') {
          if (paint === 'drive' && !dialog && ordinaryDialog(node, style)) dialog = node;
          else blockedPaint = true;
        }
        if (dialog?.contains(node) && (pagePrivacy.shadowTree(node) || node.matches('iframe,frame,object,embed') ||
            pagePrivacy.sensitive(node) || node.matches('input[type="hidden" i]') && pagePrivacy.sensitiveMarker(node))) {
          blockedPaint = true;
        }
        // The map omits native editor values. Pixel capture also needs to
        // account for selection and propagated backgrounds outside their boxes.
        if (paint === 'pixels' && (!style || unboundedBackgroundImage(node, style, win) ||
            node.matches('input,textarea') && node.selectionStart !== node.selectionEnd)) blockedPaint = true;
      }
      if (pagePrivacy.sensitive(node) ||
          node.matches('input[type="hidden" i]') && pagePrivacy.sensitiveMarker(node)) {
        const isSelect = node.localName === 'select';
        for (const secret of pagePrivacy.secretValues(node)) {
          // Charge the selected-option scan even when all values are identical.
          if (isSelect && inspected++ >= MAX_CREDENTIAL_NODES) return null;
          if (!secret) continue;
          secrets.add(secret);
          if (!knownSecrets.has(secret)) {
            if (knownSecrets.size === MAX_SECRET_VALUES) {
              historyOverflow = true;
              return null;
            }
            knownSecrets.add(secret);
          }
        }
      }
      if (node.childElementCount) stack.push(node.children[Symbol.iterator]());
      const root = pagePrivacy.shadowTree(node);
      if (root) {
        if (paint && !outside && selectionPaints(root)) blockedPaint = true;
        if (root.childElementCount) stack.push(root.children[Symbol.iterator]());
      }
      if (node.localName === 'template' && node.content.childElementCount) {
        stack.push(node.content.children[Symbol.iterator]());
      }
      const embedded = node.matches('iframe,frame') && node.contentDocument;
      if (embedded?.documentElement && !(outside && embedded === document)) {
        if (paint && !outside && !documentPaintIsOrdinary(embedded)) blockedPaint = true;
        stack.push([embedded.documentElement][Symbol.iterator]());
      }
    }
    if (stack.length) return null;
    if (liveSecrets.size !== secrets.size || [...secrets].some(secret => !liveSecrets.has(secret))) {
      liveSecrets = secrets;
      liveRevision++;
    }
    if (blockedPaint) return null;
    return { dialog, localPicture: localPicture && knownSecrets.size === 0, secrets: [...knownSecrets].sort((a, b) => b.length - a.length), historyRevision: knownSecrets.size, liveRevision };
  }

  function redactionSecrets(paint, keySnapshot) {
    const dialog = snapshots.get(keySnapshot)?.dialog;
    if (dialog) {
      const current = credentialState('drive');
      return current?.dialog === dialog ? current.secrets : null;
    }
    return credentialState(paint)?.secrets ?? null;
  }

  function companionSecrets(paint, baseline = redactionSecrets(paint)) {
    if (!baseline || companionValueOverflow || !pagePrivacy.canInspectShadows()) return null;
    const pending = [[document.documentElement][Symbol.iterator]()];
    let inspected = 0;
    while (pending.length && inspected < MAX_CREDENTIAL_NODES) {
      const next = pending.at(-1).next();
      if (next.done) {
        pending.pop();
        continue;
      }
      inspected++;
      const node = next.value;
      if (pagePrivacy.editable(node) || companionFieldReason(node) || node.matches('input[type="hidden" i]')) {
        for (const value of pagePrivacy.secretValues(node)) {
          if (node.localName === 'select' && inspected++ >= MAX_CREDENTIAL_NODES) return null;
          if (!value || companionValues.has(value)) continue;
          if (companionValues.size === MAX_SECRET_VALUES) {
            companionValueOverflow = true;
            return null;
          }
          companionValues.add(value);
        }
      }
      if (node.childElementCount) pending.push(node.children[Symbol.iterator]());
      const shadow = pagePrivacy.shadowTree(node);
      if (shadow?.childElementCount) pending.push(shadow.children[Symbol.iterator]());
      if (node.localName === 'template' && node.content.childElementCount) {
        pending.push(node.content.children[Symbol.iterator]());
      }
      const frame = node.matches('iframe,frame') && node.contentDocument;
      if (frame?.documentElement) pending.push([frame.documentElement][Symbol.iterator]());
    }
    if (pending.length) return null;
    return [...new Set([...baseline, ...companionValues])].sort((a, b) => b.length - a.length);
  }

  function roleOf(element, discoverClickables = true, fromStructure = discoverClickables) {
    const role = declaredRole(element);
    if (role && !(fromStructure && structuralRoles.has(role))) return role;
    return discoverClickables && clickable(element) && (!role || singleAction(element)) ? 'clickable' : role;
  }

  /** The structural role a `clickable` had before its own action was found, or null. */
  function containerOf(element) {
    const role = declaredRole(element);
    return structuralRoles.has(role) ? role : null;
  }

  // Nothing inside may be a control or a result of its own: those keep their entries and their names.
  function singleAction(element) {
    let inspected = 0;
    if (pagePrivacy.shadowTree(element)) return false;
    for (const child of element.querySelectorAll('*')) {
      if (++inspected > 128 || child.matches(NESTED_CONTROL) || pagePrivacy.shadowTree(child) ||
          pagePrivacy.editable(child) || nestedRoles.has(roleOf(child, true, false))) return false;
    }
    return true;
  }

  function declaredRole(element) {
    const explicit = pagePrivacy.plain(element.getAttribute('role')).split(' ').find(role => knownRoles.has(role));
    if (explicit) return explicit;
    if (element.localName === 'input') return inputRoles[element.type] ?? 'textbox';
    const native = element.localName === 'a' && !element.hasAttribute('href') ? null : nativeRoles[element.localName];
    if (native) return native;
    if (element.isContentEditable) return 'textbox';
    return element.namespaceURI === HTML_NAMESPACE ? nativeContainerRoles[element.localName] ?? null : null;
  }

  // B48 Part D · privileged listener evidence. The answer comes from the browser's own event listener service,
  // reached through the native-editor experiment (lemmaNativeListeners), never from anything the page can say.
  // At most MAX_LISTENER_CHECKS nodes are asked per map; an unavailable query is no evidence at all.
  const MAX_LISTENER_CHECKS = 3000;
  let listenerChecks = 0;
  let listenerMemo = new WeakMap();

  function resetListenerEvidence() {
    listenerChecks = 0;
    listenerMemo = new WeakMap();
  }

  function nativeListener(node) {
    const query = Object.getOwnPropertyDescriptor(globalThis, 'lemmaNativeListeners')?.value;
    if (typeof query !== 'function') return false;
    if (listenerMemo.has(node)) return listenerMemo.get(node);
    if (listenerChecks >= MAX_LISTENER_CHECKS) return false;
    listenerChecks++;
    let found = false;
    try { found = query(node) === true; } catch { found = false; }
    listenerMemo.set(node, found);
    return found;
  }

  function clickable(node) {
    if (node.namespaceURI !== HTML_NAMESPACE || ['html', 'body'].includes(node.localName)) return false;
    const win = pagePrivacy.ownerDocument(node).defaultView;
    const view = win?.visualViewport;
    const box = node.getBoundingClientRect();
    if (!view || !(box.width > 0 && box.height > 0) ||
        box.width * box.height > view.width * view.height / 2) return false;
    if (node.hasAttribute('onclick') || node.hasAttribute('tabindex') && node.tabIndex >= 0 ||
        // A label that wraps its own input adds nothing: the input is mapped as itself.
        node.localName === 'label' && node.control?.localName === 'input' && !node.contains(node.control)) return true;
    // A descendant can inherit a pointer cursor without having its own action.
    // An inline declaration is direct evidence even when the parent is also a pointer.
    const parent = parentOf(node);
    if (win.getComputedStyle(node).cursor === 'pointer' &&
        (!parent || win.getComputedStyle(parent).cursor !== 'pointer' || node.style.cursor === 'pointer')) return true;
    if (!nativeListener(node)) return false;
    // A delegated event listener on a group is not a separate control.
    // Preserve direct evidence on the group (handled above), and do not
    // consume the names of its independently actionable children.
    for (const child of node.children) {
      if (child.hasAttribute('onclick') || child.hasAttribute('tabindex') && child.tabIndex >= 0 ||
          win.getComputedStyle(child).cursor === 'pointer' && win.getComputedStyle(node).cursor !== 'pointer') return false;
    }
    return true;
  }

  // Which elements the map names as `clickable` controls. Under a modal, nothing outside the dialog is one.
  function namedControls(label) {
    const dialog = dialogScope?.dialog;
    const known = new WeakMap();
    return node => {
      if (!known.has(node)) known.set(node, (!dialog || dialog.contains(node)) && roleOf(node) === 'clickable' &&
        Boolean(label(node, 'clickable', pagePrivacy.sensitive(node))));
      return known.get(node);
    };
  }

  function insideControl(node, isControl, root = null) {
    while (node !== root && (node = parentOf(node))) if (isControl(node)) return true;
    return false;
  }

  // The outer control has the action. A heading or a result inside it stays what it is.
  function entryRole({ node, role, container }, isControl) {
    return container && insideControl(node, isControl) ? container : role;
  }

  /**
   * The role a new map would give a target that roleOf calls `clickable`. Every later check of a mapped element asks
   * this with the names of liveNames, so the map and the check agree. A point or key target stands for its own action.
   */
  function clickableRole({ node, own }, names) {
    return own ? 'clickable' : entryRole({ node, role: 'clickable', container: containerOf(node) }, namedControls(names));
  }

  function outerClickables(nodes, isControl, root) {
    return nodes.filter(item => {
      if (item.role !== 'clickable') return true;
      if (!item.container) return !insideControl(item.node, isControl, root);
      item.role = entryRole(item, isControl);
      if (item.role !== 'clickable') delete item.container;
      return true;
    });
  }

  function textRange(node, includeWhitespace = false) {
    const range = pagePrivacy.ownerDocument(node).createRange();
    range.selectNodeContents(node);
    if (!includeWhitespace) {
      // Collapsible spaces can touch another box without putting glyphs on it.
      const start = node.data.search(/\S/u);
      if (start >= 0) {
        range.setStart(node, start);
        range.setEnd(node, node.data.trimEnd().length);
      }
    }
    return range;
  }

  function boundsFor(node, pixels, ordinaryForeground) {
    if (node.nodeType === Node.ELEMENT_NODE) return node.getBoundingClientRect();
    const parent = parentOf(node);
    if (!parent) return null;
    const range = textRange(node, pixels);
    if (!pixels && /\S/u.test(node.data) && hiddenTextPaint(parent, range.getClientRects(), node, ordinaryForeground)) return null;
    return range.getBoundingClientRect();
  }

  function hiddenTextPaint(parent, fragments, text, ordinaryForeground) {
    const doc = pagePrivacy.ownerDocument(parent);
    const win = doc.defaultView;
    const style = win.getComputedStyle(parent);
    if (style.fontSize === '0px') return true;
    const color = glyphColor(parent, style);
    if (color?.alpha !== 255 || foregroundEffect(parent, win, ordinaryForeground)) return true;
    const glyphs = text ? text.data : isNativeButtonInput(parent) ? parent.value : '';
    if (inkHidden(doc, style, glyphs)) return true;
    // A wrapped line can start beside a control and finish underneath it. Its
    // enclosing rectangle includes the control even when every glyph is clear.
    if (!fragments.length || fragments.length > MAX_INSPECTED) return true;
    for (const bounds of fragments) {
      if (bounds.right <= bounds.left || bounds.bottom <= bounds.top || hiddenAgainstBackdrop(parent, bounds, color, text)) return true;
    }
    return false;
  }

  function glyphInkHidden(context, face, glyph, tolerance, originX, originY) {
    const canvas = context.canvas;
    context.font = face;
    const metrics = context.measureText(glyph);
    const width = Math.ceil(metrics.width + 2 * originX);
    if (!(metrics.width >= 0) || width > 1024) return true;
    if (canvas.width !== Math.max(128, width)) canvas.width = Math.max(128, width);
    if (canvas.height !== 160) canvas.height = 160;
    context.font = face;
    context.direction = 'ltr';
    context.textAlign = 'left';
    context.textBaseline = 'alphabetic';
    context.clearRect(0, 0, canvas.width, canvas.height);
    context.fillStyle = '#000';
    context.fillText(glyph, originX, originY);
    const ascent = Math.min(originY, metrics.fontBoundingBoxAscent ?? originX);
    const descent = Math.min(canvas.height - originY, metrics.fontBoundingBoxDescent ?? originX / 2);
    const left = originX - tolerance, right = originX + metrics.width + tolerance;
    const top = originY - ascent - tolerance, bottom = originY + descent + tolerance;
    const pixels = context.getImageData(0, 0, canvas.width, canvas.height).data;
    let inked = false;
    for (let index = 3; index < pixels.length; index += 4) {
      if (!pixels[index]) continue;
      const x = ((index - 3) / 4) % canvas.width, y = Math.floor((index - 3) / 4 / canvas.width);
      if (x < left || x > right || y < top || y > bottom) return true;
      inked = true;
    }
    return !inked;
  }

  function inkContext(doc) {
    let ink = inkContexts.get(doc);
    if (!ink) {
      const context = doc.createElement('canvas').getContext('2d', { willReadFrequently: true });
      if (!context) return null;
      ink = { context, id: ++inkContextSequence };
      inkContexts.set(doc, ink);
    }
    return ink;
  }

  function inkHidden(doc, style, text) {
    // Layout boxes come from advances, not from the glyphs a font draws. A
    // font can draw nothing, or draw its outlines far from the text's box.
    // Every distinct glyph must paint ink inside its own advance box; a face
    // the canvas cannot resolve counts as unproven.
    const shown = pagePrivacy.plain(text).replace(/\s/gu, '');
    if (!shown) return false;
    // Feature and variation settings can substitute glyphs the canvas cannot reproduce.
    if (style.fontFeatureSettings && style.fontFeatureSettings !== 'normal' ||
        style.fontVariationSettings && style.fontVariationSettings !== 'normal') return true;
    const characters = new Set(style.textTransform === 'none' ? shown
      : shown + shown.toUpperCase() + shown.toLowerCase());
    const ink = inkContext(doc);
    if (!ink) return true;
    const { context, id } = ink;
    if (!(parseFloat(style.fontSize) > 0)) return true;
    // Draw each glyph at a fixed size and require ink, all of it inside the
    // glyph's own advance box. Measured bounds alone can disagree with paint.
    const probe = '32px';
    context.font = '1px sans-serif';
    context.font = `${style.fontStyle} ${style.fontWeight} ${probe} ${style.fontFamily}`;
    if (context.font === '1px sans-serif') return true;
    const face = context.font;
    const tolerance = 11, originX = 32, originY = 96;
    for (const glyph of characters) {
      // A family name can resolve to different faces in different documents.
      const key = id + '\0' + face + '\0' + glyph;
      let hidden = glyphInk.get(key);
      if (hidden === undefined) {
        hidden = glyphInkHidden(context, face, glyph, tolerance, originX, originY);
        if (glyphInk.size >= 4096) glyphInk.clear();
        glyphInk.set(key, hidden);
      }
      if (hidden) return true;
    }
    return false;
  }

  function glyphColor(element, style) {
    if (element.namespaceURI !== SVG_NAMESPACE) return paintColor(style.webkitTextFillColor || style.color);
    // SVG glyphs use fill and stroke. Only an opaque, solid fill without
    // a competing stroke gives the contrast proof a single foreground.
    if (style.fillOpacity !== '1' || style.stroke !== 'none') return null;
    return paintColor(style.fill.toLowerCase() === 'currentcolor' ? style.color : style.fill);
  }

  function hiddenAgainstBackdrop(parent, bounds, color, text) {
    const doc = pagePrivacy.ownerDocument(parent);
    const win = doc.defaultView;
    const area = [bounds.left, bounds.top, bounds.right, bounds.bottom];
    // Find the nearest surface that could paint under these glyphs. A nearer
    // partial fill or image cannot be skipped in favor of a more distant color.
    let surface = null;
    let baseColor = null;
    for (let element = parent; element; element = parentOf(element)) {
      const style = win.getComputedStyle(element);
      const background = paintColor(style.backgroundColor);
      if (background?.alpha === 0 && style.backgroundImage === 'none') continue;
      surface = element;
      if (opaqueInterior(element, style, background, area)) baseColor = background;
      break;
    }
    const layers = paintNear(parent, area, doc, text)?.filter(layer => !behindOpaqueFixedSibling(parent, area, layer, win));
    if (layers?.length === 0) {
      if (surface) return !baseColor || baseColor.rgb === color.rgb || !plainBackdropAncestors(surface, win);
      // A transparent frame shows the embedding page through its content box.
      const frame = win.frameElement;
      if (frame) {
        // A frame whose color scheme differs from its element's gets an opaque
        // canvas of its own instead of showing the embedding page.
        if (usedScheme(doc.documentElement) !== usedScheme(frame)) return true;
        const projection = frameProjection(frame, false);
        const viewport = win.visualViewport;
        // Only a fragment already inside the child viewport has this precise
        // embedding backdrop. Scrolling could place other fragments elsewhere.
        if (projection && viewport && inside(area, [viewport.offsetLeft, viewport.offsetTop,
          viewport.offsetLeft + viewport.width, viewport.offsetTop + viewport.height])) {
          const [left, top, right, bottom] = projectFrameRect(area, projection);
          return hiddenAgainstBackdrop(frame, { left, top, right, bottom }, color);
        }
        return hiddenAgainstBackdrop(frame, frame.getBoundingClientRect(), color);
      }
      return !whiteCanvas(doc) || color.rgb === '255,255,255';
    }
    // A native caption needs both its own contrasting face and evidence that
    // no other paint covers it. A shadow or pseudo can extend outside its host.
    if (surface === parent && baseColor && baseColor.rgb !== color.rgb &&
        (nativeFace(parent, win) || win.getComputedStyle(parent).position === 'sticky') &&
        layers?.every(layer => !parent.contains(layer.node)) &&
        (aboveFlow(parent, layers, win) || visibleFaces?.has(parent))) return false;
    return !contrastingBackdrop(parent, area, surface ?? doc.documentElement, color, win, layers);
  }

  function systemCanvasIsWhite(doc) {
    const context = inkContext(doc)?.context;
    if (!context) return false;
    // A context created in the document resolves this color with the scheme
    // that the document's default canvas uses.
    context.fillStyle = '#000';
    context.fillStyle = 'Canvas';
    return context.fillStyle === '#ffffff';
  }

  function usedScheme(element) {
    const doc = pagePrivacy.ownerDocument(element);
    const win = doc.defaultView;
    const names = win.getComputedStyle(element).colorScheme.split(' ');
    const light = names.includes('light');
    if (names.includes('dark')) return light && !win.matchMedia('(prefers-color-scheme: dark)').matches ? 'light' : 'dark';
    return light || systemCanvasIsWhite(doc) ? 'light' : 'dark';
  }

  // A page without a background of its own shows the default canvas. Dark mode
  // alone leaves it white. A page can opt in with a style or a meta element,
  // and the meta element does not change the root's computed value.
  function whiteCanvas(doc) {
    canvasProbes ??= new WeakMap();
    if (!canvasProbes.has(doc)) {
      const win = doc.defaultView;
      const scheme = win.getComputedStyle(doc.documentElement).colorScheme;
      // Another origin's page can show through a frame, so dark mode stays unproved there.
      const mayTurnDark = () => win.matchMedia('(prefers-color-scheme: dark)').matches &&
        (win.top && win !== win.top || doc.querySelector('meta[name="color-scheme" i]'));
      canvasProbes.set(doc, ['normal', 'light', 'only light'].includes(scheme) &&
        !win.matchMedia('(forced-colors: active)').matches &&
        (scheme !== 'normal' || systemCanvasIsWhite(doc) && !mayTurnDark()));
    }
    return canvasProbes.get(doc);
  }

  // Ignore a lower fixed sibling only when an opaque upper fixed stacking context
  // proves it cannot paint over the glyphs. Unknown, generated and top-layer paint stay.
  function behindOpaqueFixedSibling(parent, area, layer, win) {
    if (layer.unknown || layer.generated || layer.decoration || layer.text || layer.hole) return false;
    const body = win.document.body;
    let front = parent;
    while (front && front.parentElement !== body) front = parentOf(front);
    let behind = layer.node;
    while (behind && behind.parentElement !== body) behind = parentOf(behind);
    if (!front || !behind || front === behind) return false;
    const frontStyle = win.getComputedStyle(front);
    const backStyle = win.getComputedStyle(behind);
    if (frontStyle.position !== 'fixed' || backStyle.position !== 'fixed' ||
        frontStyle.opacity !== '1' || uncertainPaint(frontStyle) || uncertainPaint(backStyle) ||
        frontStyle.zIndex === 'auto' || backStyle.zIndex === 'auto' ||
        !Number.isInteger(Number(frontStyle.zIndex)) || !Number.isInteger(Number(backStyle.zIndex)) ||
        Number(frontStyle.zIndex) <= Number(backStyle.zIndex) ||
        !opaqueInterior(front, frontStyle, paintColor(frontStyle.backgroundColor), area)) return false;
    for (let node = layer.node; node && node !== behind; node = parentOf(node)) {
      const style = win.getComputedStyle(node);
      if (node.matches(topLayerSelector) || style.overlay === 'auto') return false;
    }
    return true;
  }

  function nativeFace(node, win) {
    return node.matches('button,input[type="button" i],input[type="reset" i],input[type="submit" i]') &&
      !node.childElementCount && win.getComputedStyle(node).appearance === 'auto';
  }

  function aboveFlow(face, layers, win) {
    const doc = win.document;
    if (face.parentNode !== doc.body || !['fixed', 'sticky'].includes(win.getComputedStyle(face).position) ||
        !plainBackdropAncestors(face, win)) return false;
    // A viewport-fixed control paints after ordinary in-flow backgrounds,
    // including a replaced iframe. Positioned and isolated paint need a witness.
    return layers.every(layer => {
      // Plain in-flow border decoration is still behind an opaque sticky foreground.
      if (layer.unknown || layer.generated || layer.decoration && win.getComputedStyle(face).position !== 'sticky' ||
          layer.node.getRootNode() !== doc) return false;
      for (let node = layer.node; node; node = parentOf(node)) {
        const style = win.getComputedStyle(node);
        if (style.position !== 'static' || style.zIndex !== 'auto' || style.isolation !== 'auto' ||
            style.contain !== 'none' || style.containerType !== 'normal' || uncertainPaint(style)) return false;
      }
      return true;
    });
  }

  function opaqueInterior(element, style, background, area) {
    if (background?.alpha !== 255 || style.visibility !== 'visible' || style.backgroundImage !== 'none' ||
        !['border-box', 'padding-box'].includes(style.backgroundClip) ||
        element.getClientRects().length !== 1) return false;
    const box = element.getBoundingClientRect();
    const interior = innerBorderBox(style, [box.left, box.top, box.right, box.bottom]);
    if (interior && inside(area, interior)) return true;
    const doc = pagePrivacy.ownerDocument(element);
    const root = doc.documentElement;
    // CSS Backgrounds §2.11.2 propagates the first HTML body's background to
    // the canvas when the root is transparent. Its paint extends past its box.
    if (element !== doc.body || !isHtmlBodyChild(element, root)) return false;
    const rootStyle = doc.defaultView.getComputedStyle(root);
    return rootStyle.backgroundImage === 'none' && paintColor(rootStyle.backgroundColor)?.alpha === 0 &&
      [style, rootStyle].every(part => part.contain === 'none' && part.containerType === 'normal' &&
        part.contentVisibility === 'visible');
  }

  function innerBorderBox(style, [left, top, right, bottom]) {
    const radii = [style.borderTopLeftRadius, style.borderTopRightRadius,
      style.borderBottomRightRadius, style.borderBottomLeftRadius].join(' ').split(' ');
    if (radii.some(value => !/^\d+(?:\.\d+)?px$/.test(value))) return null;
    const radius = Math.max(...radii.map(parseFloat));
    return [left + Math.max(radius, parseFloat(style.borderLeftWidth)), top + Math.max(radius, parseFloat(style.borderTopWidth)),
      right - Math.max(radius, parseFloat(style.borderRightWidth)), bottom - Math.max(radius, parseFloat(style.borderBottomWidth))];
  }

  function foregroundEffect(node, win, ordinaryForeground) {
    for (let element = node; element; element = parentOf(element)) {
      if (ordinaryForeground?.has(element)) continue;
      const style = win.getComputedStyle(element);
      if (pagePrivacy.masksText(style) || hasReplacementContent(style) || style.opacity !== '1' || style.filter !== 'none' ||
          style.mixBlendMode !== 'normal' || Number(style.zIndex) < 0 ||
          hasMaskOrClipSource(style) || parseFloat(style.webkitTextStrokeWidth) > 0) return true;
      // A range can include glyphs drawn by a formatting pseudo of an
      // ancestor. CSSOM provides its paint, but not its exact glyph range.
      for (const kind of formattingPseudos) {
        const pseudo = win.getComputedStyle(element, kind);
        if (pseudo.color !== style.color || pseudo.webkitTextFillColor !== style.webkitTextFillColor ||
            pseudo.fontSize === '0px' || pagePrivacy.masksText(pseudo) || pseudo.backgroundImage !== 'none' ||
            paintColor(pseudo.backgroundColor)?.alpha !== 0) return true;
      }
      ordinaryForeground?.add(element);
    }
    return false;
  }

  // A long listing can contribute thousands of paint layers. Keep their original order
  // and summarize consecutive groups once per backdrop inventory. A group with any
  // unbounded layer must still be checked for every fragment.
  function groupPaintLayers(boxes) {
    if (!boxes?.length) return boxes;
    const groups = [];
    // Balance the number of groups visited against the cost of scanning one group.
    const size = Math.ceil(Math.sqrt(boxes.length));
    for (let i = 0; i < boxes.length; i += size) {
      const layers = boxes.slice(i, i + size);
      let top = Infinity, bottom = -Infinity;
      for (const { rect } of layers) {
        if (!rect) {
          top = -Infinity;
          bottom = Infinity;
          break;
        }
        top = Math.min(top, rect[1]);
        bottom = Math.max(bottom, rect[3]);
      }
      groups.push({ top, bottom, layers });
    }
    return groups;
  }

  function paintNear(parent, area, doc, text) {
    if (!backdropProbes) {
      // Reuse paint evidence within one synchronous map read, including its labels.
      backdropProbes = new WeakMap();
      queueMicrotask(() => { backdropProbes = canvasProbes = null; });
    }
    if (!backdropProbes.has(doc)) backdropProbes.set(doc, groupPaintLayers(backdropBoxes(doc)));
    const groups = backdropProbes.get(doc);
    if (!groups) return null;
    const ancestors = new Set();
    for (let element = parent; element; element = parentOf(element)) ancestors.add(element);
    const dialog = dialogScope?.dialog;
    const insideDialog = dialog?.contains(parent);
    if (dialog && !insideDialog && !dialogScope.review) return null;
    const overlaps = layer => (!dialog || dialog.contains(layer.node) === insideDialog) &&
      !(insideDialog && layer.outline && layer.node === parent && insideFocusRing(parent, area)) &&
      (layer.text ? layer.text !== text :
      layer.decoration || layer.generated || layer.unknown || !ancestors.has(layer.node)) &&
      (!layer.rect || intersect(area, layer.rect)) && (!layer.hole || !inside(area, layer.hole));
    const near = [];
    for (const { top, bottom, layers } of groups) {
      if (area[3] <= top || area[1] >= bottom) continue;
      for (const layer of layers) if (overlaps(layer)) near.push(layer);
    }
    return near;
  }

  // A native button can take focus on showModal(). An automatic ring
  // outside its caption must not erase a human-check or submit label.
  // Keep every other outline, including a neighbour's and inset rings.
  function insideFocusRing(node, area) {
    if (node !== document.activeElement || !nativeFace(node, window) || node.getClientRects().length !== 1) return false;
    const style = window.getComputedStyle(node);
    if (style.outlineStyle !== 'auto' || style.outlineOffset !== '0px' || !(parseFloat(style.outlineWidth) <= 2)) return false;
    const { left, top, right, bottom } = node.getBoundingClientRect();
    return inside(area, [left + 2, top + 2, right - 2, bottom - 2]);
  }

  function contrastingBackdrop(parent, area, background, color, win, layers) {
    if (layers?.length !== 1) return false;
    const [layer] = layers;
    if (!layer.color || layer.color.rgb === color.rgb || !inside(area, layer.rect)) return false;

    // A simple positioned layer can be proved to paint behind the text. Treat
    // other overlaps as uncertain and keep the same-color text out of the map.
    let foreground = parent;
    while (foreground && win.getComputedStyle(foreground).position === 'static') foreground = parentOf(foreground);
    if (!foreground || foreground === background || !['relative', 'absolute'].includes(win.getComputedStyle(foreground).position) ||
        !plainPaintPath(foreground, background, win)) return false;
    if (layer.generated) return (layer.node === background || background === win.document.documentElement) &&
      layer.node.contains(foreground) && layer.node !== foreground;
    return layer.node.getRootNode() === foreground.getRootNode() && plainPaintPath(layer.node, background, win) &&
      Boolean(layer.node.compareDocumentPosition(foreground) & Node.DOCUMENT_POSITION_FOLLOWING);
  }

  function inside(area, box) {
    return area[0] >= box[0] && area[1] >= box[1] && area[2] <= box[2] && area[3] <= box[3];
  }

  function solidFill(style, background) {
    return style.visibility === 'visible' && background?.alpha === 255 && style.backgroundImage === 'none' &&
      style.backgroundClip === 'border-box' && style.borderRadius === '0px' && style.borderWidth === '0px';
  }

  function plainBackdropAncestors(element, win) {
    for (let current = element; current; current = parentOf(current)) {
      const style = win.getComputedStyle(current);
      const clipsFace = (current === element && current.localName === 'input' || current === dialogScope?.dialog) &&
        clipsOverflow(style);
      if (uncertainPaint(style) || !clipsFace && (style.overflowX !== 'visible' || style.overflowY !== 'visible')) return false;
    }
    return true;
  }

  function plainPaintPath(node, boundary, win) {
    for (let current = node; current; current = parentOf(current)) {
      const style = win.getComputedStyle(current);
      if (uncertainPaint(style) || style.zIndex !== 'auto' || style.isolation !== 'auto' ||
          !['block', 'flow-root', 'inline', 'inline-block', 'list-item'].includes(style.display) ||
          style.order !== '0' || style.contain !== 'none' || style.columnCount !== 'auto' || style.columnWidth !== 'auto' ||
          current !== node && current !== boundary && style.position !== 'static') return false;
      if (current === boundary) return true;
    }
    return false;
  }

  function backdropBoxes(doc, nativePicker) {
    const stack = [{ nodes: [doc.documentElement][Symbol.iterator](), flow: null, absolute: null, fixed: null }];
    const boxes = [];
    const win = doc.defaultView;
    let inspected = 0;
    while (stack.length) {
      const scope = stack.at(-1);
      const next = scope.nodes.next();
      if (next.done) {
        stack.pop();
        continue;
      }
      const node = next.value;
      if (++inspected > MAX_CREDENTIAL_NODES) return null;
      if (node.nodeType === Node.TEXT_NODE) {
        const parent = parentOf(node);
        if (parent?.namespaceURI !== HTML_NAMESPACE || !/\S/u.test(node.data)) continue;
        const style = win.getComputedStyle(parent);
        if (style.visibility !== 'visible' || style.fontSize === '0px') continue;
        // Keep these possible covers independent of the foreground visibility
        // check. Evaluating it here would recursively depend on this inventory.
        for (const { left, top, right, bottom } of textRange(node).getClientRects()) {
          if (++inspected > MAX_CREDENTIAL_NODES) return null;
          const painted = restrictPaint([left, top, right, bottom], scope.flow);
          if (painted[0] < painted[2] && painted[1] < painted[3]) boxes.push({ node: parent, text: node, rect: painted });
        }
        continue;
      }
      if (node.nodeType !== Node.ELEMENT_NODE) continue;
      // Skipping contents does not remove the element's own background/border.
      if (isHidden(node, true, true)) continue;
      const style = win.getComputedStyle(node);
      if (['absolute', 'fixed'].includes(style.position) && style.clip === 'rect(0px, 0px, 0px, 0px)') {
        const empty = [0, 0, 0, 0];
        if (node.localName !== 'iframe') stack.push({ nodes: children(node, true)[Symbol.iterator](),
          flow: empty, absolute: empty, fixed: empty });
        continue;
      }
      const { left, top, right, bottom, width, height } = node.getBoundingClientRect();
      const rect = [left, top, right, bottom];
      const topLayer = node.matches(node === nativePicker ? authorTopLayers : topLayerSelector) || style.overlay === 'auto';
      const clip = topLayer ? null : style.position === 'absolute' ? scope.absolute :
        style.position === 'fixed' ? scope.fixed : scope.flow;
      const overflow = node.localName !== 'iframe' && node !== doc.body && node !== doc.documentElement &&
        (style.overflowX !== 'visible' || style.overflowY !== 'visible');
      const knownOverflow = overflow && (isSvgViewport(node) ? clipsSvgViewport(style) : clipsOverflow(style));
      const skippedContents = style.contentVisibility === 'hidden';
      const unknown = topLayer && node !== dialogScope?.dialog || skippedContents ||
        uncertainPaint(style, false) || overflow && !knownOverflow;
      if (unknown) boxes.push({ node, rect: clip, unknown });
      const painted = restrictPaint(rect, clip);
      // Opacity changes compositing but does not expand ink. Descendant boxes,
      // including positioned overflow, are inspected separately.
      if (!unknown && style.opacity !== '1') boxes.push({ node, rect: painted, unknown: true });
      const background = paintColor(style.backgroundColor);
      // Borders and outlines paint even on transparent boxes. Keep the bands
      // separate so an ancestor's ordinary edge does not hide its own content.
      const edges = [style.borderLeftWidth, style.borderTopWidth, style.borderRightWidth, style.borderBottomWidth].map(parseFloat);
      if (hasBorderImage(style) || style.columnRuleStyle && style.columnRuleStyle !== 'none') {
        boxes.push({ node, rect: borderImageOutsetsBox(style) ? clip : painted, decoration: true });
      } else if (edges.some(Boolean)) {
        const hole = !unknown && node.getClientRects().length === 1 && innerBorderBox(style, rect);
        boxes.push({ node, rect: painted, hole, decoration: true });
      }
      if (style.outlineStyle !== 'none') {
        const outset = Math.max(0, parseFloat(style.outlineWidth) + parseFloat(style.outlineOffset));
        boxes.push({ node, rect: restrictPaint([left - outset, top - outset, right + outset, bottom + outset], clip),
          decoration: true, outline: true });
      }
      const replaced = hasReplacementContent(style) || isNativeButtonInput(node) ||
        node.matches('canvas, img, iframe, svg, video, object, embed');
      if (!unknown && width && height && (background?.alpha || style.backgroundImage !== 'none' || replaced)) {
        const solid = !clip && !replaced && solidFill(style, background);
        boxes.push({ node, rect: painted, color: solid && ['relative', 'absolute'].includes(style.position) ? background : null });
      }
      if (!unknown) {
        const graphic = svgGraphicLayer(node, style, painted, clip);
        if (graphic) boxes.push(graphic);
      }

      const contained = !unknown && width && height && containsPaint(style);
      const clipped = !unknown && width && height && knownOverflow;
      const flow = contained || clipped ? painted : clip;
      // Ordinary overflow clips in-flow descendants and absolutely positioned
      // descendants anchored here. A fixed child can escape ordinary overflow.
      const absolute = contained || style.position !== 'static' ? flow : scope.absolute;
      const fixed = contained ? flow : scope.fixed;
      // Keep the outer paint unproved, and never infer paint from skipped children.
      if (skippedContents) continue;
      for (const { kind, style: pseudo } of generatedInkStyles(node, style, true)) {
        if (emptyGeneratedContent(pseudo) && !paintsEmptyBox(pseudo)) continue;
        const pseudoClip = kind === '::marker' || pseudo.position === 'fixed' ? fixed :
          pseudo.position === 'absolute' ? absolute : flow;
        const altBoxes = altTextBoxes(node, style, kind, pseudo);
        if (altBoxes) {
          for (const box of altBoxes) {
            if (++inspected > MAX_CREDENTIAL_NODES) return null;
            boxes.push({ node, rect: restrictPaint(box, pseudoClip), unknown: true, generated: true });
          }
          continue;
        }
        const layer = canvasBackdrop(node, style, kind, pseudo, doc);
        boxes.push(layer ?? { node, rect: pseudoClip, unknown: true, generated: true });
      }
      if (node.localName !== 'iframe') {
        stack.push({ nodes: children(node, true)[Symbol.iterator](), flow, absolute, fixed });
      }
    }
    return boxes;
  }

  function isSvgViewport(node) {
    return node.namespaceURI === SVG_NAMESPACE && node.localName === 'svg';
  }

  function clipsSvgViewport(style) {
    // Gecko clips an outer SVG's descendants for scrollable overflow values.
    return style.display !== 'contents' &&
      [style.overflowX, style.overflowY].every(value => ['hidden', 'auto', 'scroll'].includes(value));
  }

  function svgGraphicLayer(node, style, painted, clip) {
    if (node.namespaceURI !== SVG_NAMESPACE || typeof node.getBBox !== 'function' ||
        ['svg', 'g', 'a', 'switch', 'defs', 'symbol'].includes(node.localName)) return null;
    // Instanced or embedded content can paint beyond its geometric box.
    if (['use', 'foreignObject'].includes(node.localName)) return { node, rect: clip };
    if (style.visibility !== 'visible') return null;
    // Engines can return a fill-only SVG client rectangle. Use the known
    // ancestor clip for strokes and markers, including lines with zero fill area.
    if (style.stroke !== 'none' && style.strokeOpacity !== '0' && parseFloat(style.strokeWidth) !== 0 ||
        [style.markerStart, style.markerMid, style.markerEnd].some(value => value && value !== 'none')) return { node, rect: clip };
    const hasFill = node.localName === 'image' || style.fill !== 'none' && style.fillOpacity !== '0';
    return hasFill && painted[0] < painted[2] && painted[1] < painted[3] ? { node, rect: painted } : null;
  }

  function restrictPaint(rect, clip) {
    return clip ? intersect(rect, clip) ?? [0, 0, 0, 0] : rect;
  }

  function uncertainPaint(style, includeOpacity = true) {
    return ['transform', 'translate', 'rotate', 'scale', 'perspective', 'offsetPath', 'filter', 'boxShadow',
      'textShadow', 'clipPath'].some(key => style[key] && style[key] !== 'none') ||
      hasBackdropFilter(style) || hasMaskOrClipSource(style) || style.clip !== 'auto' ||
      includeOpacity && style.opacity !== '1' || style.mixBlendMode !== 'normal' ||
      Number.parseFloat(style.webkitTextStrokeWidth) > 0 ||
      Boolean(style.zoom && !['normal', '1'].includes(style.zoom)) || style.willChange !== 'auto';
  }

  function hasBackgroundImage(style) {
    return Boolean(style.backgroundImage && !/^none(?:,\s*none)*$/.test(style.backgroundImage));
  }

  function hasReplacementContent(style) {
    return Boolean(style.content && !['none', 'normal'].includes(style.content));
  }

  function hasBackdropFilter(style) {
    return [style.backdropFilter, style.webkitBackdropFilter].some(value => value && value !== 'none');
  }

  function hasMaskOrClipSource(style) {
    const masks = [style.maskImage, style.webkitMaskImage, style.maskBorderSource, style.webkitMaskBoxImageSource];
    const clips = [style.clipPath, style.webkitClipPath];
    return masks.some(value => value && !/^none(?:,\s*none)*$/.test(value)) ||
      clips.some(value => value?.startsWith('url('));
  }

  function usesSeparatePaintSource(style) {
    return hasBackdropFilter(style) || hasMaskOrClipSource(style) ||
      [style.filter, style.webkitFilter].some(value => value?.includes('url('));
  }

  function isHtmlBodyChild(element, root) {
    return element.localName === 'body' && element.namespaceURI === HTML_NAMESPACE &&
      element.parentNode === root && root?.localName === 'html' && root.namespaceURI === HTML_NAMESPACE;
  }

  function unboundedBackgroundImage(node, style, win) {
    if (!hasBackgroundImage(style)) return false;
    // Table track backgrounds also paint in the cells that belong to them.
    if (['table-column', 'table-column-group', 'table-row', 'table-row-group',
      'table-header-group', 'table-footer-group'].includes(style.display)) return true;
    const parent = node.parentNode;
    // CSS Backgrounds §2.11 extends a root background to the whole canvas.
    if (parent === win.document) return true;
    if (!isHtmlBodyChild(node, parent) || parent.parentNode?.nodeType !== Node.DOCUMENT_NODE) return false;
    // A transparent HTML root may use its body's image, even outside the
    // body's painted box. Check it before pruning hidden or zero-size boxes.
    return !paintColor(win.getComputedStyle(parent).backgroundColor)?.alpha;
  }

  function hasBorderImage(style) {
    return Boolean(style.borderImageSource && style.borderImageSource !== 'none');
  }

  function borderImageOutsetsBox(style) {
    return hasBorderImage(style) && !/^0(?:px)?(?: 0(?:px)?){0,3}$/.test(style.borderImageOutset);
  }

  function paintsEmptyBox(style) {
    return isListItem(style) || style.backgroundImage !== 'none' || paintColor(style.backgroundColor)?.alpha !== 0 ||
      hasBorderImage(style) || style.outlineStyle !== 'none' || uncertainPaint(style) ||
      [style.borderLeftWidth, style.borderTopWidth, style.borderRightWidth, style.borderBottomWidth].some(value => parseFloat(value) > 0);
  }

  function canvasBackdrop(node, style, kind, pseudo, doc) {
    // An empty, untransformed ::before stretched over the initial containing
    // block has exact canvas coverage. General generated paint is uncertain.
    if (node !== doc.body || kind !== '::before' || !emptyGeneratedContent(pseudo) || style.position !== 'static' ||
        style.overflowX !== 'visible' || style.overflowY !== 'visible' ||
        pseudo.visibility !== 'visible' || pseudo.position !== 'absolute' || pseudo.zIndex !== 'auto' || pseudo.backgroundImage !== 'none' ||
        pseudo.backgroundClip !== 'border-box' || pseudo.borderRadius !== '0px' || pseudo.borderWidth !== '0px' ||
        hasBorderImage(pseudo) || pseudo.outlineStyle !== 'none' || uncertainPaint(pseudo) ||
        ![pseudo.left, pseudo.top, pseudo.right, pseudo.bottom, pseudo.marginLeft, pseudo.marginTop,
          pseudo.marginRight, pseudo.marginBottom].every(value => value === '0px')) return null;
    const win = doc.defaultView;
    const root = doc.documentElement;
    const rootStyle = win.getComputedStyle(root);
    if (rootStyle.position !== 'static' || uncertainPaint(rootStyle) || style.contain !== 'none' || rootStyle.contain !== 'none' ||
        [style, rootStyle].some(paint => paint.containerType && paint.containerType !== 'normal') ||
        !(Number.parseFloat(pseudo.width) >= root.clientWidth && Number.parseFloat(pseudo.height) >= root.clientHeight)) return null;
    const color = paintColor(pseudo.backgroundColor);
    if (color?.alpha !== 255) return null;
    return { node, rect: [-win.scrollX, -win.scrollY, root.clientWidth - win.scrollX, root.clientHeight - win.scrollY],
      color, generated: true };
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
    const color = { rgb: pixel.subarray(0, 3).join(','), alpha: pixel[3] };
    if (paintColors.size >= 256) paintColors.clear();
    paintColors.set(value, color);
    return color;
  }

  function intersect(a, b) {
    const result = [Math.max(a[0], b[0]), Math.max(a[1], b[1]), Math.min(a[2], b[2]), Math.min(a[3], b[3])];
    return result[0] < result[2] && result[1] < result[3] ? result : null;
  }

  function nodeRect(node, pixels, ordinaryForeground) {
    const box = boundsFor(node, pixels, ordinaryForeground);
    return box && box.width > 0 && box.height > 0 ? [box.left, box.top, box.right, box.bottom] : null;
  }

  function clipAncestors(node, rect, viewOnly, fullText) {
    const doc = pagePrivacy.ownerDocument(node);
    for (let ancestor = parentOf(node); ancestor; ancestor = parentOf(ancestor)) {
      if (ancestor === doc.scrollingElement || ancestor.localName === 'body') continue;
      rect = clipOverflow(ancestor, rect, doc.defaultView.getComputedStyle(ancestor), viewOnly, fullText);
      if (!rect) return null;
    }
    return rect;
  }

  function clipOverflow(ancestor, rect, style, viewOnly, fullText) {
    const contained = containsPaint(style);
    const hardX = ['clip', 'hidden'].includes(style.overflowX) || contained && style.overflowX === 'visible';
    const hardY = ['clip', 'hidden'].includes(style.overflowY) || contained && style.overflowY === 'visible';
    const clipX = hardX || viewOnly && style.overflowX !== 'visible';
    const clipY = hardY || viewOnly && style.overflowY !== 'visible';
    if (!clipX && !clipY) return rect;
    const clip = ancestor.getBoundingClientRect();
    if (fullText && (hardX || hardY)) {
      const inner = innerBorderBox(style, [clip.left, clip.top, clip.right, clip.bottom]);
      if (!inner) return null;
      if (style.overflowClipMargin?.startsWith('content-box')) {
        inner[0] += parseFloat(style.paddingLeft);
        inner[1] += parseFloat(style.paddingTop);
        inner[2] -= parseFloat(style.paddingRight);
        inner[3] -= parseFloat(style.paddingBottom);
      }
      // Exporting node.data would include the clipped prefix or suffix.
      if (hardX && (rect[0] < inner[0] || rect[2] > inner[2]) ||
          hardY && (rect[1] < inner[1] || rect[3] > inner[3])) return null;
    }
    return intersect(rect, [clipX ? clip.left : -Infinity, clipY ? clip.top : -Infinity,
      clipX ? clip.right : Infinity, clipY ? clip.bottom : Infinity]);
  }

  function simpleCoordinates(node, win) {
    for (let ancestor = node; ancestor; ancestor = parentOf(ancestor)) {
      const style = win.getComputedStyle(ancestor);
      if (['transform', 'rotate', 'scale', 'perspective', 'offsetPath'].some(key => style[key] && style[key] !== 'none') ||
          style.zoom && !['normal', '1'].includes(style.zoom)) return false;
    }
    return true;
  }

  function frameProjection(frame, pixels) {
    const box = frame.getBoundingClientRect();
    if (!pixels) {
      const win = pagePrivacy.ownerDocument(frame).defaultView;
      const style = win.getComputedStyle(frame);
      if (!simpleCoordinates(frame, win)) return null;
      // A frame's browsing context starts at the content edge. The border
      // box alone cannot locate it when the iframe has CSS padding.
      return { left: box.left + parseFloat(style.borderLeftWidth) + parseFloat(style.paddingLeft),
        top: box.top + parseFloat(style.borderTopWidth) + parseFloat(style.paddingTop), xScale: 1, yScale: 1 };
    }
    const xScale = box.width / frame.offsetWidth;
    const yScale = box.height / frame.offsetHeight;
    if (!(xScale > 0 && yScale > 0 && Number.isFinite(xScale) && Number.isFinite(yScale))) return null;
    return { left: box.left + xScale * frame.clientLeft, top: box.top + yScale * frame.clientTop, xScale, yScale };
  }

  function projectFrameRect(rect, { left, top, xScale, yScale }) {
    return [left + xScale * rect[0], top + yScale * rect[1], left + xScale * rect[2], top + yScale * rect[3]];
  }

  function clippedBounds(node, frames, viewOnly, pixels = false) {
    let rect = nodeRect(node, pixels);
    if (!rect) return null;
    let current = node;
    for (let depth = frames.length; depth >= 0; depth--) {
      if (!pixels) {
        rect = clipAncestors(current, rect, viewOnly, node.nodeType === Node.TEXT_NODE);
        if (!rect) return null;
      }
      if (!depth) break;
      const frame = frames[depth - 1];
      if (viewOnly) {
        const view = !pixels && frame.contentWindow?.visualViewport;
        rect = intersect(rect, [0, 0, view ? view.width : frame.clientWidth, view ? view.height : frame.clientHeight]);
        if (!rect) return null;
      }
      const projection = frameProjection(frame, pixels);
      if (!projection) return null;
      rect = projectFrameRect(rect, projection);
      current = frame;
    }
    return rect;
  }

  function viewport() {
    const { offsetLeft, offsetTop, width, height, pageLeft, pageTop, scale } = window.visualViewport;
    return { left: offsetLeft, top: offsetTop, width, height, pageLeft, pageTop, scale,
      pixelsPerCssPixel: window.devicePixelRatio * scale };
  }

  function viewportRect(node, frames, view = viewport(), pixels = false) {
    const rect = clippedBounds(node, frames, true, pixels);
    const visible = rect && intersect(rect, [view.left, view.top, view.left + view.width, view.top + view.height]);
    return visible?.map((position, index) => position - (index % 2 === 0 ? view.left : view.top)) ?? null;
  }

  function whereInView(node, frames, view, pageRect) {
    if (viewportRect(node, frames, view)) return 'in_view';
    return pageRect && pageRect[3] <= view.top ? 'above' : 'below';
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

  function scrollFootprint(rect, scroller, { direction, writingMode }, x, y, fullText = false) {
    const horizontal = writingMode === 'horizontal-tb';
    const rtl = direction === 'rtl';
    const leftward = horizontal ? rtl : writingMode.endsWith('-rl');
    const upward = !horizontal && rtl !== (writingMode === 'sideways-lr');
    const travelX = x === null ? 0 : Math.max(0, scroller.scrollWidth - scroller.clientWidth);
    const travelY = y === null ? 0 : Math.max(0, scroller.scrollHeight - scroller.clientHeight);
    const minX = leftward ? -travelX : 0, maxX = leftward ? 0 : travelX;
    const minY = upward ? -travelY : 0, maxY = upward ? 0 : travelY;
    const offsetX = x ?? 0, offsetY = y ?? 0;
    const left = rect[0] + offsetX, top = rect[1] + offsetY;
    const right = rect[2] + offsetX, bottom = rect[3] + offsetY;
    // An intersecting sweep can still leave text beyond a reachable scroll edge.
    if (fullText && (left < minX || top < minY || right > maxX + scroller.clientWidth ||
        bottom > maxY + scroller.clientHeight)) return null;
    return [left - maxX, top - maxY, right - minX, bottom - minY];
  }

  function scrollsInPage(overflow) {
    return overflow === 'auto' || overflow === 'scroll';
  }

  function documentFootprint(node, rect, fullText) {
    const doc = pagePrivacy.ownerDocument(node);
    const win = doc.defaultView;
    const viewport = win.visualViewport;
    const scroller = doc.scrollingElement;
    if (!viewport || !scroller) return null;
    const text = node.nodeType === Node.TEXT_NODE;
    let fixed = false;
    for (let ancestor = node, parent; ancestor; ancestor = parent) {
      parent = parentOf(ancestor);
      // assignedSlot intentionally hides slots in a closed shadow tree. The
      // light DOM parent alone cannot prove which positioning ancestors paint it.
      if (parent && parent === ancestor.parentElement && !parent.shadowRoot && pagePrivacy.shadowTree(parent)) return null;
      if (ancestor.nodeType !== Node.ELEMENT_NODE || fixed) continue;
      const style = win.getComputedStyle(ancestor);
      // A stuck element uses viewport paint bounds while remaining in document flow.
      fixed = ['fixed', 'sticky'].includes(style.position) && style.display !== 'contents';
    }
    const rootStyle = win.getComputedStyle(doc.documentElement);
    const bodyStyle = doc.body?.localName === 'body' ? win.getComputedStyle(doc.body) : null;
    const propagates = bodyStyle && bodyStyle.display !== 'none' &&
      [rootStyle, bodyStyle].every(style => style.contain === 'none' && style.containerType === 'normal' &&
        style.contentVisibility === 'visible');
    const bodyOverflow = propagates && rootStyle.overflowX === 'visible' && rootStyle.overflowY === 'visible';
    for (let ancestor = parentOf(node); ancestor; ancestor = parentOf(ancestor)) {
      if (ancestor === scroller || ancestor === doc.documentElement || ancestor === doc.body && bodyOverflow) continue;
      const style = win.getComputedStyle(ancestor);
      rect = clipOverflow(ancestor, rect, style, fixed, text);
      if (!rect) return null;
      const horizontal = !fixed && scrollsInPage(style.overflowX);
      const vertical = !fixed && scrollsInPage(style.overflowY);
      if (!horizontal && !vertical) continue;
      if (!simpleCoordinates(ancestor, win)) return null;
      const box = ancestor.getBoundingClientRect();
      const left = box.left + ancestor.clientLeft;
      const top = box.top + ancestor.clientTop;
      // Text must lie wholly inside the range a person can scroll this box
      // through; negative overflow and offset content cannot be reached.
      if (fullText && !scrollFootprint([horizontal ? rect[0] - left : 0, vertical ? rect[1] - top : 0,
        horizontal ? rect[2] - left : 0, vertical ? rect[3] - top : 0], ancestor, style,
      horizontal ? ancestor.scrollLeft : null, vertical ? ancestor.scrollTop : null, true)) return null;
      rect = scrollFootprint(rect, ancestor, style, horizontal ? ancestor.scrollLeft : null, vertical ? ancestor.scrollTop : null);
      rect = intersect(rect, [horizontal ? left : -Infinity, vertical ? top : -Infinity,
        horizontal ? left + ancestor.clientWidth : Infinity, vertical ? top + ancestor.clientHeight : Infinity]);
      if (!rect) return null;
    }
    if (fixed) {
      const { offsetLeft: left, offsetTop: top, width, height } = viewport;
      return intersect(rect, [left, top, left + width, top + height]);
    }

    const overflow = bodyOverflow ? bodyStyle : rootStyle;
    const clipX = ['hidden', 'clip'].includes(overflow.overflowX);
    const clipY = ['hidden', 'clip'].includes(overflow.overflowY);
    const { clientWidth: width, clientHeight: height } = scroller;
    rect = scrollFootprint(rect, scroller, propagates ? bodyStyle : rootStyle,
      clipX ? null : win.scrollX, clipY ? null : win.scrollY, fullText);
    return rect && intersect(rect, [0, 0, width, height]);
  }

  function visiblePageRect(node, frames, rect = nodeRect(node, false), fullText = node.nodeType === Node.TEXT_NODE) {
    if (!rect) return null;
    let footprint = rect;
    for (let depth = frames.length; depth >= 0; depth--) {
      footprint = documentFootprint(node, footprint, fullText);
      if (!footprint) return null;
      if (!depth) return rect;
      // Only the part that could appear inside a child viewport can reach the
      // embedding document. Keep the actual position for text-run ordering.
      node = frames[depth - 1];
      if (hiddenAncestry(node)) return null;
      const projection = frameProjection(node, false);
      if (!projection) return null;
      footprint = projectFrameRect(footprint, projection);
      if (!framePaintVisible(node, footprint)) return null;
      rect = projectFrameRect(rect, projection);
    }
    return null;
  }

  function framePaintVisible(frame, area) {
    const doc = pagePrivacy.ownerDocument(frame);
    const win = doc.defaultView;
    for (let node = frame; node; node = parentOf(node)) {
      const style = win.getComputedStyle(node);
      if (style.visibility !== 'visible' || uncertainPaint(style) || Number(style.zIndex) < 0) return false;
    }
    // An opaque child backdrop still reaches the viewer through the embedding
    // document's compositing and stacking contexts.
    const layers = paintNear(frame, area, doc);
    return Boolean(layers?.every(layer => fixedPaintOutsideViewport(layer, win) || siblingPaintBehindFrame(frame, layer, win)));
  }

  function fixedPaintOutsideViewport(layer, win) {
    if (!layer.rect || layer.unknown || layer.generated || layer.decoration ||
        win.getComputedStyle(layer.node).position !== 'fixed') return false;
    for (let node = parentOf(layer.node); node; node = parentOf(node)) {
      const style = win.getComputedStyle(node);
      if (uncertainPaint(style) || style.contain !== 'none' || style.containerType !== 'normal' ||
          style.contentVisibility !== 'visible') return false;
    }
    // A viewport-fixed surface beyond the layout viewport cannot cover a
    // reachable page region when the user scrolls to it.
    return !intersect(layer.rect, [0, 0, win.innerWidth, win.innerHeight]);
  }

  function siblingPaintBehindFrame(frame, layer, win) {
    const other = layer.node;
    const parent = frame.parentElement;
    if (!parent || other === frame || other.parentElement !== parent || pagePrivacy.shadowTree(parent) ||
        layer.generated || other.matches(':modal, :popover-open, :fullscreen')) return false;
    const style = win.getComputedStyle(frame);
    const otherStyle = win.getComputedStyle(other);
    const frameLevel = positionedStackLevel(style);
    const otherLevel = positionedStackLevel(otherStyle);
    if (frameLevel === null || otherLevel === null || otherStyle.overlay === 'auto') return false;
    if (frameLevel !== otherLevel) return frameLevel > otherLevel;
    return ['block', 'flow-root'].includes(win.getComputedStyle(parent).display) && style.order === '0' && otherStyle.order === '0' &&
      Boolean(other.compareDocumentPosition(frame) & Node.DOCUMENT_POSITION_FOLLOWING);
  }

  function positionedStackLevel(style) {
    if (['fixed', 'sticky'].includes(style.position) ||
        ['relative', 'absolute'].includes(style.position) && style.zIndex !== 'auto') {
      return style.zIndex === 'auto' ? 0 : Number(style.zIndex);
    }
    return null;
  }

  function embeddingFrames(node) {
    const frames = [];
    for (let doc = pagePrivacy.ownerDocument(node); doc !== document;) {
      const frame = doc.defaultView?.frameElement;
      if (!frame) return null;
      frames.unshift(frame);
      doc = pagePrivacy.ownerDocument(frame);
    }
    return frames;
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
    const joinedRedacts = items => {
      // A fragment that redacts on its own is masked by its own run. Judge
      // the rest both with that fragment masked and with it left out, so it
      // neither implicates its neighbours nor separates a split value.
      const masked = items.map(item => item.alone ? pagePrivacy.clean(item.node.data, secrets, 8192) : item.node.data);
      const omitted = items.filter(item => !item.alone).map(item => item.node.data);
      return [masked, omitted].some(fragments => fragments.length > 1 &&
        (redacts(fragments.join(''), secrets) || redacts(fragments.join(' '), secrets) ||
          redacts(fragments.reverse().join(''), secrets)));
    };
    const maskSpans = group => {
      // Spaced flex items, grid cells and letter boxes still read as one
      // value. Check neighbouring fragments regardless of the gaps between them.
      if (group.length < 2) return;
      if (group.length > 64 || group.reduce((sum, item) => sum + item.node.data.length, 0) > 8192) {
        group.forEach(item => mask(item.run));
        return;
      }
      if (!joinedRedacts(group)) return;
      for (let first = 0; first < group.length - 1; first++) {
        for (let last = first + 1; last < group.length; last++) {
          const span = group.slice(first, last + 1);
          if (!joinedRedacts(span)) continue;
          span.forEach(item => mask(item.run));
          break;
        }
      }
    };
    const finishRow = () => {
      row.sort((a, b) => a.rect[0] - b.rect[0]);
      for (const item of row) item.alone = redacts(item.node.data, secrets);
      maskSpans(row);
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
      const box = pixels ? clippedBounds(node, frames, false, true) : item.pageRect;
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
        if (!item.pageRect || scope === 'viewport' && !viewportRect(node, frames, view)) continue;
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
    const frames = pixels ? [] : embeddingFrames(element);
    if (!frames) return '';
    const stack = [{ siblings: children(element, pixels)[Symbol.iterator](), space: false }];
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
        const rect = pixels ? clippedBounds(node, [], false, true) : visiblePageRect(node, frames);
        if (rect) {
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
      stack.push({ siblings: children(node, pixels)[Symbol.iterator](), space });
    }
    return parts.join('');
  }

  function joinedLabels(labels, runs, secrets) {
    const parts = Array.from(labels ?? [], label => pagePrivacy.plain(visibleLabel(label, runs))).filter(Boolean);
    return parts.includes(pagePrivacy.MASK) || redacts(parts.join(''), secrets)
      ? pagePrivacy.MASK : parts.join(' ');
  }

  function isNativeButtonInput(node) {
    return node.localName === 'input' && ['button', 'submit', 'reset'].includes(node.type);
  }

  function inputButtonLabel(node, pixels = false) {
    if (!isNativeButtonInput(node)) return '';
    if (!pixels) {
      const style = pagePrivacy.ownerDocument(node).defaultView.getComputedStyle(node);
      if (style.textIndent !== '0px') return '';
      const box = node.getBoundingClientRect();
      const left = box.left + parseFloat(style.borderLeftWidth) + parseFloat(style.paddingLeft);
      const top = box.top + parseFloat(style.borderTopWidth) + parseFloat(style.paddingTop);
      const right = box.right - parseFloat(style.borderRightWidth) - parseFloat(style.paddingRight);
      const bottom = box.bottom - parseFloat(style.borderBottomWidth) - parseFloat(style.paddingBottom);
      const frames = embeddingFrames(node);
      if (right <= left || bottom <= top || !frames || !visiblePageRect(node, frames, [left, top, right, bottom], true) ||
          hiddenTextPaint(node, [{ left, top, right, bottom }]) || !captionFits(node.value, style, right - left, bottom - top)) return '';
    }
    return node.value;
  }

  function captionFits(text, style, width, height) {
    // Native captions have no text range. Prove one ordinary line fits its face.
    const fontSize = parseFloat(style.fontSize);
    const lineHeight = style.lineHeight === 'normal' ? fontSize : parseFloat(style.lineHeight);
    if (text.length > 8192 || fontSize > height || lineHeight > height || style.textTransform !== 'none' ||
        style.writingMode !== 'horizontal-tb' || style.fontFeatureSettings !== 'normal' ||
        style.fontStretch && !['normal', '100%'].includes(style.fontStretch) ||
        style.fontVariantCaps && style.fontVariantCaps !== 'normal' ||
        style.fontVariationSettings && style.fontVariationSettings !== 'normal') return false;
    colorContext.font = '1px sans-serif';
    colorContext.font = `${style.fontStyle} ${style.fontWeight} ${style.fontSize} ${style.fontFamily}`;
    if (colorContext.font === '1px sans-serif') return false;
    colorContext.direction = style.direction;
    colorContext.fontKerning = style.fontKerning;
    const metrics = colorContext.measureText(text);
    const letterSpacing = Math.max(0, parseFloat(style.letterSpacing) || 0) * text.length;
    const wordSpacing = Math.max(0, parseFloat(style.wordSpacing) || 0) * (text.match(/\s/gu)?.length ?? 0);
    return Math.max(metrics.width, metrics.actualBoundingBoxLeft + metrics.actualBoundingBoxRight) +
      letterSpacing + wordSpacing <= width;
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

  function usesNativeOptionLabels(select) {
    // Native pickers show a textual label. A customizable picker paints
    // arbitrary DOM, so option.label can contain text that it never shows.
    return pagePrivacy.ownerDocument(select).defaultView.getComputedStyle(select).appearance !== 'base-select';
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
    if (item.container) {
      entry.container = item.container;
      // A control is named by all its text. A result is named only by a label of its own.
      if (nameOf(node, item.container, sensitive, secrets, runs)) entry.labelled = true;
    }
    const states = {};
    if (node.matches(':disabled,[aria-disabled="true"]')) states.disabled = true;
    if (node.matches('[readonly],[aria-readonly="true"]')) states.readonly = true;
    if (node.getRootNode().activeElement === node) states.focused = true;
    if ('checked' in node && ['checkbox', 'radio'].includes(node.type)) states.checked = node.checked;
    if (node.localName === 'option') states.selected = node.selected;
    if (node.localName === 'summary' && node.parentElement?.localName === 'details') {
      states.expanded = node.parentElement.open;
    }
    if ('required' in node && node.required) states.required = true;
    // Native validity of a secret field can reveal information about its value.
    if (!sensitive && node.validity && !node.validity.valid) states.invalid = true;
    if (!sensitive && ['true', 'grammar', 'spelling'].includes(node.getAttribute('aria-invalid'))) states.invalid = true;
    if (!sensitive && !('invalid' in states) && node.getAttribute('aria-invalid') === 'false') states.invalid = false;
    for (const key of ['checked', 'expanded', 'pressed', 'selected', 'required']) {
      const value = node.getAttribute('aria-' + key);
      if (!(key in states) && ['true', 'false', 'mixed'].includes(value)) {
        states[key] = value === 'mixed' ? value : value === 'true';
      }
    }
    if (pagePrivacy.editable(node)) states.filled = Boolean(pagePrivacy.secretValue(node));
    if (Object.keys(states).length) entry.states = states;
    const autocomplete = pagePrivacy.declaredAutocomplete(node).filter(token => !token.startsWith('section-') ||
      !pagePrivacy.containsCredential(token, secrets.map(secret => secret.toLowerCase()))).join(' ');
    if (autocomplete) entry.autocomplete = autocomplete;
    if (node.localName === 'input' || node.localName === 'button') entry.type = node.type;
    // A locally mapped child is still a child. Supply the same screened frame
    // origin the native file classifier uses for a stitched control.
    if (entry.type === 'file' && item.frames.length && location.protocol === 'https:' &&
        pagePrivacy.ownerDocument(node).location.origin === location.origin &&
        pagePrivacy.safeUrl(location.origin, null, secrets)) entry.frame = location.origin;
    if (sensitive) entry.value = pagePrivacy.MASK;
    if (node.localName === 'select' && !sensitive && usesNativeOptionLabels(node)) {
      entry.options = visibleOptions(node).map(option => ({
        ref: refFor(option), name: pagePrivacy.clean(option.label, secrets, 80),
        selected: option.selected, disabled: option.matches(':disabled'),
      }));
    }
    if (role === 'link') entry.href = pagePrivacy.safeUrl(node.href, node.baseURI, secrets);
    if (node.localName === 'iframe') entry.opaque = routedFrame(node) || !node.contentDocument;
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
      if (version.dialog && (!version.dialog.matches('dialog[open]:modal') || !version.dialog.contains(item.node))) continue;
      const select = item.node.localName === 'option' ? item.node.closest('select') : null;
      if (select && (pagePrivacy.sensitive(select) || !usesNativeOptionLabels(select))) continue;
      let parentDocument = document;
      let valid = true;
      for (const frame of item.frames) {
        if (!frame.isConnected || pagePrivacy.ownerDocument(frame) !== parentDocument || hiddenAncestry(frame)) {
          valid = false;
          break;
        }
        parentDocument = frame.contentDocument;
      }
      if (valid && parentDocument === pagePrivacy.ownerDocument(item.node)) return { ...item, snapshotId, dialog: version.dialog };
    }
    return null;
  }

  function read(options) {
    // Gecko versions without compositor visibility tracking use only the
    // synchronous paint-order proofs. Geometric intersection alone cannot
    // establish that a native face is unobscured.
    const stable = () => document.visibilityState === 'visible' && document.fonts.status === 'loaded' &&
      !document.getAnimations().length;
    if (!('trackVisibility' in IntersectionObserver.prototype) || !stable() ||
        document.querySelector('iframe,frame,object,embed,video,canvas,svg')) return readMap(options);
    const controls = document.querySelectorAll('button,input:is([type="button" i],[type="submit" i],[type="reset" i])');
    if (controls.length > 64) return readMap(options);
    const frames = new Map();
    for (const node of controls) {
      if (!nativeFace(node, window)) continue;
      const box = node.getBoundingClientRect();
      if (!box.width || !box.height || box.left < 0 || box.top < 0 || box.right > innerWidth || box.bottom > innerHeight) continue;
      const layers = paintNear(node, [box.left, box.top, box.right, box.bottom], document);
      if (layers?.some(layer => layer.unknown && !node.contains(layer.node))) frames.set(node, null);
    }
    if (!frames.size) return readMap(options);
    // Observe every tree that can change paint, including closed author roots.
    const roots = [document];
    let count = 0;
    for (const root of roots) {
      if (root.getAnimations().length || root.querySelector('iframe,frame,object,embed,video,canvas,svg')) return readMap(options);
      for (const node of root.querySelectorAll('*')) {
        if (++count > MAX_INSPECTED) return readMap(options);
        const shadow = pagePrivacy.shadowTree(node);
        if (shadow) roots.push(shadow);
      }
    }
    const view = JSON.stringify(viewport());
    return new Promise((resolve, reject) => {
      let settled = false;
      let observedFrame;
      let observer, frame;
      let attempts = 0;
      const invalidate = () => finish([]);
      const mutations = new MutationObserver(invalidate);
      // Leave time for the map itself within the native port's 3 s deadline.
      const timeout = setTimeout(invalidate, 1200);
      function sample() {
        attempts++;
        frame = requestAnimationFrame(time => {
          observedFrame = time;
          observer = new IntersectionObserver(observed, { threshold: 1, trackVisibility: true, delay: 100 });
          for (const [node, first] of frames) {
            const box = node.getBoundingClientRect(), face = presentation(node);
            if (first && (!sameBox(first.box, box) || first.face !== face)) return invalidate();
            frames.set(node, { box, face });
            observer.observe(node);
          }
        });
      }
      function sameBox(a, b) {
        return a.left === b.left && a.top === b.top && a.right === b.right && a.bottom === b.bottom;
      }
      function observed(entries, source) {
        if (settled || source !== observer) return;
        if (mutations.takeRecords().length || !stable() || roots.some(root => root.getAnimations().length) ||
            view !== JSON.stringify(viewport())) return invalidate();
        // Rendering and delivery are separate tasks. Use the browser's actual
        // observation time, and resample when another frame preceded delivery.
        const current = document.timeline.currentTime;
        const fresh = current !== null && entries.length && entries.every(entry =>
          entry.time >= observedFrame && entry.time >= current);
        if (fresh || attempts >= 8) return finish(fresh ? entries : []);
        source.disconnect();
        observer = null;
        sample();
      }
      function presentation(node) {
        const style = getComputedStyle(node);
        return [node.value ?? node.textContent, style.webkitTextFillColor, style.color, style.backgroundColor,
          style.backgroundImage, style.font, style.textIndent, style.opacity].join('\n');
      }
      function finish(entries) {
        if (settled) return;
        settled = true;
        clearTimeout(timeout);
        cancelAnimationFrame(frame);
        const changed = mutations.takeRecords().length;
        mutations.disconnect();
        observer?.disconnect();
        document.removeEventListener('scroll', invalidate, true);
        const faces = new Set();
        if (!changed) {
          for (const entry of entries) {
            const node = entry.target;
            const before = frames.get(node);
            const after = node.getBoundingClientRect();
            if (entry.isVisible === true && entry.intersectionRatio === 1 && node.isConnected && before?.face === presentation(node) &&
                sameBox(before.box, entry.boundingClientRect) && sameBox(before.box, after)) faces.add(node);
          }
        }
        // Consume these witnesses synchronously in this one map snapshot. A
        // later read (including a delta) must obtain new compositor evidence.
        backdropProbes = null;
        visibleFaces = faces;
        try { resolve(readMap(options)); } catch (error) { reject(error); }
        finally { visibleFaces = null; }
      }
      for (const root of roots) mutations.observe(root, { subtree: true, attributes: true, childList: true, characterData: true });
      document.addEventListener('scroll', invalidate, true);
      sample();
    });
  }

  // The iframe's content box in this document's viewport, through every readable frame around it, or null when one of
  // them is transformed or empty.
  function frameContentBox(iframe, view) {
    let box = ownContentBox(iframe);
    for (const outer of (embeddingFrames(iframe) ?? [null]).reverse()) {
      const around = box && outer && ownContentBox(outer);
      box = around ? box.map((edge, index) => edge + around[index % 2]) : null;
    }
    return box?.map((edge, index) => edge - (index % 2 ? view.top : view.left)) ?? null;
  }

  // The part of that content box which the readable frames around the iframe let through.
  function frameClip(iframe, view) {
    let clip = frameContentBox(iframe, view);
    for (const outer of embeddingFrames(iframe) ?? []) {
      const around = clip && frameContentBox(outer, view);
      clip = around ? intersect(clip, around) : null;
    }
    return clip;
  }

  // The content box of an iframe in the viewport of the document that holds it.
  function ownContentBox(iframe) {
    const box = iframe.getBoundingClientRect();
    if (!(box.width > 0 && box.height > 0) || Math.abs(box.width - iframe.offsetWidth) > 1 ||
        Math.abs(box.height - iframe.offsetHeight) > 1) return null;
    const win = pagePrivacy.ownerDocument(iframe).defaultView;
    const style = win.getComputedStyle(iframe);
    for (let node = iframe; node; node = parentOf(node)) {
      const current = node === iframe ? style : win.getComputedStyle(node);
      if (['transform', 'rotate', 'translate', 'scale', 'perspective'].some(key => current[key] && current[key] !== 'none') ||
          Number.parseFloat(current.zoom) > 0 && Number.parseFloat(current.zoom) !== 1) return null;
    }
    const padding = name => Number.parseFloat(style[name]) || 0;
    const left = box.left + iframe.clientLeft + padding('paddingLeft');
    const top = box.top + iframe.clientTop + padding('paddingTop');
    const width = iframe.clientWidth - padding('paddingLeft') - padding('paddingRight');
    const height = iframe.clientHeight - padding('paddingTop') - padding('paddingBottom');
    return width > 0 && height > 0 ? [left, top, left + width, top + height] : null;
  }

  // A frame's entries were screened by that frame's own document. This document screens them again with its own
  // credentials, represents unproved nested frames without a name or origin from the child, and keeps only public fields.
  function frameElements(elements, secrets) {
    if (!Array.isArray(elements)) return [];
    const clean = value => typeof value === 'string' ? pagePrivacy.clean(value, secrets) : value;
    const kept = [];
    for (const entry of elements) {
      if (!entry || typeof entry !== 'object' || typeof entry.ref !== 'string') continue;
      if (entry.role === 'frame') {
        kept.push({ ref: entry.ref, role: 'frame', unreadable: true, rect: entry.rect });
        if (kept.length >= 150) break;
        continue;
      }
      const copy = { ref: entry.ref, role: String(entry.role),
        name: entry.masked === true ? pagePrivacy.MASK : clean(entry.name ?? '') };
      for (const key of ['type', 'autocomplete', 'where', 'rect', 'states', 'value', 'href']) {
        if (entry[key] !== undefined) copy[key] = key === 'value' || key === 'href' ? clean(entry[key]) : entry[key];
      }
      if (structuralRoles.has(entry.container)) {
        copy.container = entry.container;
        if (entry.labelled === true) copy.labelled = true;
      }
      if (Array.isArray(entry.options)) {
        copy.options = entry.options.map(option => ({ ...option, name: clean(option.name ?? '') }));
      }
      kept.push(copy);
      if (kept.length >= 150) break;
    }
    return kept;
  }

  // Screens the reports of the frames inside this one with this document's own values, and the reports inside those.
  // Only the refs of the entries to cover are returned, or null for a frame that cannot be screened.
  function nestedRepeats(reports) {
    const secrets = credentialState()?.secrets;
    if (!secrets || !Array.isArray(reports)) return null;
    const lower = secrets.map(secret => secret.toLowerCase());
    const tight = text => text.replace(/\s/gu, '');
    const whole = secrets.map(tight).filter(Boolean);
    return reports.map(report => {
      const frame = currentTarget(report?.ref)?.node;
      const parts = frame && spreadSecrets(frame, secrets);
      if (!parts) return null;
      const repeats = text => Boolean(text) && (pagePrivacy.containsCredential(text, secrets) ||
        whole.some(secret => tight(text).includes(secret)) || !parts.reduce((rest, part) => rest.replaceAll(part, ' '), text).trim() ||
        // A name is cut at 160 characters, perhaps inside a value.
        text.length >= 160 && parts.some(part => text.includes(part) || part.includes(text)));
      const screen = ({ elements, children }) => Array.isArray(elements) ? {
        repeats: elements.filter(entry => [entry.name, ...(entry.options ?? []).map(option => option.name)].some(repeats) ||
          entry.href && !pagePrivacy.safeUrl(entry.href, null, secrets) ||
          pagePrivacy.containsCredential(entry.autocomplete, lower)).map(entry => entry.ref),
        children: children.map(screen),
      } : null;
      return screen(report);
    });
  }

  // The texts of a readable frame that renderedRuns masks for these values, as it does in this document. Null when that
  // frame cannot be inspected in full.
  function spreadSecrets(frame, secrets) {
    const parts = new Set();
    const documents = secrets.length && frame.contentDocument ? [frame.contentDocument] : [];
    glyphInk.clear();
    for (const doc of documents) {
      if (!doc.documentElement) continue;
      const { nodes, limited } = scan(doc.documentElement, []);
      if (limited) return null;
      const held = renderedRuns(nodes, secrets), ordinary = renderedRuns(nodes, []);
      for (const { node } of nodes) {
        if (node.nodeType !== Node.TEXT_NODE) {
          if (routedFrame(node) && node.contentDocument) documents.push(node.contentDocument);
        } else if (held.byNode.get(node)?.masked && !ordinary.byNode.get(node)?.masked) parts.add(pagePrivacy.plain(node.data));
      }
    }
    parts.delete('');
    return [...parts].sort((a, b) => b.length - a.length);
  }

  function screenedFrame(report, secrets, depth = 1) {
    if (!report || depth > 4) return null;
    const origin = report.origin && pagePrivacy.safeUrl(report.origin, null, secrets) ? report.origin : null;
    return { frameId: report.frameId, origin, documentId: report.documentId, snapshot: report.reply?.id,
      elements: frameElements(report.reply?.elements, secrets), ref: report.ref, box: report.box, clip: report.clip,
      children: Array.isArray(report.children) ? report.children.slice(0, 16)
        .map(child => screenedFrame(child, secrets, depth + 1)).filter(Boolean) : [] };
  }

  // Paint inventories are synchronous and local to the current layer. In
  // particular, a private classifier read must not seed a later public label.
  function withDialog(dialog, review, read) {
    if (!dialog) return read();
    const previous = dialogScope;
    const probes = backdropProbes;
    dialogScope = { dialog, review };
    backdropProbes = null;
    try { return read(); }
    finally { dialogScope = previous; backdropProbes = probes; }
  }

  function readMap(options = {}) {
    if (options.personalProof && !options.personalProof()) throw new Error('personal-read-expired');
    const credentials = credentialState(options.companion ? 'map' : 'drive');
    if (!credentials) throw new Error('page-redaction-unavailable');
    return withDialog(credentials.dialog, options.semanticOnly, () => buildMap(options, credentials));
  }

  function buildMap({ scope = 'viewport', element, sinceLast, snapshot, semanticOnly = false, companion = false, screenshotMarks = false,
    frameReports = [], personalProof, contentOnly = false, frameIdOf = null }, credentials) {
    // Capture fresh glyph evidence even after an asynchronous visibility probe.
    glyphInk.clear();
    resetListenerEvidence();
    if (!['viewport', 'page', 'element'].includes(scope)) throw new Error('invalid-scope');
    const anchor = scope === 'element' ? currentTarget(element, snapshot) : null;
    if (scope === 'element' && !anchor) throw new Error('missing-element');
    const { dialog, historyRevision, liveRevision } = credentials;
    // A public modal map omits the inert page. Mark it incomplete so
    // ReviewPageCheck still inspects the entire document before any action.
    const modalOnly = dialog && !semanticOnly;
    if (modalOnly && anchor && !dialog.contains(anchor.node)) throw new Error('missing-element');
    const secrets = companion ? companionSecrets(undefined, credentials.secrets) : credentials.secrets;
    if (!secrets) throw new Error('page-redaction-unavailable');
    const { nodes, hiddenTextRemoved, limited } = scan(modalOnly ? dialog : document.documentElement,
      [], MAX_INSPECTED, false, !companion);
    const subtree = anchor && scan(anchor.node, anchor.frames, MAX_INSPECTED, false, !companion);
    const runs = renderedRuns(nodes, secrets, false, limited);
    const view = viewport();
    const isControl = namedControls((node, role, sensitive) => nameOf(node, role, sensitive, secrets, runs));
    const candidates = outerClickables(subtree?.nodes ?? nodes, isControl, anchor?.node);
    // A visible label that only forwards activation to its visible input is an alias,
    // not a second identically named action. Preserve labels with their own name or
    // handler, and labels that are the only reachable control in this view.
    const mappedControls = new Map(candidates.filter(item => item.role && item.node.nodeType === Node.ELEMENT_NODE)
      .map(item => [item.node, item]));
    const distinctCandidates = semanticOnly || companion ? candidates : candidates.filter(item => {
      const label = item.node;
      if (item.role !== 'clickable' || label.localName !== 'label' || label.hasAttribute('onclick') ||
          label.hasAttribute('tabindex') || nativeListener(label)) return true;
      const control = mappedControls.get(label.control);
      if (!control || !viewportRect(label, item.frames, view) ||
          !viewportRect(control.node, control.frames, view)) return true;
      const name = nameOf(label, item.role, item.sensitive, secrets, runs);
      return !name || name !== nameOf(control.node, control.role, control.sensitive, secrets, runs);
    });
    const targets = new Map();
    const map = {
      id: documentId + ':' + (++sequence), scope, element: anchor ? element : null,
      sinceLast: null, url: pagePrivacy.safeUrl(location.href, null, secrets),
      originVisible: Boolean(pagePrivacy.safeUrl(location.origin, null, secrets)),
      title: pagePrivacy.clean(document.title, secrets), untrusted: true, hiddenTextRemoved,
      truncated: Boolean(modalOnly) || limited || Boolean(subtree?.limited), elements: [], removed: [],
    };
    // Reserve space for the false/true truncation change and separators.
    let used = tokens(JSON.stringify(map)) + 2;
    const buckets = { in_view: [], below: [], above: [] };
    const reviewItems = [];
    const frameRoutes = new Map();
    const byNode = new Map(frameReports.map(report => [report.node, report]));
    const frameMaps = typeof lemmaFrameMaps === 'undefined' ? null : lemmaFrameMaps;
    const viewBox = [0, 0, view.width, view.height];
    const embeddings = [];
    for (const item of semanticOnly ? candidates : mappedItems(distinctCandidates, secrets, runs, scope, view)) {
      if (semanticOnly && !item.role) continue;
      if (item.node.nodeType !== Node.TEXT_NODE && !item.role && item !== anchor && item.node !== anchor?.node) continue;
      const pageRect = item.node.nodeType === Node.TEXT_NODE ? item.pageRect : visiblePageRect(item.node, item.frames);
      if (!pageRect) continue;
      const where = whereInView(item.node, item.frames, view, pageRect);
      if (scope === 'viewport' && where !== 'in_view') continue;
      if (semanticOnly) {
        reviewItems.push({ item, where });
        continue;
      }
      const candidate = { item, where };
      (contentOnly ? reviewItems : buckets[where]).push(candidate);
      if (item.role !== 'frame' || item.node.localName !== 'iframe' || item.node.contentDocument) continue;

      const report = byNode.get(item.node);
      const contentBox = report?.reply && frameMaps ? frameContentBox(item.node, view) : null;
      const clip = contentBox && frameClip(item.node, view);
      const staged = contentBox ? frameMaps.stageTree(screenedFrame(report, secrets), contentBox, clip ?? contentBox,
        () => 'e' + (++refSequence)) : null;
      if (!staged) {
        candidate.unreadable = frameMaps ? frameMaps.unreadable(report?.origin).label : 'Frame (not readable)';
        continue;
      }
      for (const child of staged.entries) {
        const shown = child.rect && clip && intersect(child.rect, clip);
        const visible = shown && intersect(shown, viewBox);
        child.where = child.rect ? (visible ? 'in_view' : child.rect[3] <= 0 ? 'above' : 'below') : where;
        if (scope === 'viewport' && child.where !== 'in_view') continue;
        if (screenshotMarks && visible) child.rect = visible;
        else delete child.rect;
        (contentOnly ? reviewItems : buckets[child.where]).push({ child, node: item.node, bindings: staged.bindings });
      }
    }
    // Top-document and authenticated frame entries share each band and the same token budget.
    // Semantic review retains its original order.
    const ordered = semanticOnly || contentOnly ? reviewItems : [...buckets.in_view, ...buckets.below, ...buckets.above];
    for (const { item, where, child, node, bindings, unreadable } of ordered) {
      const entry = child ?? (item.role || item.node.nodeType === Node.TEXT_NODE
        ? describe(item, secrets, runs)
        : { ref: refFor(item.node), role: 'region', name: nameOf(item.node, 'region', false, secrets, runs) });
      if (entry.role === 'text' && !entry.name) continue;
      if (!child) {
        if (unreadable) {
          entry.name = unreadable;
          entry.unreadable = true;
        }
        if (semanticOnly && dialog?.contains(item.node) && dialogReviewRoles.has(entry.role) &&
            !provedDialogLabel(entry.name)) map.truncated = true;
        if (screenshotMarks && item.node.nodeType === Node.ELEMENT_NODE) {
          const rect = viewportRect(item.node, item.frames, view);
          if (rect) entry.rect = rect;
        }
        if (!semanticOnly && entry.role !== 'text') entry.where = where;
        if (semanticOnly && entry.role === 'clickable') {
          entry.role = 'button';
          entry.type = 'button';
        }
      }
      // The settlement digest never leaves as a map, so the size of a map must not decide what it covers.
      const cost = contentOnly ? 0 : tokens(JSON.stringify(entry)) + 1;
      if (used + cost > MAX_TOKENS) {
        map.truncated = true;
        break;
      }
      used += cost;
      map.elements.push(entry);
      if (child) {
        for (const ref of [entry.ref, ...(entry.options ?? []).map(option => option.ref)]) {
          const binding = bindings.get(ref);
          if (binding) frameRoutes.set(ref, { ...binding, node });
        }
        continue;
      }
      targets.set(entry.ref, item);
      if (frameIdOf && entry.role === 'frame' && entry.opaque === true && !item.frames.length && embeddings.length < 16) {
        const frameId = frameIdOf(item.node);
        const box = frameContentBox(item.node, view);
        const clip = viewportRect(item.node, [], view);
        if (frameId > 0 && box && clip) embeddings.push({ ref: entry.ref, frameId, box, clip });
      }
      if (entry.options) {
        for (const option of visibleOptions(item.node)) {
          targets.set(refFor(option), { node: option, frames: item.frames });
        }
      }
    }
    // A heading can repeat an editor's accessible name verbatim. Keep both
    // entries, but place the unique actionable match first within its band.
    // Never substitute one ref for another when handling an input operation.
    if (!semanticOnly && !companion && !contentOnly) {
      for (const heading of map.elements.filter(entry => (entry.container ?? entry.role) === 'heading' && entry.name)) {
        const matches = map.elements.filter(entry => ['textbox', 'searchbox'].includes(entry.role) &&
          entry.name === heading.name && entry.where === heading.where && !entry.states?.disabled);
        if (matches.length !== 1) continue;
        const start = map.elements.indexOf(heading);
        const end = map.elements.indexOf(matches[0]);
        if (start < end) {
          map.elements.splice(start, 1);
          map.elements.splice(end, 0, heading);
        }
      }
    }
    if (personalProof && !personalProof()) throw new Error('personal-read-expired');
    if (!semanticOnly && screenshotMarks) map.frames = frameBoxes(frameReports);
    if (frameIdOf) map.embeddings = embeddings;
    if (contentOnly) return map;
    // Where a control sits (`where`, `rect`) changes with every scroll and reflow. It is not content: a delta
    // lists what was added, removed or changed in what a control is or says, not where it now is.
    const serialized = new Map(map.elements.map(entry => [entry.ref, JSON.stringify({ ...entry, where: undefined, rect: undefined })]));
    if (personalProof && !personalProof()) throw new Error('personal-read-expired');
    const baseline = snapshots.get(sinceLast);
    const messageFields = new Map(), sendButtons = new Map();
    if (!semanticOnly && !companion) {
      for (const [id, item] of targets) {
        if (item.frames?.length !== 0 || item.node?.nodeType !== Node.ELEMENT_NODE) continue;
        const node = item.node;
        if (node.matches('button[type="submit" i],input[type="submit" i],button:not([type])') &&
            node.form && !node.matches(':disabled') && !pagePrivacy.sensitive(node)) {
          const field = soleMessageField(node.form);
          if (field) sendButtons.set(id, { node, form: node.form,
            submission: JSON.stringify(pagePrivacy.formDetails(node.form, node)), field });
        }
        if (node.matches('textarea, input[type="text" i]') && ordinaryMessageField(node)) {
          messageFields.set(id, { ref: id, node, form: node.form, name: node.name, type: node.type, id: node.id });
        }
      }
    }
    snapshots.set(map.id, { scope, semanticOnly, personal: Boolean(personalProof), element: map.element, serialized,
      messageFields, sendButtons, targets, frameRoutes, dialog,
      root: document.documentElement, url: location.href, historyRevision, liveRevision,
      localPicture: !semanticOnly && !companion && credentials.localPicture === true });
    trimReadSnapshots();
    if (baseline?.scope === scope && baseline.element === map.element && baseline.semanticOnly === semanticOnly) {
      const delta = {
        ...map, sinceLast,
        elements: map.elements.filter(entry => baseline.serialized.get(entry.ref) !== serialized.get(entry.ref)),
        removed: [...baseline.serialized.keys()].filter(ref => !serialized.has(ref)),
      };
      if (tokens(JSON.stringify(delta)) <= MAX_TOKENS) return delta;
    }
    return map;
  }

  function matchesCredentialSnapshot(snapshot, credentials, historyOnly = false) {
    const previous = snapshots.get(snapshot);
    return previous && previous.root === document.documentElement && previous.url === location.href &&
      credentials && previous.dialog === credentials.dialog && previous.historyRevision === credentials.historyRevision &&
      (historyOnly || previous.liveRevision === credentials.liveRevision) &&
      document.lemmaInputBoundary?.captures() === true;
  }

  function validateRead(snapshot, local = false) {
    if (!snapshots.has(snapshot)) return null;
    const credentials = credentialState('drive');
    if (!matchesCredentialSnapshot(snapshot, credentials)) return null;
    const result = { snapshot, originVisible: Boolean(pagePrivacy.safeUrl(location.origin, null, credentials.secrets)) };
    // Only the private validation reply reaches the native seat. The published map never carries this evidence.
    if (local) result.localPicture = snapshots.get(snapshot).pixelProof === true && credentials.localPicture === true;
    return result;
  }

  function soleMessageField(form) {
    const list = pagePrivacy.formProperty(form, 'elements');
    if (list.length > 128) return null;
    const fields = [...list].filter(field => field.localName === 'textarea' && field.form === form);
    return fields.length === 1 ? fields[0] : null;
  }

  function ordinaryMessageField(node) {
    return node.ownerDocument === document && node.getRootNode() === document &&
      node.matches('textarea, input[type="text" i]') && !node.hasAttribute('is') &&
      !node.matches(':disabled,[readonly],[inert],[aria-disabled="true"],[aria-readonly="true"]') &&
      !node.closest('[inert],[contenteditable]') && !pagePrivacy.sensitive(node) &&
      !pagePrivacy.sensitiveMarker(node) && !companionFieldReason(node) && !hiddenAncestry(node);
  }

  // A native Owner handover can place a cursor only. Never takes a value, clicks, or submits.
  function focusOwnerMessage(snapshot, ref) {
    const version = snapshots.get(snapshot);
    if (!version?.messageFields || window !== window.top || document.visibilityState !== 'visible' ||
        !validateRead(snapshot)) return false;
    const target = currentTarget(ref, snapshot);
    if (!target || target.frames.length !== 0 || target.node.getRootNode() !== document) return false;
    const anchor = target.node;
    let source = version.messageFields.get(ref);
    if (!source) {
      if (!anchor.matches('button[type="submit" i],input[type="submit" i],button:not([type])') ||
          !anchor.form || anchor.disabled || pagePrivacy.sensitive(anchor)) return false;
      const trigger = version.sendButtons.get(ref);
      if (!trigger || trigger.node !== anchor || trigger.form !== anchor.form ||
          trigger.submission !== JSON.stringify(pagePrivacy.formDetails(anchor.form, anchor)) ||
          anchor.matches(':disabled')) return false;
      const candidates = [...version.messageFields.values()].filter(field =>
        field.form === anchor.form && field.node.localName === 'textarea');
      if (candidates.length !== 1 || candidates[0].node !== trigger.field || soleMessageField(anchor.form) !== trigger.field) return false;
      source = candidates[0];
    }
    const field = source.node;
    if (currentTarget(source.ref, snapshot)?.node !== field || !field.isConnected || field.form !== source.form || field.type !== source.type ||
        field.name !== source.name || field.id !== source.id || !ordinaryMessageField(field)) return false;
    field.focus();
    return document.activeElement === field;
  }

  // Owner review only. Read visible labelled text on this document without consulting the
  // payment state, frames, hidden markup, input values or an assistant's map.
  function ownerOrder() {
    if (window !== window.top || document.visibilityState !== 'visible' || !document.body) return null;
    const credentials = credentialState('drive');
    if (!credentials) return null;
    const walker = document.createTreeWalker(document.body, NodeFilter.SHOW_TEXT);
    const labels = /^(order(?: number| no\.?)?|shop|sold by|merchant|from|arrives|arrival|delivery date|estimated delivery)\s*(?:(?:[:#]\s*|\s+)(.+))?$/i;
    const result = {}, seen = new Set();
    let pending, count = 0;
    function safeReceiptText(element) {
      for (let at = element; at; at = at.parentElement) {
        if (pagePrivacy.editable(at) || pagePrivacy.sensitive(at) || pagePrivacy.sensitiveMarker(at) ||
            pagePrivacy.masksText(getComputedStyle(at)) || at.matches('label,output,button,input,select,textarea,[contenteditable]')) return false;
      }
      return true;
    }
    function add(key, value) {
      if (seen.has(key)) { delete result[key]; return; }
      seen.add(key);
      const safe = pagePrivacy.clean(value, credentials.secrets, 121);
      if (safe.includes(pagePrivacy.MASK) || !safe || safe.length > 120 ||
          /[\p{Cc}\p{Cf}\u2028\u2029]/u.test(safe)) return;
      if (key === 'order' && !/^(?=[A-Za-z0-9._/-]{2,64}$)(?=.*\d)[A-Za-z0-9][A-Za-z0-9._/-]*$/.test(safe)) return;
      if (key === 'shop' && !/^[\p{L}\p{N}][\p{L}\p{M}\p{N} .,&'’-]{0,99}$/u.test(safe)) return;
      if (key === 'arrival' && !/^(?:\d{4}-\d\d-\d\d|[\p{L}\p{M}0-9 ,.-]{2,48})$/u.test(safe)) return;
      result[key] = safe;
    }
    while (walker.nextNode()) {
      if (++count > 4000) return null;
      const node = walker.currentNode, parent = node.parentElement;
      if (!parent || !node.data.trim()) continue;
      if (node.data.length > 180 || parent.closest('input,textarea,select,button,[contenteditable],script,style,noscript,template') ||
          !safeReceiptText(parent) || hiddenAncestry(parent) || !visiblePageRect(node, [])) { pending = null; continue; }
      const words = node.data.trim().replace(/\s+/g, ' ');
      const line = words.match(labels);
      if (line) {
        const name = line[1].toLowerCase();
        const key = name.startsWith('order') ? 'order' : /^(arriv|delivery|estimated)/.test(name) ? 'arrival' : 'shop';
        pending = null;
        if (line[2]) add(key, line[2]);
        else pending = { key, parent };
      } else if (pending) {
        const from = pending.parent;
        if (from === parent || from.nextElementSibling === parent || from.contains(parent)) add(pending.key, words);
        pending = null;
      }
    }
    return result;
  }

  function heldRedactionSecrets(snapshot) {
    if (!snapshots.has(snapshot)) return null;
    const credentials = credentialState();
    // The witnessed held crop already masks every credential known at its snapshot.
    return matchesCredentialSnapshot(snapshot, credentials, true) ? credentials.secrets : null;
  }

  function liveNames(secrets, keySnapshot) {
    const dialog = snapshots.get(keySnapshot)?.dialog;
    if (dialog) return (node, role, sensitive) => dialog.contains(node) && redactionSecrets('map', keySnapshot)
      ? withDialog(dialog, false, () => renderedNames(secrets)(node, role, sensitive)) : null;
    if (!redactionSecrets('map')) return (_, __, sensitive) => sensitive ? 'Sensitive field' : '';
    return renderedNames(secrets);
  }

  function provedDialogLabel(name) {
    return Boolean(name) && !name.includes(pagePrivacy.MASK);
  }

  function renderedNames(secrets) {
    glyphInk.clear();
    const dialog = dialogScope?.dialog;
    const { nodes, limited } = scan(dialog ?? document.documentElement, [], MAX_INSPECTED, false, Boolean(dialog));
    const runs = renderedRuns(nodes, secrets, false, limited);
    const label = (node, role, sensitive) => nameOf(node, role, sensitive, secrets, runs);
    // Fail closed at preparation and every recheck, even if the focused
    // button is still named and the unproved label belongs to a sibling.
    const isControl = dialog && namedControls(label);
    if (dialog && (limited || nodes.some(item => {
      const role = entryRole(item, isControl);
      return dialogReviewRoles.has(role) && !provedDialogLabel(label(item.node, role, item.sensitive));
    }))) return () => null;
    return label;
  }

  // A native focus ring can extend over the edge of the adjacent label.
  // Only a private release comparison on this exact editor can look behind
  // its own automatic ring. Keep every other cover and re-read the label.
  function confirmedEditorName(node, role, secrets) {
    const doc = pagePrivacy.ownerDocument(node);
    const style = doc.defaultView.getComputedStyle(node);
    if (node.getRootNode().activeElement !== node || style.outlineStyle !== 'auto' ||
        style.outlineOffset !== '0px' || !(parseFloat(style.outlineWidth) <= 2) ||
        !redactionSecrets('map')) return null;
    const layers = backdropBoxes(doc);
    if (!layers) return null;
    const previous = backdropProbes;
    const withoutRing = layers.filter(layer => layer.node !== node || !layer.outline);
    backdropProbes = new WeakMap([[doc, groupPaintLayers(withoutRing)]]);
    try { return renderedNames(secrets)(node, role, false); }
    finally { backdropProbes = previous; }
  }

  function confirmedChoiceName(node, role, sensitive, secrets) {
    const picker = detectsOpenSelect && node.matches('select:open') ? node : null;
    if ((picker && !usesNativeOptionLabels(picker)) || !credentialState('map', picker)) return null;
    if (!picker) return renderedNames(secrets)(node, role, sensitive);
    // The native menu covers the page after the trusted click. Compare the underlying
    // caption privately, with every other cover still present. Only the option ID leaves
    // the content script, and public reads must never reuse this backdrop inventory.
    const doc = pagePrivacy.ownerDocument(picker);
    const previous = backdropProbes;
    backdropProbes = new WeakMap([[doc, groupPaintLayers(backdropBoxes(doc, picker))]]);
    try { return renderedNames(secrets)(node, role, sensitive); }
    finally { backdropProbes = previous; }
  }

  /**
   * What the page calls a control beside [name], its proved name: labels, a caption that paint does not prove, the names
   * of images inside. Only the checks of a step read these. Null stands for words that repeat a secret.
   */
  function unprovedNames(node, role, name, secrets) {
    if (!captionRoles.has(role) && !pagePrivacy.editable(node)) return [];
    // A value can be spread over neighbours of the control, so then every painted text of the page counts.
    const painted = root => {
      const { nodes, limited } = scan(root, embeddingFrames(root) ?? [], MAX_INSPECTED, true);
      return renderedRuns(nodes, secrets, true, limited);
    };
    const page = secrets.length ? painted(document.documentElement) : null;
    const worded = text => text === pagePrivacy.MASK || /[\p{L}\p{N}]/u.test(text);
    const words = element => {
      const runs = page ?? painted(element);
      const shown = [visibleLabel(element, runs, true), spelledLabel(element, runs, secrets)];
      if (shown.some(worded)) return shown;
      const written = spelledLabel(element, runs, secrets, true);
      return [partOfSecret(written, secrets) ? pagePrivacy.MASK : written];
    };
    const texts = [
      ...['aria-label', 'alt', 'placeholder', 'title'].map(key => node.getAttribute(key)), inputButtonLabel(node, true),
      ...[...pagePrivacy.referencedLabels(node), ...node.labels ?? []].flatMap(words),
      ...captionRoles.has(role) && !pagePrivacy.editable(node) ? words(node) : [],
    ];
    const names = new Set();
    for (const text of texts) {
      const cleared = pagePrivacy.clean(text, secrets);
      if (cleared === name || !cleared) continue;
      if (text === pagePrivacy.MASK || redacts(text, secrets)) {
        // The proved name is masked already, and the step is judged by that.
        if (!name.includes(pagePrivacy.MASK)) names.add(null);
      } else if (worded(cleared)) names.add(cleared);
    }
    return [...names];
  }

  function partOfSecret(text, secrets) {
    const tight = text.replace(/\s/gu, '');
    return Boolean(tight) && secrets.some(secret => secret.replace(/\s/gu, '').includes(tight));
  }

  // The words of an element in the order of the page, with the names of its images and icons and the text that CSS adds. A
  // control inside answers for itself. [all] keeps the text that is not shown, as on a button whose caption waits for a
  // wider screen. Words that repeat a secret, or a part of one that paint does not screen, hide the whole label.
  function spelledLabel(element, runs, secrets, all = false) {
    const win = pagePrivacy.ownerDocument(element).defaultView;
    const added = (node, kind) => {
      const content = win.getComputedStyle(node, kind).content;
      return content?.startsWith('"') ? content.replace(/"/g, '') : '';
    };
    const parts = [];
    let inspected = 0, kept = false;
    const spell = parent => {
      parts.push(added(parent, '::before'));
      for (const node of children(parent, true)) {
        if (++inspected > 128) return;
        if (node.nodeType === Node.TEXT_NODE) {
          kept ||= runs.byNode.get(node)?.masked ?? partOfSecret(node.data, secrets);
          parts.push(node.data);
          continue;
        }
        if (node.nodeType !== Node.ELEMENT_NODE || node.matches('script,style,template,noscript,iframe,frame') ||
            pagePrivacy.editable(node) || !all && node.matches(NESTED_CONTROL)) continue;
        // The title of an icon is a name, and no engine paints it.
        const icon = node.localName === 'title';
        if (!all && !icon && isHidden(node, true)) continue;
        const name = node.getAttribute('aria-label') || node.getAttribute('alt') ||
          (icon ? node.textContent : !node.firstChild && node.getAttribute('title'));
        const apart = name || !win.getComputedStyle(node).display.startsWith('inline');
        if (apart) parts.push(' ');
        if (name) parts.push(name);
        else spell(node);
        if (apart) parts.push(' ');
      }
      parts.push(added(parent, '::after'));
    };
    spell(element);
    return kept ? pagePrivacy.MASK : parts.join('');
  }

  function labelRedacts(node, role, secrets, runs) {
    if (redacts(inputButtonLabel(node, true), secrets)) return true;
    if (!titleAttrRoles.has(role)) return false;
    if (runs.maskedElements.has(node)) return true;
    const label = visibleLabel(node, runs, true);
    return label === pagePrivacy.MASK || redacts(label, secrets);
  }

  function emptyGeneratedContent(style) {
    return style.content === '""' || style.content === "''";
  }

  function isListItem(style) {
    return style.display.split(' ').includes('list-item');
  }

  function markerHasUnprovedInk(box, marker, pixels) {
    if (marker.content === 'none') return false;
    if (marker.content !== 'normal' || box.listStyleImage !== 'none') return true;
    // A decimal marker uses a page-controlled counter value. Only the
    // predefined symbolic glyphs have a fixed appearance independent of it.
    return !fixedListMarkers.has(box.listStyleType) && (pixels || box.listStyleType !== 'decimal');
  }

  // Gecko paints an image that did not arrive as its alternative text. Return
  // the image's own boxes when nothing restyles that text and it stays inside
  // them. Otherwise return null, because the paint is then unproved.
  function altTextBoxes(node, box, kind, alt) {
    if (kind !== '::before' || alt.content !== '-moz-alt-content' || node.namespaceURI !== HTML_NAMESPACE ||
        node.localName !== 'img' || !node.complete) return null;
    const doc = pagePrivacy.ownerDocument(node);
    const win = doc.defaultView;
    const plainDecoration = style => plainLineDecoration(style, alt, doc);
    if (alt.display !== 'inline' || alt.position !== 'static' || !plainLineStyle(alt, box) || !plainDecoration(alt) ||
        alt.textIndent !== '0px' || alt.textEmphasisStyle !== 'none' ||
        hasBackgroundImage(alt) || paintColor(alt.backgroundColor)?.alpha !== 0 ||
        hasBorderImage(alt) || alt.borderWidth !== '0px' || alt.outlineStyle !== 'none' ||
        alt.lineHeight !== 'normal' && !(parseFloat(alt.lineHeight) >= parseFloat(alt.fontSize))) return null;
    // Text can leave a box with a size of its own.
    if (box.display !== 'inline' && !(['block', 'inline-block'].includes(box.display) && box.alignContent === 'normal' &&
        node.scrollWidth <= node.clientWidth && node.scrollHeight <= node.clientHeight)) return null;
    // Stacked marks can leave the line even when each one stays inside it.
    if (/\p{M}{3}/u.test(node.alt) || inkHidden(doc, alt, node.alt)) return null;
    for (let element = node; element; element = parentOf(element)) {
      const style = win.getComputedStyle(element);
      const lines = formattingPseudos.map(line => win.getComputedStyle(element, line));
      if (![style, ...lines].every(plainDecoration) || !lines.every(line => plainLineStyle(line, style))) return null;
    }
    return [...node.getClientRects()].map(({ left, top, right, bottom }) => [left, top, right, bottom]);
  }

  // Whether a pseudo leaves its text where the surrounding style puts it.
  function plainLineStyle(style, parent) {
    return style.cssFloat === 'none' && style.verticalAlign === 'baseline' && !uncertainPaint(style, false) &&
      ['fontFamily', 'fontSize', 'lineHeight'].every(key => style[key] === parent[key]) &&
      [style.letterSpacing, style.wordSpacing].every(value => ['normal', '0px'].includes(value)) &&
      [style.marginLeft, style.marginTop, style.marginRight, style.marginBottom].every(value => value === '0px');
  }

  // A line decoration also runs along the text of descendants. The font and
  // the size of its own element give its position and thickness.
  function plainLineDecoration(style, alt, doc) {
    return style.textDecorationLine === 'none' || style.fontSize === alt.fontSize && style.textDecorationStyle !== 'wavy' &&
      [style.textDecorationThickness, style.textUnderlineOffset, style.textUnderlinePosition]
        .every(value => ['auto', 'from-font'].includes(value)) &&
      ![style, alt].some(({ fontFamily }) => namesPageFont(doc, fontFamily));
  }

  // A font that the page brings chooses its own line metrics, and no API
  // reports them. A name that needs quotes or escapes counts as a match.
  function namesPageFont(doc, fontFamily) {
    const used = fontFamily.toLowerCase();
    return [...doc.fonts].some(({ family }) => {
      const name = family.replace(/^(["'])(.*)\1$/u, '$2').toLowerCase();
      return !/^[\w -]+$/.test(name) || used.includes(name);
    });
  }

  function* generatedInkStyles(node, box, includingEmptyBoxes = false) {
    const owner = pagePrivacy.ownerDocument(node).defaultView;
    for (const kind of ['::before', '::after']) {
      const style = owner.getComputedStyle(node, kind);
      if (style.display === 'none' || style.opacity === '0' || !style.content || ['none', 'normal'].includes(style.content)) continue;
      // Gecko reports its alt-text fallback even when a decoded HTML image replaces it.
      if (kind === '::before' && style.content === '-moz-alt-content' &&
          node.namespaceURI === HTML_NAMESPACE && node.localName === 'img' && node.complete && node.naturalWidth > 0) continue;
      // CSSOM does not prove the nested marker's paint from the generated
      // list item's style. It can have ink even with an empty content string.
      if (isListItem(style)) yield { kind: '::marker', style };
      else if (style.visibility !== 'hidden' &&
          (includingEmptyBoxes || !emptyGeneratedContent(style) || hasBackgroundImage(style) ||
           hasBorderImage(style) || usesSeparatePaintSource(style))) yield { kind, style };
    }
    if (isListItem(box)) {
      const style = owner.getComputedStyle(node, '::marker');
      if (markerHasUnprovedInk(box, style, !includingEmptyBoxes)) yield { kind: '::marker', style };
    }
    for (const kind of formattingPseudos) {
      const style = owner.getComputedStyle(node, kind);
      if (hasBackgroundImage(style) || usesSeparatePaintSource(style)) yield { kind, style };
    }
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
      /^(?:(?:content|padding|border)-box(?: 0px)?|0px)$/.test(style.overflowClipMargin || '0px');
  }

  // Owner's picture only. Keep strings inside the isolated page map. Match across inline
  // fragments, including a number split between links, without exporting their text or IDs.
  function pictureRuns(nodes, runs, view) {
    const fragments = new Map();
    const masks = new WeakMap();
    const places = [];
    for (const { node, frames } of nodes) {
      if (node.nodeType !== Node.TEXT_NODE || frames.length) continue;
      const run = runs.byNode.get(node);
      if (!run) continue;
      let flow = fragments.get(run);
      if (!flow) fragments.set(run, flow = { text: '', parts: [] });
      if (flow.text.length + node.data.length > 65536) return null;
      flow.parts.push({ node, start: flow.text.length });
      flow.text += node.data;
    }
    for (const { text, parts } of fragments.values()) {
      let from = 0;
      for (const token of text.matchAll(/[^\s,;<>]+/gu)) {
        const email = token[0].includes('@');
        const values = email ? [token] : token[0].matchAll(/\p{Nd}{4,}/gu);
        for (const value of values) {
          const start = email ? token.index : token.index + value.index;
          const end = start + value[0].length;
          while (from < parts.length && parts[from].start + parts[from].node.length <= start) from++;
          let top = Infinity;
          for (let i = from; i < parts.length && parts[i].start < end; i++) {
            const { node, start: offset } = parts[i];
            // The surrounding credential scan still owns proof for editors, frames, masks
            // and non-local paint effects. A CSS transform cannot move this ink unnoticed.
            const range = node.ownerDocument.createRange();
            range.setStart(node, Math.max(0, start - offset));
            range.setEnd(node, Math.min(node.length, end - offset));
            const bounds = viewportRect(node, [], view, true);
            if (!bounds) continue;
            for (const box of range.getClientRects()) {
              const visible = intersect(bounds, [box.left - view.left, box.top - view.top,
                box.right - view.left, box.bottom - view.top]);
              if (!visible) continue;
              let list = masks.get(node);
              if (!list) masks.set(node, list = []);
              if (list.length >= 1024) return null;
              list.push(visible);
              top = Math.min(top, visible[1]);
            }
          }
          if (Number.isFinite(top)) places.push(top);
        }
      }
    }
    return { masks, places };
  }

  function screenshotMask(crop, readSnapshot, companion) {
    // Constant diagnostic categories never include page text, values, origins or geometry.
    screenshotFailure = 'credentials';
    const credentials = credentialState('pixels');
    if (!credentials) return null;
    screenshotFailure = 'snapshot';
    if (readSnapshot !== undefined && !matchesCredentialSnapshot(readSnapshot, credentials)) return null;
    if (readSnapshot !== undefined && !crop && !companion) {
      const version = snapshots.get(readSnapshot);
      version.pixelProof = version.pixelProof !== false && version.localPicture === true && credentials.localPicture === true;
    }
    screenshotFailure = 'secrets';
    const secrets = companion ? companionSecrets(undefined, credentials.secrets) : credentials.secrets;
    if (!secrets) return null;
    screenshotFailure = 'scan-limit';
    const { nodes, limited } = scan(document.documentElement, [], MAX_INSPECTED, true);
    if (limited) return null;
    screenshotFailure = 'paint';
    const view = viewport();
    let clip;
    if (companion) {
      clip = companion.rect;
    } else if (crop) {
      const item = currentTarget(crop.ref, crop.snapshot);
      clip = item && viewportRect(item.node, item.frames, view);
      if (!clip || !Array.isArray(crop.rect) || clip.some((coordinate, index) =>
        Math.fround(coordinate) !== Math.fround(crop.rect[index]))) return null;
    }
    const rectangles = [];
    const reasons = [];
    const runs = renderedRuns(nodes, secrets, true);
    const picture = companion?.coverNumbers === true ? pictureRuns(nodes, runs, view) : undefined;
    if (picture === null) return null;
    const inkEffects = new WeakMap();
    const transformsText = new WeakMap();
    const scrollFrames = new WeakMap();
    const scrollable = /^(auto|scroll|hidden|overlay)$/;
    const canScrollIndependently = start => {
      for (let node = start; node; node = parentOf(node)) {
        if (node === document.scrollingElement) continue;
        if (!scrollFrames.has(node)) {
          const owner = pagePrivacy.ownerDocument(node);
          const style = owner.defaultView.getComputedStyle(node);
          scrollFrames.set(node,
            (node === owner.scrollingElement || scrollable.test(style.overflowX)) && node.scrollWidth > node.clientWidth ||
            (node === owner.scrollingElement || scrollable.test(style.overflowY)) && node.scrollHeight > node.clientHeight);
        }
        if (scrollFrames.get(node)) return true;
      }
      return false;
    };
    const textCanDifferFromDom = start => {
      for (let element = start; element; element = parentOf(element)) {
        if (!transformsText.has(element)) {
          const win = pagePrivacy.ownerDocument(element).defaultView;
          const styles = [win.getComputedStyle(element), ...formattingPseudos.map(pseudo => win.getComputedStyle(element, pseudo))];
          transformsText.set(element, styles.some(style => style.textTransform && style.textTransform !== 'none'));
        }
        if (transformsText.get(element)) return true;
      }
      return false;
    };
    const extendsInk = style => ['textShadow', 'filter', 'boxShadow', 'webkitBoxReflect']
      .some(key => style[key] && style[key] !== 'none') ||
      style.outlineStyle !== 'none' && Number.parseFloat(style.outlineWidth) > 0 ||
      Number.parseFloat(style.webkitTextStrokeWidth) > 0 || borderImageOutsetsBox(style);
    const highlightExtendsInk = style => extendsInk(style) ||
      style.stroke !== 'none' && Number.parseFloat(style.strokeWidth) > 0 ||
      style.textDecorationLine !== 'none' &&
        [style.textDecorationThickness, style.textUnderlineOffset].some(value => Math.abs(Number.parseFloat(value)) > 0);
    const unboundedInk = start => {
      for (let element = start; element; element = parentOf(element)) {
        if (!inkEffects.has(element)) {
          const win = pagePrivacy.ownerDocument(element).defaultView;
          const style = win.getComputedStyle(element);
          inkEffects.set(element, extendsInk(style) || style.contentVisibility !== 'hidden' &&
            (formattingPseudos.some(pseudo => extendsInk(win.getComputedStyle(element, pseudo))) ||
             highlightPseudos.some(pseudo => highlightExtendsInk(win.getComputedStyle(element, pseudo)))));
        }
        if (inkEffects.get(element)) return true;
      }
      return false;
    };
    const animations = document.getAnimations().filter(animation => animation.pending || animation.playState === 'running');
    if (companion && animations.length) return null;
    const moving = new Set(animations.map(animation => animation.effect?.target));
    for (const animation of animations) {
      const effect = animation.effect;
      if (!clip || effect?.target?.nodeType !== Node.ELEMENT_NODE || effect.pseudoElement || !effect.getKeyframes) return null;
      let contained = false;
      let child = effect.target;
      for (let boundary = parentOf(child); boundary; child = boundary, boundary = parentOf(boundary)) {
        if (child.matches(topLayerSelector) || window.getComputedStyle(child).overlay === 'auto') break;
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
      const paint = !text && pagePrivacy.ownerDocument(node).defaultView.getComputedStyle(node);
      // Backdrop filters and SVG filter references can import private pixels.
      // Image masks and referenced clips can imprint a separate silhouette.
      if (paint && usesSeparatePaintSource(paint)) return null;
      // The outer SVG client rectangle is its viewport, even when descendants escape it.
      if (paint && isSvgViewport(node) && !node.ownerSVGElement && !clipsSvgViewport(paint)) return null;
      const disclosedMedia = companion?.media === node;
      if (paint && paint.contentVisibility !== 'hidden') {
        // The mask over an undisclosed image covers its contained alternative text.
        const generated = [...generatedInkStyles(node, paint)]
          .filter(({ kind, style }) => disclosedMedia || !altTextBoxes(node, paint, kind, style));
        if (generated.some(({ style }) => usesSeparatePaintSource(style)) || generated.length &&
            (unboundedInk(node) || !paintContainedOutsideCrop(node, frames, clip, view))) return null;
      }
      // Raw text runs cannot prove the string that casing and other transforms
      // render, including native captions and credentials split across nodes.
      const unprovedText = text ? pagePrivacy.plain(node.data) && textCanDifferFromDom(parentOf(node)) :
        isNativeButtonInput(node) && textCanDifferFromDom(node);
      if (unprovedText) return null;
      const reason = companion && !text ? companionFieldReason(node) : null;
      const needsMask = privateInk || reason || (text
        ? runs.byNode.get(node)?.masked
        : sensitive || pagePrivacy.editable(node) ||
          !disclosedMedia && node.matches('iframe, frame, img, svg, canvas, video, object, embed, input[type="image" i]') ||
          companion && node.matches('[role="listbox"], [role="option"], datalist') ||
          node.localName.includes('-') || !node.shadowRoot && Boolean(pagePrivacy.shadowTree(node)) ||
          hasBorderImage(paint) || hasBackgroundImage(paint) || hasReplacementContent(paint) ||
          labelRedacts(node, role, secrets, runs));
      // The document witness follows root scrolling. An inner APZ frame can still
      // move protected paint or previously clipped text into the capture between samples.
      if (companion && (needsMask || text && pagePrivacy.plain(node.data)) &&
          (canScrollIndependently(parentOf(node)) ||
          frames.some(frame => canScrollIndependently(parentOf(frame))))) return null;
      const extra = picture?.masks.get(node);
      if (!needsMask && !extra) continue;
      // Layout bounds cannot prove coverage of CSS ink extending beyond the box.
      if (unboundedInk(text ? parentOf(node) : node) || frames.some(unboundedInk)) return null;
      const rect = viewportRect(node, frames, view, true);
      if (extra && !needsMask) {
        for (const area of extra) {
          rectangles.push(area);
          reasons.push(null);
        }
        continue;
      }
      const visible = rect && (clip ? intersect(rect, clip) : rect);
      if (visible) {
        rectangles.push(visible);
        if (companion) reasons.push(reason || null);
      }
    }
    screenshotFailure = 'proved';
    return { view, rectangles, ...(companion && { reasons }), ...(clip && { clip }),
      ...(picture && { places: picture.places }) };
  }

  function companionFieldReason(node) {
    if (!pagePrivacy.editable(node) && !node.matches('[role="listbox"], [role="option"]')) return null;
    const tokens = pagePrivacy.declaredAutocomplete(node);
    const labels = ['name', 'id', 'placeholder', 'title', 'aria-label'].map(name => node.getAttribute(name));
    for (const label of [...(node.labels ?? []), ...pagePrivacy.referencedLabels(node)]) labels.push(label.textContent);
    const words = labels.map(value => pagePrivacy.plain(value)).join(' ').replace(/([a-z\d])([A-Z])/g, '$1 $2').replace(/[_-]/g, ' ');
    if (/\b(?:pin|पिन)\b/i.test(words)) return 'pin';
    if (tokens.some(token => token.startsWith('cc-')) ||
        /\b(?:card (?:number|no|holder|expiry|expiration|security code)|credit card|debit card|cvv|cvc|csc|pan)\b/i.test(words)) return 'card';
    if (tokens.includes('transaction-amount') ||
        /\b(?:payment|transaction|upi|vpa)\b/i.test(words)) return 'payment';
    const field = typeof lemmaFillFields === 'undefined' ? null : lemmaFillFields.find(node);
    if (field?.kind === 'code' || tokens.includes('one-time-code') ||
        /\b(?:otp|one time|verification code|auth(?:entication)? code|security code)\b/i.test(words)) return 'otp';
    if (field?.kind === 'password' || node.type === 'password' ||
        tokens.some(token => token.endsWith('-password'))) return 'password';
    return null;
  }

  function rememberCompanion(item) {
    const id = 'pm:' + documentId + ':' + refFor(item.node);
    if (companionRefs.size >= 6000 && !companionRefs.has(id)) companionRefs.delete(companionRefs.keys().next().value);
    companionRefs.set(id, item);
    return id;
  }

  function companionTarget(id, allowFrames = false) {
    const item = companionRefs.get(id);
    if (!item?.node.isConnected || !allowFrames && item.frames.length) return null;
    let owner = document;
    for (const frame of item.frames) {
      if (!frame.isConnected || pagePrivacy.ownerDocument(frame) !== owner || hiddenAncestry(frame)) return null;
      owner = frame.contentDocument;
      if (!owner || owner.location?.origin !== document.location.origin) return null;
    }
    if (pagePrivacy.ownerDocument(item.node) !== owner) return null;
    const element = item.node.nodeType === Node.TEXT_NODE ? parentOf(item.node) : item.node;
    if (!element || hiddenAncestry(element) || pagePrivacy.editable(element) ||
        companionFieldReason(element) || pagePrivacy.sensitive(element)) return null;
    return { ...item, element };
  }

  function companionLabels(secrets) {
    return {
      url: pagePrivacy.safeUrl(location.href, null, secrets),
      title: pagePrivacy.clean(document.title, secrets, 300),
    };
  }

  function safeSelectionRange(range) {
    if (!range || range.collapsed || range.startContainer.getRootNode() !== document ||
        range.endContainer.getRootNode() !== document) return false;
    for (const point of [range.startContainer, range.endContainer]) {
      for (let node = point.nodeType === Node.ELEMENT_NODE ? point : parentOf(point); node; node = parentOf(node)) {
        if (pagePrivacy.editable(node) || pagePrivacy.sensitive(node) || companionFieldReason(node)) return false;
      }
    }
    return true;
  }

  function currentCompanionSelection() {
    const selection = document.getSelection();
    const range = selection?.rangeCount === 1 ? selection.getRangeAt(0) : null;
    return safeSelectionRange(range) ? range : null;
  }

  function rememberCompanionSelection() {
    const range = currentCompanionSelection();
    if (range) recentCompanionSelection = { range: range.cloneRange(), at: performance.now() };
  }

  function companionSelection(raw) {
    const secrets = companionSecrets();
    if (!secrets || document.activeElement?.matches('iframe,frame')) return null;
    const current = currentCompanionSelection();
    const cached = typeof raw === 'string' && recentCompanionSelection &&
      performance.now() - recentCompanionSelection.at < 1500 ? recentCompanionSelection.range : null;
    const range = current ?? cached;
    if (!safeSelectionRange(range)) return null;
    if (typeof raw === 'string' && !pagePrivacy.plain(range.toString(), 16004).startsWith(pagePrivacy.plain(raw, 16004))) return null;
    const position = range.startContainer;
    const { nodes, limited } = scan(document.documentElement, []);
    const runs = renderedRuns(nodes, secrets, false, limited);
    const parts = [];
    let length = 0;
    for (const item of nodes) {
      const { node, frames, pageRect } = item;
      if (frames.length || !pageRect || node.nodeType !== Node.TEXT_NODE || !range.intersectsNode(node)) continue;
      const start = node === range.startContainer ? range.startOffset : 0;
      const end = node === range.endContainer ? range.endOffset : node.length;
      const run = runs.byNode.get(node);
      if (!run || end <= start) continue;
      const part = run.masked ? pagePrivacy.MASK : node.data.slice(start, end);
      parts.push(part);
      length += part.length;
      if (length > 16002) break;
    }
    const text = pagePrivacy.clean(parts.join(' '), secrets, 16002, 16004);
    if (!text) return null;
    const heading = position && [...document.querySelectorAll('h1,h2,h3,h4,h5,h6')].slice(0, 400).reverse().find(node =>
      !hiddenAncestry(node) && node.compareDocumentPosition(position) & Node.DOCUMENT_POSITION_FOLLOWING);
    const headingMap = heading && scan(heading, []);
    const headingRuns = headingMap && renderedRuns(headingMap.nodes, secrets, false, headingMap.limited);
    return { ...companionLabels(secrets), text, cut: length > 16002 || Array.from(text).length > 8000,
      heading: headingRuns ? pagePrivacy.clean(visibleLabel(heading, headingRuns), secrets) : '' };
  }

  async function companionMap(visibleOnly) {
    const scope = visibleOnly ? 'viewport' : 'page';
    const data = await lemmaPageMap.read({ scope, secureFill: true, companion: true });
    if (!validateRead(data.id)) return null;
    const snapshot = snapshots.get(data.id);
    const entries = data.elements.map(({ ref, role, name, href, form }) => {
      const item = snapshot.targets.get(ref);
      if (!item) return null;
      const node = item.node;
      if (node.nodeType === Node.ELEMENT_NODE) {
        if (node.localName === 'option' || isNativeButtonInput(node)) return null;
        if (pagePrivacy.editable(node) || companionFieldReason(node)) return name ? { role: 'field-label', name } : null;
      }
      return { id: rememberCompanion(item), role, name, ...(href && { href }), ...(form && { form }) };
    }).filter(Boolean);
    return { url: data.url, title: data.title, entries, truncated: data.truncated };
  }

  function companionPicker(kind, contextSource) {
    const secrets = companionSecrets('map');
    const view = viewport();
    if (!secrets) return null;
    const { nodes, limited } = scan(document.documentElement, []);
    const runs = renderedRuns(nodes, secrets, false, limited);
    const entries = [];
    for (const item of nodes) {
      if (entries.length >= 180) break;
      const { node, frames } = item;
      if (frames.length || node.nodeType !== Node.ELEMENT_NODE || pagePrivacy.sensitive(node) ||
          pagePrivacy.editable(node) || companionFieldReason(node)) continue;
      const tag = node.localName;
      if (kind === 'image' ? tag !== 'img' : kind === 'video' ? !['video','audio'].includes(tag) :
        kind === 'link' ? tag !== 'a' : !companionTags.has(tag) && !node.matches('article,section,figure,[role="table"]')) continue;
      const source = kind === 'link' ? node.href : node.currentSrc || node.src;
      if (typeof contextSource === 'string' && contextSource !== source) continue;
      const rect = viewportRect(node, frames, view);
      if (!rect && !(kind === 'video' && tag === 'audio' && contextSource)) continue;
      entries.push({ id: rememberCompanion(item), rect,
        name: nameOf(node, item.role, false, secrets, runs) || pagePrivacy.clean(visibleLabel(node, runs), secrets) || tag });
    }
    return { width: view.width, height: view.height, entries };
  }

  function companionDetails(id, mediaMode) {
    const target = companionTarget(id);
    const secrets = companionSecrets('map');
    if (!target || !secrets) return null;
    const { node } = target;
    const { nodes, limited } = scan(document.documentElement, []);
    const runs = renderedRuns(nodes, secrets, false, limited);
    const shown = new Set(nodes.map(item => item.node));
    let remaining = 1200;
    let budget = 16_384;
    function outline(current, depth) {
      if (!shown.has(current) || depth > 48 || --remaining < 0 || budget <= 0) return null;
      if (current.nodeType === Node.TEXT_NODE) {
        const run = runs.byNode.get(current);
        if (!run) return null;
        const text = (run.masked ? pagePrivacy.MASK : pagePrivacy.clean(current.data, secrets, 8000)).slice(0, budget);
        budget -= text.length;
        return text;
      }
      const tag = current.localName;
      if (current.matches('script,style,template,noscript,input,textarea,select,option,button,iframe,frame') ||
          pagePrivacy.editable(current) || companionFieldReason(current)) return null;
      budget -= tag.length * 2 + 5;
      const childNodes = [];
      for (const child of children(current, false)) {
        if (remaining <= 0 || budget <= 0) break;
        const projected = outline(child, depth + 1);
        if (projected !== null) childNodes.push(projected);
      }
      return { tag: companionTags.has(tag) ? tag : 'group', children: childNodes,
        ...(tag === 'a' && { href: pagePrivacy.safeUrl(current.href, current.baseURI, secrets) }),
        ...(tag === 'img' && { alt: pagePrivacy.clean(current.alt, secrets) }) };
    }
    const result = { ...companionLabels(secrets), outline: outline(node, 0),
      text: pagePrivacy.clean(visibleLabel(node, runs) || nameOf(node, target.role, false, secrets, runs), secrets, 8000) };
    if (mediaMode === 'image') {
      if (node.localName !== 'img') return null;
      const figure = node.closest('figure');
      const caption = figure?.querySelector('figcaption');
      result.text = [result.text, caption && pagePrivacy.clean(visibleLabel(caption, runs), secrets)].filter(Boolean).join('\n');
      // No additional request is made to establish which images are public.
    } else if (mediaMode === 'video') {
      if (!['video','audio'].includes(node.localName) || node.mediaKeys || !Number.isFinite(node.currentTime) ||
          node.currentTime < 0 || node.currentTime > 2147483647) return null;
      const time = Math.floor(node.currentTime);
      const captions = [];
      for (const track of node.textTracks) {
        if (!['captions','subtitles'].includes(track.kind) || !track.cues) continue;
        // Cue text is data, and is never interpreted as markup.
        for (const cue of Array.from(track.cues).slice(0, 20_000)) {
          if (captions.length >= 60) break;
          if (cue.endTime >= time - 30 && cue.startTime <= time + 30 && cue.startTime >= 0 && typeof cue.text === 'string') {
            captions.push({ t: Math.floor(cue.startTime), text: pagePrivacy.clean(cue.text, secrets, 300) });
          }
        }
      }
      result.video = { time_s: time, captions };
      if (Number.isFinite(node.duration) && node.duration >= 0 && node.duration <= 2147483647) {
        result.video.duration_s = Math.floor(node.duration);
      }
      result.audio = node.localName === 'audio';
    }
    return result;
  }

  function companionPlan(options) {
    const view = viewport();
    const anchor = options.id && companionTarget(options.id);
    if (options.id && !anchor) return null;
    let rect = anchor && viewportRect(anchor.node, anchor.frames, view, true);
    if (anchor && !rect) return null;
    if (options.area) {
      const area = options.area;
      if (!Array.isArray(area) || area.length !== 4 || area.some(n => !Number.isFinite(n) || n < 0 || n > 1) ||
          area[2] <= area[0] || area[3] <= area[1]) return null;
      rect = area.map((value, index) => value * (index % 2 === 0 ? view.width : view.height));
    }
    const media = options.media && anchor?.node;
    if (options.media === 'image' && media?.localName !== 'img' ||
        options.media === 'video' && (media?.localName !== 'video' || media.mediaKeys)) return null;
    // Native dropdowns have no dependable DOM box. If an editable control still owns
    // focus, cover the entire frame. Android's window overlays are outside capturePixels.
    let focus = document.activeElement;
    for (let depth = 0; focus && depth < 24; depth++) {
      if (pagePrivacy.editable(focus) || companionFieldReason(focus)) {
        return { view, rectangles: [[0, 0, view.width, view.height]], reasons: [companionFieldReason(focus)],
          ...(options.coverNumbers === true && { places: [] }), ...(rect && { clip: rect }) };
      }
      focus = pagePrivacy.shadowTree(focus)?.activeElement ?? focus.contentDocument?.activeElement;
    }
    // Drawing placement uses the shared capture call. Only an owner picture asks for extra covers.
    const plan = options.coverNumbers === true
      ? screenshotMask(null, undefined, { rect, media, coverNumbers: true })
      : screenshotMask(null, undefined, { rect, media });
    return plan && plan.rectangles.length <= 1024 ? plan : null;
  }

  async function companionReveal(id) {
    const item = companionTarget(id, true);
    if (!item) return null;
    for (const frame of item.frames) frame.scrollIntoView({ block: 'center', inline: 'nearest', behavior: 'instant' });
    item.element.scrollIntoView({ block: 'center', inline: 'nearest', behavior: 'instant' });
    await new Promise(resolve => requestAnimationFrame(() => requestAnimationFrame(resolve)));
    const current = companionTarget(id, true);
    const view = viewport();
    const rect = current && viewportRect(current.node, current.frames, view);
    return rect && { width: view.width, height: view.height, rect };
  }

  function retire() {
    publishedSnapshot = null;
    snapshots.clear();
    companionRefs.clear();
    recentCompanionSelection = null;
    // The back-forward cache can restore this same document and its credential history.
    liveSecrets.clear();
  }

  function mediaNodes() {
    const media = [];
    const roots = [document];
    let inspected = 0;
    for (const root of roots) {
      for (const node of root.querySelectorAll('*')) {
        if (node.shadowRoot) roots.push(node.shadowRoot);
        if (node.localName === 'iframe') {
          if (node.contentDocument) roots.push(node.contentDocument);
        } else if (['video', 'audio'].includes(node.localName)) {
          media.push(node);
        }
        if (++inspected >= MAX_INSPECTED || media.length === 64) return media;
      }
    }
    return media;
  }

  function mediaText(value, secrets, limit = 160) {
    // Even a page-authored title/track label cannot smuggle an address into the media result.
    return pagePrivacy.clean(value, secrets, limit).replace(
      /(?:\b(?:https?|blob|data|magnet):[^\s<>]+|(?:\S*\/)?[^\s<>]+\.(?:mp4|webm|mp3|m4a|m3u8?|mpd)(?:[?#][^\s<>]*)?)/gi, ''
    ).trim();
  }

  function mediaAddress(value, base) {
    if (typeof value !== 'string' || !value || value.length > 8192) return null;
    try {
      const url = new URL(value, base);
      return ['http:', 'https:'].includes(url.protocol) && !url.username && !url.password ? url : null;
    } catch { return null; }
  }

  function mediaSelection(node) {
    return JSON.stringify([node.getAttribute('src'), ...[...node.querySelectorAll('source[src]')].slice(0, 32)
      .map(source => source.getAttribute('src'))]);
  }

  function mediaLicence(doc, secrets, rawSource) {
    const links = [...doc.querySelectorAll('[rel~="license"],[itemprop~="license"],a[href*="creativecommons.org/"]')].slice(0, 16);
    const candidates = links.map(link => link.getAttribute('href') || link.getAttribute('content'));
    for (const json of [...doc.querySelectorAll('script[type="application/ld+json"]')].slice(0, 8)) {
      if (json.textContent.length > 65_536) continue;
      try {
        const item = JSON.parse(json.textContent);
        const graph = Array.isArray(item?.['@graph']) ? item['@graph'].slice(0, 16) : [];
        for (const object of [...(Array.isArray(item) ? item.slice(0, 16) : [item]), ...graph]) {
          candidates.push(typeof object?.license === 'string' ? object.license : object?.license?.['@id']);
        }
      } catch { /* A malformed schema.org entry is no licence hint. */ }
    }
    let generic = false;
    for (const value of candidates) {
      const url = mediaAddress(value, doc.baseURI);
      if (!url || url.href === rawSource || /\.(?:mp4|webm|mp3|m4a|m3u8?|mpd)$/i.test(url.pathname)) continue;
      if (['creativecommons.org', 'www.creativecommons.org'].includes(url.hostname)) {
        const publicDomain = /^\/publicdomain\/(?:zero|mark)\//i.test(url.pathname);
        if (!publicDomain && !/^\/licenses\/[a-z-]+\/\d+\.\d+(?:\/(?:deed(?:\.[a-z-]+)?)?)?$/i.test(url.pathname)) continue;
        return { kind: publicDomain ? 'public_domain' : 'cc', label: publicDomain ? 'Public domain' : 'Creative Commons',
          url: pagePrivacy.safeUrl(url.origin + url.pathname, null, secrets) || undefined };
      }
      generic = true;
    }
    for (const badge of [...doc.querySelectorAll('img[alt*="creative commons" i][src]')].slice(0, 8)) {
      const url = mediaAddress(badge.src);
      if (url && ['i.creativecommons.org', 'licensebuttons.net'].includes(url.hostname) &&
          /^\/l\/[a-z-]+\/\d+\.\d+\//i.test(url.pathname)) return { kind: 'cc', label: 'Creative Commons' };
    }
    if (generic) return { kind: 'none', label: 'Site licence' };
    const host = mediaAddress(doc.URL)?.hostname;
    if (host && ['archive.org', 'commons.wikimedia.org', 'nptel.ac.in', 'ocw.mit.edu', 'arxiv.org']
      .some(archive => host === archive || host.endsWith('.' + archive))) return { kind: 'archive_host' };
    return { kind: 'none' };
  }

  async function mediaSource(node, address) {
    let engine;
    if (typeof globalThis.lemmaNativeMediaEvidence === 'function') {
      let timeout;
      try {
        engine = await Promise.race([
          new Promise(resolve => globalThis.lemmaNativeMediaEvidence(node, address, resolve)),
          new Promise(resolve => { timeout = setTimeout(() => resolve(null), 1_000); }),
        ]);
      } finally { clearTimeout(timeout); }
    }
    if ((node.currentSrc || node.src || '') !== address || !node.isConnected) return 'unknown';
    if (engine === 'protected' || node.mediaKeys) return 'protected';
    const path = mediaAddress(address)?.pathname ?? '';
    if (engine === 'stream' || node.srcObject || /^blob:/i.test(address) || /\.(?:m3u8?|mpd|m4s|cmfa|cmfv|ts|ism|isml)$/i.test(path)) {
      return 'stream';
    }
    return engine === 'direct' && /\.(?:mp4|webm|mp3|m4a)$/i.test(path) ? 'direct' : 'unknown';
  }

  function mediaElementId(node) {
    return 'pm:' + documentId + ':' + refFor(node);
  }

  function siteMediaDownload(link) {
    if (hiddenAncestry(link) || link.disabled ||
        !(link.hasAttribute('download') || /^download(?:\s|$)/i.test(link.textContent.trim()))) return false;
    let address;
    if (link.localName === 'a') address = mediaAddress(link.href);
    else {
      const form = link.form;
      const target = link.getAttribute('formtarget') ?? form?.target;
      if (link.type !== 'submit' || link.name || form?.elements.length !== 1 ||
          (link.getAttribute('formmethod') ?? form.method).toLowerCase() !== 'get' || target && target !== '_self'
      ) return false;
      address = mediaAddress(link.hasAttribute('formaction') ? link.formAction : form.action);
      if (address?.search || address?.hash) return false;
    }
    return Boolean(address) && !/\.(?:m3u8?|mpd|m4s|cmfa|cmfv|ts|ism|isml)$/i.test(address.pathname);
  }

  async function mediaInfo() {
    const root = document.documentElement;
    const address = location.href;
    if (!root) throw new Error('media-page-unavailable');
    const list = await Promise.all(mediaNodes().map(async node => {
      const selected = node.currentSrc || node.src || '';
      const declaration = mediaSelection(node);
      return { node, selected, declaration, source: await mediaSource(node, selected) };
    }));
    const credentials = credentialState('map');
    if (!credentials || document.documentElement !== root || location.href !== address) throw new Error('media-page-changed');
    const { secrets, historyRevision, liveRevision } = credentials;
    const seconds = value => Number.isFinite(value) && value >= 0 && value <= 2147483647 ? Math.floor(value) : undefined;
    const media = [];
    for (const { node, selected, declaration, source } of list) {
      if (!node.isConnected || (node.currentSrc || node.src || '') !== selected || mediaSelection(node) !== declaration) continue;
      const doc = node.ownerDocument;
      const licence = mediaLicence(doc, secrets, selected);
      const mediaRoot = node.getRootNode();
      const linkRoots = mediaRoot === doc ? [doc] : [mediaRoot, doc];
      const links = source === 'direct' ? linkRoots.flatMap(root => [...root.querySelectorAll('a[href],button')]).filter(siteMediaDownload)
        .slice(0, 8).map(link => ({ element_id: mediaElementId(link), text: 'Download' })) : [];
      const captions = [...node.querySelectorAll('track[src]')].filter(track =>
        ['captions', 'subtitles'].includes(track.kind) && mediaAddress(track.src)
      ).slice(0, 16).map(track => ({ lang: mediaText(track.srclang, secrets, 32) || 'und', kind: track.kind }));
      media.push({ element_id: mediaElementId(node), kind: node.localName,
        title: mediaText(node.title || doc.title, secrets) || undefined,
        duration_s: seconds(node.duration), current_s: seconds(node.currentTime), source,
        site_download_links: links, licence, captions, app_link: false });
    }
    const id = documentId + ':' + (++sequence);
    snapshots.set(id, { root, url: address, historyRevision, liveRevision, targets: new Map() });
    trimReadSnapshots();
    return { id, originVisible: Boolean(pagePrivacy.safeUrl(location.origin, null, secrets)), media };
  }

  async function mediaDownloadProof(destination) {
    const root = document.documentElement;
    const address = location.href;
    const url = mediaAddress(destination);
    if (!url) return null;
    const element = mediaNodes().find(node => mediaAddress(node.currentSrc || node.src)?.href === url.href);
    if (!element || typeof globalThis.lemmaNativeMediaDownloadCheck !== 'function') return null;
    const source = element.currentSrc || element.src;
    const declaration = mediaSelection(element);
    if (await mediaSource(element, source) !== 'direct' ||
        !await new Promise(resolve => globalThis.lemmaNativeMediaDownloadCheck(element, source, resolve)) ||
        mediaSelection(element) !== declaration || (element.currentSrc || element.src) !== source ||
        document.documentElement !== root || location.href !== address) return null;
    const licence = mediaLicence(element.ownerDocument, [], url.href);
    return { direct: true, licenceHint: licence.kind !== 'none' || licence.label === 'Site licence' };
  }

  const review = () => read({ scope: 'page', semanticOnly: true });

  // B48 Part A · every iframe in view and the origin the browser holds for it (null when it holds none). Screenshots
  // fill a frame black when its origin is null or a payment, sign-in or human-check provider.
  function frameBoxes(frameReports = []) {
    const view = viewport();
    const byNode = new Map(frameReports.map(report => [report.node, report]));
    const found = [];
    const roots = [document];
    let visited = 0;
    for (const root of roots) {
      for (const node of root.querySelectorAll('*')) {
        if (++visited > MAX_INSPECTED) return found;
        const shadow = pagePrivacy.shadowTree(node);
        if (shadow) roots.push(shadow);
        if (!node.matches('iframe,frame')) continue;
        const rect = viewportRect(node, embeddingFrames(node) ?? [], view);
        if (!rect) continue;
        let sameOrigin = null;
        try {
          sameOrigin = node.contentDocument?.location.origin ?? null;
          // A readable frame can hold a provider's frame, which has its own box and its own origin.
          if (node.contentDocument) roots.push(node.contentDocument);
        } catch { sameOrigin = null; }
        const report = byNode.get(node);
        // A cross-origin ancestor may contain a provider the top DOM cannot inspect.
        const nested = Array.isArray(report?.reply?.embeddings) && report.reply.elements?.some(entry => entry.role === 'frame');
        const origin = nested ? null : report?.origin ?? (/^https?:/.test(sameOrigin ?? '') ? sameOrigin : null);
        found.push({ rect, origin });
      }
    }
    return found;
  }

  // One delivered Drive map and one private point target sit beside the ordinary read history.
  function trimReadSnapshots() {
    const reads = [...snapshots.entries()].filter(([id, version]) => !version.point && id !== publishedSnapshot);
    if (reads.length > MAX_SNAPSHOTS) snapshots.delete(reads[0][0]);
  }

  // Retention grants no input authority. The live node and all normal input proofs still apply.
  // A delayed frame release must not clear a subsequent publication in that frame.
  function publishSnapshot(id, expected = publishedSnapshot) {
    if (id === null) {
      if (expected !== publishedSnapshot) return null;
      snapshots.delete(publishedSnapshot);
      publishedSnapshot = null;
      return [];
    }
    const routes = publicationRoutes(id);
    if (!routes) return null;
    publishedSnapshot = id;
    trimReadSnapshots();
    return routes;
  }

  function retirePersonalReads() {
    for (const [id, version] of snapshots) if (version.personal) snapshots.delete(id);
  }

  function publicationRoutes(id) {
    const version = snapshots.get(id);
    if (!version?.frameRoutes || version.semanticOnly ||
        version.root !== document.documentElement || version.url !== location.href) return null;
    const frames = new Map();
    for (const { frameId, origin, documentId, snapshot } of version.frameRoutes.values()) {
      frames.set(frameId, { frameId, origin, documentId, snapshot });
    }
    return [...frames.values()];
  }

  function hasSnapshot(id) {
    const version = snapshots.get(id);
    return version?.root === document.documentElement && version.url === location.href;
  }

  function frameRoute(ref, id) { return snapshots.get(id)?.frameRoutes?.get(ref) ?? null; }

  // Native-only. A fresh guarded read must still contain the same file control. No file details
  // or private tickets are added to the public page map.
  function fileTargets(id) {
    const version = snapshots.get(id);
    if (!version || version.semanticOnly || version.point || !validateRead(id)?.originVisible) return null;
    const local = [];
    for (const [ref, entry] of version.targets) {
      if (entry.node.matches?.('input[type="file" i]')) {
        // A detached document can still own a connected node, without a viewport.
        if (!pagePrivacy.ownerDocument(entry.node).defaultView) continue;
        const item = currentTarget(ref, id);
        if (item) local.push({ ref, item });
      }
    }
    return { local, routes: version.frameRoutes };
  }

  // B48 Part B · a point step resolves to the element under the point. That element joins a private, one-target
  // snapshot of this document so the ordinary prepare, fence and release proofs apply to it unchanged.
  function registerPointTarget(node, frames, key = false) {
    const credentials = credentialState(key ? 'drive' : 'map');
    if (!credentials || credentials.dialog && (node !== document.activeElement || !credentials.dialog.contains(node))) return null;
    const id = documentId + ':' + (++sequence);
    // The node's own name in this document, the same in every snapshot.
    const ref = refFor(node);
    const role = roleOf(node) ?? 'region';
    const targets = new Map([[ref, { node, frames, role, own: true }]]);
    for (const [prior, version] of snapshots) if (version.point) snapshots.delete(prior);
    snapshots.set(id, { root: document.documentElement, url: location.href, historyRevision: credentials.historyRevision,
      liveRevision: credentials.liveRevision, targets, point: true, dialog: credentials.dialog });
    return { snapshot: id, ref };
  }
  // Private to the packaged, top-level content script. No window/message or page event can mint a ticket.
  let pen = null;

  function guideDate(value, label, today = new Date()) {
    const dayFirst = /\b(?:day\s*\/\s*month|dd\s*\/\s*mm)\b/i.test(label);
    const monthFirst = /\b(?:month\s*\/\s*day|mm\s*\/\s*dd)\b/i.test(label);
    if (dayFirst === monthFirst) return null;
    const match = /^(\d{1,2})(\s*\/\s*)(\d{1,2})(\s*\/\s*)(\d{4})$/.exec(value);
    if (!match) return null;
    const year = +match[5], a = +match[1], b = +match[3];
    function date(day, month) {
      const result = new Date(year, month - 1, day);
      return result.getFullYear() === year && result.getMonth() === month - 1 && result.getDate() === day ? result : null;
    }
    const normal = dayFirst ? date(a, b) : date(b, a);
    const other = dayFirst ? date(b, a) : date(a, b);
    if (!normal && !other) return null;
    return { reversed: !normal, future: (normal || other) > today,
      replacement: !normal ? match[3] + match[2] + match[1] + match[4] + match[5] : null };
  }

  function guideScan() {
    if (window !== window.top || document.visibilityState !== 'visible' || !document.documentElement) return null;
    const secrets = companionSecrets('map');
    if (!secrets) return null;
    const root = document.documentElement;
    const { nodes, limited } = scan(root, []);
    if (limited) return null;
    const runs = renderedRuns(nodes, secrets, false, limited);
    const boxes = [], choices = new Map();
    const ownerLabel = /\b(?:password|passcode|pin|otp|code|card|cvv|cvc|ccv|token|payment|account number|iban|upi|secret)\b/i;
    for (const { node, role, frames } of nodes) {
      if (node.nodeType !== Node.ELEMENT_NODE || !node.matches('input,textarea,select') ||
          node.matches(':disabled,[readonly],[inert],[aria-disabled="true"],[aria-readonly="true"]') ||
          ['submit', 'button', 'image', 'reset', 'hidden'].includes(node.type) ||
          node.getRootNode() !== node.ownerDocument || !visiblePageRect(node, frames)) continue;
      const reason = companionFieldReason(node);
      const kind = reason || (node.localName === 'select' ? 'select' : node.type);
      const framed = frames.length > 0;
      const label = nameOf(node, role, false, secrets, runs).slice(0, 160);
      const hints = [node.name, node.id, node.autocomplete, label].join(' ').normalize('NFKC')
        .replace(/[\p{Cf}\p{Mn}]/gu, '').replace(/([a-z\d])([A-Z])/g, '$1 $2').replace(/[_-]/g, ' ');
      const secure = framed || Boolean(reason) || pagePrivacy.sensitive(node) || pagePrivacy.sensitiveMarker(node) ||
        pagePrivacy.credentialLabel(hints) || ownerLabel.test(hints) || !label || label.includes(pagePrivacy.MASK);
      const editable = !secure && ['text', 'search', 'textarea'].includes(kind) &&
        !node.hasAttribute('is') && !node.isContentEditable && !node.closest('[contenteditable]');
      const filled = kind === 'checkbox' || kind === 'radio' ? node.checked :
        kind === 'file' ? node.files.length > 0 : node.value !== '';
      const date = editable && filled ? guideDate(node.value, label) : null;
      const field = { id: mediaElementId(node), kind, label: secure ? '' : label,
        secure, framed, editable, filled, required: node.required || node.getAttribute('aria-required') === 'true',
        checkedBefore: !secure && kind === 'checkbox' && node.defaultChecked && node.checked,
        reversed: date?.reversed === true, future: date?.future === true };
      const group = kind === 'password' ? 'password' : kind === 'radio' && node.name ? 'radio:' + node.name : null;
      const key = group && mediaElementId(node.form || node.ownerDocument) + ':' + group;
      if (key && choices.has(key)) {
        const first = choices.get(key);
        first.filled = kind === 'password' ? first.filled && filled : first.filled || filled;
        first.required ||= field.required;
        continue;
      }
      if (key) choices.set(key, field);
      // Borrow a single file identity for the lifetime of this owner scan. Never project a name or file contents.
      const file = kind === 'file' && !node.multiple && node.files.length === 1 ? node.files[0] : null;
      boxes.push({ field, node, form: node.form, date, file });
      if (boxes.length > 40) return null;
    }
    return boxes;
  }

  function guideMap() {
    pen = null;
    const boxes = guideScan();
    if (!boxes?.length) return null;
    const ticket = documentId + ':' + (++sequence);
    pen = { ticket, root: document.documentElement, address: location.href, boxes };
    return { ticket, boxes: boxes.map(item => item.field) };
  }

  function guideStep(operation, options) {
    const offer = pen;
    if (!offer || options.ticket !== offer.ticket) return null;
    pen = null; // Consume even a refusal. A caller cannot replay a Put against a replacement box.
    if (operation === 'guide-stop') return { stopped: true };
    if (offer.address !== location.href || offer.root !== document.documentElement) return null;
    const boxes = guideScan();
    if (!boxes || boxes.length !== offer.boxes.length || boxes.some((item, i) => item.node !== offer.boxes[i].node ||
        item.form !== offer.boxes[i].form || item.field.id !== offer.boxes[i].field.id)) return null;
    const index = boxes.findIndex(item => item.field.id === options.id);
    if (index < 0) return null;
    const before = offer.boxes[index], { field, node, date } = boxes[index];
    if (JSON.stringify(field) !== JSON.stringify(before.field) || field.framed) return null;
    if (operation === 'guide-proof') {
      const file = before.file;
      if (!file || file !== boxes[index].file || field.kind !== 'file' || !field.filled ||
          boxes.filter(item => item.field.kind === 'file' && item.field.filled).length !== 1 ||
          file.size !== options.size || file.lastModified !== options.modified || file.name !== options.name) return null;
      pen = offer;
      return { same: true };
    }
    if (operation === 'guide-locate') {
      node.scrollIntoView({ block: 'center', inline: 'nearest', behavior: 'instant' });
      const view = viewport();
      const rect = field.secure ? null : viewportRect(node, [], view);
      pen = offer;
      return { width: view.width, height: view.height, ...(rect && { rect }) };
    }
    if (operation !== 'guide-edit' || field.secure || !node.isConnected || node.ownerDocument !== document ||
        !document.hasFocus() || document.visibilityState !== 'visible' || hiddenAncestry(node)) return null;
    const rect = node.getBoundingClientRect();
    if (document.elementFromPoint(rect.left + rect.width / 2, rect.top + rect.height / 2) !== node) return null;
    const edit = options.edit;
    if (edit === 'untick' && field.checkedBefore && field.kind === 'checkbox') {
      Object.getOwnPropertyDescriptor(HTMLInputElement.prototype, 'checked').set.call(node, false);
      return { applied: !node.checked };
    }
    if (!field.editable) return null;
    const words = options.words;
    let replacement;
    if (edit === 'put' && !field.filled && typeof words === 'string' && words.trim() && Array.from(words).length <= 2000 &&
        !/[\p{Cc}\p{Cf}\p{Cs}\p{Zl}\p{Zp}\u034f\u115f\u1160\u17b4\u17b5\u180b-\u180f\u2800\u3164\ufe00-\ufe0f\uffa0\u{e0000}-\u{e0fff}]/u.test(words) &&
        !/[^\S ]/u.test(words) && (node.maxLength < 0 || words.length <= node.maxLength)) replacement = words;
    if (edit === 'turn' && date?.reversed && date.replacement === before.date?.replacement) replacement = date.replacement;
    if (edit === 'remove' && typeof words === 'string' && words === node.value && field.filled) replacement = '';
    if (replacement === undefined) return null;
    // Only the native value property of this exact ordinary input. Never dispatch, click, synthesize a key, or submit.
    const prototype = node.localName === 'textarea' ? HTMLTextAreaElement.prototype : HTMLInputElement.prototype;
    Object.getOwnPropertyDescriptor(prototype, 'value').set.call(node, replacement);
    return { applied: node.value === replacement };
  }

  return { guideMap, guideStep, guideDate, mediaInfo, mediaDownloadProof, read, review, validateRead, focusOwnerMessage, ownerOrder, heldRedactionSecrets, screenshotMask, maskFailureReason: () => screenshotFailure, currentTarget,
    frameRoute, frameBoxes, frameContentBox, frameClip, embeddingFrames, routedFrame, registerPointTarget, publicationRoutes, publishSnapshot, retirePersonalReads, hasSnapshot, fileTargets, nestedRepeats,
    viewport, viewportRect, hiddenAncestry, roleOf, clickableRole, liveNames, unprovedNames, confirmedEditorName,
    companionSecrets, companionLabels, companionSelection, rememberCompanionSelection, companionMap, companionPicker, companionDetails, companionPlan, companionReveal,
    confirmedChoiceName, redactionSecrets, parentOf, retire };
})();
