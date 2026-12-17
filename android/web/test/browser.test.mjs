import { test } from 'node:test';
import assert from 'node:assert/strict';
import { createServer } from 'node:http';
import { readFileSync } from 'node:fs';
import { resolve } from 'node:path';
import { chromium } from 'playwright';

test('bundled MRR interface loads, polls, edits and saves using the phone API', { timeout: 60000 }, async () => {
  const dir = resolve(process.env.REELER_WEB_OUT || '../app/build/generated/reelerWebAssets/web');
  const initial = { server: 'https://mrr.example', nickname: 'Reeler', command: 'reeler', alerts: true,
    lowBattery: 20, criticalBattery: 5, hotBattery: 45, overlay: true, idleSeconds: 120, feedback: true };
  const state = { config: { ...initial }, root: true, rootStatus: 'Root granted', overlayAvailable: true,
    mrr: 'Connected as spectator', mrrReady: true, serverMode: 'open', activity: 'Setup', battery: 78,
    plugged: true, charging: true, temperature: 31.5, uptime: 123, screenOn: true,
    addresses: ['192.168.0.20'], devices: [{ name: 'Test keyboard', descriptor: 'abc', external: true }],
    events: [{ time: 1000, message: 'Root access granted' }], configError: null,
    station: { title: 'Instagram Reels', activity: 'instagram', status: 'Maintenance', maintenance: true,
      accessibility: true, stats: '0 accepted physical presses', ready: false,
      controllers: [{id:'0123456789abcdef',name:'Test keyboard',captured:false}], learnStatus:'Choose a controller',
      bindings: ['NEXT','LIKE','PREVIOUS'].map((control,i)=>({control,label:['Front left','Front right','Side'][i],binding:null,connected:false,captured:false})),
      apps: [{packageId:'com.instagram.android',label:'Instagram'},{packageId:'com.google.android.youtube',label:'YouTube'},{packageId:'org.example.arcade',label:'Arcade'}], available: [{id:'instagram',title:'Instagram Reels',packageId:'com.instagram.android',enabled:true,installed:true,available:true,startup:[],buttons:{},sounds:{}},{id:'youtube',title:'YouTube Shorts',packageId:'com.google.android.youtube',enabled:true,installed:true,available:true,startup:[],buttons:{},sounds:{}}] } };
  let saves = 0, checks = 0, captures=0, taught=0, launches=0;
  const screenImage="/9j/4AAQSkZJRgABAQAAAQABAAD/2wBDABcQERQRDhcUEhQaGBcbIjklIh8fIkYyNSk5UkhXVVFIUE5bZoNvW2F8Yk5QcptzfIeLkpSSWG2grJ+OqoOPko3/2wBDARgaGiIeIkMlJUONXlBejY2NjY2NjY2NjY2NjY2NjY2NjY2NjY2NjY2NjY2NjY2NjY2NjY2NjY2NjY2NjY2NjY3/wAARCACgAFoDASIAAhEBAxEB/8QAHwAAAQUBAQEBAQEAAAAAAAAAAAECAwQFBgcICQoL/8QAtRAAAgEDAwIEAwUFBAQAAAF9AQIDAAQRBRIhMUEGE1FhByJxFDKBkaEII0KxwRVS0fAkM2JyggkKFhcYGRolJicoKSo0NTY3ODk6Q0RFRkdISUpTVFVWV1hZWmNkZWZnaGlqc3R1dnd4eXqDhIWGh4iJipKTlJWWl5iZmqKjpKWmp6ipqrKztLW2t7i5usLDxMXGx8jJytLT1NXW19jZ2uHi4+Tl5ufo6erx8vP09fb3+Pn6/8QAHwEAAwEBAQEBAQEBAQAAAAAAAAECAwQFBgcICQoL/8QAtREAAgECBAQDBAcFBAQAAQJ3AAECAxEEBSExBhJBUQdhcRMiMoEIFEKRobHBCSMzUvAVYnLRChYkNOEl8RcYGRomJygpKjU2Nzg5OkNERUZHSElKU1RVVldYWVpjZGVmZ2hpanN0dXZ3eHl6goOEhYaHiImKkpOUlZaXmJmaoqOkpaanqKmqsrO0tba3uLm6wsPExcbHyMnK0tPU1dbX2Nna4uPk5ebn6Onq8vP09fb3+Pn6/9oADAMBAAIRAxEAPwDnqKKKACiiigAooooAKKKKACiiigAooooAKKKKACiiigAooooAKKKKACiiigAooooAKKKKACiiigAooooAKKKKALmnwRz+Z5i7sYxyR61d+w23/PP/AMeNVtJ/5a/h/WtGgCv9htv+ef8A48aPsNt/zz/8eNWKKAK/2G2/55/+PGj7Dbf88/8Ax41YooAqTWVukEjLHghSRyfSsmt24/49pf8AcP8AKsKgAooooAKKKKANDSf+Wv4f1rRrO0n/AJa/h/WtGgAooooAKKKKAI7j/j2l/wBw/wAqwq3bj/j2l/3D/KsKgAooooAKKKKANDSf+Wv4f1rRrO0n/lr+H9a0aACiiigAooooAjuP+PaX/cP8qwq3bj/j2l/3D/KsKgAooooAKKKKALVjcpbb94Y7sYxVr+04f7sn5D/GsuigDU/tOH+7J+Q/xo/tOH+7J+Q/xrLooA1P7Th/uyfkP8aP7Th/uyfkP8ay6KANKXUYnhdAr5ZSBkD/ABrNoooAKKKKACiiigAooooAKKKKACiiigAooooAKKKKACiiigAooooAKKKKACiiigAooooAKKKKACiiigAooooAKKKKAP/Z";
  const server = createServer(async (req, res) => {
    res.setHeader('Content-Security-Policy', "default-src 'self'; img-src 'self' data:; frame-ancestors 'none'; object-src 'none'; base-uri 'none'");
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
      if(req.url==='/api/desktop'){
        const data=JSON.parse(body);
        let value;
        if(data.operation==='frame') value={frame:++captures,width:90,height:160,image:screenImage};
        else if(data.operation==='openApp'){
          assert.equal(data.packageId,'org.example.arcade'); launches++; value={message:'App opened'};
        } else if(data.operation==='teach'){
          assert.equal(data.packageId,'org.example.arcade');
          assert.ok(data.frame>0 && data.frame<=captures);
          assert.ok(data.x>0.1 && data.x<0.9 && data.y>0.1 && data.y<0.9);
          assert.equal(data.swipe,false);
          taught++; value={message:'Action demonstrated',step:{kind:'CLICK',target:'id:arcade_control',duration:200,x:50,y:75,toX:50,toY:25,key:66}};
        } else {res.writeHead(400);res.end(JSON.stringify({error:'Unexpected desktop operation'}));return;}
        res.end(JSON.stringify(value));return;
      }
      if (req.url === '/api/station') {
        const data = JSON.parse(body);
        if (data.operation === 'learn') {
          assert.equal(data.device,'0123456789abcdef');
          state.station.learning = data.control;
          state.station.learnStatus = 'Waiting for physical press';
        }
        if (data.operation === 'cancelLearn') {
          state.station.learning = null;
          state.station.learnStatus = 'Learning or test ended';
        }
        if (data.operation === 'select') {
          state.station.activity = data.activity;
          state.station.title = state.station.available.find(p=>p.id===data.activity).title;
        }
        if(data.operation==='saveProfile'){
          assert.equal(data.profile.packageId,'org.example.arcade');
          assert.equal(data.profile.buttons.NEXT[0].kind,'CLICK');
          assert.equal(data.profile.buttons.NEXT[0].target,'id:arcade_control');
          assert.equal(data.profile.enabled,true);
          assert.equal(taught,1);
          state.station.available.push({...data.profile,installed:true,available:true});
        }
        res.end(JSON.stringify(state)); return;
      }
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
    await page.getByRole('button', { name: 'Controller', exact: true }).click();
    await page.getByLabel('Connected external controller',{exact:true}).selectOption('0123456789abcdef');
    await page.getByRole('button', { name: 'Learn button', exact: true }).first().click();
    await page.getByText('Waiting for physical press', { exact: true }).waitFor();
    await page.getByRole('button', { name: 'End learning / test' }).click();
    await page.getByText('Learning or test ended', { exact: true }).waitFor();
    await page.getByRole('button', { name: 'Activities', exact: true }).click();
    await page.getByRole('button', { name: 'Select activity', exact: true }).last().click();
    await page.getByText('YouTube Shorts: Maintenance', { exact: true }).waitFor();
    await page.getByRole('button',{name:'Add activity',exact:true}).click();
    await page.getByLabel('Activity name',{exact:true}).fill('Arcade');
    await page.getByLabel('Chat command',{exact:true}).fill('arcade');
    const appPicker=page.getByRole('combobox',{name:'Android app',exact:true});
    await appPicker.selectOption('org.example.arcade');
    await page.getByRole('button',{name:'Open selected app',exact:true}).click();
    await page.getByText('App opened',{exact:true}).waitFor();
    assert.equal(launches,1);
    const preview=page.getByRole('img',{name:'Live phone screen'});
    await preview.waitFor();
    await page.waitForFunction(()=>document.querySelector('img[alt="Live phone screen"]')?.naturalWidth>0);
    await page.getByRole('button',{name:'Teach front left',exact:true}).click();
    await preview.click();
    await page.getByText('1. Click a learned control',{exact:true}).waitFor();
    assert.equal(taught,1);
    await page.getByLabel('Enable for rover use and MRR chat').check();
    await page.getByRole('button',{name:'Stop preview',exact:true}).click();
    await page.getByRole('button',{name:'Save activity',exact:true}).click();
    await page.getByText('Chat: reeler arcade',{exact:true}).waitFor();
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
