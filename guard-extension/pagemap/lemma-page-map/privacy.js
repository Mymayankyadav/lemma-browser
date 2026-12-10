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
  // Keep overlapping candidates so nearby numeric fields cannot shift which card digits are masked.
  const cardNumber = /(?<![0-9])(?=((?:[0-9][ -]*){12,18}[0-9](?![0-9])))/g;
  const invisible = /[\p{Cf}\p{Cc}\p{Variation_Selector}\u034f\u115f\u1160\u17b4\u17b5\u2800\u3164\uffa0]/gu;
  const numberGlyph = /\p{N}/u;
  const decimalDigits = /^\p{Nd}+$/u;
  const decimalGlyphs = /\p{Nd}/gu;
  const numericGrouping = /[ \p{Dash}]/gu;
  const numberGroups = /\p{N}[\p{N} \p{Dash}]*/gu;
  const numericSecret = /^\p{N}(?:[\p{N} \p{Dash}]*\p{N})?$/u;

  function plain(value, limit = 8192) {
    // Keep whitespace that separates words. Strip formatting and bidi controls entirely.
    return String(value ?? '').slice(0, limit).replace(/[\t\r\n]/g, ' ')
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

  function credentialLabel(value) {
    const normalized = plain(value).replace(/[_-]/g, ' ');
    const words = normalized.replace(/([A-Z])([A-Z][a-z])/g, '$1 $2').replace(/([a-z\d])([A-Z])/g, '$1 $2');
    return credentialMarker.test(normalized) || credentialMarker.test(words);
  }

  function sensitiveMarker(element) {
    if (['password', 'file'].includes(element.type) || declaredAutocomplete(element).some(token => sensitiveAutocomplete.test(token))) {
      return true;
    }
    const labels = ['id', 'name', 'aria-label', 'placeholder', 'title'].map(key => element.getAttribute(key));
    for (const label of [...(element.labels ?? []), ...referencedLabels(element)]) labels.push(label.textContent);
    return labels.some(credentialLabel);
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
    // The chosen option's visible label is as private as its submitted value.
    for (const option of element.selectedOptions) {
      yield plain(option.value);
      yield plain(option.label);
      yield plain(option.text);
    }
  }

  function* occurrences(text, value) {
    for (let index = text.indexOf(value); index !== -1; index = text.indexOf(value, index + 1)) yield index;
  }

  function asciiDecimal(glyph) {
    const point = glyph.codePointAt(0);
    if (point >= 0x30 && point <= 0x39) return glyph;
    // A contiguous run of Unicode decimal digits consists of one or more ordered zero-to-nine sets.
    let first = point;
    while (decimalDigits.test(String.fromCodePoint(first - 1))) first--;
    return String((point - first) % 10);
  }

  function* foldedNumberGroups(text, keepGrouping) {
    // A generic card match counts digits regardless of their script or value.
    const digitReplacement = keepGrouping ? '0' : asciiDecimal;
    for (const group of text.matchAll(numberGroups)) {
      let folded = '';
      const spans = [];
      let start = group.index;
      for (const glyph of group[0]) {
        const end = start + glyph.length;
        let part = '';
        if (numberGlyph.test(glyph)) {
          const normalized = glyph.normalize('NFKC');
          // A numeric glyph that does not fold to decimals breaks a match.
          part = decimalDigits.test(normalized) ? normalized.replace(decimalGlyphs, digitReplacement) : '\0';
        } else if (keepGrouping) {
          part = glyph === ' ' ? ' ' : '-';
        }
        folded += part;
        const span = [start, end];
        for (let i = 0; i < part.length; i++) spans.push(span);
        start = end;
      }
      yield { folded, spans };
    }
  }

  function* groupedCredentials(text, secrets) {
    if (!numberGlyph.test(text)) return;
    const known = new Set();
    for (const secret of secrets) {
      if (!numericSecret.test(secret)) continue;
      const digits = secret.normalize('NFKC').replace(numericGrouping, '');
      if (decimalDigits.test(digits)) known.add(digits.replace(decimalGlyphs, asciiDecimal));
    }
    if (!known.size) return;
    for (const { folded, spans } of foldedNumberGroups(text, false)) {
      for (const secret of known) {
        for (const index of occurrences(folded, secret)) {
          yield [spans[index][0], spans[index + secret.length - 1][1]];
        }
      }
    }
  }

  function* cardSpans(text) {
    for (const { folded, spans } of foldedNumberGroups(text, true)) {
      for (const match of folded.matchAll(cardNumber)) {
        yield [spans[match.index][0], spans[match.index + match[1].length - 1][1]];
      }
    }
  }

  function clean(value, secrets = [], limit = 160, inputLimit = 8192) {
    const text = plain(value, inputLimit);
    let ends;
    const cover = (start, end) => {
      ends ??= new Uint16Array(text.length);
      ends[start] = Math.max(ends[start], end);
    };
    for (const secret of secrets) {
      if (!secret) continue;
      for (const start of occurrences(text, secret)) cover(start, start + secret.length);
    }
    for (const [start, end] of groupedCredentials(text, secrets)) cover(start, end);
    for (const [start, end] of cardSpans(text)) cover(start, end);
    if (!ends) return text.slice(0, limit);

    // Combine overlaps in the original text before replacing any match.
    let masked = '';
    let cursor = 0;
    for (let start = 0; start < ends.length; start++) {
      let end = ends[start];
      if (end <= start) continue;
      for (let overlap = start + 1; overlap < end; overlap++) end = Math.max(end, ends[overlap]);
      masked += text.slice(cursor, start) + MASK;
      cursor = end;
      start = end - 1;
    }
    return (masked + text.slice(cursor)).slice(0, limit);
  }

  function containsCredential(value, secrets) {
    const text = plain(value);
    for (const secret of secrets) if (secret && text.includes(secret)) return true;
    return !groupedCredentials(text, secrets).next().done || !cardSpans(text).next().done;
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
      // URL only exposes the ASCII hostname; an IDNA label can conceal a credential in its Unicode form.
      if (/(?:^|\.)xn--/.test(url.hostname)) return null;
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

  return { MASK, clean, containsCredential, credentialLabel, plain, declaredAutocomplete, editable, referencedLabels, sensitive, sensitiveMarker, masksText, ownerDocument,
    shadowTree, canInspectShadows, formProperty, formDetails, safeUrl, secretValue, secretValues };
})();
