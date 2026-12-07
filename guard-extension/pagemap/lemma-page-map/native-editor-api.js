// SPDX-License-Identifier: MPL-2.0

const ACTOR = 'LemmaNativeEditor';

this.lemmaNativeEditor = class extends ExtensionAPI {
  getAPI() {
    const extension = this.extension;
    return { lemmaNativeEditor: {
      bind: async tabId => {
        if (!this.registered) {
          // Gecko imports system modules from resource/chrome URIs. This
          // substitution is browser-only and points at our installed package.
          this.resource = 'lemma-editor-' + Services.uuid.generateUUID().toString().slice(1, -1);
          this.resources = Services.io.getProtocolHandler('resource').QueryInterface(Ci.nsISubstitutingProtocolHandler);
          this.resources.setSubstitution(this.resource, extension.rootURI);
          try {
            ChromeUtils.registerWindowActor(ACTOR, {
              matches: ['http://*/*', 'https://*/*'],
              child: { esModuleURI: `resource://${this.resource}/native-editor-child.sys.mjs` },
            });
          } catch (error) {
            this.resources.setSubstitution(this.resource, null);
            throw error;
          }
          this.registered = true;
          extension.callOnClose(this);
        }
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
