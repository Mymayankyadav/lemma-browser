// SPDX-License-Identifier: MPL-2.0

// Runs in B12's isolated world. Field values never leave that world through its map.
const lemmaFillFields = (() => {
  const sensitive = pagePrivacy.sensitive;
  const protectedFields = new Map();
  const echoSources = new Map();
  let detectionEnabled = false;
  let revision = 0;
  const codeLabel = /(?:\botp\b|\bcode\b|\bone[\s-]*time\b|ओ\s*टी\s*पी|कोड|एक[\s-]*बार)/iu;
  const otherCode = /(?:\b(?:postal|zip|country|area|coupon|discount|promo|product|referral|card|cvv|cvc|upi|pin)\b|पिन|पिनकोड|डाक)/iu;
  const codeTypes = new Set(['text', 'tel', 'number', 'password']);

  function words(node) {
    const attributes = ['name', 'id', 'aria-label', 'placeholder', 'title'];
    const labels = [...(node.labels ?? []), ...pagePrivacy.referencedLabels(node)];
    return [...attributes.map(key => node.getAttribute(key)), ...labels.map(label => label.textContent)]
      .map(label => pagePrivacy.plain(label).replace(/([a-z\d])([A-Z])/g, '$1 $2').replace(/[_-]/g, ' ')).join(' ');
  }

  function numeric(node) {
    return ['number', 'tel'].includes(node.type) || ['numeric', 'decimal', 'tel'].includes(node.inputMode) ||
      /^(?:\^)?(?:\\d|\[0-9\])(?:[+*?]|\{\d+(?:,\d*)?\})?(?:\$)?$/.test(node.pattern);
  }

  function declaresCode(node) {
    return pagePrivacy.declaredAutocomplete(node).includes('one-time-code');
  }

  function splitBox(node) {
    return node?.localName === 'input' && codeTypes.has(node.type) && node.maxLength === 1 &&
      !otherCode.test(words(node)) &&
      !pagePrivacy.declaredAutocomplete(node).some(token => token.startsWith('cc-') || token.endsWith('-password'));
  }

  function boxWithin(element) {
    if (!element || !element.matches('input,label,div,span')) return null;
    const pending = [element];
    let box = null;
    let inspected = 0;
    while (pending.length) {
      const child = pending.pop();
      if (child.matches('input,select,textarea,button,[contenteditable]')) {
        if (box || !splitBox(child)) return null;
        box = child;
      }
      if (++inspected + pending.length + child.childElementCount > 16) return null;
      pending.push(...child.children);
    }
    return box;
  }

  function siblingsInForm(node, item) {
    const inForm = element => {
      const box = boxWithin(element);
      return box?.form === node.form ? box : null;
    };
    let first = item;
    let inspected = 1;
    while (inForm(first.previousElementSibling)) {
      if (++inspected > 8) return null;
      first = first.previousElementSibling;
    }
    const siblings = [];
    for (let sibling = first, box; (box = inForm(sibling)); sibling = sibling.nextElementSibling) {
      siblings.push(box);
      if (siblings.length > 8) return null;
    }
    if (siblings.length < 4) return null;
    const container = item.parentElement;
    const legend = container?.localName === 'fieldset' ? container.querySelector(':scope > legend')?.textContent : '';
    const label = container ? words(container) + ' ' + pagePrivacy.plain(legend) : '';
    if (otherCode.test(label)) return null;
    const hasCodeLabel = codeLabel.test(label) || siblings.some(box => declaresCode(box) || codeLabel.test(words(box)));
    return hasCodeLabel || siblings.every(numeric) ? { nodes: siblings, label } : null;
  }

  function group(node) {
    if (!splitBox(node)) return null;
    let item = node;
    for (let depth = 0; depth <= 2 && boxWithin(item) === node; depth++, item = item.parentElement) {
      const siblings = siblingsInForm(node, item);
      if (siblings) return siblings;
    }
    return null;
  }

  function find(node) {
    if (node.localName !== 'input') return null;
    const tokens = pagePrivacy.declaredAutocomplete(node);
    if (tokens.some(token => token.startsWith('cc-'))) return null;
    const siblings = group(node);
    if (siblings) return { kind: 'code', ...siblings };
    if (codeTypes.has(node.type) && declaresCode(node)) return { kind: 'code', nodes: [node] };
    if (tokens.includes('current-password') || tokens.includes('new-password')) {
      return { kind: 'password', nodes: [node] };
    }
    const label = words(node);
    if (codeTypes.has(node.type) && numeric(node) && codeLabel.test(label) && !otherCode.test(label) && node.maxLength !== 1) {
      return { kind: 'code', nodes: [node] };
    }
    if (node.type === 'password') return { kind: 'password', nodes: [node] };
    return null;
  }

  // Keep an isolated, document-local equality proof. Map, screenshot and request reads
  // fail closed if the original field no longer supplies the value B12 needs to mask.
  const modulus = (1n << 127n) - 1n;
  const seed = crypto.getRandomValues(new Uint32Array(4));
  const key = 2n + seed.reduce((acc, word) => (acc << 32n) | BigInt(word), 0n) % (modulus - 2n);
  function fingerprint(value) {
    if (!value || value.length > 8192 || !pagePrivacy.plain(value)) return null;
    let proof = BigInt(value.length);
    for (let index = 0; index < value.length; index++) {
      proof = (proof * key + BigInt(value.charCodeAt(index) + 1)) % modulus;
    }
    return proof;
  }

  function inDocument(node) {
    if (!node.isConnected) return false;
    for (let owner = pagePrivacy.ownerDocument(node); owner !== document;) {
      const frame = owner.defaultView?.frameElement;
      if (!frame?.isConnected || frame.contentDocument !== owner) return false;
      owner = pagePrivacy.ownerDocument(frame);
    }
    return true;
  }

  function hasProof() {
    for (const [node, { proof }] of protectedFields) {
      if (!inDocument(node) || proof === null || fingerprint(node.value) !== proof) return false;
    }
    return true;
  }

  function redactionState() {
    if (!hasProof()) return null;
    // The page still owns the value. Publication reads it only for this redaction pass.
    const values = new Set();
    const groups = new Set();
    for (const [node, field] of protectedFields) {
      values.add(pagePrivacy.secretValue(node));
      if (field.group) groups.add(field.group);
    }
    for (const group of groups) {
      values.add(group.filter(node => protectedFields.has(node)).map(pagePrivacy.secretValue).join(''));
    }
    const approved = [...values];
    for (const [node, proofs] of echoSources) {
      if (!inDocument(node) || proofs.has(null)) return null;
      const current = new Set();
      for (const value of pagePrivacy.secretValues(node)) {
        const proof = fingerprint(value);
        if (proofs.has(proof)) {
          current.add(proof);
          values.add(value);
        }
      }
      if (current.size !== proofs.size) return null;
    }
    return { approved, values, revision };
  }

  function isTransientSecret(node, value, state) {
    if (state.values.has(value)) return true;
    if (!state.approved.length || !pagePrivacy.containsCredential(value, state.approved)) return false;
    state.values.add(value);
    const proofs = echoSources.get(node) ?? new Set();
    const proof = fingerprint(value);
    if (!proofs.has(proof)) state.revision = ++revision;
    proofs.add(proof);
    echoSources.set(node, proofs);
    return true;
  }

  pagePrivacy.sensitive = node => sensitive(node) || protectedFields.has(node) || detectionEnabled && Boolean(find(node));

  return {
    find, words, hasProof, redactionState, isTransientSecret,
    enableDetection() { detectionEnabled = true; },
    startWrite(node, group) {
      const previous = protectedFields.get(node)?.proof ?? null;
      protectedFields.set(node, { proof: null, group });
      revision++;
      return previous;
    },
    matchesPrefix(value, length, proof) {
      return value.length === length && fingerprint(value) === proof;
    },
    finishWrite(node) {
      protectedFields.get(node).proof = fingerprint(node.value);
    },
  };
})();
