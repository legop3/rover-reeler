import { frames } from './fixtures/h264.mjs';
import { test } from 'node:test';
import assert from 'node:assert/strict';
import { createServer } from 'node:http';
import { readFileSync } from 'node:fs';
import { resolve } from 'node:path';
import { chromium } from 'playwright';

test('bundled MRR interface loads, polls, edits and saves using the phone API', { timeout: 60000 }, async () => {
  const dir = resolve(process.env.REELER_WEB_OUT || '../app/build/generated/reelerWebAssets/web');
  const initial = { server: 'https://mrr.example', nickname: 'Reeler', command: 'reeler', alerts: true,
    lowBattery: 20, criticalBattery: 5, hotBattery: 45, overlay: true, idleSeconds: 120, feedback: true, powerAnnouncements:'ALL',attention:{beacon:true,beaconSeconds:30,screen:true,torch:true,beep:true,attract:false,intervalSeconds:300,attractSeconds:15,audienceOnly:true,attractSound:false} };
  const state = { config: { ...initial }, root: true, rootStatus: 'Root granted', overlayAvailable: true,
    provisioning:{busy:false,ready:true,checks:[{label:'Accessibility',ready:true},{label:'Camera',ready:true},{label:'Bluetooth scanning',ready:true}]},
    mrr: 'Connected as spectator', mrrReady: true, serverMode: 'open', activity: 'Setup', battery: 78,
    plugged: true, charging: true, temperature: 31.5, uptime: 123, screenOn: true,
    addresses: ['192.168.0.20'], devices: [{ name: 'Test keyboard', descriptor: 'abc', external: true }],
    events: [{ time: 1000, message: 'Root access granted' }], configError: null,
    photos:{items:[],bytes:0,total:0,offset:0,pageSize:24,revision:0,temporaryBytes:0},
    build:{versionName:'0.5.0-dev.31',versionCode:1031,revision:'test-revision'},
    update:{phase:'AVAILABLE',detail:'Update 0.5.0-dev.32 available',automatic:false,availableVersion:'0.5.0-dev.32',availableCode:1032,bytes:0,totalBytes:1234,lastCheck:0,requested:false},
    station: { title: 'Instagram Reels', activity: 'instagram', status: 'Maintenance', maintenance: true,
      accessibility: true, stats: '0 accepted physical presses', ready: false, photoBooth:{front:true,back:true,permission:true},
      controllers: [{id:'0123456789abcdef',name:'Test keyboard',captured:false,transport:'HID'}, {id:'ble-010203040506',name:'Reeler Controller 040506',captured:false,transport:'BLE',diagnostics:{firmware:'1.0.0-dev.1',rssi:-42,uptimeMinutes:5,receivedPresses:3}}], nativeBle:{scan:'Listening',advertising:'Broadcasting',permissions:true,received:3,duplicates:8,stale:0,acknowledged:3}, learnStatus:'Choose a controller',
      bindings: ['NEXT','LIKE','PREVIOUS'].map((control,i)=>({control,label:['Front left','Front right','Side'][i],binding:null,connected:false,captured:false})),
      apps: [{packageId:'com.instagram.android',label:'Instagram'},{packageId:'com.google.android.youtube',label:'YouTube'},{packageId:'org.example.arcade',label:'Arcade'}], available: [{id:'instagram',title:'Instagram Reels',packageId:'com.instagram.android',enabled:true,installed:true,available:true,startup:[],buttons:{},sounds:{}},{id:'youtube',title:'YouTube Shorts',packageId:'com.google.android.youtube',enabled:true,installed:true,available:true,startup:[],buttons:{},sounds:{}}] } };
  let saves = 0, checks = 0, captures=0, taught=0, launches=0, inspected=0, burstVideo=null, activeGestures=0, booths=0;
  const learnedDevices=[], updateOperations=[];
  const server = createServer(async (req, res) => {
    res.setHeader('Content-Security-Policy', "default-src 'self'; img-src 'self' data: https://files.catbox.moe https://i.ibb.co; media-src 'self' blob:; frame-ancestors 'none'; object-src 'none'; base-uri 'none'");
    res.setHeader('X-Content-Type-Options', 'nosniff');
    if (req.url === '/api/state' && req.method === 'GET') {
      res.setHeader('Content-Type', 'application/json'); res.end(JSON.stringify(state)); return;
    }
    if(req.url==='/api/photos?offset=24'&&req.method==='GET'){
      res.setHeader('Content-Type','application/json');res.end(JSON.stringify({...state.photos,offset:24,items:[{id:'a'.repeat(32),title:'Older booth photo',created:1000,storage:'HOSTED',downloadable:false,state:'SHARED',url:'https://files.catbox.moe/old.jpg'}]}));return;
    }
    if (req.method === 'POST') {
      if (req.headers['x-reeler-request'] !== '1' || req.headers['content-type'] !== 'application/json') {
        res.writeHead(403); res.end(); return;
      }
      let body = ''; for await (const part of req) body += part;
      res.setHeader('Content-Type', 'application/json');
      if(req.url==='/api/video'){
        res.setHeader('Content-Type','video/h264');
        res.setHeader('X-Reeler-Stream',String(++captures));
        res.setHeader('X-Reeler-Video-Format','scrcpy');
        // Real H.264 access units, delivered continuously at their encoded rate.
        let index=0;
        const packet=(bytes,pts,config=false,key=false)=>{
          const header=Buffer.alloc(12);
          header.writeBigUInt64BE(config?1n<<63n:BigInt(pts)|(key?1n<<62n:0n),0);
          header.writeUInt32BE(bytes.length,8);
          const data=Buffer.concat([header,bytes]);
          res.write(data.subarray(0,7));res.write(data.subarray(7));
        };
        const tick=()=>{
          const frame=frames[index%frames.length],pts=index*66667;
          if(index%frames.length===0){
            const offset=frame.indexOf(Buffer.from('00000165','hex'));
            if(offset>0){packet(frame.subarray(0,offset),0,true);packet(frame.subarray(offset),pts,false,true);}
            else packet(frame,pts,false,true);
          }else packet(frame,pts);
          index++;
        };
        res.flushHeaders();tick();
        const timer=setInterval(tick,67);
        const burst=()=>{for(let i=0;i<45;i++)tick();};
        burstVideo=burst;
        res.on('close',()=>{clearInterval(timer);if(burstVideo===burst)burstVideo=null;});
        return;
      }
      if(req.url==='/api/desktop'){
        const data=JSON.parse(body);
        let value;
        if(data.operation==='openApp'){
          assert.equal(data.packageId,'org.example.arcade'); launches++; value={message:'App opened'};
        } else if(data.operation==='gesture'){
          assert.equal(state.station.maintenance,false);assert.ok(data.stream>0);activeGestures++;value={message:'Tap sent'};
        } else if(data.operation==='inspectElements'){
          inspected++;
          assert.equal(data.packageId,'org.example.arcade');assert.ok(data.stream>0 && data.stream<=captures);
          const target='ui:'+JSON.stringify({id:'org.example.arcade:id/play',description:'Play',role:'android.widget.Button'});
          value={message:'Choose the element to record',elements:[{target,label:'Play',id:'org.example.arcade:id/play',role:'Button',description:'Play',x:0.3,y:0.3,width:0.4,height:0.4,count:1}]};
        } else if(data.operation==='testStartup'){
          assert.equal(data.packageId,'org.example.arcade');
          assert.deepEqual(data.steps,[]);
          assert.equal(data.readyTarget,'');
          value={message:'Startup successful: Arcade ready'};
        } else if(data.operation==='testAction'){
          assert.equal(data.packageId,'org.example.arcade');
          assert.deepEqual(data.steps.map(s=>s.kind),['CLICK','SWIPE','TAP']);
          assert.equal(JSON.parse(data.steps[0].target.slice(3)).description,'Play');
          value={message:'Test action completed'};
        } else if(data.operation==='teach'){
          assert.equal(data.packageId,'org.example.arcade');
          assert.ok(data.stream>0 && data.stream<=captures);
          assert.ok(data.x>0.1 && data.x<0.9 && data.y>0.1 && data.y<0.9);
          assert.equal(data.swipe,false);
          taught++; value={message:'Action demonstrated',step:{kind:'TAP',target:'',duration:200,x:50,y:75,toX:50,toY:25,key:66}};
        } else {res.writeHead(400);res.end(JSON.stringify({error:'Unexpected desktop operation'}));return;}
        res.end(JSON.stringify(value));return;
      }
      if (req.url === '/api/station') {
        const data = JSON.parse(body);
        if(data.operation==='retryPhoto')assert.equal(data.id,'a'.repeat(32));
        if(data.operation==='checkUpdate'){
          updateOperations.push('check');state.update.phase='AVAILABLE';
        }
        if(data.operation==='autoUpdate'){
          updateOperations.push('auto:'+data.enabled);state.update.automatic=data.enabled;state.config.autoUpdate=data.enabled;
        }
        if(data.operation==='installUpdate'){
          updateOperations.push('install');state.update={...state.update,phase:'READY',detail:'Verified APK ready',requested:true,waiting:'Waiting for the phone to sleep'};
        }
        if(data.operation==='cancelUpdate'){
          updateOperations.push('cancel');state.update.requested=false;state.update.waiting=null;state.update.phase='AVAILABLE';state.update.detail='Update 0.5.0-dev.32 available';
        }
        if (data.operation === 'learn') {
          learnedDevices.push(data.device);
          assert.ok(['ble-010203040506','0123456789abcdef'].includes(data.device));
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
        if(data.operation==='saveProfile'&&data.profile.kind==='PHOTO_BOOTH'){
          assert.equal(data.profile.id,'photo');assert.equal(data.profile.enabled,true);
          assert.equal(data.profile.packageId,'');assert.deepEqual(data.profile.buttons,{});
          assert.equal(data.profile.photo.countdown,4);assert.equal(data.profile.photo.countdownSound,false);assert.equal(data.profile.photo.sharing,true);assert.equal(data.profile.photo.provider,'catbox');assert.equal(data.profile.photo.apiKey,'');
          assert.equal(data.profile.photo.stripCount,3);assert.equal(data.profile.photo.stripInterval,2);assert.equal(data.profile.photo.stripGrid,true);assert.equal(data.profile.photo.sessionBranding,true);
          booths++;state.station.available.push({...data.profile,installed:true,available:true,unavailableReason:''});
        } else if(data.operation==='saveProfile'){
          assert.equal(data.profile.packageId,'org.example.arcade');
          assert.equal(data.profile.buttons.NEXT[0].kind,'CLICK');
          assert.equal(JSON.parse(data.profile.buttons.NEXT[0].target.slice(3)).description,'Play');
          assert.equal(data.profile.buttons.NEXT[2].kind,'TAP');
          assert.equal(data.profile.buttons.NEXT[1].kind,'SWIPE');
          assert.equal(data.profile.buttons.NEXT[1].toY,20);
          assert.equal(data.profile.enabled,true);
          assert.equal(taught,1);
          state.station.available.push({...data.profile,installed:true,available:true});
        }
        if(data.operation==='openApp'&&data.activity==='photo'){
          state.station.photoBooth.permission=true;
          state.station.available.find(p=>p.id==='photo').available=true;
          state.station.available.find(p=>p.id==='photo').unavailableReason='';
          state.station.setupProfile='photo';state.station.setupStatus='Launch requested; check the phone screen';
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
    browser = await chromium.launch({ channel: 'chrome' });
    const page = await browser.newPage({ viewport: { width: 390, height: 844 } });
    const errors = [];
    page.on('pageerror', e => errors.push(e.message));
    await page.goto('http://127.0.0.1:' + server.address().port);
    assert.equal(await page.evaluate(() => !!window.MediaSource?.isTypeSupported('video/mp4; codecs="avc1.42C00A"')), true,
      'The integration browser must support the H.264 Constrained Baseline fixture');
    await page.getByText('78% · Charging', { exact: true }).waitFor();
    assert.equal(await page.getByRole('button',{name:'Check for updates',exact:true}).count(),0);
    await page.getByRole('button',{name:'Settings',exact:true}).click();
    await page.getByText('Version code 1031 · test-revision',{exact:true}).waitFor();
    await page.getByRole('button',{name:'Check for updates',exact:true}).click();
    const autoUpdate=page.getByRole('checkbox',{name:'Install updates automatically while the phone is asleep'});
    await autoUpdate.click();
    await page.waitForFunction(()=>Array.from(document.querySelectorAll('input[type=checkbox]')).some(e=>e.checked&&e.parentElement.textContent.includes('Install updates automatically')));
    await autoUpdate.click();
    await page.waitForFunction(()=>Array.from(document.querySelectorAll('input[type=checkbox]')).some(e=>!e.checked&&e.parentElement.textContent.includes('Install updates automatically')));
    await page.getByRole('button',{name:'Install update',exact:true}).click();
    await page.getByRole('button',{name:'Confirm update',exact:true}).click();
    await page.getByText('Verified APK ready',{exact:true}).waitFor();
    await page.getByText('Waiting for the phone to sleep',{exact:true}).waitFor();
    await page.getByRole('button',{name:'Cancel pending installation',exact:true}).click();
    await page.getByRole('button',{name:'Cancel pending installation',exact:true}).waitFor({state:'hidden'});
    assert.deepEqual(updateOperations,['check','auto:true','auto:false','install','cancel']);
    await page.getByRole('button',{name:'Overview',exact:true}).click();
    assert.equal(await page.getByRole('button',{name:'Check for updates',exact:true}).count(),0);
    assert.ok(await page.locator('section.panel-section').count() >= 3, 'Upstream CardFrame rendered');
    const background = await page.locator('section.panel-section').first().evaluate(node => getComputedStyle(node).backgroundColor);
    assert.notEqual(background, 'rgba(0, 0, 0, 0)', 'Upstream card style loaded');
    await page.getByText('Android setup complete',{exact:true}).waitFor();
    state.provisioning={busy:false,ready:false,checks:[{label:'Bluetooth scanning',ready:false,detail:'Grant failed'}]};
    await page.getByText('Grant failed',{exact:true}).waitFor();
    await page.getByRole('button', { name: 'Check root again' }).click();
    await page.getByText('Root check requested.', { exact: true }).waitFor();
    assert.equal(checks, 1);
    state.provisioning={busy:false,ready:true,checks:[{label:'Bluetooth scanning',ready:true}]};
    await page.getByRole('button', { name: 'Controller', exact: true }).click();
    await page.getByLabel('Connected external controller',{exact:true}).selectOption('ble-010203040506');
    await page.getByText('Firmware: 1.0.0-dev.1 · Signal: -42 dBm',{exact:true}).waitFor();
    await page.getByRole('button', {name:'Learn button',exact:true}).first().click();
    await page.getByText('Waiting for physical press',{exact:true}).waitFor();
    await page.getByRole('button',{name:'End learning / test'}).click();
    await page.getByText('Learning or test ended',{exact:true}).waitFor();
    await page.getByLabel('Connected external controller',{exact:true}).selectOption('0123456789abcdef');
    await page.getByRole('button', { name: 'Learn button', exact: true }).first().click();
    await page.getByText('Waiting for physical press', { exact: true }).waitFor();
    await page.getByRole('button', { name: 'End learning / test' }).click();
    await page.getByText('Learning or test ended', { exact: true }).waitFor();
    assert.deepEqual(learnedDevices,['ble-010203040506','0123456789abcdef']);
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
    const preview=page.locator('video[aria-label="Live phone screen"]');
    await preview.waitFor();
    try{await page.waitForFunction(()=>document.querySelector('video[aria-label="Live phone screen"]')?.videoWidth>0,undefined,{timeout:12000});}
    catch(e){throw Error('H264 playback failed: '+JSON.stringify(await preview.evaluate(v=>({error:v.error?.message,src:v.currentSrc,ready:v.readyState,buffered:v.buffered.length,codec:MediaSource.isTypeSupported('video/mp4; codecs="avc1.42E01E"')})))+'; '+(await page.locator('body').innerText()).slice(-2500)+'; JS: '+errors.join('; '),{cause:e});}
    const startTime=await preview.evaluate(v=>v.currentTime);
    await page.waitForFunction(t=>{
      const video=document.querySelector('video[aria-label="Live phone screen"]');
      return video.currentTime>t+0.2 && video.getVideoPlaybackQuality().totalVideoFrames>=3;
    },startTime);
    // Inject a real burst of encoded data instead of relying on a live
    // player retaining old history. Confirm decoded playback advances and
    // the playhead stays close to the newest buffered frame.
    const beforeBurst=await preview.evaluate(v=>({frames:v.getVideoPlaybackQuality().totalVideoFrames,time:v.currentTime}));
    assert.ok(burstVideo,'Video stream is active');
    burstVideo();
    await page.waitForFunction(previous=>{
      const v=document.querySelector('video[aria-label="Live phone screen"]');
      return !v.paused && v.buffered.length>0 && v.getVideoPlaybackQuality().totalVideoFrames>previous.frames+3
        && v.currentTime>previous.time+0.2 && v.buffered.end(v.buffered.length-1)-v.currentTime<0.6;
    },beforeBurst,{timeout:5000});
    await page.getByRole('button',{name:'Teach startup',exact:true}).click();
    await page.getByRole('button',{name:'Test startup',exact:true}).first().click();
    await page.getByText('Startup successful: Arcade ready',{exact:true}).waitFor();
    await page.getByRole('button',{name:'Teach front left',exact:true}).click();
    await page.locator('video[aria-label="Live phone screen"][aria-disabled="false"]').waitFor();
    const selectedStream=await preview.getAttribute('data-stream');
    await preview.click();
    try{await page.getByRole('group',{name:'Detected elements'}).getByText('Play',{exact:true}).waitFor({timeout:5000});}
    catch(e){throw Error('Element picker failed: inspections='+inspected+', stream before='+selectedStream+', now='+await preview.getAttribute('data-stream')+'; '+(await page.locator('body').innerText()).slice(-2500)+'; JS: '+errors.join('; '),{cause:e});}
    assert.equal(taught,0,'Element selection must not send a coordinate tap');
    await page.getByRole('button',{name:'Add selected element'}).click();
    await page.getByText('1. Click Play',{exact:true}).waitFor();
    await page.getByRole('button',{name:'Add swipe up',exact:true}).click();
    await page.getByText('2. Swipe up',{exact:true}).waitFor();
    const positionMode=page.getByRole('button',{name:'Record position / swipe'});
    await positionMode.click();
    await page.waitForFunction(()=>document.querySelector('button[aria-pressed="true"]')?.textContent==='Record position / swipe'||Array.from(document.querySelectorAll('button[aria-pressed="true"]')).some(b=>b.textContent==='Record position / swipe'));
    await page.locator('video[aria-label="Live phone screen"][aria-disabled="false"]').waitFor();
    // A stream reconnect between pointer-down and pointer-up is deliberately
    // ignored by the app. Retry the test's tap only if no request was accepted.
    for(let attempt=0;attempt<3&&taught===0;attempt++){
      await preview.click();
      try { await page.getByText('3. Tap position',{exact:true}).waitFor({timeout:1500}); }
      catch(e){if(taught>0)throw e;}
    }
    await page.getByText('3. Tap position',{exact:true}).waitFor();
    assert.equal(taught,1);
    await page.getByRole('button',{name:'Test front left',exact:true}).click();
    await page.getByText('Test action completed',{exact:true}).first().waitFor();
    await page.getByLabel('Enable for rover use and MRR chat').check();
    await page.getByRole('button',{name:'Stop preview',exact:true}).click();
    await page.getByRole('button',{name:'Save activity',exact:true}).click();
    await page.getByText('Chat: reeler arcade',{exact:true}).waitFor();
    await page.getByRole('button',{name:'Add Photo Booth',exact:true}).click();
    await page.getByLabel('Countdown (seconds)',{exact:true}).fill('4');
    assert.equal(await page.getByLabel('Play countdown sounds').isChecked(),true);
    await page.getByLabel('Play countdown sounds').uncheck();
    await page.getByLabel('Pictures per capture').selectOption('3');
    await page.getByLabel('Seconds between pictures').fill('2');
    await page.getByLabel('Grid instead of vertical strip').check();
    await page.getByLabel('Include MRR server and active rover context').check();
    await page.getByLabel('Upload captured photos and post them in MRR chat').check();
    assert.equal(await page.getByLabel('Hosting provider').inputValue(),'catbox');
    assert.equal(await page.getByLabel('ImgBB API key').count(),0);
    await page.getByRole('button',{name:'Save activity',exact:true}).click();
    await page.getByText('Chat: reeler photo',{exact:true}).waitFor();
    state.photos={...state.photos,total:25,bytes:138412032,revision:1};
    await page.getByRole('button',{name:'Photos',exact:true}).click();
    await page.getByText('132.0 MB stored locally. No library quota. Local photos are never evicted automatically.',{exact:true}).waitFor();
    await page.getByRole('button',{name:'Older photos',exact:true}).click();
    await page.getByText('Hosted only. No local image was saved.',{exact:true}).waitFor();
    await page.getByRole('button',{name:'Send to chat again',exact:true}).click();
    await page.getByRole('button',{name:'Confirm share',exact:true}).click();
    await page.getByRole('button',{name:'Newer photos',exact:true}).click();
    assert.equal(booths,1);
    await page.getByRole('button',{name:'Activities',exact:true}).click();
    await page.getByRole('button',{name:'Preview Photo Booth',exact:true}).click();
    await page.getByText('Launch requested; check the phone screen',{exact:true}).waitFor();
    state.station.maintenance=false;state.station.status='Ready';state.station.ready=true;
    await page.getByRole('button',{name:'Phone screen',exact:true}).click();
    await page.locator('video[aria-label="Live phone screen"][aria-disabled="false"]').waitFor({timeout:12000});
    await page.locator('video[aria-label="Live phone screen"]').click();
    await page.getByText('Tap sent',{exact:true}).waitFor();
    assert.equal(activeGestures,1);assert.equal(state.station.maintenance,false);
    await page.getByRole('button', { name: 'Settings', exact: true }).click();
    const nickname = page.getByLabel('Bot nickname');
    await nickname.fill('New station');
    await page.getByLabel('Power announcements',{exact:true}).selectOption('PLUGGED_IN');
    await page.waitForTimeout(3000);
    assert.equal(await nickname.inputValue(), 'New station', 'Polling must not erase edits');
    await page.getByRole('button', { name: 'Save configuration' }).click();
    await page.getByText('Configuration saved.', { exact: true }).waitFor();
    assert.equal(saves, 1);
    assert.deepEqual(state.config, { ...initial, nickname: 'New station', powerAnnouncements:'PLUGGED_IN' });
    assert.equal(await page.getByLabel('Power announcements',{exact:true}).inputValue(),'PLUGGED_IN');
    await page.getByRole('button', { name: 'Diagnostics', exact: true }).click();
    await page.getByText('Test keyboard', { exact: true }).waitFor();
    assert.equal(await page.getByRole('button',{name:'Check for updates',exact:true}).count(),0);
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
