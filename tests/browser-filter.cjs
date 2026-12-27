// Run with playwright-core installed and CHROME_BIN pointing to Chromium.
const {chromium} = require('playwright-core');
const assert = require('node:assert/strict');
const path = require('node:path');

async function test() {
  const browser = await chromium.launch({executablePath: process.env.CHROME_BIN});
  try {
    const page = await browser.newPage({viewport: {width: 360, height: 720}});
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
    const opened = page.waitForEvent('popup', {timeout:5000});
    await page.locator('#tab').click({timeout:3000});
    const tab = await opened;
    await tab.waitForLoadState();
    assert.equal(tab.url(), 'https://video.example.org/watch');
    assert.equal(page.context().pages().length, 2);
    assert.deepEqual(errors, []);
    console.log('PASS: overlays, scroll, dynamic ads, click traps, login, player, iframe, links, popups, manual cleanup');
  } finally {
    await browser.close();
  }
}
test().catch(e => { console.error(e); process.exitCode = 1; });
