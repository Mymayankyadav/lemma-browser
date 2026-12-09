// SPDX-License-Identifier: MPL-2.0
(() => {
  const NATIVE_APP = 'lemma_reader';
  const EXCLUDED = 'script, style, noscript, template, input, textarea, select, iframe, form, ' +
    '[hidden], [inert], [aria-hidden=true], [contenteditable=true]';
  const CHROME = 'nav, header, footer, aside, [role=navigation], [role=banner], [role=contentinfo]';
  const MAX_TEXT_NODES = 6000;
  const send = message => browser.runtime.sendNativeMessage(NATIVE_APP, message);

  function visible(node, publicPage) {
    for (let element = node; element; element = element.parentElement) {
      if (element.matches(EXCLUDED) || (publicPage && element.matches(CHROME))) return false;
      const style = getComputedStyle(element);
      if (style.display === 'none' || style.visibility !== 'visible' || Number(style.opacity) === 0) return false;
    }
    return true;
  }

  function text(root, limit, publicPage = false) {
    const reader = document.createTreeWalker(root, NodeFilter.SHOW_TEXT);
    const words = [];
    let remaining = limit;
    for (let count = 0; count < MAX_TEXT_NODES && remaining > 0; count += 1) {
      const node = reader.nextNode();
      if (!node) break;
      if (!visible(node.parentElement, publicPage)) continue;
      const value = node.data.slice(0, limit * 2)
        .replace(/[\u0000-\u001f\u007f\u200b-\u200f\u202a-\u202e\u2066-\u2069\ufeff]/g, ' ')
        .replace(/\s+/g, ' ').trim().slice(0, remaining);
      if (value) {
        words.push(value);
        remaining -= value.length + 1;
      }
    }
    return words.join(' ');
  }

  function link(element) {
    const href = element.getAttribute('href');
    if (!element.matches('a[href]') || element.hasAttribute('download') || !href) return null;
    try {
      // Page-supplied <base> has no effect on either extraction or navigation.
      const url = new URL(href, location.href);
      if (url.origin === location.origin && url.protocol === 'https:' && !url.hash &&
          !url.username && !url.password && url.href.length <= 2048) return url.href;
    } catch {
      // Malformed links are excluded from the result.
    }
    return null;
  }

  function waitFor(selector, timeoutMs) {
    const ready = () => (!selector || document.querySelector(selector)) && document.readyState !== 'loading';
    if (ready()) return Promise.resolve(true);
    return new Promise(resolve => {
      const check = () => { if (ready()) finish(true); };
      const observer = new MutationObserver(check);
      const timer = setTimeout(() => finish(false), timeoutMs);
      function finish(ready) {
        observer.disconnect();
        document.removeEventListener('DOMContentLoaded', check);
        clearTimeout(timer);
        resolve(ready);
      }
      observer.observe(document, { childList: true, subtree: true, attributes: true });
      document.addEventListener('DOMContentLoaded', check);
    });
  }

  // Only role, name and form metadata go to the native BF4 classifier. Field values stay in the DOM.
  function reviewElements() {
    const result = [];
    const selector = 'input[type=password], input[autocomplete], form[action], iframe, ' +
      'h1, h2, h3, h4, h5, h6, [role=heading], button, [role=button], a[href]';
    for (const element of document.querySelectorAll(selector)) {
      if (result.length >= 128) break;
      const type = element.matches('input') ? element.type : '';
      const role = element.matches('input') ? 'textbox' :
        element.matches('iframe') ? 'frame' :
        element.matches('h1, h2, h3, h4, h5, h6, [role=heading]') ? 'heading' :
        element.matches('a') ? 'link' : element.matches('form') ? 'form' : 'button';
      const name = role === 'textbox' || role === 'form' ? '' :
        (element.getAttribute('aria-label') || text(element, 240)).slice(0, 240);
      const metadata = {
        role, name, type, autocomplete: (element.getAttribute('autocomplete') || '').slice(0, 100),
      };
      if (role === 'form') {
        try {
          const target = new URL(element.getAttribute('action'), location.href);
          if (target.protocol === 'https:' && !target.username && !target.password) {
            metadata.formAction = (target.origin + target.pathname).slice(0, 2048);
          }
        } catch {
          // A malformed destination contributes no evidence.
        }
      }
      result.push(metadata);
    }
    return result;
  }

  function provenanceUrl(value) {
    if (!value || value.length > 2048) return null;
    try {
      const url = new URL(value, location.href);
      return url.protocol === 'https:' && !url.username && !url.password && !url.port && !url.hash &&
        url.href.length <= 2048 ? url : null;
    } catch { return null; }
  }

  const resultsSelectors = {
    GOOGLE_LENS: '#search .g, #search [data-hveid], [role=main] a[href], main article, [data-item-id]',
    BING: 'a.iusc, .imgpt, .vsResult, .vsi-card',
    TINEYE: '.match, .match-container, .match-result, [class*=match-row]',
    YANDEX: '.CbirSites-Item, [class*=CbirSites-ItemTitle], [class*=Sites-Item]',
  };

  function matchLink(anchor, engine) {
    if (!anchor || anchor.hasAttribute('download') || !visible(anchor, false)) return null;
    let url = provenanceUrl(anchor.getAttribute('href'));
    if (engine === 'GOOGLE_LENS' && url?.hostname === 'www.google.com' && url.pathname === '/url') {
      url = provenanceUrl(url.searchParams.get('q') || url.searchParams.get('url'));
    }
    return url && url.origin !== location.origin && url.hostname !== 'www.google.com' ? url.href : null;
  }

  function provenanceMatches(engine, image) {
    const selector = Object.hasOwn(resultsSelectors, engine) ? resultsSelectors[engine] : null;
    if (!selector) return { provenance: { matches: [] } };
    const matches = [];
    const seen = new Set();
    const rows = document.querySelectorAll(selector);
    for (let index = 0; index < Math.min(rows.length, 160) && matches.length < 8; index += 1) {
      const row = rows[index];
      if (!visible(row, false)) continue;
      const anchor = row.matches('a[href]') ? row : Array.from(row.querySelectorAll('a[href]'))
        .slice(0, 12).find(node => matchLink(node, engine));
      let page = matchLink(anchor, engine);
      const asset = row.querySelector('a.image-link, a.match-image, a[rel~=enclosure]');
      const preview = row.querySelector('img');
      let matchedImage = provenanceUrl(asset?.getAttribute('href') || preview?.getAttribute('data-src') ||
        preview?.getAttribute('src'))?.href;
      if (engine === 'BING') {
        const metadata = (anchor || row).getAttribute('m');
        if (metadata && metadata.length <= 8192) {
          try {
            const item = JSON.parse(metadata);
            page = provenanceUrl(item.purl)?.href || page;
            matchedImage = provenanceUrl(item.murl)?.href || matchedImage;
          } catch { /* Unparseable metadata cannot establish an image match. */ }
        }
      }
      if (!page || seen.has(page)) continue;
      seen.add(page);
      const date = row.querySelector('time[datetime], .crawl-date, [class*=crawl-date]');
      const section = row.closest('section, [role=region]');
      const heading = section?.querySelector('h2, h3');
      const exactLensMatch = engine === 'GOOGLE_LENS' && matchedImage &&
        heading && visible(heading, false) && /^exact (?:image )?matches$/i.test(text(heading, 40));
      matches.push({
        page, matchedImage,
        title: anchor ? text(anchor, 240) : text(row, 240),
        date: date?.getAttribute('datetime')?.slice(0, 40) || (date ? text(date, 60) : ''),
        sameImage: engine === 'TINEYE' || Boolean(image && image === matchedImage || exactLensMatch),
      });
    }
    return { provenance: { matches } };
  }

  function provenanceReview() {
    const root = document.querySelector('main, article, [role=main]') || document.body;
    if (!root) return [];
    const elements = [];
    const nodes = root.querySelectorAll('h1, h2, h3, button, input, iframe, [role=button]');
    for (let index = 0; index < Math.min(nodes.length, 72); index += 1) {
      const node = nodes[index];
      const tag = node.localName;
      if (!visible(node.parentElement, true) || node.matches('[hidden], [aria-hidden=true]')) continue;
      const style = getComputedStyle(node);
      if (style.display === 'none' || style.visibility !== 'visible' || Number(style.opacity) === 0) continue;
      const role = /^h[1-3]$/.test(tag) ? 'heading' : tag === 'iframe' ? 'frame' :
        tag === 'input' && node.type !== 'submit' ? 'textbox' : 'button';
      const label = node.getAttribute('aria-label') || (tag === 'iframe' ? node.title :
        tag === 'input' ? '' : text(node, 120, true));
      elements.push({ role, name: label.slice(0, 120), type: (node.getAttribute('type') || '').slice(0, 32),
        autocomplete: (node.getAttribute('autocomplete') || '').slice(0, 80) });
    }
    return elements;
  }

  function provenancePublisher(images) {
    const meta = selector => document.querySelector(selector)?.getAttribute('content')?.slice(0, 2048);
    const ogImage = provenanceUrl(meta('meta[property="og:image"]'))?.href;
    const candidates = document.querySelectorAll('main img, article img, figure img, img[itemprop=image]');
    let selected;
    let shownImage;
    if (images.length) {
      for (let index = 0; index < Math.min(candidates.length, 300); index += 1) {
        const node = candidates[index];
        const shown = ['src', 'data-src'].map(name => provenanceUrl(node.getAttribute(name))?.href)
          .find(value => images.includes(value));
        if (shown && visible(node, true)) { selected = node; shownImage = shown; break; }
      }
    }
    if (!shownImage && images.includes(ogImage)) shownImage = ogImage;
    const figure = selected?.closest('figure, [itemscope][itemtype$="ImageObject"]');
    const caption = figure?.querySelector('figcaption, [itemprop=caption]');
    const captions = [
      caption && visible(caption, true) ? text(caption, 480, true) : null,
      selected?.getAttribute('alt')?.slice(0, 480),
      ogImage && images.includes(ogImage) ? meta('meta[property="og:description"]')?.slice(0, 480) : null,
    ].filter(Boolean);
    const creatorTag = figure?.querySelector('[itemprop=creator], [itemprop=creditText]');
    const licenseTag = figure?.querySelector('a[rel~=license], [itemprop=license]');
    const matchesOpenGraph = Boolean(shownImage && shownImage === ogImage);
    const imageMeta = selector => matchesOpenGraph ? meta(selector) : undefined;
    const credit = (creatorTag && (creatorTag.getAttribute('content') ||
      (visible(creatorTag, true) ? text(creatorTag, 160, true) : ''))) ||
      imageMeta('meta[property="og:image:creator"], meta[name="photo.credit"]');
    const license = licenseTag && (licenseTag.getAttribute('content') || text(licenseTag, 160, true)) ||
      provenanceUrl(licenseTag?.getAttribute('href') || imageMeta('meta[property="og:image:license"]'))?.href;
    const originalTag = figure?.querySelector('[rel~=original-source], [itemprop=isBasedOn]');
    const original = provenanceUrl(originalTag?.getAttribute('href') || originalTag?.getAttribute('content') ||
      imageMeta('meta[property="og:image:original_source"]'))?.href;
    const claimsOriginal = original === location.href ||
      /^(?:original (?:photograph|photo|image) by\b|originally published here\b|own work\b)/i.test(credit || '');
    // A Person in a photo credit does not describe who is in the image.
    const namedPeople = caption ? Array.from(caption.querySelectorAll('[itemprop~=about][itemscope][itemtype$="/Person"]'))
      .slice(0, 4).filter(node => visible(node, true)).map(node => {
        const name = node.querySelector('[itemprop=name]');
        return name ? text(name, 80, true) : text(node, 80, true);
      }).filter(Boolean) : [];
    return { provenance: {
      title: document.title.slice(0, 480),
      captions,
      published: meta('meta[property="article:published_time"], meta[itemprop=datePublished]')?.slice(0, 40) ||
        document.querySelector('article time[datetime]')?.getAttribute('datetime')?.slice(0, 40),
      creator: credit?.slice(0, 160), license: license?.slice(0, 160), original, claimsOriginal, shownImage, namedPeople,
      review: provenanceReview(),
    } };
  }

  function extract(config) {
    if (config.imageProvenance === 'matches') return provenanceMatches(config.engine, config.image);
    if (config.imageProvenance === 'publisher') return provenancePublisher(Array.isArray(config.images) ? config.images : []);
    if (config.publicReadability) {
      const landmark = document.querySelector('main, article, [role=main]');
      const preferred = landmark && visible(landmark, true) ? text(landmark, 4000, true) : '';
      const publicText = preferred || (document.body ? text(document.body, 4000, true) : '');
      if (config.research === true) return { publicText, title: document.title.slice(0, 500), review: reviewElements() };
      return { publicText, rows: [] };
    }
    const rows = [];
    for (const row of document.querySelectorAll(config.rowSelector)) {
      if (rows.length >= config.maxRows) break;
      if (!visible(row, false)) continue;
      const fields = {};
      for (const field of config.fields) {
        const node = row.querySelector(field.selector);
        if (!node || !visible(node, false)) continue;
        const value = field.kind === 'link' ? link(node) : text(node, field.maxLength);
        if (value) fields[field.name] = value;
      }
      if (Object.keys(fields).length) rows.push(fields);
    }
    return { rows };
  }

  async function read() {
    const config = await send({ type: 'ready' });
    if (config?.type !== 'read') return;
    try {
      if (await waitFor(config.readySelector, config.timeoutMs)) {
        await send({ type: 'result', ...extract(config) });
        return;
      }
    } catch {
      // A malformed selector or unavailable DOM is a failed read.
    }
    await send({ type: 'failed' });
  }

  // The delegate exists only in the dedicated reader session. Unavailable providers receive no DOM data.
  read().catch(() => {});
})();
