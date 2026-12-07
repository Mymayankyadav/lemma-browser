// SPDX-License-Identifier: MPL-2.0

this.lemmaWorkerRequest = class extends ExtensionAPI {
  getAPI(context) {
    const extension = this.extension;
    return { lemmaWorkerRequest: {
      contentType: async requestId => {
        try {
          const id = Number(requestId);
          if (!Number.isSafeInteger(id) || id < 0 || String(id) !== requestId) return null;
          const background = context.xulBrowser;
          const channel = background.ownerGlobal.ChannelWrapper.getRegisteredChannel(id, extension.policy,
            background.frameLoader.remoteTab);
          const headers = channel?.getRequestHeaders().filter(header => header.name.toLowerCase() === 'content-type');
          return headers?.length === 1 ? headers[0].value.split(';')[0].trim().toLowerCase() : null;
        } catch { return null; }
      },
      prove: async (requestId, tabId, page, controller) => {
        try {
          // WebRequest registers this exact channel with our add-on's policy before dispatching its event.
          const background = context.xulBrowser;
          const channel = background.ownerGlobal.ChannelWrapper.getRegisteredChannel(Number(requestId), extension.policy,
            background.frameLoader.remoteTab);
          const browser = extension.tabManager.get(tabId).browser;
          const document = browser.browsingContext.currentWindowGlobal;
          if (!channel || channel.browserElement || channel.type !== 'xmlhttprequest' ||
              !(channel.channel.loadFlags & Ci.nsIChannel.LOAD_BYPASS_SERVICE_WORKER) ||
              !document || document.documentURI.spec !== page) return false;

          // The private GeckoView context is unique to the Drive seat. A matching host or
          // a page-supplied referrer cannot attest to the worker's browser storage partition.
          const principal = document.documentPrincipal;
          const storage = document.documentStoragePrincipal;
          const partition = principal.originAttributes;
          const source = channel.loadInfo?.triggeringPrincipal;
          if (!source || !partition.geckoViewSessionContextId || !partition.privateBrowsingId ||
              !(source.equals(principal) || source.equals(storage))) return false;

          const workers = Cc['@mozilla.org/serviceworkers/manager;1'].getService(Ci.nsIServiceWorkerManager);
          const scope = workers.getScopeForUrl(storage, page);
          const registration = workers.getRegistrationByPrincipal(storage, scope);
          return registration?.unregistered === false && registration.principal.equals(storage) &&
            registration.activeWorker?.scriptSpec === controller;
        } catch {
          return false;
        }
      },
    } };
  }
};
