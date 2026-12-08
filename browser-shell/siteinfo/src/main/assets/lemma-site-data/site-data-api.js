// SPDX-License-Identifier: MPL-2.0
"use strict";

this.lemmaSiteData = class extends ExtensionAPI {
  getAPI() {
    return {
      lemmaSiteData: {
        async usage(origin, contextId, privateMode) {
          const url = Services.io.newURI(origin);
          if ((!url.schemeIs("http") && !url.schemeIs("https")) ||
              url.userPass || url.pathQueryRef !== "/" ||
              (contextId && !/^gvctx(?:empty|[a-f0-9]+)$/.test(contextId))) {
            return {};
          }
          const attributes = { privateBrowsingId: privateMode ? 1 : 0 };
          if (contextId) attributes.geckoViewSessionContextId = contextId;
          const principal = Services.scriptSecurityManager.createContentPrincipal(url, attributes);
          const host = url.asciiHost;
          let cookies;
          try {
            cookies = Services.cookies.getCookiesFromHost(host, attributes, false)
              .filter(cookie => cookie.rawHost === host)
              .length;
          } catch {
            cookies = null;
          }
          // Gecko's quota total is for this principal, including IndexedDB, Cache API and filesystem data.
          // It is separate from the cookie count and the network cache.
          const bytes = await new Promise(resolve => {
            Services.qms.getUsageForPrincipal(principal, request => {
              try {
                resolve(Components.isSuccessCode(request.resultCode)
                  ? request.result.QueryInterface(Ci.nsIQuotaOriginUsageResult).usage
                  : null);
              } catch {
                resolve(null);
              }
            });
          }).catch(() => null);
          return { bytes, cookies };
        },
      },
    };
  }
};
