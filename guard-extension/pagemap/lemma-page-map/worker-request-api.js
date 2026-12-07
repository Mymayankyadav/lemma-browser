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
        let failure = 'proof-channel';
        try {
          // WebRequest registers this exact channel with our add-on's policy before dispatching its event.
          const background = context.xulBrowser;
          const channel = background.ownerGlobal.ChannelWrapper.getRegisteredChannel(Number(requestId), extension.policy,
            background.frameLoader.remoteTab);
          if (!channel) return failure;
          failure = 'proof-channel-context';
          if (channel.browserElement || channel.type !== 'xmlhttprequest') return failure;
          failure = 'proof-worker-flag';
          if (!(channel.channel.loadFlags & Ci.nsIChannel.LOAD_BYPASS_SERVICE_WORKER)) return failure;

          failure = 'proof-document';
          const browser = extension.tabManager.get(tabId).browser;
          const document = browser.browsingContext.currentWindowGlobal;
          if (document?.documentURI?.spec !== page) return failure;

          // The private GeckoView context is unique to the Drive seat. A matching host or
          // a page-supplied referrer cannot attest to the worker's browser storage partition.
          failure = 'proof-private-partition';
          const principal = document.documentPrincipal;
          const storage = document.documentStoragePrincipal;
          const partition = principal.originAttributes;
          if (!partition.geckoViewSessionContextId || !partition.privateBrowsingId) return failure;
          failure = 'proof-principal';
          const source = channel.loadInfo?.triggeringPrincipal;
          if (!source || !(source.equals(principal) || source.equals(storage))) return failure;

          failure = 'proof-scope';
          const workers = Cc['@mozilla.org/serviceworkers/manager;1'].getService(Ci.nsIServiceWorkerManager);
          const scope = workers.getScopeForUrl(storage, page);
          if (!scope) return failure;
          failure = 'proof-registration';
          const registration = workers.getRegistrationByPrincipal(storage, scope);
          if (registration?.unregistered !== false || !registration.principal.equals(storage)) return failure;
          failure = 'proof-controller';
          return registration.activeWorker?.scriptSpec === controller ? 'proof-proved' : failure;
        } catch {
          return failure;
        }
      },
    } };
  }
};
