// Run with playwright-core installed and CHROME_BIN pointing to Chromium.
const {chromium} = require('playwright-core');
const assert = require('node:assert/strict');
const path = require('node:path');

async function test() {
  const browser = await chromium.launch({executablePath: process.env.CHROME_BIN});
  try {
    const page = await browser.newPage({hasTouch:true, viewport: {width: 360, height: 720}});
    const errors = [];
    page.on('pageerror', error => errors.push(error.message));
    await page.addInitScript({path: path.resolve(__dirname, '../app/src/main/resources/fcbrowser/filter.js')});
    await page.context().route('**/*', route => route.fulfill({
      contentType: 'text/html',
      body: `<!DOCTYPE html><body style="overflow:hidden">
        <style>.float {position:fixed;inset:0;z-index:5000}</style>
        <div class="modal-backdrop float"></div>
        <div id="cover" class="float"><div class="iklan-popup">Promo</div></div>
        <div class="adsbygoogle" data-ad-slot="xyz">Iklan</div>
        <main>
          <a id="normal" href="#section">Tonton</a>
          <button id="play">Putar</button>
          <video controls></video>
          <form><input type="text" placeholder="login"></form>
          <div class="downloads">Unduh</div>
          <div id="section">Video</div>
          <a id="tab" href="/watch" target="_blank">Buka</a>
        </main>
        <iframe id="player" srcdoc="<b>Player</b><div class='ad-banner'>Ads</div>" allowfullscreen></iframe>
        <script>
          window.addEventListener('click', () => window.open('https://promo.example.org/'), true);
          document.querySelector('#play').onclick = () => window.played = true;
        </script>`
    }));
    await page.goto('https://video.example.org/');
    const hidden = selector => page.locator(selector).waitFor({state:'hidden',timeout:3000});
    await hidden('#cover');
    await hidden('.modal-backdrop');
    await hidden('.adsbygoogle');
    assert.equal(await page.evaluate(() => getComputedStyle(document.body).overflowY), 'auto');
    await page.evaluate(() => {
      document.body.insertAdjacentHTML('beforeend', `
        <div id="glass" class="float" style="cursor:pointer"></div>
        <a class="float" id="trap" href="https://promo.example.org"></a>
        <aside id="late" style="position:fixed;bottom:0;width:100%;height:90px">
          <a href="https://banner.example.org/"><img></a>
        </aside>
        <div id="login" class="float" role="dialog"><form><input type="password"></form></div>
        <div id="delayed" class="float"></div>
        <div id="odd">Ad</div>`);
    });
    await hidden('#trap');
    await hidden('#glass');
    await hidden('#late');
    await page.locator('#delayed').evaluate(node => {
      node.innerHTML = '<button aria-label="Tutup iklan">x</button><img>';
    });
    await hidden('#delayed');
    await page.locator('#odd').evaluate(node => node.className = 'floatingAds');
    await hidden('#odd');
    await page.locator('#odd').evaluate(node => node.style.setProperty('display','block','important'));
    await hidden('#odd');
    assert.ok(await page.locator('#login').isVisible());
    await page.locator('#login').evaluate(node => node.remove());
    for (const selector of ['#player', 'video', 'form', '.downloads', '#normal', '#play']) {
      assert.ok(await page.locator(selector).isVisible(), selector);
    }
    const frame = page.frameLocator('#player');
    assert.ok(await frame.locator('b').isVisible());
    await frame.locator('.ad-banner').waitFor({state:'hidden',timeout:3000});
    await page.locator('#play').click({timeout:3000});
    assert.ok(await page.evaluate(() => window.played));
    await page.locator('#normal').click({timeout:3000});
    assert.equal(new URL(page.url()).hash, '#section');
    assert.equal(page.context().pages().length, 1, 'no extra ad windows');
    await page.evaluate(() => document.body.insertAdjacentHTML('beforeend',
      '<div class="float" id="missed"><img>Promo</div>'));
    assert.ok(await page.locator('#missed').isVisible());
    assert.equal(await page.evaluate(() => window.__fcClean()), 1);
    await hidden('#missed');
    await page.evaluate(() => {
      document.querySelector('#missed').remove();
      document.body.insertAdjacentHTML('beforeend', `
        <div class="float" id="replacement"><img>Promo berikutnya</div>
        <div class="float" id="wrapper"><div><span></span></div></div>
        <div class="float" id="verify"><div class="cf-turnstile"><img></div></div>`);
    });
    await hidden('#replacement');
    await page.locator('#wrapper span').evaluate(el => el.innerHTML = '<img>Promo baru');
    await hidden('#wrapper');
    assert.ok(await page.locator('#verify').isVisible());
    await page.locator('#verify').evaluate(node => node.remove());
    const opened = page.waitForEvent('popup', {timeout:5000});
    await page.locator('#tab').click({timeout:3000});
    const tab = await opened;
    await tab.waitForLoadState();
    assert.equal(tab.url(), 'https://video.example.org/watch');
    assert.equal(page.context().pages().length, 2);
    await tab.close();
    await testVerification(page);
    await testTouch(page);
    await testRedirects(page);
    await testApprovedMove(page);
    assert.deepEqual(errors, []);
    console.log('PASS: overlays, scroll, dynamic ads, click traps, login, player, iframe, links, popups, manual cleanup');
  } finally {
    await browser.close();
  }
}
// Gunakan koordinat sentuh asli. Locator.click bisa menunggu lapisan hilang dan menutupi bug.
async function testTouch(page) {
  await page.route('**/touch', route => route.fulfill({contentType:'text/html', body:`<!doctype html>
    <meta name="viewport" content="width=device-width,initial-scale=1">
    <style>
      .row {position:relative;width:320px;height:76px;margin:6px}
      button, a {display:block;width:100%;height:100%}
      .shield {position:absolute;inset:0;z-index:2}
      .tiny {position:absolute;left:134px;top:12px;width:52px;height:52px}
      iframe {border:0;width:100%;height:100%}
    </style>
    <div class="row jwplayer">
      <button id="play">Play</button>
      <div class="shield" id="mask"><span class="tiny"></span></div>
    </div>
    <div class="row">
      <a id="link" href="#read">Buka tautan</a>
      <a id="steal" class="shield" href="#ad" style="opacity:.01">Sponsored</a>
      <div class="tiny" id="small" style="background:rgba(255,255,255,.01)"></div>
    </div>
    <div class="row"><iframe id="embed" allowfullscreen src="/inside"></iframe>
      <div class="shield" id="overEmbed"></div></div>
    <div class="row"><video controls width="320" height="76"></video>
      <div id="nativeMask" class="shield"></div></div>
    <div class="row"><button id="safe">Safe</button>
      <div class="shield" id="modal" role="dialog" aria-modal="true"></div></div>
    <div class="row"><video width="320" height="76"></video>
      <div class="shield" role="button" id="custom" aria-label="Play"></div></div>
    <div style="height:950px"></div>
    <div class="row"><a id="below" href="#below">Lanjut</a>
      <div class="shield" style="opacity:0"><a href="#wrong">Promo</a></div></div>
    <div class="row"><button id="second">Putar lagi</button>
      <iframe class="shield" style="opacity:0" src="about:blank"></iframe></div>
    <script>
      window.taps = [];
      document.addEventListener('click', e => taps.push([e.target.id,e.isTrusted]));
      window.addEventListener('message', e => { if (e.data === 'played') taps.push(['frame',true]); });
    </script>`}));
  await page.route('**/inside', route => route.fulfill({contentType:'text/html', body:`<!doctype html>
    <style>body {margin:0} button,span {position:absolute;inset:0;width:100%;height:100%}</style>
    <button onclick="if(event.isTrusted)parent.postMessage('played','*')">Play</button>
    <span id="innerMask"></span>`}));
  await page.goto('https://video.example.org/touch');
  const settle = () => page.evaluate(() => new Promise(resolve =>
    requestAnimationFrame(() => requestAnimationFrame(() => resolve()))));
  const tap = async selector => {
    const r = await page.locator(selector).boundingBox();
    assert.ok(r, selector + ' must remain visible');
    await page.touchscreen.tap(r.x + r.width / 2, r.y + r.height / 2);
  };
  await settle();
  await tap('#play');
  await settle();
  assert.deepEqual(await page.evaluate(() => window.taps), [['play',true]]);
  await tap('#link');
  await settle();
  assert.deepEqual(await page.evaluate(() => window.taps.at(-1)), ['link', true]);
  assert.equal(new URL(page.url()).hash, '#read');
  await tap('#embed');
  await page.waitForFunction(() => taps.some(t => t[0] === 'frame'), null, {timeout:3000});
  await page.locator('#play').evaluate(button => {
    const el = document.createElement('div');
    el.className = 'tiny';
    button.parentElement.appendChild(el);
  });
  await settle();
  await tap('#play');
  await tap('#modal');
  await tap('#custom');
  await settle();
  assert.deepEqual(await page.evaluate(() => window.taps), [
    ['play',true], ['link',true], ['frame',true], ['play',true], ['modal',true], ['custom',true]
  ]);
  assert.equal(await page.evaluate(() => {
    const r = document.querySelector('video').getBoundingClientRect();
    return document.elementFromPoint(r.x + 100, r.y + 30).localName;
  }), 'video');
  await page.locator('#second').scrollIntoViewIfNeeded();
  await settle();
  await tap('#second');
  await tap('#below');
  await settle();
  assert.deepEqual(await page.evaluate(() => taps.slice(-2)), [['second',true], ['below',true]]);
  console.log('PASS: trusted touchscreen taps, player, link, nested iframe, stacked and late masks, dialog, custom play');
}
test().catch(e => { console.error(e); process.exitCode = 1; });

async function testRedirects(page) {
  const start = 'https://video.example.org/player';
  const requests = [];
  await page.route('**/player', route => route.fulfill({contentType:'text/html', body:`<!doctype html>
    <meta name="viewport" content="width=device-width,initial-scale=1">
    <style>button,a{display:block;width:220px;height:60px}</style>
    <button id="play" aria-label="Play">Play</button>
    <a id="watch" href="/next">Next</a>
    <script>
      window.played = 0;
      document.addEventListener('click', e => {
        if(e.target.id==='play') {
          window.played++;
          window.open('/jump');
          const ad = document.createElement('a');
          ad.href = 'https://unknown.example.net/jump';
          ad.target = '_blank';
          ad.click();
          location.assign('/jump');
          setTimeout(() => location.replace('https://unknown.example.net/jump'), 70);
        }
        if(e.target.id==='watch') location.assign('/jump');
      }, true);
    </script>`}));
  await page.context().route('**/jump', route => {
    requests.push(route.request().url());
    return route.fulfill({contentType:'text/html', body:'unwanted redirect'});
  });
  await page.goto(start);
  await page.locator('#play').tap({timeout:4000});
  await page.waitForTimeout(350);
  assert.equal(page.url(), start, 'Play should not leave the player');
  assert.equal(await page.evaluate(() => window.played), 1);
  assert.equal(page.context().pages().length, 1);
  await page.locator('#watch').tap({timeout:4000});
  await page.waitForURL('https://video.example.org/next', {timeout:4000});
  assert.deepEqual(requests, [], 'No ad navigation should reach the network');
  console.log('PASS: Play stays on page, synthetic redirects blocked, genuine link follows original URL');
}

// Lanjutkan ke situs pilihan pengguna saat pelindung ketukan Play masih aktif.
async function testApprovedMove(page) {
  const destination = 'https://read.example.net/story/42';
  await page.route(destination, route => route.fulfill({
    contentType: 'text/html',
    body: `<!doctype html><meta name="viewport" content="width=device-width,initial-scale=1">
      <button id="ready" onclick="this.textContent='OK'">Lanjut</button>
      <section id="feed"></section>
      <script>
        const feed = document.querySelector('#feed');
        feed.innerHTML = '<div><span>Item</span></div>'.repeat(3000);
        const ad = document.createElement('div');
        ad.id = 'ad-slot';
        ad.textContent = 'late';
        feed.appendChild(ad);
      </script>`
  }));
  await page.goto('https://video.example.org/player');
  await page.locator('#play').tap({timeout:4000});
  await page.goto(destination, {waitUntil:'domcontentloaded', timeout:7000});
  await page.locator('#ready').tap({timeout:4000});
  assert.equal(await page.locator('#ready').textContent(), 'OK');
  assert.equal(page.url(), destination);
  await page.locator('#ad-slot').waitFor({state:'hidden',timeout:8000});
  console.log('PASS: explicit site change after Play, responsive destination with 6,000 elements');
}

async function testVerification(page) {
  for (const url of ['https://challenges.cloudflare.com/test', 'https://t.co/sample',
    'https://video.example.org/cdn-cgi/challenge-platform/test']) {
    await page.route(url, route => route.fulfill({contentType:'text/html', body:'<button>Verify</button>'}));
    await page.goto(url);
    assert.equal(await page.evaluate(() => typeof window.__fcClean), 'undefined');
    assert.ok(await page.evaluate(() => window.open.toString().includes('[native code]')));
  }
  const url = 'https://video.example.org/verification';
  await page.route(url, route => route.fulfill({contentType:'text/html', body:`<!doctype html>
    <script>window._cf_chl_opt={}</script>
    <div class="ad-popup" style="position:fixed;inset:0"><button>Verify</button></div>`}));
  await page.goto(url);
  assert.equal(await page.evaluate(() => window.__fcClean()), -1);
  assert.ok(await page.evaluate(() => window.open.toString().includes('[native code]')));
  assert.ok(await page.evaluate(() => HTMLAnchorElement.prototype.click.toString().includes('[native code]')));
  assert.ok(await page.locator('button').isVisible());
  console.log('PASS: replacement overlays, protected verification widget and challenge documents');
}
