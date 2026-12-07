// SPDX-License-Identifier: MPL-2.0

// Hold the real settings reply while the synthetic results record their first frames.
const firstFrames = new Promise(resolve => {
  function sampled() {
    if (document.documentElement?.hasAttribute('data-fixture-sampled')) {
      observer.disconnect();
      resolve();
    }
  }
  const observer = new MutationObserver(sampled);
  observer.observe(document, { subtree: true, childList: true, attributes: true, attributeFilter: ['data-fixture-sampled'] });
  sampled();
});

lemmaWatchView.start(
  () => new URL('https://www.amazon.in/s?k=fixture'),
  () => browser.runtime.connectNative('lemma.watch_view'),
  () => Promise.all([browser.runtime.sendMessage('watch-saved-filters'), firstFrames]).then(([filters]) => filters),
  acquireWatchLease,
);
