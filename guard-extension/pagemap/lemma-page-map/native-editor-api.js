// SPDX-License-Identifier: MPL-2.0

const ACTOR = 'LemmaNativeEditor';

this.lemmaNativeEditor = class extends ExtensionAPI {
  getAPI() {
    const extension = this.extension;
    // B48 Part E: a frame is found in this tab's own browsing-context tree by the id the browser gave it (the WebExtension
    // frame id of a sub-frame is its browsing context id). A frame of another tab, a detached one or one without a live
    // window global is not bound. Its actor child checks the same id again from the inside.
    const bindFrame = async (tabId, frameId) => {
      const top = extension.tabManager.get(tabId).browser.browsingContext;
      const find = context => {
        for (const child of context.children) {
          if (child.id === frameId) return child;
          const inner = find(child);
          if (inner) return inner;
        }
        return null;
      };
      const frame = Number.isSafeInteger(frameId) && frameId > 0 ? find(top) : null;
      const window = frame?.top === top ? frame.currentWindowGlobal : null;
      if (!window) return false;
      return window.getActor(ACTOR).sendQuery('Bind', { extension: extension.id, frame: frameId });
    };
    return { lemmaNativeEditor: {
      bind: async (tabId, frameId = 0) => {
        if (!this.registered) {
          // Gecko imports system modules from resource/chrome URIs. This
          // substitution is browser-only and points at our installed package.
          this.resource = 'lemma-editor-' + Services.uuid.generateUUID().toString().slice(1, -1);
          this.resources = Services.io.getProtocolHandler('resource').QueryInterface(Ci.nsISubstitutingProtocolHandler);
          this.resources.setSubstitution(this.resource, extension.rootURI);
          try {
            ChromeUtils.registerWindowActor(ACTOR, {
              matches: ['http://*/*', 'https://*/*'],
              // B48 Part E: the actor exists in every frame, but a frame's child binds only on its own parent's
              // request, named by frame id, and then exports the two input gates only.
              allFrames: true,
              child: { esModuleURI: `resource://${this.resource}/native-editor-child.sys.mjs` },
            });
          } catch (error) {
            this.resources.setSubstitution(this.resource, null);
            throw error;
          }
          this.registered = true;
          extension.callOnClose(this);
        }
        if (frameId !== 0) return bindFrame(tabId, frameId);
        const window = extension.tabManager.get(tabId).browser.browsingContext.currentWindowGlobal;
        if (!window) return false;
        return window.getActor(ACTOR).sendQuery('Bind', extension.id);
      },
    } };
  }

  close() {
    try {
      ChromeUtils.unregisterWindowActor(ACTOR);
    } finally {
      this.resources.setSubstitution(this.resource, null);
    }
  }
};
