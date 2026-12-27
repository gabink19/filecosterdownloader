// Dijalankan sedini mungkin di setiap dokumen Browser, termasuk bingkai pemutar.
(() => {
  'use strict';
  if (window.__fcClean || document.contentType !== 'text/html') return;
  // Jangan mengubah API di halaman perantara atau bingkai verifikasi.
  const challenge = () => !!window._cf_chl_opt ||
    document.getElementById('challenge-form')?.matches('form[action*="__cf_chl"]');
  if (location.hostname === 't.co' || location.origin === 'https://challenges.cloudflare.com' ||
      location.pathname.startsWith('/cdn-cgi/challenge-platform/') || challenge()) return;
  const verification = '.cf-turnstile,#challenge-form,iframe[src^="https://challenges.cloudflare.com/"],' +
    'iframe[src*="captcha"],[name="cf-turnstile-response"]';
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
    'iframe[src*="/embed/"],' + verification;
  const hidden = new WeakSet();
  const closeAd = /^(?:(?:close|skip)\s+(?:ad|ads|advertisement)|(?:tutup|lewati)\s+iklan)\b/i;
  const candidates = 'div,aside,section,dialog,ins,iframe,a,img,span,footer,object,embed,amp-ad,button,video';
  const fixed = el => /^(fixed|sticky)$/.test(getComputedStyle(el).position);
  const protectedContent = el => el.matches(keep) || !!el.querySelector(keep);
  const tagged = el => el.matches(markers) || el.localName === 'amp-ad' ||
    label.test(el.id + ' ' + (el.getAttribute('class') || ''));

  // Hentikan window.open dari skrip iklan saat pengguna menyentuh halaman atau pemutar.
  // Tautan HTML biasa, termasuk target="_blank", tetap ditangani WebView.
  const listeners = new AbortController();
  const signal = listeners.signal;
  const open = window.open;
  const mediaTap = 'video,.jwplayer,.video-js,.plyr,.video-player,.ytp-chrome-bottom,' +
    '.vjs-big-play-button,.jw-icon-playback,.ytp-large-play-button,[data-plyr=play],' +
    '#play,.play-button,.play-btn,[aria-label="play" i],[aria-label="putar" i]';
  let pressed = null, expected = '', playing = false, until = 0;
  const recent = () => performance.now() < until;
  function hijack(url) {
    return recent() && (playing || (expected && url !== expected));
  }
  for (const type of ['pointerdown', 'click', 'keydown']) {
    window.addEventListener(type, event => {
      if (!event.isTrusted) {
        const link = event.target.closest?.('a[href]');
        if (type === 'click' && link && hijack(link.href)) {
          event.preventDefault();
          event.stopImmediatePropagation();
        }
        return;
      }
      // Simpan href sebelum skrip situs mengubah tautan di tengah ketukan.
      const control = event.target.closest?.('a[href],button,[role=button],input[type=button]');
      if (type === 'click' && recent() && control === pressed) return;
      pressed = control;
      expected = control?.matches('a[href]') && /^https?:$/.test(control.protocol) ? control.href : '';
      playing = !expected && !!event.target.closest?.(mediaTap);
      until = performance.now() + 1500;
    }, {capture:true, signal});
  }
  // location.assign/replace dapat dipanggil dari penangkap klik tanpa lapisan DOM.
  // Jaga juga URL perantara pada host yang sama. Kunci host utama tetap ada di WebView.
  window.navigation?.addEventListener('navigate', event => {
    if (!event.cancelable || event.hashChange || event.formData ||
        event.navigationType === 'traverse' || event.navigationType === 'reload') return;
    if (hijack(event.destination.url)) event.preventDefault();
  }, {signal});
  // Klik pada anchor yang belum dipasang di DOM tidak melewati listener window.
  const anchorClick = HTMLAnchorElement.prototype.click;
  const guardedClick = function () {
    if (!this.isConnected && hijack(this.href)) return;
    return anchorClick.call(this);
  };
  const guardedOpen = function (url, ...args) {
    if (!recent() || !navigator.userActivation?.isActive || !pressed?.isConnected) return null;
    let target;
    try { target = new URL(url, document.baseURI); } catch (_) { return null; }
    if (!/^https?:$/.test(target.protocol) || hijack(target.href)) return null;
    if (expected ? expected !== target.href : target.origin !== location.origin) return null;
    pressed = null;
    return open.call(window, target.href, ...args);
  };

  HTMLAnchorElement.prototype.click = guardedClick;
  window.open = guardedOpen;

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

  // Periksa tumpukan elemen di titik kontrol, bukan hanya ukuran layar dan z-index.
  // Jangan meneruskan klik buatan. WebView harus mengirim sentuhan asli ke kontrol.
  const playerButtons = '[role=button],[role=link],.vjs-big-play-button,.jw-icon-playback,' +
    '.jw-display-icon-container,.plyr__control,[data-plyr=play],.play-button,.play-btn,' +
    '.ytp-large-play-button,[aria-label="play" i],[aria-label="putar" i]';
  const controls = 'video,iframe,button,a[href],' + playerButtons;
  const guarded = 'dialog,[role=dialog],[aria-modal=true],form,[contenteditable=true],' +
    '[inert],[aria-disabled=true],.modal-backdrop,.vjs-control-bar,.jw-controlbar,.plyr__controls,' +
    verification;
  const masks = 'div,span,a,aside,section,ins,iframe';
  function clearBackground(css) {
    if (css.backgroundImage !== 'none') return false;
    const color = css.backgroundColor;
    if (color === 'rgba(0, 0, 0, 0)') return true;
    const alpha = /^rgba\(.*,[ ]*([\d.]+)\)$/.exec(color);
    return !!alpha && Number(alpha[1]) <= .05;
  }

  function invisibleLayer(el, css) {
    if (!el.matches(masks) || !/^(absolute|fixed|sticky)$/.test(css.position) ||
        el.matches('[aria-label],[data-plyr],' + playerButtons) || el.closest(guarded)) return false;
    if (el.matches('iframe')) return Number(css.opacity) <= .05 && !el.matches(keep);
    if (el.childElementCount > 5 || protectedContent(el) ||
        el.querySelector('button,[role=button],[role=link],iframe,svg')) return false;
    if (Number(css.opacity) <= .05) return true;
    if (el.textContent.trim() || el.querySelector('img,picture,object,embed') ||
        !clearBackground(css)) return false;
    // Ikon Play dapat digambar melalui CSS.
    for (const pseudo of ['::before','::after']) {
      if (getComputedStyle(el, pseudo).content !== 'none') return false;
    }
    return true;
  }

  function uncover(x, y) {
    const layers = new Set();
    for (const el of document.elementsFromPoint(x, y)) {
      if (el === document.body || el === document.documentElement || el.closest(guarded)) break;
      const css = getComputedStyle(el);
      if (invisibleLayer(el, css)) {
        layers.add(el);
        continue;
      }
      // Opacity tidak diwariskan. Tautan di dalam pembungkus transparan bisa terlihat
      // normal menurut computed style walaupun tidak terlihat di layar.
      const control = el.closest(controls);
      if (control && control.matches('a[href]')) {
        let ancestor = control.parentElement;
        for (let i = 0; ancestor && i < 3; i++, ancestor = ancestor.parentElement) {
          const style = getComputedStyle(ancestor);
          if (Number(style.opacity) <= .05 && invisibleLayer(ancestor, style)) {
            layers.add(ancestor);
            break;
          }
        }
        if (Array.from(layers).some(layer => layer.contains(control))) continue;
      }
      if (control && !control.matches(':disabled') && Number(getComputedStyle(control).opacity) > .05) {
        // Jangan sembunyikan induk kontrol atau bagian dari tautan yang sama.
        let count = 0;
        for (const layer of layers) {
          if (!layer.contains(control) && !control.contains(layer)) count += hide(layer);
        }
        return count;
      }
      // Hanya lewati anak kosong di dalam lapisan transparan.
      if (!el.matches('span,div,ins') || el.textContent.trim() || !clearBackground(css) ||
          el.matches('[tabindex]')) break;
    }
    return 0;
  }

  function probe(el) {
    if (hidden.has(el) || !el.matches(masks + ',' + controls)) return 0;
    const css = getComputedStyle(el);
    if (css.display === 'none' || css.pointerEvents === 'none') return 0;
    const control = el.matches(controls);
    if (!control && !/^(absolute|fixed|sticky)$/.test(css.position)) return 0;
    const r = el.getBoundingClientRect();
    const x = r.left + r.width / 2, y = r.top + r.height / 2;
    if (r.width < 4 || r.height < 4 || x < 0 || x >= innerWidth || y < 0 || y >= innerHeight) return 0;
    if (control && document.elementFromPoint(x, y) === el && !invisibleLayer(el, css)) return 0;
    return uncover(x, y);
  }

  // Periksa lagi saat kontrol yang tadinya di luar layar mulai terlihat.
  const inView = new IntersectionObserver(entries => {
    for (const entry of entries) {
      if (entry.isIntersecting && entry.target.isConnected) probe(entry.target);
    }
  }, {threshold:[0, .5, 1]});

  // Lapisan bisa berpindah di antara dua frame. Blokir ketukan yang terlanjur
  // mengenai lapisan, tanpa mengirim klik ke tautan lain secara otomatis.
  window.addEventListener('pointerdown', event => {
    if (!event.isTrusted || !event.isPrimary || !event.target.matches?.(masks)) return;
    if (uncover(event.clientX, event.clientY)) {
      pressed = null;
      event.stopImmediatePropagation();
      event.preventDefault();
    }
  }, {capture:true, passive:false, signal});

  function check(el, manual) {
    if (el.closest(verification)) return 0;
    if (hidden.has(el)) return hide(el);
    if (tagged(el) && !protectedContent(el)) return dismiss(el);
    if (el.matches('video,button,' + playerButtons) || el.closest(guarded)) return 0;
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
        !el.querySelector('nav,article,h1,button,[role=button]') && el.textContent.trim().length < 250) return dismiss(el);
    return 0;
  }

  // Periksa hanya bagian DOM yang berubah, sekali per frame. Tidak ada timer pemindaian berkala.
  // Bagi pekerjaan untuk halaman panjang agar WebView sempat memproses ketukan.
  const added = new Set(), changed = new Set();
  // Pilihan pengguna berlaku sampai dokumen diganti, termasuk untuk iklan yang dibuat ulang.
  let frame = 0, manualMode = false;
  function drain() {
    frame = 0;
    if (stopForChallenge()) return;
    const started = performance.now();
    for (const root of added) {
      if (!root.isConnected || added.has(root.parentElement)) continue;
      changed.add(root);
      for (const el of root.querySelectorAll(candidates)) changed.add(el);
    }
    added.clear();
    let processed = 0;
    for (const el of changed) {
      changed.delete(el);
      if (el.isConnected && el.matches(candidates)) {
        if (el.matches(controls)) inView.observe(el);
        if (!probe(el)) check(el, manualMode);
      }
      if (++processed % 16 === 0 && performance.now() - started >= 6) break;
    }
    if (changed.size) frame = requestAnimationFrame(drain);
  }
  // Penanda halaman challenge bisa muncul sesudah skrip awal dokumen berjalan.
  function stopForChallenge() {
    if (signal.aborted) return true;
    if (!challenge()) return false;
    listeners.abort();
    observer.disconnect();
    inView.disconnect();
    added.clear();
    changed.clear();
    if (window.open === guardedOpen) window.open = open;
    if (HTMLAnchorElement.prototype.click === guardedClick) HTMLAnchorElement.prototype.click = anchorClick;
    return true;
  }
  const observer = new MutationObserver(records => {
    if (stopForChallenge()) return;
    for (const change of records) {
      // Spanduk sering diisi sedikit demi sedikit setelah wadahnya terpasang.
      if (change.target.nodeType === 1) {
        changed.add(change.target);
        if (manualMode && change.type === 'childList') {
          let parent = change.target.parentElement;
          for (let i = 0; parent && i < 3; i++, parent = parent.parentElement) changed.add(parent);
        }
      }
      for (const node of change.addedNodes) {
        if (node.nodeType === 1) added.add(node);
      }
    }
    if (!frame && (added.size || changed.size)) frame = requestAnimationFrame(drain);
  });
  observer.observe(document, {subtree:true, childList:true, attributes:true,
    attributeFilter:['id','class','role','style','src','href','data-ad-slot','data-ad-client','data-ad-unit','data-google-query-id','aria-label','title']});
  function scan() {
    if (document.body) added.add(document.body);
    if (!frame) frame = requestAnimationFrame(drain);
  }
  if (document.readyState === 'loading') document.addEventListener('DOMContentLoaded', scan, {once:true, signal});
  else scan();
  window.__fcClean = () => {
    if (stopForChallenge()) return -1;
    manualMode = true;
    let count = 0;
    for (const el of document.querySelectorAll(candidates)) {
      if (el.getClientRects().length) count += probe(el) + check(el, true);
    }
    if (count) releaseScroll();
    return count;
  };
})();
