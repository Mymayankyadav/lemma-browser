// SPDX-License-Identifier: MPL-2.0

const pagePrivacy = (() => {
  const MASK = '••••';
  const getOwnerDocument = Object.getOwnPropertyDescriptor(Node.prototype, 'ownerDocument').get;
  const getShadowRoot = Object.getOwnPropertyDescriptor(Element.prototype, 'openOrClosedShadowRoot')?.get;

  function ownerDocument(node) {
    return getOwnerDocument.call(node);
  }

  function shadowTree(element) {
    if (getShadowRoot) return getShadowRoot.call(element);
    return (typeof browser === 'undefined' ? null : browser.dom?.openOrClosedShadowRoot?.(element)) ?? element.shadowRoot;
  }

  function canInspectShadows() {
    return Boolean(getShadowRoot || typeof browser !== 'undefined' && browser.dom?.openOrClosedShadowRoot);
  }
  const sensitiveAutocomplete = /^(?:username|email|current-password|new-password|one-time-code|cc-[a-z-]+|transaction-amount)$/;
  const autocompleteFields = /^(?:on|off|name|honorific-(?:prefix|suffix)|(?:given|additional|family)-name|nickname|organization(?:-title)?|street-address|address-line[1-3]|address-level[1-4]|country(?:-name)?|postal-code|language|bday(?:-day|-month|-year)?|sex|url|photo|tel(?:-[a-z-]+)?|email|impp|webauthn|shipping|billing|home|work|mobile|fax|pager)$/;
  const credentialMarker = /(?:^|[^a-z0-9])(?:pass(?:word|phrase|code|key)|passwd|otp|pin|cv[cvn]|cvc|cid|pan|(?:one.?time|verification|2fa|mfa|security|access|auth(?:entication)?|confirmation)\s*(?:code|number|token|pin)|(?:cc|credit|debit|payment|card)\s*(?:num(?:ber)?|no|expiry|expiration|code|holder|cvc|cvv|month|year)|(?:credit\s*card|debit\s*card|user\s*name|login|secret|csrf|xsrf|nonce|authenticity|api\s*key|private\s*key|token|upi\s*(?:id|pin)))(?:$|[^a-z0-9])/i;
  const cardNumber = /(?:^|(?<=[^\d]))(?:\d[ -]?){12,18}\d(?![ -]?\d)/g;
  const invisible = /[\p{Cf}\p{Cc}\u034f\u115f\u1160\u17b4\u17b5\u180b-\u180d\u2800\u3164\ufe00-\ufe0f\uffa0]/gu;

  function plain(value) {
    // Keep whitespace that separates words. Strip formatting and bidi controls entirely.
    return String(value ?? '').slice(0, 8192).replace(/[\t\r\n]/g, ' ')
      .replace(invisible, '').replace(/\s+/gu, ' ').trim();
  }

  function declaredAutocomplete(element) {
    return plain(element.getAttribute('autocomplete')).toLowerCase().split(' ')
      .filter((token, index) => autocompleteFields.test(token) || sensitiveAutocomplete.test(token) ||
        index === 0 && /^section-[a-z0-9][a-z0-9_-]{0,39}$/.test(token));
  }

  function editable(element) {
    return element.matches('textarea, select, [role="textbox"], [role="searchbox"]') ||
      element.isContentEditable ||
      (element.localName === 'input' && !['button', 'checkbox', 'hidden', 'image', 'radio', 'reset', 'submit'].includes(element.type));
  }

  function referencedLabels(element) {
    const root = element.getRootNode();
    return plain(element.getAttribute('aria-labelledby')).split(' ').slice(0, 16)
      .map(id => root.getElementById?.(id)).filter(Boolean);
  }

  function sensitiveMarker(element) {
    if (['password', 'file'].includes(element.type) || declaredAutocomplete(element).some(token => sensitiveAutocomplete.test(token))) {
      return true;
    }
    const labels = ['id', 'name', 'aria-label', 'placeholder', 'title'].map(key => element.getAttribute(key));
    for (const label of [...(element.labels ?? []), ...referencedLabels(element)]) labels.push(label.textContent);
    return labels.some(label => {
      const normalized = plain(label).replace(/[_-]/g, ' ');
      const words = normalized.replace(/([A-Z])([A-Z][a-z])/g, '$1 $2').replace(/([a-z\d])([A-Z])/g, '$1 $2');
      return credentialMarker.test(normalized) || credentialMarker.test(words);
    });
  }

  function sensitive(element) {
    if (!editable(element)) return false;
    return sensitiveMarker(element) || masksText(ownerDocument(element).defaultView?.getComputedStyle(element));
  }

  function masksText(style) {
    return Boolean(style?.webkitTextSecurity && style.webkitTextSecurity !== 'none');
  }

  function secretValue(element) {
    if (element.type === 'file') return '';
    return plain('value' in element ? element.value : element.textContent);
  }

  function* secretValues(element) {
    if (element.localName !== 'select') {
      yield secretValue(element);
      return;
    }
    for (const option of element.selectedOptions) yield plain(option.value);
  }

  function clean(value, secrets = [], limit = 160) {
    let text = plain(value);
    for (const secret of secrets) text = text.replaceAll(secret, MASK);
    return text.replace(cardNumber, MASK).slice(0, limit);
  }

  function containsCredential(value, secrets) {
    const text = plain(value);
    for (const secret of secrets) if (text.includes(secret)) return true;
    return text.search(cardNumber) !== -1;
  }

  function formProperty(form, key) {
    // An input named "action", "method", or "elements" can shadow a form's DOM properties.
    const native = ownerDocument(form).defaultView.HTMLFormElement.prototype;
    return Object.getOwnPropertyDescriptor(native, key).get.call(form);
  }

  function formDetails(form, submitter) {
    return {
      action: submitter?.hasAttribute('formaction') ? submitter.formAction : formProperty(form, 'action'),
      method: submitter?.hasAttribute('formmethod') ? submitter.formMethod : formProperty(form, 'method'),
      encoding: submitter?.hasAttribute('formenctype') ? submitter.formEnctype : formProperty(form, 'enctype'),
    };
  }

  function safeUrl(value, base, secrets) {
    try {
      const url = base ? new URL(value, base) : new URL(value);
      if (!['https:', 'http:'].includes(url.protocol) || url.username || url.password) return null;
      const locator = url.origin + url.pathname;
      let candidate = locator;
      for (let decode = 0; decode < 4; decode++) {
        const normalized = plain(candidate);
        if (clean(normalized, secrets, 8192) !== normalized) return null;
        if (!candidate.includes('%')) return locator.slice(0, 240);
        candidate = decodeURIComponent(candidate);
      }
      return null;
    } catch {
      return null;
    }
  }

  return { MASK, clean, containsCredential, plain, declaredAutocomplete, editable, referencedLabels, sensitive, sensitiveMarker, masksText, ownerDocument,
    shadowTree, canInspectShadows, formProperty, formDetails, safeUrl, secretValue, secretValues };
})();
