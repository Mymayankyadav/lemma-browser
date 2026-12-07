// SPDX-License-Identifier: MPL-2.0

const lemmaWatchView = (() => {
  const effectAttribute = 'data-lemma-watch-effect';
  const supported = [
    {
      site: 'youtube', hosts: ['www.youtube.com', 'm.youtube.com'], path: /^\/results\/?$/,
      cards: 'ytd-search ytd-video-renderer,ytd-search ytd-reel-shelf-renderer,ytd-search yt-lockup-view-model,' +
        'ytm-search ytm-video-with-context-renderer,ytm-search ytm-shorts-lockup-view-model',
      title: '#video-title,h3', source: '#channel-name,ytm-channel-name',
      kind: node => node.matches('ytd-reel-shelf-renderer,ytm-shorts-lockup-view-model') ||
        node.querySelector('a[href^="/shorts/"]') ? 'short' :
        node.matches('ytd-video-renderer,ytm-video-with-context-renderer') || node.querySelector('a[href^="/watch"]') ? 'video' : null,
    },
    {
      site: 'amazon', hosts: ['www.amazon.com', 'www.amazon.in', 'www.amazon.co.uk'], path: /^\/s\/?$/,
      cards: '.s-main-slot [data-component-type="s-search-result"]',
      title: 'h2', source: '[data-cy="brand-recipe"]',
      kind: amazonKind,
    },
    {
      site: 'google', hosts: ['www.google.com', 'www.google.co.in', 'www.google.co.uk'], path: /^\/search\/?$/,
      cards: '#search .g,#rso > .MjjYud', title: 'h3', source: 'cite',
      kind: node => node.closest('#tads,#bottomads') ? 'sponsored' : 'result',
    },
  ];
  const viewActions = new Set(['hide', 'dim', 'highlight', 'reorder']);
  const filterFields = new Set(['kind', 'title', 'source']);
  const filterEffects = ['hide', 'highlight', 'dim'];
  const maxSnapshotItems = 500;

  function amazonKind(node, page) {
    if (node.closest('.AdHolder,[data-component-type="sp-sponsored-result"]') ||
        node.querySelector('.puis-sponsored-label-text,[aria-label="Sponsored" i],[data-component-type="sp-sponsored-result"]')) {
      return 'sponsored';
    }
    const heading = node.querySelector('h2');
    const link = heading?.querySelector('a[href]') ?? heading?.closest('a[href]');
    const href = link?.getAttribute('href');
    if (!href) return null;
    let url;
    try { url = new URL(href, page); } catch { return null; }
    if (url.origin !== page.origin) return null;
    const ranks = [/\/ref=([^/]+)/.exec(url.pathname)?.[1], url.searchParams.get('ref_'), url.searchParams.get('ref')];
    if (/^\/sspa\/click(?:\/|$)/.test(url.pathname) || ranks.some(rank => /(?:^|_)sspa(?:_|$)/i.test(rank ?? ''))) {
      return 'sponsored';
    }
    // A direct product title identifies a completed organic result. An
    // ambiguous placeholder remains pending until its product or ad metadata arrives.
    const asin = node.getAttribute('data-asin')?.toUpperCase();
    const product = /^\/(?:[^/]+\/)?dp\/([a-z0-9]{10})(?:\/|$)/i.exec(url.pathname)?.[1].toUpperCase();
    return heading.textContent.trim() && node.getAttribute('aria-busy') !== 'true' &&
      /^[A-Z0-9]{10}$/.test(asin ?? '') && product === asin ? 'product' : null;
  }

  function validCommand(command) {
    return command && Object.keys(command).length === 3 && viewActions.has(command.op) &&
      typeof command.snapshot === 'string' && /^[0-9-]{5,40}:[1-9][0-9]{0,10}$/.test(command.snapshot) &&
      Array.isArray(command.items) && command.items.length > 0 && command.items.length <= 100 &&
      new Set(command.items).size === command.items.length &&
      command.items.every(ref => typeof ref === 'string' && /^e[1-9][0-9]{0,10}$/.test(ref));
  }

  function validFilter(filter) {
    return filter && supported.some(adapter => adapter.site === filter.site) && filterFields.has(filter.field) &&
      filterEffects.includes(filter.effect) && typeof filter.contains === 'string' &&
      filter.contains.trim().length > 0 && filter.contains.length <= 80;
  }

  function start(getUrl, connect, loadFilters) {
    let port = null;
    let ready = false;
    let watching = false;
    let showHidden = false;
    let filters = [];
    let revision = '';
    let watchEpoch = 0;
    let snapshot;
    let order = [];
    let chipHost;
    let chip;
    let settingsRequest;
    let settingsReady = Promise.resolve();
    let pageActive = true;
    let reconnectTimer = null;
    let reconnectDelay = 250;
    const chatEffects = new Map();
    const decorated = new Set();

    function adapter() {
      const url = getUrl();
      if (url.protocol !== 'https:') return null;
      return supported.find(site => site.hosts.includes(url.hostname) && site.path.test(url.pathname));
    }

    function results(site) {
      if (!site) return [];
      const nodes = document.querySelectorAll(site.cards);
      const cards = [];
      for (const node of nodes) {
        if (!node.parentElement?.closest(site.cards)) cards.push(node);
      }
      return cards;
    }

    function refresh() {
      const url = getUrl().href;
      if (url !== revision) {
        revision = url;
        watchEpoch++;
        resetView();
        showHidden = false;
      }
      if (!ready || !document.documentElement) return;
      const site = adapter();
      const current = new Set(results(site));
      for (const item of decorated) {
        if (!current.has(item)) {
          item.removeAttribute(effectAttribute);
          decorated.delete(item);
          chatEffects.delete(item);
        }
      }
      const siteFilters = site ? filters.filter(filter => filter.site === site.site) : [];
      let hidden = 0;
      for (const item of current) {
        const device = savedEffect(site, siteFilters, item);
        const chat = chatEffects.get(item);
        // A current chat command chooses the visible treatment; owner hide and
        // pending decisions still prevent disclosure, and pause restores the saved view.
        const effect = device === 'pending' ? 'pending' :
          device === 'hide' || chat === 'hide' ? 'hide' : chat ?? device;
        if (effect === 'hide' || effect === 'pending') hidden++;
        if (effect) {
          const paint = (effect === 'hide' || effect === 'pending') && showHidden ? 'shown' : effect;
          if (item.getAttribute(effectAttribute) !== paint) item.setAttribute(effectAttribute, paint);
          decorated.add(item);
        } else if (decorated.delete(item)) item.removeAttribute(effectAttribute);
      }
      if (!document.documentElement.hasAttribute('data-lemma-watch-ready')) {
        document.documentElement.setAttribute('data-lemma-watch-ready', '');
      }
      updateChip(hidden);
    }

    function savedEffect(site, siteFilters, item) {
      const values = new Map();
      const matches = new Set();
      const incomplete = new Set();
      for (const filter of siteFilters) {
        if (!values.has(filter.field)) {
          const content = filter.field === 'kind' ? site.kind(item, getUrl())
            : item.querySelector(site[filter.field])?.textContent;
          values.set(filter.field, content?.trim() ? content.slice(0, 400).toLowerCase() : null);
        }
        const value = values.get(filter.field);
        if (value === null) incomplete.add(filter.effect);
        else if (value.includes(filter.contains.trim().toLowerCase())) matches.add(filter.effect);
      }
      if (matches.has('hide')) return 'hide';
      // A card whose filtered field has not hydrated is not an admitted result yet.
      if (incomplete.has('hide')) return 'pending';
      return filterEffects.find(effect => matches.has(effect) || incomplete.has(effect));
    }

    function updateChip(hidden) {
      if (!hidden || !document.body) {
        chipHost?.remove();
        return;
      }
      if (!chipHost) {
        chipHost = document.createElement('div');
        const shadow = chipHost.attachShadow({ mode: 'closed' });
        // The pinned Gecko cannot set adoptedStyleSheets through content-script
        // Xray wrappers. CSSOM properties also avoid inline-sheet page CSP limits.
        for (const [name, value] of Object.entries({ all: 'initial', position: 'fixed', display: 'block',
          visibility: 'visible', opacity: '1', 'z-index': '2147483647', inset: 'auto 12px 12px auto' })) {
          chipHost.style.setProperty(name, value, 'important');
        }
        chip = document.createElement('button');
        for (const [name, value] of Object.entries({ all: 'initial', display: 'block', font: '14px system-ui', color: '#fff',
          background: '#272c36', border: '1px solid #9aa7bf', padding: '8px 12px', 'border-radius': '24px',
          'min-height': '36px', cursor: 'pointer' })) chip.style.setProperty(name, value, 'important');
        chip.type = 'button';
        chip.addEventListener('click', event => {
          if (!event.isTrusted) return;
          showHidden = !showHidden;
          refresh();
        });
        shadow.append(chip);
      }
      const label = hidden + ' hidden · ' + (showHidden ? 'Hide' : 'Show');
      if (chip.textContent !== label) chip.textContent = label;
      chip.setAttribute('aria-pressed', String(showHidden));
      if (!chipHost.isConnected) document.body.append(chipHost);
    }

    async function read(isCurrent) {
      const site = adapter();
      const [visible, full] = await Promise.all([
        lemmaPageMap.read({ scope: 'viewport' }),
        lemmaPageMap.read({ scope: 'page' }),
      ]);
      if (!isCurrent()) return false;
      const cards = new Set(results(site));
      const refs = new Map();
      const seen = new Set();
      const items = [];
      for (const map of [visible, full]) {
        for (const entry of map.elements) {
          if (items.length === maxSnapshotItems) break;
          if (!entry.name || !['link', 'heading', 'listitem', 'article'].includes(entry.role)) continue;
          const target = lemmaPageMap.currentTarget(entry.ref, map.id);
          let card = site ? target?.node.closest(site.cards) : null;
          while (card && !cards.has(card)) card = card.parentElement?.closest(site.cards);
          if (!cards.has(card) || seen.has(card)) continue;
          seen.add(card);
          refs.set(entry.ref, card);
          items.push({ ref: entry.ref, name: entry.name, href: entry.href ?? null });
        }
      }
      snapshot = { id: full.id, url: revision, refs };
      return { snapshot: snapshot.id, items, untrusted: true };
    }

    function apply(command) {
      invalidateChangedItems(observer.takeRecords());
      if (!validCommand(command) || snapshot?.id !== command.snapshot || snapshot.url !== revision) return false;
      const cards = new Set(results(adapter()));
      const items = command.items.map(ref => snapshot.refs.get(ref));
      if (!items.every(item => cards.has(item))) return false;
      if (command.op === 'reorder') {
        const parent = items[0].parentElement;
        if (!items.every(item => item.parentElement === parent)) return false;
        restoreOrder();
        const selected = new Set(items);
        for (const item of Array.from(parent.children).filter(child => selected.has(child))) {
          const anchor = document.createComment('');
          item.before(anchor);
          order.push({ anchor, item });
        }
        order.forEach(({ anchor }, index) => anchor.after(items[index]));
      } else {
        for (const item of items) chatEffects.set(item, command.op);
      }
      refresh();
      return true;
    }

    function invalidateChangedItems(records) {
      if (!records.length) return;
      const bound = new Set([...(snapshot?.refs.values() ?? []), ...chatEffects.keys(), ...order.map(value => value.item)]);
      const changed = new Set([...bound].filter(card => records.some(record =>
        record.target === card || card.contains(record.target))));
      if (!changed.size) return;
      // Result sites recycle card nodes. A ref remains valid only while the
      // captured card's content is unchanged, including changes in this task.
      snapshot = null;
      watchEpoch++;
      for (const card of changed) chatEffects.delete(card);
      restoreOrder();
      refresh();
    }

    function restoreOrder() {
      for (const { anchor, item } of order) {
        if (anchor.isConnected && item.parentNode === anchor.parentNode) anchor.after(item);
        anchor.remove();
      }
      order = [];
    }

    function resetView() {
      snapshot = null;
      chatEffects.clear();
      restoreOrder();
    }

    function pause(report = false, keepView = false) {
      watching = false;
      watchEpoch++;
      if (keepView) snapshot = null;
      else resetView();
      refresh();
      if (report) {
        try { port?.postMessage(JSON.stringify({ type: 'paused' })); }
        catch { /* The page has already stopped accepting Watch commands. */ }
      }
    }

    function configure(next) {
      if (ready) return;
      filters = Array.isArray(next) && next.length <= 64 && next.every(validFilter) ? next : [];
      ready = true;
      refresh();
    }

    function open() {
      pageActive = true;
      ready = false;
      document.documentElement?.removeAttribute('data-lemma-watch-ready');
      const request = {};
      settingsRequest = request;
      settingsReady = Promise.resolve().then(loadFilters).then(next => {
        if (settingsRequest === request) configure(next);
      }, () => {
        if (settingsRequest === request) configure(filters);
      });
      connectPort();
    }

    function retryConnection() {
      if (!pageActive || document.hidden || port || reconnectTimer !== null) return;
      reconnectTimer = setTimeout(() => {
        reconnectTimer = null;
        if (pageActive && !document.hidden && !port) connectPort();
      }, reconnectDelay);
      reconnectDelay = Math.min(5_000, reconnectDelay * 2);
    }

    function connectPort() {
      const settings = settingsReady;
      try {
        const current = connect();
        port = current;
        current.onMessage.addListener(async message => {
          if (port !== current) return;
          if (message?.type === 'close-port') {
            port = null;
            pause();
            current.disconnect();
            retryConnection();
          } else if (message?.type === 'start') {
            reconnectDelay = 250;
            watching = !document.hidden;
          }
          else if (message?.type === 'pause') pause();
          else if (watching && !document.hidden && Number.isSafeInteger(message?.request)) {
            invalidateChangedItems(observer.takeRecords());
            refresh();
            const epoch = watchEpoch;
            const url = revision;
            const isCurrent = () => port === current && watching && ready && !document.hidden &&
              watchEpoch === epoch && revision === url && getUrl().href === url;
            let data = false;
            try {
              if (!ready) await settings;
              if (!isCurrent()) return;
              data = message.type === 'read' ? await read(isCurrent) : message.type === 'apply' && apply(message.command);
            } catch { /* A failed read or command returns false while the session is current. */ }
            if (isCurrent()) {
              // Match B12's JSON transport so GeckoView preserves arrays and null fields.
              try { current.postMessage(JSON.stringify({ request: message.request, data })); }
              catch { pause(); }
            }
          }
        });
        current.onDisconnect.addListener(() => {
          if (port !== current) return;
          port = null;
          pause();
          retryConnection();
        });
      } catch {
        port = null;
        retryConnection();
      }
    }

    const observer = new MutationObserver(records => { invalidateChangedItems(records); refresh(); });
    observer.observe(document, { subtree: true, childList: true, characterData: true,
      attributes: true, attributeFilter: ['id', 'href', 'class', 'data-component-type', 'data-cy', 'aria-label', 'data-asin', 'aria-busy'] });
    for (const event of ['pointerdown', 'keydown']) {
      document.addEventListener(event, input => {
        if (watching && input.isTrusted) pause(true, input.composedPath().includes(chipHost));
      }, true);
    }
    document.addEventListener('visibilitychange', () => {
      if (watching && document.hidden) pause(true);
      if (!document.hidden) retryConnection();
    });
    window.addEventListener('pagehide', event => {
      if (!event.isTrusted) return;
      pageActive = false;
      clearTimeout(reconnectTimer);
      reconnectTimer = null;
      settingsRequest = null;
      pause();
      const previous = port;
      port = null;
      previous?.disconnect();
    });
    window.addEventListener('pageshow', event => {
      if (event.isTrusted && event.persisted) open();
    });
    open();
  }

  return { start, validCommand };
})();
