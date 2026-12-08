// SPDX-License-Identifier: MPL-2.0
"use strict";

// The pinned Android startup initializes this controller only on first foreground.
// Settings must also own its lifecycle when the owner enables Automatic later.
this.lemmaRuntimePolicy = class extends ExtensionAPI {
  getAPI() {
    const { DoHController } = ChromeUtils.importESModule(
      "moz-src:///toolkit/components/doh/DoHController.sys.mjs"
    );
    let applied;
    let operation = Promise.resolve();
    return { lemmaRuntimePolicy: {
      synchronizeDoh(automatic) {
        operation = operation.catch(() => {}).then(async () => {
          if (applied === automatic) return;
          if (automatic) {
            if (DoHController._asyncShutdownBlocker) {
              await DoHController.reset();
            } else {
              await DoHController.cleanupPrefs();
              await DoHController.init();
            }
          } else {
            if (DoHController._asyncShutdownBlocker) {
              await DoHController._uninit();
              delete DoHController._asyncShutdownBlocker;
            }
            await DoHController.cleanupPrefs();
          }
          applied = automatic;
        });
        return operation;
      },
    } };
  }
};
