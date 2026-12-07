// SPDX-License-Identifier: MPL-2.0
lemmaWatchView.start(
  () => new URL(location.href),
  () => browser.runtime.connectNative('lemma.watch_view'),
  () => browser.runtime.sendMessage('watch-saved-filters'),
  acquireWatchLease,
);
