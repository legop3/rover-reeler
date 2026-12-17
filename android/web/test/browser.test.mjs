import { test } from 'node:test';
import assert from 'node:assert/strict';
import { createServer } from 'node:http';
import { readFileSync } from 'node:fs';
import { resolve } from 'node:path';
import { chromium } from 'playwright';

test('bundled MRR interface loads, polls, edits and saves using the phone API', { timeout: 60000 }, async () => {
  const dir = resolve(process.env.REELER_WEB_OUT || '../app/build/generated/reelerWebAssets/web');
  const initial = { server: 'https://mrr.example', nickname: 'Reeler', command: 'reeler', alerts: true,
    lowBattery: 20, criticalBattery: 5, hotBattery: 45, overlay: true };
  const state = { config: { ...initial }, root: true, rootStatus: 'Root granted', overlayAvailable: true,
    mrr: 'Connected as spectator', mrrReady: true, serverMode: 'open', activity: 'Setup', battery: 78,
    plugged: true, charging: true, temperature: 31.5, uptime: 123, screenOn: true,
    addresses: ['192.168.0.20'], devices: [{ name: 'Test keyboard', descriptor: 'abc', external: true }],
    events: [{ time: 1000, message: 'Root access granted' }], configError: null };
  let saves = 0, checks = 0;
  const server = createServer(async (req, res) => {
    res.setHeader('Content-Security-Policy', "default-src 'self'; frame-ancestors 'none'; object-src 'none'; base-uri 'none'");
    res.setHeader('X-Content-Type-Options', 'nosniff');
    if (req.url === '/api/state' && req.method === 'GET') {
      res.setHeader('Content-Type', 'application/json'); res.end(JSON.stringify(state)); return;
    }
    if (req.method === 'POST') {
      if (req.headers['x-reeler-request'] !== '1' || req.headers['content-type'] !== 'application/json') {
        res.writeHead(403); res.end(); return;
      }
      let body = ''; for await (const part of req) body += part;
      res.setHeader('Content-Type', 'application/json');
      if (req.url === '/api/config') { state.config = JSON.parse(body); saves++; res.end(JSON.stringify(state)); return; }
      if (req.url === '/api/root/check') { checks++; res.end('{"accepted":true}'); return; }
    }
    const routes = { '/': ['index.html', 'text/html'], '/app.js': ['app.js', 'application/javascript'], '/style.css': ['style.css', 'text/css'] };
    const entry = routes[req.url];
    if (!entry) { res.writeHead(404); res.end(); return; }
    res.setHeader('Content-Type', entry[1]); res.end(readFileSync(resolve(dir, entry[0])));
  });
  await new Promise(resolve => server.listen(0, '127.0.0.1', resolve));
  let browser;
  try {
    browser = await chromium.launch();
    const page = await browser.newPage({ viewport: { width: 390, height: 844 } });
    const errors = [];
    page.on('pageerror', e => errors.push(e.message));
    await page.goto('http://127.0.0.1:' + server.address().port);
    await page.getByText('78% · Charging', { exact: true }).waitFor();
    assert.ok(await page.locator('section.panel-section').count() >= 3, 'Upstream CardFrame rendered');
    const background = await page.locator('section.panel-section').first().evaluate(node => getComputedStyle(node).backgroundColor);
    assert.notEqual(background, 'rgba(0, 0, 0, 0)', 'Upstream card style loaded');
    await page.getByRole('button', { name: 'Check root again' }).click();
    await page.getByText('Root check requested.', { exact: true }).waitFor();
    assert.equal(checks, 1);
    await page.getByRole('button', { name: 'Settings', exact: true }).click();
    const nickname = page.getByLabel('Bot nickname');
    await nickname.fill('New station');
    await page.waitForTimeout(3000);
    assert.equal(await nickname.inputValue(), 'New station', 'Polling must not erase edits');
    await page.getByRole('button', { name: 'Save configuration' }).click();
    await page.getByText('Configuration saved.', { exact: true }).waitFor();
    assert.equal(saves, 1);
    assert.deepEqual(state.config, { ...initial, nickname: 'New station' });
    await page.getByRole('button', { name: 'Diagnostics', exact: true }).click();
    await page.getByText('Test keyboard', { exact: true }).waitFor();
    await page.getByText('Root access granted', { exact: true }).waitFor();
    await page.getByLabel('Page theme').selectOption('hazard-stripes');
    assert.ok(await page.locator('main.page-theme-hazard-stripes').count());
    await page.reload();
    await page.locator('main.page-theme-hazard-stripes').waitFor();
    assert.deepEqual(errors, []);
  } finally {
    await browser?.close();
    await new Promise(resolve => server.close(resolve));
  }
});
