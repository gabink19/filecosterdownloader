// Dijalankan sedini mungkin di setiap dokumen Browser, termasuk bingkai pemutar.
(() => {
  'use strict';
  if (window.__fcClean || document.contentType !== 'text/html') return;
  const markers = [
    'ins.adsbygoogle', '[id^="google_ads_"]', '[id^="div-gpt-ad"]', '[id^="aswift_"]',
    '[data-ad-slot]', '[data-ad-client]', '[data-google-query-id]', '[data-ad-unit]',
    '[aria-label="advertisement" i]', '[aria-label="iklan" i]', '[title="advertisement" i]',
    'iframe[src*="doubleclick.net/"]', 'iframe[src*="googlesyndication.com/"]',
    'iframe[src*="highperformanceformat.com/"]', 'iframe[src*="adsterra.com/"]',
    'iframe[src*="/ads/"]', 'a[href*="highcpmgate.com/"]', 'a[href*="adsterra.com/"]',
    '.mgbox', '.OUTBRAIN', '.trc_related_container', '[id^="taboola-"]'
  ].join(',');
  const label = /(?:^|[\s_-])(?:ads?\d*|advert(?:s|isement|ising)?|adsbygoogle|iklan\d*|pop[-_]?(?:under|ads?)|clickunder|(?:floating|sticky|popup|overlay|banner|native|video|bottom|top|slot|interstitial|fixed|anchor|sidebar)(?:ads?|iklan)|(?:ads?|iklan)(?:wrap(?:per)?|unit|space|box|layer|slot|container|overlay|float(?:ing)?|sticky|popup|frame|banner|blocker?popup|vertisement|player))(?=$|[\s_-])/i;
  const keep = 'main,article,form,input,textarea,video,audio,canvas,[contenteditable=true],'+
    '[role=main],[role=navigation],.video-js,.jwplayer,.plyr,iframe[allowfullscreen],'+
    'iframe[src*="/embed/"],iframe[src*="captcha"],iframe[src*="challenges.cloudflare.com"]';
  const hidden = new WeakSet();
  const closeAd = /^(?:(?:close|skip)\s+(?:ad|ads|advertisement)|(?:tutup|lewati)\s+iklan)\b/i;
  const candidates = 'div,aside,section,dialog,ins,iframe,a,img,span,footer,object,embed,amp-ad';
  const fixed = el => /^(fixed|sticky)$/.test(getComputedStyle(el).position);
  const protectedContent = el => el.matches(keep) || !!el.querySelector(keep);
  const tagged = el => el.matches(markers) || el.localName === 'amp-ad' ||
    label.test(el.id + ' ' + (el.getAttribute('class') || ''));

  // Hentikan window.open dari skrip iklan saat pengguna menyentuh halaman atau pemutar.
  // Tautan HTML biasa, termasuk target="_blank", tetap ditangani WebView.
  const open = window.open;
  let pressed = null;
  for (const type of ['pointerdown', 'click', 'keydown']) {
    window.addEventListener(type, event => {
      if (!event.isTrusted) return;
      pressed = event.target.closest?.('a[href],button,[role=button],input[type=button]') || null;
    }, true);
  }
  window.open = function (url, ...args) {
    if (!navigator.userActivation?.isActive || !pressed || !pressed.isConnected) return null;
    let target;
    try { target = new URL(url, document.baseURI); } catch (_) { return null; }
    if (!/^https?:$/.test(target.protocol)) return null;
    if (pressed.matches('a[href]') ? pressed.href !== target.href : target.origin !== location.origin) return null;
    pressed = null;
    return open.call(window, target.href, ...args);
  };

  function hide(el) {
    if (el.style.getPropertyValue('display') === 'none' &&
        el.style.getPropertyPriority('display') === 'important') return 0;
    if (el.localName === 'dialog' && el.open) el.close();
    hidden.add(el);
    el.style.setProperty('display', 'none', 'important');
    return 1;
  }

  function releaseScroll() {
    if (!document.body || document.fullscreenElement) return;
    for (const dialog of document.querySelectorAll('dialog[open],[aria-modal=true],[role=dialog]')) {
      if (dialog.getClientRects().length) return;
    }
    // Beberapa situs membuat latar modal terpisah yang masih menangkap sentuhan.
    for (const backdrop of document.querySelectorAll('.modal-backdrop,.ad-backdrop,.iklan-backdrop')) {
      if (fixed(backdrop) && !backdrop.childElementCount && !backdrop.textContent.trim()) hide(backdrop);
    }
    for (const el of [document.documentElement, document.body]) {
      if (['hidden', 'clip'].includes(getComputedStyle(el).overflowY)) {
        el.style.setProperty('overflow-y', 'auto', 'important');
      }
    }
  }

  // Hanya singkirkan pembungkus jika isinya memang iklan. Jangan sembunyikan pemutar/login.
  function dismiss(el) {
    let outer = el;
    for (let depth = 0; depth < 4; depth++) {
      const parent = outer.parentElement;
      if (!parent || parent === document.body || !parent.matches('div,aside,section,dialog,a,span')) break;
      if (parent.childElementCount > 4 || protectedContent(parent) || parent.textContent.trim().length > 100) break;
      if (parent.childElementCount !== 1 && !fixed(parent) && !tagged(parent)) break;
      if (parent.querySelectorAll('a,img,iframe').length > el.querySelectorAll('a,img,iframe').length + 1) break;
      outer = parent;
      if (fixed(outer) || outer.localName === 'dialog') break;
    }
    // Jangan sembunyikan wadah aplikasi yang mungkin baru diisi setelah iklan.
    if (!fixed(outer) && outer.localName !== 'dialog' && !tagged(outer)) outer = el;
    const overlay = fixed(outer) || fixed(el) || outer.localName === 'dialog';
    const count = hide(outer);
    if (overlay && count) releaseScroll();
    return count;
  }

  function check(el, manual) {
    if (hidden.has(el)) return hide(el);
    if (tagged(el) && !protectedContent(el)) return dismiss(el);
    if (!manual && el.parentElement !== document.body && !el.style.position &&
        !el.matches('iframe,a[href],dialog,[role=dialog]')) return 0;
    const css = getComputedStyle(el);
    if (css.display === 'none' || css.pointerEvents === 'none' ||
        !/^(fixed|sticky|absolute)$/.test(css.position)) return 0;
    const r = el.getBoundingClientRect();
    if (r.width < innerWidth * .45 || r.height < 32 || r.bottom <= 0 || r.top >= innerHeight) return 0;
    if (protectedContent(el) || el.closest('nav,header,[role=navigation],.video-js,.jwplayer,.plyr')) return 0;
    const full = r.width >= innerWidth * .8 && r.height >= innerHeight * .65;
    const link = el.matches('a[href]') ? el : el.querySelector('a[href]');
    const external = link && link.hostname && link.hostname !== location.hostname;
    const high = Number(css.zIndex) >= 99;
    // Lapisan transparan yang mengambil ketukan, atau banner gambar mengambang ke situs lain.
    const transparent = css.opacity === '0' ||
      (css.backgroundColor === 'rgba(0, 0, 0, 0)' && css.backgroundImage === 'none');
    const blank = !el.childElementCount && !el.matches('iframe,img,object,embed,[role=button]') &&
      !el.closest('[role=dialog],dialog,.player,[class*="player-"]');
    const trap = full && high && !el.textContent.trim() && !el.querySelector('button,iframe,svg') &&
      (external || (transparent && blank && (manual || css.cursor === 'pointer' || el.hasAttribute('onclick'))));
    const banner = css.position !== 'absolute' && external && el.querySelector('img,picture') &&
      !el.querySelector('p,nav,h1,h2') && el.textContent.trim().length < 80 &&
      (high || link.relList.contains('sponsored') || r.height < innerHeight * .28);
    const close = el.querySelector('button,[role=button],a[aria-label],[title]');
    const adDialog = close && (high || full || fixed(el)) &&
      closeAd.test((close.getAttribute('aria-label') || close.title || close.textContent).trim());
    if (trap || banner || adDialog) return dismiss(el);
    if (manual && (high || fixed(el)) && (link || el.matches('iframe') || el.querySelector('img,iframe')) &&
        !el.querySelector('nav,article,h1') && el.textContent.trim().length < 250) return dismiss(el);
    return 0;
  }

  // Periksa hanya bagian DOM yang berubah, sekali per frame. Tidak ada timer pemindaian berkala.
  const added = new Set(), changed = new Set();
  let frame = 0;
  function drain() {
    frame = 0;
    const items = new Set(changed);
    for (const root of added) {
      if (!root.isConnected || added.has(root.parentElement)) continue;
      items.add(root);
      for (const el of root.querySelectorAll(candidates)) items.add(el);
    }
    added.clear();
    changed.clear();
    for (const el of items) {
      if (el.isConnected && el.matches(candidates)) check(el, false);
    }
  }
  new MutationObserver(records => {
    for (const change of records) {
      // Spanduk sering diisi sedikit demi sedikit setelah wadahnya terpasang.
      if (change.target.nodeType === 1) changed.add(change.target);
      for (const node of change.addedNodes) {
        if (node.nodeType === 1) added.add(node);
      }
    }
    if (!frame && (added.size || changed.size)) frame = requestAnimationFrame(drain);
  }).observe(document, {subtree:true, childList:true, attributes:true,
    attributeFilter:['id','class','style','src','href','data-ad-slot','data-ad-client','data-ad-unit','data-google-query-id','aria-label','title']});
  function scan() {
    if (document.body) added.add(document.body);
    if (!frame) frame = requestAnimationFrame(drain);
  }
  if (document.readyState === 'loading') document.addEventListener('DOMContentLoaded', scan, {once:true});
  else scan();
  window.__fcClean = () => {
    let count = 0;
    for (const el of document.querySelectorAll(candidates)) {
      if (el.getClientRects().length) count += check(el, true);
    }
    if (count) releaseScroll();
    return count;
  };
})();
