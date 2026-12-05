// SPDX-License-Identifier: MPL-2.0
import { installGuard } from './guard.mjs';

installGuard(browser);

browser.runtime.onMessage.addListener((message, sender) => {
  if (message?.type === 'lemma-payment-tab' && Number.isInteger(sender.tab?.id)) {
    return Promise.resolve(sender.tab.id);
  }
});
