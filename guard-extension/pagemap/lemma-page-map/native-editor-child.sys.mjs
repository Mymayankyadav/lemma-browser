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
  }

  receiveMessage({ name, data }) {
    if (name !== 'Bind' || data !== EXTENSION_ID) return false;
    const extension = ExtensionProcessScript.getExtensionChild(EXTENSION_ID);
    const window = this.contentWindow;
    if (!extension || !window || window !== window.top) return false;
    const document = window.document;
    const isolated = doc => Cu.waiveXrays(extension.getContext(doc.defaultView).sandbox);
    const sandbox = isolated(document);
    if (Object.hasOwn(sandbox, 'lemmaNativeEditor')) {
      return typeof sandbox.lemmaNativeEditor === 'function' && typeof sandbox.lemmaNativeInputFence === 'function' &&
        typeof sandbox.lemmaNativeWorkerController === 'function';
    }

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
            if (event.type !== 'contextmenu' && event.originalTarget?.ownerDocument === path.owner &&
                usable(event.type) === true && live()) return;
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
    return true;
  }
}
