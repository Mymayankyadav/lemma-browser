// SPDX-License-Identifier: MPL-2.0

const { ExtensionProcessScript } = ChromeUtils.importESModule('resource://gre/modules/ExtensionProcessScript.sys.mjs');
const EXTENSION_ID = 'page-map@lemma.invalid';
const SYSTEM_CAPTURE = { capture: true, mozSystemGroup: true, passive: false };
const EDIT_EVENTS = ['beforeinput', 'textInput'];

export class LemmaNativeEditorChild extends JSWindowActorChild {
  receiveMessage({ name, data }) {
    if (name !== 'Bind' || data !== EXTENSION_ID) return false;
    const extension = ExtensionProcessScript.getExtensionChild(EXTENSION_ID);
    const window = this.contentWindow;
    if (!extension || !window || window !== window.top) return false;
    const document = window.document;
    const isolated = doc => Cu.waiveXrays(extension.getContext(doc.defaultView).sandbox);
    const sandbox = isolated(document);
    if (Object.hasOwn(sandbox, 'lemmaNativeEditor')) return typeof sandbox.lemmaNativeEditor === 'function';

    Cu.exportFunction((route, expected, nonce, text, usable) => {
      try {
        const nodes = Array.from(route, node => Cu.unwaiveXrays(node));
        const docs = Array.from(expected, doc => Cu.unwaiveXrays(doc));
        const node = nodes.at(-1);
        const owner = docs.at(-1);
        if (!node || !owner || docs.length !== nodes.length || docs[0] !== document) return 'sensitive';
        const root = owner.defaultView?.windowRoot;
        if (!root) return 'sensitive';
        const ownsRoute = () => nodes.every((item, index) => {
          const doc = docs[index];
          return item.ownerDocument === doc && item.getRootNode({ composed: true }) === doc &&
            doc.defaultView?.document === doc && (index === nodes.length - 1 || item.contentDocument === docs[index + 1]);
        });
        const live = () => {
          try {
            return ownsRoute() && nodes.every((item, index) => {
              const attest = Object.getOwnPropertyDescriptor(isolated(docs[index]), 'lemmaAttestEditorCapture')?.value;
              return attest?.(item, nonce) === nonce;
            }) && ownsRoute();
          } catch {
            return false;
          }
        };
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
