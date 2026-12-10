// SPDX-License-Identifier: MPL-2.0
"use strict";

const ROLLOUT_REGION = "doh-rollout.home-region";
const ACTIVE_ROLLOUT_PREFS = [
  "doh-rollout.disable-heuristics", "doh-rollout.doneFirstRun", "doh-rollout.mode",
  "doh-rollout.self-enabled", "doh-rollout.skipHeuristicsCheck", "doh-rollout.uri",
];

async function prepareRolloutRegion() {
  if (Services.prefs.getStringPref(ROLLOUT_REGION, "")) return;
  const { Region } = ChromeUtils.importESModule("resource://gre/modules/Region.sys.mjs");
  await Region.init().catch(() => {});
  if (!Services.prefs.getStringPref(ROLLOUT_REGION, "")) {
    // Gecko 145's DoHConfig waits for a region event even when the lookup yields no region.
    // Unknown selects Gecko's global config and lets a later detected region take precedence.
    Services.prefs.getDefaultBranch("").setStringPref(ROLLOUT_REGION, Region.current || Region.home || "ZZ");
  }
}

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
          if (automatic) await prepareRolloutRegion();
          if (DoHController._asyncShutdownBlocker) {
            await DoHController.resetPromise;
            await DoHController._uninit();
            delete DoHController._asyncShutdownBlocker;
          }
          for (const name of ACTIVE_ROLLOUT_PREFS) Services.prefs.clearUserPref(name);
          if (automatic) await DoHController.init();
          applied = automatic;
        });
        return operation;
      },
    } };
  }
};
