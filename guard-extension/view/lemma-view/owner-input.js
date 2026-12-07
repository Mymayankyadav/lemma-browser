// SPDX-License-Identifier: MPL-2.0
(() => {
  function ownerInput(event) {
    if (!event.isTrusted) return;
    try {
      void browser.runtime.sendNativeMessage('lemma.watch_input', { type: 'owner-input' }).catch(() => {});
    } catch { /* An unattached tab has no Watch session to pause. */ }
  }
  document.addEventListener('pointerdown', ownerInput, true);
  document.addEventListener('keydown', ownerInput, true);
})();
