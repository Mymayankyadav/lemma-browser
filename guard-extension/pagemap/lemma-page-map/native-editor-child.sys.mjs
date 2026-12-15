// SPDX-License-Identifier: MPL-2.0

const { ExtensionProcessScript } = ChromeUtils.importESModule('resource://gre/modules/ExtensionProcessScript.sys.mjs');
const EXTENSION_ID = 'page-map@lemma.invalid';
const SYSTEM_CAPTURE = { capture: true, mozSystemGroup: true, passive: false };
const INPUT_CAPTURE = { capture: true, passive: false };
const EDIT_EVENTS = ['beforeinput', 'textInput'];
const POINTER_EVENTS = ['pointerdown', 'pointermove', 'pointerup', 'touchstart', 'touchmove', 'touchend',
  'mousedown', 'mouseup', 'click', 'auxclick', 'dblclick', 'contextmenu'];

function inputRoute(route, expected, document) {
  const nodes = Array.from(route, node => Cu.unwaiveXrays(node));
  const docs = Array.from(expected, doc => Cu.unwaiveXrays(doc));
  const node = nodes.at(-1);
  const owner = docs.at(-1);
  if (!node || !owner || docs.length !== nodes.length || docs[0] !== document) return null;
  const ownsRoute = () => nodes.every((item, index) => {
    const doc = docs[index];
    return item.ownerDocument === doc && item.getRootNode({ composed: true }) === doc &&
      doc.defaultView?.document === doc && (index === nodes.length - 1 || item.contentDocument === docs[index + 1]);
  });
  return { nodes, docs, node, owner, ownsRoute };
}

function capturesInput(route, isolated, nonce, windowOnly = false) {
  try {
    return route.ownsRoute() && route.nodes.every((item, index) => {
      const attest = Object.getOwnPropertyDescriptor(isolated(route.docs[index]), 'lemmaAttestInputCapture')?.value;
      return attest?.(item, nonce, windowOnly) === nonce;
    }) && route.ownsRoute();
  } catch {
    return false;
  }
}

function attestRoot(root, node, doc) {
  const probe = new doc.defaultView.Event('lemma-native-input-fence', { bubbles: true, composed: true });
  let seen = false;
  const witness = event => {
    if (event !== probe || event.originalTarget !== node) return;
    seen = true;
    event.stopImmediatePropagation();
  };
  root.addEventListener(probe.type, witness, INPUT_CAPTURE, true);
  try {
    node.dispatchEvent(probe);
  } finally {
    root.removeEventListener(probe.type, witness, INPUT_CAPTURE);
  }
  return seen;
}

export class LemmaNativeEditorChild extends JSWindowActorChild {
  didDestroy() {
    this.releaseInputFence?.();
    this.releaseCompanionCover?.();
  }

  // The two native input gates. They are bound in the top document and, since B48 Part E, in a cross-origin frame
  // that is itself the route of a gesture. Each actor child belongs to one window, so the release-event proof, the
  // fence and its listeners live in the frame that receives the event, never in another window's actor.
  exportInput(window, document, isolated, sandbox) {
    Cu.exportFunction((route, expected, usable, reject) => {
      try {
        if (typeof usable !== 'function' || typeof reject !== 'function') return null;
        const path = inputRoute(route, expected, document);
        const stamp = 'lemma-native-input-fence';
        const live = () => path && capturesInput(path, isolated, stamp, true);
        if (!live()) return null;
        const roots = path.docs.map(doc => doc.defaultView?.windowRoot);
        if (!roots.every((root, index) => root && attestRoot(root, path.nodes[index], path.docs[index])) || !live()) {
          return null;
        }
        const targets = new Set(roots);
        const filter = event => {
          if (!event.isTrusted) return;
          try {
            // A closed tree retargets composedPath() outside the tree. Attest
            // only this exact trusted event for the armed button, never its
            // host, a different descendant, or another frame's document.
            const exact = event.originalTarget === path.node && path.node.localName === 'button' &&
              path.node.getRootNode().mode === 'closed';
            if (event.type !== 'contextmenu' && event.originalTarget?.ownerDocument === path.owner &&
                usable(event.type, exact ? event : null) === true && live()) return;
          } catch { /* A changed route cannot receive native input. */ }
          event.preventDefault();
          event.stopImmediatePropagation();
          reject();
        };
        const release = () => {
          if (this.releaseInputFence !== release) return;
          for (const root of targets) {
            for (const type of POINTER_EVENTS) root.removeEventListener(type, filter, INPUT_CAPTURE);
          }
          this.releaseInputFence = null;
        };
        this.releaseInputFence?.();
        this.releaseInputFence = release;
        // The ordinary capture group runs before the page. The chrome target
        // survives document.open(), which removes the proved Window listeners.
        try {
          for (const root of targets) {
            for (const type of POINTER_EVENTS) root.addEventListener(type, filter, INPUT_CAPTURE);
          }
          return Cu.exportFunction(release, sandbox);
        } catch (error) {
          release();
          throw error;
        }
      } catch {
        return null;
      }
    }, sandbox, { defineAs: 'lemmaNativeInputFence' });

    Cu.exportFunction((route, expected, nonce, text, usable) => {
      try {
        const path = inputRoute(route, expected, document);
        if (!path) return 'sensitive';
        const { node, owner } = path;
        const root = owner.defaultView?.windowRoot;
        if (!root) return 'sensitive';
        const live = () => capturesInput(path, isolated, nonce);
        if (!live()) return 'sensitive';

        // A legacy event inside a shadow root takes the non-composed route to
        // Gecko's chrome event target. Require that route before the native edit.
        const probe = new owner.defaultView.Event('lemma-native-editor-' + nonce, { bubbles: true });
        let seen = false;
        const attest = event => { seen = event === probe && event.originalTarget === node; };
        root.addEventListener(probe.type, attest, SYSTEM_CAPTURE, true);
        try {
          node.dispatchEvent(probe);
        } finally {
          root.removeEventListener(probe.type, attest, SYSTEM_CAPTURE);
        }
        if (!seen || !live()) return 'sensitive';
        if (text === undefined) return nonce;

        const stillUsable = () => live() ? usable() : 'sensitive';
        const ready = stillUsable();
        if (ready !== true) return ready;
        let refusal;
        const finish = event => {
          if (!event.isTrusted) return;
          let allowed;
          try {
            allowed = event.originalTarget === node && event.data === text && event.cancelable
              ? stillUsable() : 'sensitive';
          } catch {
            allowed = 'sensitive';
          }
          if (allowed === true) return;
          if (refusal !== 'sensitive') refusal = allowed === false ? false : 'sensitive';
          event.preventDefault();
        };
        // The chrome target outlives document.open(). Its system capture runs
        // after content handlers, including passive ones that stop propagation.
        try {
          for (const type of EDIT_EVENTS) root.addEventListener(type, finish, SYSTEM_CAPTURE);
          const applied = owner.defaultView.Document.prototype.execCommand.call(owner, 'insertText', false, text);
          return refusal ?? applied;
        } finally {
          for (const type of EDIT_EVENTS) root.removeEventListener(type, finish, SYSTEM_CAPTURE);
        }
      } catch {
        return 'sensitive';
      }
    }, sandbox, { defineAs: 'lemmaNativeEditor' });
  }

  // B48 Part E · a frame. The parent names the frame by the id the browser gave it, and this child answers only if it
  // belongs to exactly that frame of a live document. A frame gets the two input gates and nothing else: no capture
  // cover, media, listener, worker, widget-bounds or autofill access.
  bindFrame(data) {
    const extension = ExtensionProcessScript.getExtensionChild(EXTENSION_ID);
    const window = this.contentWindow;
    if (!extension || !window || window === window.top) return false;
    const document = window.document;
    if (data.extension !== EXTENSION_ID || !Number.isSafeInteger(data.frame) || data.frame <= 0 ||
        window.browsingContext?.id !== data.frame || window.document !== document || document.nodePrincipal?.isNullPrincipal) {
      return false;
    }
    const isolated = doc => Cu.waiveXrays(extension.getContext(doc.defaultView).sandbox);
    const frameSandbox = isolated(document);
    if (Object.hasOwn(frameSandbox, 'lemmaNativeEditor')) {
      return typeof frameSandbox.lemmaNativeEditor === 'function' && typeof frameSandbox.lemmaNativeInputFence === 'function';
    }
    this.exportInput(window, document, isolated, frameSandbox);
    return true;
  }

  receiveMessage({ name, data }) {
    if (name === 'Bind' && typeof data === 'object' && data !== null && data.frame !== undefined) return this.bindFrame(data);
    if (name !== 'Bind' || data !== EXTENSION_ID) return false;
    const extension = ExtensionProcessScript.getExtensionChild(EXTENSION_ID);
    const window = this.contentWindow;
    if (!extension || !window || window !== window.top) return false;
    const document = window.document;
    const isolated = doc => Cu.waiveXrays(extension.getContext(doc.defaultView).sandbox);
    const sandbox = isolated(document);
    if (Object.hasOwn(sandbox, 'lemmaNativeEditor')) {
      return typeof sandbox.lemmaNativeEditor === 'function' && typeof sandbox.lemmaNativeInputFence === 'function' &&
        typeof sandbox.lemmaNativeWorkerController === 'function' && typeof sandbox.lemmaNativeCompanionCover === 'function';
    }

    Cu.exportFunction(serialized => {
      let content;
      let unobservePaint;
      try {
        if (window.document !== document || window !== window.top || typeof serialized !== 'string' ||
            serialized.length > 120_000) return null;
        const { width, height, pageLeft, pageTop, regions } = JSON.parse(serialized);
        const view = window.visualViewport;
        if (width !== view.width || height !== view.height || pageLeft !== view.pageLeft || pageTop !== view.pageTop ||
            ![width, height, pageLeft, pageTop].every(Number.isFinite) || width < 24 || height < 24 ||
            width * height > 16_000_000 || !Array.isArray(regions) || regions.length < 4 || regions.length > 1028) return null;
        const valid = regions.every(region => {
          if (!Array.isArray(region) || region.length !== 5) return false;
          const [x, y, right, bottom, color] = region;
          return [x, y, right, bottom].every(Number.isFinite) && x >= 0 && y >= 0 && right <= width &&
            bottom <= height && right > x && bottom > y && typeof color === 'string' && /^#[0-9a-f]{6}$/.test(color);
        });
        if (!valid) return null;

        // Firefox's anonymous content is outside the page's DOM and cascade.
        // Author code cannot inspect or paint the one-use witness.
        this.releaseCompanionCover?.();
        const utils = window.windowUtils;
        const beforeId = utils.lastTransactionId;
        const beforePaint = utils.paintCount;
        const events = window.windowRoot;
        let acknowledged = null;
        let ownerEvents = 0, laterDamageEvents = 0;
        let transaction = null, sealedPaint = null, sealedEvents = 0;
        const afterPaint = event => {
          if (event.isTrusted && event.target === window && Number.isSafeInteger(event.transactionId) &&
              event.transactionId > beforeId) {
            acknowledged = event.transactionId;
            ownerEvents++;
            if (transaction !== null && event.transactionId > transaction && event.clientRects.length) laterDamageEvents++;
          }
        };
        events.addEventListener('MozAfterPaint', afterPaint, true);
        unobservePaint = () => events.removeEventListener('MozAfterPaint', afterPaint, true);
        content = document.insertAnonymousContent();
        // Solid backgrounds are display-list primitives. Canvas2D would give the
        // shield its own asynchronous image pipeline on WebRender.
        const html = 'http://www.w3.org/1999/xhtml';
        const shield = document.createElementNS(html, 'div');
        shield.style.cssText = 'position:absolute!important;pointer-events:none!important;' +
          'overflow:clip!important;forced-color-adjust:none!important;' +
          `left:${pageLeft}px!important;top:${pageTop}px!important;width:${width}px!important;height:${height}px!important`;
        shield.setAttribute('aria-hidden', 'true');
        for (const [x, y, right, bottom, color] of regions) {
          const box = document.createElementNS(html, 'div');
          box.style.cssText = `position:absolute!important;left:${x}px!important;top:${y}px!important;` +
            `width:${right - x}px!important;height:${bottom - y}px!important;background-color:${color}!important`;
          shield.appendChild(box);
        }
        content.root.appendChild(shield);
        // Gecko records an invalidation for callers awaiting this document's pending paint.
        void utils.isMozAfterPaintPending;
        const release = () => {
          if (this.releaseCompanionCover !== release) return;
          this.releaseCompanionCover = null;
          unobservePaint();
          try { document.removeAnonymousContent(content); } catch { /* The document already retired the shield. */ }
        };
        this.releaseCompanionCover = release;
        return Cu.exportFunction(operation => {
          if (operation === 'release') {
            release();
            return true;
          }
          if (this.releaseCompanionCover !== release || window.document !== document) return false;
          const current = utils.lastTransactionId;
          if (!Number.isSafeInteger(current) || current <= 0) return false;
          if (operation === 'seal' && transaction === null) {
            // rAF runs before paint. Wait for the compositor to acknowledge this
            // document's new paint, including any later queued transaction.
            if (utils.isMozAfterPaintPending || utils.paintCount <= beforePaint || acknowledged !== current) return 'pending';
            transaction = current;
            sealedPaint = utils.paintCount;
            sealedEvents = ownerEvents;
            return true;
          }
          if (operation === 'counters' && transaction !== null) {
            return JSON.stringify([beforeId, beforePaint, transaction, sealedPaint, sealedEvents,
              current, utils.paintCount, acknowledged, ownerEvents, laterDamageEvents]);
          }
          return operation === 'verify' && transaction === current;
        }, sandbox);
      } catch {
        unobservePaint?.();
        if (content) {
          try { document.removeAnonymousContent(content); } catch { /* The document already retired the shield. */ }
        }
        return null;
      }
    }, sandbox, { defineAs: 'lemmaNativeCompanionCover' });

    // The Xray-unwrapped WebIDL accessor is available to chrome. DOM attributes,
    // application events and window properties cannot prove that a decoder is clear.
    const mediaEvidence = async (candidate, expected) => {
      const node = Cu.unwaiveXrays(candidate);
      const owner = node?.ownerDocument;
      const current = () => window.document === document && node?.isConnected &&
        owner?.defaultView?.top === window && (node.currentSrc || node.src) === expected;
      if (!current() || !['video', 'audio'].includes(node.localName)) return null;
      const protectedMedia = () => node.isEncrypted === true || Boolean(node.mediaKeys);
      const streamed = () => Boolean(node.srcObject || node.mozMediaSourceObject);
      if (protectedMedia()) return 'protected';
      if (streamed()) return 'stream';
      if (node.readyState < 1 || node.isEncrypted !== false) return null;
      try {
        const detail = await node.mozRequestDebugInfo();
        if (!current()) return null;
        if (protectedMedia()) return 'protected';
        if (streamed()) return 'stream';
        const type = detail?.decoder?.containerType?.toLowerCase();
        if (['application/vnd.apple.mpegurl', 'application/x-mpegurl', 'audio/x-mpegurl',
          'audio/mpegurl', 'application/dash+xml', 'application/vnd.ms-sstr+xml'].includes(type)) return 'stream';
        if (node.isEncrypted === false &&
            ['audio/mp4', 'audio/x-m4a', 'video/mp4', 'audio/mpeg', 'audio/webm', 'video/webm'].includes(type)) return 'direct';
      } catch { /* Missing decoder evidence is classified as unknown. */ }
      return null;
    };
    Cu.exportFunction((candidate, expected, reply) => {
      if (typeof reply === 'function') mediaEvidence(candidate, expected).then(reply, () => reply(null));
    }, sandbox, { defineAs: 'lemmaNativeMediaEvidence' });

    Cu.exportFunction((candidate, expected, reply) => {
      if (typeof reply !== 'function') return;
      const node = Cu.unwaiveXrays(candidate);
      const current = () => window.document === document && node?.isConnected && node.ownerDocument?.defaultView?.top === window &&
        (node.currentSrc || node.src) === expected && node.isEncrypted === false && !node.mediaKeys;
      try {
        const uri = Services.io.newURI(expected);
        if (!current() || !uri.schemeIs('https') || uri.userPass) { reply(false); return; }
        const principal = Services.scriptSecurityManager.createContentPrincipal(uri, node.nodePrincipal.originAttributes);
        const classifier = Cc['@mozilla.org/url-classifier/dbservice;1'].getService(Ci.nsIURIClassifier);
        if (!classifier.classify(principal, status => reply(status === Cr.NS_OK && current()))) reply(current());
      } catch { reply(false); }
    }, sandbox, { defineAs: 'lemmaNativeMediaDownloadCheck' });

    // B48 Part D · privileged listener evidence. The answer comes from the event listener service of this very
    // process, so a page cannot supply or forge it. Only click-like listeners of the page's own (not the system's)
    // count, on an element of this top document. The page map bounds the number of questions per map.
    const CLICK_LISTENERS = new Set(['click', 'mousedown', 'mouseup', 'pointerdown', 'pointerup', 'touchstart', 'touchend']);
    Cu.exportFunction(candidate => {
      try {
        if (window.document !== document) return false;
        const node = Cu.unwaiveXrays(candidate);
        if (!node || node.nodeType !== 1 || node.ownerDocument?.defaultView?.top !== window) return false;
        return Services.els.getListenerInfoFor(node).some(info =>
          CLICK_LISTENERS.has(info.type) && !info.inSystemEventGroup && info.listenerObject !== null);
      } catch { return false; }
    }, sandbox, { defineAs: 'lemmaNativeListeners' });

    // Use the current PresShell's visual transform, including the initial zoom
    // on pages without a mobile viewport. Return only widget pixel coordinates.
    Cu.exportFunction((left, top, right, bottom) => {
      if (window.document !== document || ![left, top, right, bottom].every(Number.isFinite)) return null;
      const v = window.visualViewport;
      if (left < 0 || top < 0 || right <= left || bottom <= top || right > v.width || bottom > v.height) return null;
      const project = (x, y, width, height) => {
        const r = window.windowUtils.toTopLevelWidgetRect(x + v.offsetLeft, y + v.offsetTop, width, height);
        return [r.left, r.top, r.right, r.bottom];
      };
      return JSON.stringify({ view: project(0, 0, v.width, v.height), rect: project(left, top, right - left, bottom - top) });
    }, sandbox, { defineAs: 'lemmaNativeWidgetBounds' });

    // Gecko hides the service-worker interface in an expanded add-on
    // principal. Read the browser's native controller in this actor's realm.
    const source = Cu.unwaiveXrays(window);
    Cu.exportFunction(() => {
      try {
        if (Cu.unwaiveXrays(this.contentWindow) !== source || source !== source.top || source.document !== document) {
          return null;
        }
        const script = source.navigator.serviceWorker?.controller?.scriptURL;
        return typeof script === 'string' && script.length > 0 ? script : null;
      } catch {
        return null;
      }
    }, sandbox, { defineAs: 'lemmaNativeWorkerController' });

    this.exportInput(window, document, isolated, sandbox);
    return true;
  }
}
