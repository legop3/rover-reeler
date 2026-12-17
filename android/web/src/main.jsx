import React, { useEffect, useId, useRef, useState } from 'react';
import { createRoot } from 'react-dom/client';
import CardFrame from '@mrr/components/CardFrame/index.jsx';
import { PAGE_THEME_OPTIONS, getPageThemeClass, normalizePageThemeKey } from '@mrr/themes/catalog.js';
import { themeGapClass } from '@mrr/themes/layout.js';
import { api } from './api.js';
import JMuxer from 'jmuxer';
import { maintainLiveEdge } from './live-video.js';
import { screenMuxer } from './screen-packets.js';
import './style.css';

const Button = ({ children, ...props }) => <button type="button" className="button-dark px-3 py-2 disabled:opacity-50" {...props}>{children}</button>;
const Card = ({ children, ...props }) => <CardFrame bodyClassName="p-3 space-y-3" {...props}>{children}</CardFrame>;
// Label only the primary form control. Select option text and secondary
// controls (such as the inspected-target picker) are not part of its name.
function Field({ label, children }) {
  const id = useId();
  const [primary, ...additional] = React.Children.toArray(children);
  return <div className="flex min-w-0 flex-col gap-1 text-sm">
    <label className="text-slate-300" htmlFor={id}>{label}</label>
    {React.isValidElement(primary) ? React.cloneElement(primary, { id }) : primary}
    {additional}
  </div>;
}
const Input = ({ value, onChange, ...props }) => <input className="field-input min-w-0 w-full px-2 py-2" value={value} onChange={e => onChange(e.target.value)} {...props} />;
const Check = ({ label, checked, onChange, disabled }) => <label className="flex items-center gap-2 text-sm"><input type="checkbox" className="size-5" checked={checked} disabled={disabled} onChange={e => onChange(e.target.checked)} />{label}</label>;
const Muted = ({ children }) => <p className="text-sm text-slate-400">{children}</p>;
const editable = config => Object.fromEntries(['server', 'nickname', 'command', 'alerts', 'lowBattery',
  'criticalBattery', 'hotBattery', 'overlay', 'idleSeconds', 'feedback', 'powerAnnouncements','attention'].map(key => [key, config[key] ??
    ({ idleSeconds: 120, feedback: true, powerAnnouncements: 'ALL', attention:{beacon:true,beaconSeconds:30,screen:true,torch:true,beep:true,attract:false,intervalSeconds:300,attractSeconds:15,audienceOnly:true,attractSound:false} })[key]]));
function readTheme() {
  try { return normalizePageThemeKey(localStorage.getItem('reeler-theme')); } catch { return 'black'; }
}

/** The installed-build card owns both manual and automatic update controls.
 * A download or package replacement outlives a single HTTP request. */
function InstalledBuild({s,operate,busy,online,dirty}) {
  const [confirm,setConfirm]=useState(false);
  const update=s?.update;
  const working=['CHECKING','DOWNLOADING','INSTALLING'].includes(update?.phase);
  const canInstall=update?.availableVersion&&['AVAILABLE','READY','ERROR'].includes(update.phase);
  const disabled=busy||!online||working;
  const percent=update?.totalBytes>0?Math.min(100,Math.floor(100*update.bytes/update.totalBytes)):0;
  useEffect(()=>{setConfirm(false)},[update?.availableCode]);
  return <Card title="Installed build" meta={s?.build?.versionName||"Checking…"}>
    <Muted>{s?.build?`Version code ${s.build.versionCode} · ${s.build.revision}`:"The installed service has not reported its build yet."}</Muted>
    {update&&<>
      <p role="status" className="text-sm">{update.detail}</p>
      {update.phase==='DOWNLOADING'&&<progress aria-label="APK download progress" className="w-full" value={percent} max={100}/>}
      {update.waiting&&<Muted>{update.waiting}</Muted>}
      {update.lastResult&&<Muted>{update.lastResult}</Muted>}
      {update.automaticBlocked&&<Muted>Automatic retry is disabled for this failed release. You can retry manually.</Muted>}
      {update.lastCheck>0&&<Muted>Last checked: {new Date(update.lastCheck).toLocaleString()}</Muted>}
      <div className="flex flex-wrap gap-2">
        <Button disabled={disabled||update.requested} onClick={()=>operate('checkUpdate')}>Check for updates</Button>
        {canInstall&&<Button disabled={disabled||!s.root||dirty||update.requested} onClick={()=>setConfirm(true)}>Install update</Button>}
        {update.requested&&!update.automatic&&!working&&<Button disabled={busy||!online} onClick={()=>operate('cancelUpdate')}>Cancel pending installation</Button>}
      </div>
      {confirm&&canInstall&&<div className="space-y-2">
        <Muted>Install {update.availableVersion} from the official Reeler release? Reeler will wait for maintenance or sleep, preserve saved data, and restart. The connection will briefly disappear.</Muted>
        <Button disabled={disabled||!s.root||dirty} onClick={async()=>{if(await operate('installUpdate'))setConfirm(false)}}>Confirm update</Button> <Button onClick={()=>setConfirm(false)}>Cancel</Button>
      </div>}
      {dirty&&<Muted>Save or discard configuration edits before installing.</Muted>}
      <Check label="Install updates automatically while the phone is asleep" checked={!!update.automatic}
        disabled={busy||!online||update.requested||update.phase==='INSTALLING'}
        onChange={value=>operate('autoUpdate',{enabled:value})}/>
      <Muted>Checks automatically every six hours. Installs only when no controller, screen or photo operation is in progress and the phone has enough power. This is a development build; the public signing key does not authenticate the publisher.</Muted>
    </>}
    <a className="text-sm" href="https://github.com/legop3/rover-reeler/releases/latest" target="_blank" rel="noreferrer">Latest APK release</a>
  </Card>;
}

function Overview({ s, rootCheck, checking, operate, busy, online }) {
  if (!s) return <Card title="Overview">Waiting for appliance service…</Card>;
  const values = [
    ['Root', s.root ? 'Granted' : 'Required'], ['MRR', s.mrr],
    ['Battery', (s.battery == null ? 'Unknown' : s.battery + '%') + (s.charging ? ' · Charging' : s.plugged ? ' · Plugged in' : '')],
    ['Temperature', s.temperature == null ? 'Unknown' : s.temperature + ' °C'],
    ['Activity', s.activity], ['Display', s.screenOn ? 'On' : 'Asleep'],
    ['Server mode', s.serverMode || 'Unknown'],
    ['MRR drivers',s.audience?.connected?s.audience.drivers:'Unknown'],
    ['Phone uptime', Math.floor(s.uptime / 3600) + 'h ' + Math.floor(s.uptime / 60) % 60 + 'm'],
  ];
  return <>
    <Card title="Overview" meta={s.root ? 'Setup' : 'Root required'}>
      <div className="grid grid-cols-2 sm:grid-cols-4 gap-3" aria-live="polite">
        {values.map(([label, value]) => <div key={label} className="min-w-0">
          <div className="text-xs text-slate-400">{label}</div><div className="text-base font-semibold break-words">{value}</div>
        </div>)}
      </div>
      <div className="border-t border-neutral-700 pt-2">
        <Muted>Remote access</Muted>
        {s.addresses.length ? s.addresses.map(ip => <div key={ip} className="text-sm break-all">http://{ip}:8080</div>) : <Muted>No LAN address detected.</Muted>}
      </div>
    </Card>
    {s.station && <Card title="Appliance" meta={s.station.maintenance ? 'Maintenance' : s.station.ready ? 'Ready' : 'Active'}>
      <p className="font-semibold">{s.station.title}</p>
      <p>{s.station.status}</p>
      <Muted>{s.station.bindings.filter(b => b.binding).length}/3 controls learned · {s.station.bindings.filter(b => b.connected).length}/3 connected</Muted>
      <Muted>{s.station.accessibility ? 'Media accessibility connected' : 'Waiting for automatic accessibility setup. See Root access.'}</Muted>
      <div className="flex flex-wrap gap-2">
        <Button disabled={busy||!online||s.station.maintenance||!s.config.attention?.beacon} onClick={()=>operate('beacon')}>Start beacon</Button>
        {s.station.maintenance
          ? <Button disabled={busy || !online || !s.root || !(s.station.canResume ?? (s.station.accessibility && !s.station.bindings.some(b => !b.binding) && s.station.available.some(m => m.id === s.station.activity && m.available)))} onClick={() => operate('resume')}>Resume appliance</Button>
          : <Button disabled={busy || !online} onClick={() => operate('maintenance')}>Enter maintenance</Button>}
      </div>
      {s.station.lastAction&&<p className="text-sm">Last physical action: {s.station.lastAction.control} · {s.station.lastAction.state}: {s.station.lastAction.message}</p>}
      {s.station.pendingControl&&<Muted>Pending: {s.station.pendingControl}.</Muted>}
      {s.station.lastAction?.queueMs!=null&&<Muted>Last action: {s.station.lastAction.queueMs} ms waiting, {s.station.lastAction.executionMs} ms execution.</Muted>}
      <Muted>Maintenance releases controller grabs and stops automatic foreground and display management.</Muted>
      <Muted>{s.station.stats}</Muted>
    </Card>}
    <Card title="Root access" actions={<Button onClick={rootCheck} disabled={checking||s.provisioning?.busy}>{checking||s.provisioning?.busy ? 'Checking…' : 'Check root again'}</Button>}>
      <p className={s.root ? 'text-green-300 text-sm' : 'text-amber-300 text-sm'}>{s.rootStatus}</p>
      <Muted>Approve the root manager request once. Reeler sets up its Android permissions and services automatically.</Muted>
      {s.provisioning&&<div className="space-y-2">
        <p className="text-sm font-semibold">{s.provisioning.ready?'Android setup complete':s.provisioning.busy?'Configuring Android automatically…':s.root?'Waiting for automatic Android setup':'Waiting for root'}</p>
        {s.provisioning.checks.map(check=><div key={check.label} className="flex flex-wrap justify-between gap-1 text-sm">
          <span>{check.label}</span><span className={check.ready?'text-green-300':'text-amber-300'}>{check.ready?'Ready':check.detail||'Pending'}</span>
        </div>)}
      </div>}
      {s.configError && <p className="text-red-300">{s.configError}</p>}
    </Card>
  </>;
}
function Settings({ s, draft, edit, save, discard, busy, dirty, online }) {
  if (!draft) return <Card title="Configuration">Waiting for configuration…</Card>;
  const disabled = busy || !online || Boolean(s?.configError);
  return <form className={'flex flex-col ' + themeGapClass} onSubmit={save}>
    <fieldset disabled={disabled} className={'flex min-w-0 flex-col ' + themeGapClass}>
      <Card title="MRR connection" meta={s?.mrrReady ? 'Connected' : null}>
        <Field label="Server URL"><Input name="server" type="url" value={draft.server} onChange={v => edit('server', v)} placeholder="https://your-rover-server.example" /></Field>
        <div className="grid sm:grid-cols-2 gap-3">
          <Field label="Bot nickname"><Input name="nickname" maxLength={32} required value={draft.nickname} onChange={v => edit('nickname', v)} /></Field>
          <Field label="Command name"><Input name="command" maxLength={24} required value={draft.command} onChange={v => edit('command', v)} /></Field>
        </div>
        <Muted>Chat commands: {draft.command} lists available activity commands. Use the beacon command to locate the station if enabled. Use {draft.command} status for availability, {draft.command} modes for the activity list and {draft.command} stats for usage. Resume maintenance here, not in chat.</Muted>
      </Card>
      <Card title="Health alerts">
        <Check label="Announce appliance health in MRR chat" checked={draft.alerts} onChange={v => edit('alerts', v)} />
        <Field label="Power announcements">
          <select className="field-input px-2 py-2" value={draft.powerAnnouncements} disabled={!draft.alerts} onChange={e=>edit('powerAnnouncements',e.target.value)}>
            <option value="ALL">All power and charging changes</option>
            <option value="PLUGGED_IN">Only when plugged in</option>
            <option value="OFF">Disabled</option>
          </select>
        </Field>
        <Muted>Plugged-in only sends one message when external power returns. Unplugging and charging-state changes remain in diagnostics. Battery level and temperature warnings are independent of this selection.</Muted>
        <div className="grid sm:grid-cols-3 gap-3">
          {[
            ['lowBattery', 'Low battery (%)', 2, 80],
            ['criticalBattery', 'Critical battery (%)', 1, 30],
            ['hotBattery', 'High temperature (°C)', 35, 60],
          ].map(([key, label, min, max]) => <Field key={key} label={label}>
            <Input name={key} type="number" min={min} max={max} required value={draft[key]} onChange={v => edit(key, v === '' ? '' : Number(v))} />
          </Field>)}
        </div>
      </Card>
      <Card title="Display and sound">
        <Field label="Idle timeout (seconds)"><Input name="idleSeconds" type="number" min={15} max={86400} required
          value={draft.idleSeconds} onChange={v => edit('idleSeconds', v === '' ? '' : Number(v))} /></Field>
        <Muted>Physical input resets the idle timer. Live screen viewing and photo capture hold the display. The first press after sleep only wakes the phone; press again once the activity is ready.</Muted>
        <Check label="Play sound feedback on accepted physical presses" checked={draft.feedback} onChange={v => edit('feedback', v)} />
      </Card>
      <Card title="Beacon and attract mode">
        <Muted>Beacon helps rovers locate the phone. Flashes are limited to two per second; avoid use near people sensitive to flashing lights.</Muted>
        {[['beacon','Enable chat beacon'],['screen','Flash screen'],['torch','Flash camera light'],['beep','Play beacon beeps'],['attract','Enable periodic attract mode'],['audienceOnly','Only attract when MRR has drivers'],['attractSound','Play attract sound']].map(([key,label])=><Check key={key} label={label} checked={!!draft.attention?.[key]} onChange={v=>edit('attention',{...draft.attention,[key]:v})}/>)}
        {[['beaconSeconds','Beacon duration (seconds)',5,30],['intervalSeconds','Attract interval (seconds)',60,86400],['attractSeconds','Attract duration (seconds)',5,30]].map(([key,label,min,max])=><Field key={key} label={label}><Input type="number" min={min} max={max} value={draft.attention?.[key]??min} onChange={v=>edit('attention',{...draft.attention,[key]:Number(v)})}/></Field>)}
      </Card>
      <Card title="Onscreen controls">
        <Check label="Show appliance status and floating maintenance / resume button" checked={draft.overlay} onChange={v => edit('overlay', v)} />
        <Muted>Shows large, full-screen messages for sleep, activity preparation and MRR chat instructions. Hidden during normal activity use and remote screen operation.</Muted>
        <Muted>{s?.overlayAvailable ? 'Overlay permission granted.' : 'Overlay permission unavailable. Check root.'}</Muted>
      </Card>
    </fieldset>
    <Card title="Configuration" meta={dirty ? 'Unsaved changes' : 'Saved'}>
      <div className="flex flex-wrap gap-2">
        <Button type="submit" disabled={disabled || !dirty}>{busy ? 'Saving…' : 'Save configuration'}</Button>
        <Button disabled={busy || !dirty} onClick={discard}>Discard changes</Button>
      </div>
    </Card>
  </form>;
}
function ConfigBackup({s,operate,busy,online,dirty}) {
  const [backup,setBackup]=useState(null),[error,setError]=useState('');
  const disabled=!online||busy||dirty||!s?.config;
  function download(){
    const a=document.createElement('a');a.href='/api/config/backup';a.download='reeler-config.json';a.click();
  }
  async function choose(file){
    setBackup(null);setError('');
    if(!file)return;
    try{
      if(file.size>1024*1024)throw Error('Backup too large');
      const data=JSON.parse(await file.text());
      if(data.backupVersion!==1||!data.config)throw Error('Invalid Reeler backup');
      setBackup(data);
    }catch(e){setError(e.message)}
  }
  return <Card title="Configuration backup">
    <Muted>Contains saved settings, profiles, controller mappings and hosting credentials. Keep the file private. Photos are not included.</Muted>
    <Button disabled={disabled} onClick={download}>Export configuration</Button>
    <Field label="Restore configuration file"><input type="file" accept=".json,application/json" disabled={disabled||!s?.station?.maintenance} onChange={e=>choose(e.target.files[0])}/></Field>
    {!s?.station?.maintenance&&<Muted>Enter maintenance before restoring.</Muted>}
    {error&&<p role="alert">{error}</p>}
    {backup&&<><Muted>Replace the saved configuration with this backup? Reeler will remain in maintenance.</Muted>
      <Button disabled={disabled||!s.station.maintenance} onClick={async()=>{if(await operate('restoreConfig',{backup}))setBackup(null)}}>Confirm restore</Button> <Button onClick={()=>setBackup(null)}>Cancel</Button></>}
  </Card>;
}
function Controller({ s, operate, busy, online }) {
  const station = s?.station;
  const [device, setDevice] = useState('');
  const devices = station?.controllers || [];
  const selected = devices.some(d => d.id === device) ? device : devices[0]?.id || '';
  if (!station) return <Card title="Controller">Waiting for controller service…</Card>;
  const disabled = busy || !online || !s.root;
  const selectedDevice=devices.find(d=>d.id===selected);
  const native=station.nativeBle;
  return <>
    <Card title="Physical controller" meta={station.maintenance ? 'Maintenance' : 'Active'}>
      <Muted>Power on your Reeler controller and select it below. Native BLE controllers are discovered automatically, without Android pairing. Ordinary keyboards and gamepads still work; their selected input node is exclusively intercepted while in use.</Muted>
      {!station.maintenance && <Button disabled={disabled} onClick={() => operate('maintenance')}>Enter maintenance to edit controls</Button>}
      <Field label="Connected external controller">
        <select className="field-input px-2 py-2" value={selected} onChange={e => setDevice(e.target.value)} disabled={disabled || !station.maintenance || !!station.learning}>
          {!devices.length && <option value="">No compatible controller detected</option>}
          {devices.map(d => <option key={d.id} value={d.id}>{d.name}{d.transport==='BLE'?' (native BLE)':d.captured?' (intercepted)':''}</option>)}
        </select>
      </Field>
      {station.controllerError && <p className="text-amber-300 text-sm">{station.controllerError}</p>}
      {native&&<>
        <Muted>Native BLE: {native.scan} · Phone status: {native.advertising}</Muted>
        {!native.permissions&&<Muted>Reeler grants Bluetooth permissions using its root session. Check automatic setup in Overview if it remains unavailable.</Muted>}
        {native.error&&<p className="text-amber-300 text-sm">{native.error}</p>}
      </>}
      <p role="status" className="text-sm">{station.learnStatus}</p>
      {station.lastTest && <p className="text-green-300 text-sm">{station.lastTest}</p>}
    </Card>
    {selectedDevice?.transport==='BLE'&&<Card title="Native controller" meta="Discovered">
      <p className="text-sm">{selectedDevice.name}</p>
      <Muted>Firmware: {selectedDevice.diagnostics?.firmware||'Waiting for information'} · Signal: {selectedDevice.diagnostics?.rssi??'Unknown'} dBm</Muted>
      <Muted>Uptime: {selectedDevice.diagnostics?.uptimeMinutes==null?'Unknown':selectedDevice.diagnostics.uptimeMinutes+' min'} · Presses received: {selectedDevice.diagnostics?.receivedPresses??0}</Muted>
      {selectedDevice.diagnostics?.reportGapMs!=null&&<Muted>Latest report interval: {selectedDevice.diagnostics.reportGapMs} ms · Delivery delay: {selectedDevice.diagnostics.deliveryMs} ms</Muted>}
      <Muted>Learn the three physical buttons to register this controller. No Bluetooth connection is required. The phone LED follows appliance state once registered.</Muted>
      <a className="text-sm underline" href="https://github.com/legop3/rover-reeler/releases" target="_blank" rel="noreferrer">Controller firmware releases</a>
    </Card>}
    {native&&<Card title="BLE diagnostics"><Muted>Unique events received: {native.received} · Repeated advertisements: {native.duplicates} · Stale events: {native.stale} · Receipt broadcasts: {native.acknowledged} · Scanner recoveries: {native.scanRestarts??0}</Muted></Card>}
    {station.bindings.map(b => <Card key={b.control} title={b.label} meta={b.binding ? b.captured ? (b.binding.type===4?'Listening':'Intercepted') : b.connected ? 'Connected' : 'Disconnected' : 'Not learned'}>
      <Muted>{({NEXT:'Front left',LIKE:'Front right',PREVIOUS:'Side'})[b.control]}</Muted>
      {b.binding && <p className="text-sm">{b.binding.name} · {(b.binding.type === 1 || b.binding.type === 4) ? 'Button ' + b.binding.code : 'Direction ' + b.binding.code + ' / ' + b.binding.direction}</p>}
      <div className="flex flex-wrap gap-2">
        <Button disabled={disabled || !station.maintenance || !selected || !!station.learning || station.testing}
          onClick={() => operate('learn', { control: b.control, device: selected })}>{station.learning === b.control ? 'Waiting for press…' : b.binding ? 'Relearn' : 'Learn button'}</Button>
        {b.binding && <Button disabled={disabled || !station.maintenance || !!station.learning || station.testing}
          onClick={() => operate('clear', {control:b.control})}>Clear</Button>}
      </div>
    </Card>)}
    <Card title="Test physical controls">
      <Muted>Press the actual buttons to check their assignments without interacting with a media app. Learning and testing end automatically after 30 seconds.</Muted>
      <div className="flex flex-wrap gap-2">
        <Button disabled={disabled || !station.maintenance || !station.bindings.some(b => b.binding) || !!station.learning || station.testing} onClick={() => operate('test')}>Test learned buttons</Button>
        <Button disabled={disabled || (!station.learning && !station.testing)} onClick={() => operate('cancelLearn')}>End learning / test</Button>
      </div>
      <Muted>For ordinary keyboards or gamepads, disable Key Mapper's mappings before resuming. Native BLE does not generate Android key events.</Muted>
    </Card>
  </>;
}
const controls = [['startup','Startup navigation'],['NEXT','Front left'],['LIKE','Front right'],['PREVIOUS','Side']];
const photoEffects=[['NORMAL','Normal'],['MONO','Black and white'],['SEPIA','Sepia'],['FISHEYE','Fisheye'],['PIXEL','Pixelated'],['THERMAL','Thermal'],['CARTOON','Cartoon'],['FRAME','Party frame'],['NEGATIVE','Negative'],['POP_ART','Pop art'],['SKETCH','Pencil sketch'],['NEON','Neon edges'],['NIGHT_VISION','Night vision'],['COOL','Ice blue'],['WARM','Golden hour'],['MIRROR','Mirror world'],['VIGNETTE','Vignette'],['DUOTONE','Two tone']];
const newPhoto = () => ({camera:'front',effectsSchema:2,effects:photoEffects.map(([key])=>key),countdown:3,quality:85,branding:'',shutter:true,countdownSound:true,sharing:false,provider:'catbox',apiKey:'',expiration:86400});
const newProfile = () => ({id:'',title:'',packageId:'',enabled:false,kind:'EXTERNAL',photo:newPhoto(),readyTarget:'',startup:[],buttons:{},sounds:{}});
const delayStep = duration => ({kind:'WAIT',duration});
const swipeStep=(x,y,toX,toY)=>({kind:'SWIPE',x,y,toX,toY,duration:140});
const commonActions=[
  ['Swipe up',swipeStep(50,80,50,20)],['Swipe down',swipeStep(50,20,50,80)],
  ['Swipe left',swipeStep(80,50,20,50)],['Swipe right',swipeStep(20,50,80,50)],
  ['Back',{kind:'KEY',key:4}],['Play / pause',{kind:'KEY',key:85}],
  ['Wait one second',delayStep(1000)]
];
function stepName(step) {
  if(step.kind==='WAIT') return 'Wait '+(step.duration/1000)+' s';
  if(step.kind==='CLICK') {
    if(step.target?.startsWith('ui:')){try{const t=JSON.parse(step.target.slice(3));return 'Click '+(t.description||t.text||t.id?.split('/').pop()||t.role?.split('.').pop()||'element')+(t.count>1?' ('+(t.occurrence+1)+' of '+t.count+')':'');}catch{}}
    return 'Click '+(step.target||'learned element');
  }
  if(step.kind==='TAP') return 'Tap position';
  if(step.kind==='SWIPE') return Math.abs(step.toY-step.y)>=Math.abs(step.toX-step.x)
    ? (step.toY<step.y?'Swipe up':'Swipe down') : (step.toX<step.x?'Swipe left':'Swipe right');
  return 'Navigation key';
}

/** One screen surface for human maintenance and visual teaching. Pointer
 * coordinates are derived from the rendered phone image, never typed. */
function PhoneScreen({enabled,packageId='',teaching='',onTeach,onReady,onBusyChange,limitReached=false}) {
  const [working,setWorking]=useState(false),[message,setMessage]=useState('');
  const localWebView=navigator.userAgent.includes('RoverReelerLocal');
  const [started,setStarted]=useState(!localWebView),[stream,setStream]=useState(0),[videoStatus,setVideoStatus]=useState('Connecting'),[previewReady,setPreviewReady]=useState(false);
  const [visible,setVisible]=useState(!document.hidden);
  const video=useRef(null),pointer=useRef(null),manual=useRef(false),alive=useRef(false);
  const [text,setText]=useState(''),[key,setKey]=useState(66),[recordMode,setRecordMode]=useState('element');
  const [elements,setElements]=useState([]),[chosen,setChosen]=useState(0),[matchId,setMatchId]=useState(false),[elementStream,setElementStream]=useState(0);
  const [videoFormat,setVideoFormat]=useState(''),[videoStats,setVideoStats]=useState(null),[inputMs,setInputMs]=useState(null);
  useEffect(()=>{setElements([]);setChosen(0);setRecordMode('element');},[teaching,packageId]);
  // A semantic selector is independent of the transport session. Keep an
  // already-inspected choice through a reconnect, but hide its stale outline.
  useEffect(()=>setMatchId(false),[elements,chosen]);
  useEffect(()=>{alive.current=true;return()=>{alive.current=false;};},[]);
  useEffect(()=>{const update=()=>setVisible(!document.hidden);document.addEventListener('visibilitychange',update);return()=>document.removeEventListener('visibilitychange',update);},[]);
  useEffect(()=>{
    if(!enabled||!started||!visible)return;
    let live=true,controller,muxer,retry,catchup,startupTimer,packetFailures=0,forceRaw=false;
    const cleanup=()=>{
      clearInterval(catchup);clearTimeout(startupTimer);controller?.abort();muxer?.destroy();muxer=null;pointer.current=null;
      if(live){setStream(0);setPreviewReady(false);setVideoStats(null);setVideoFormat('');}
    };
    async function connect(){
      cleanup();
      setVideoStatus('Connecting');
      const node=video.current;
      if(!node)return;
      const source=window.MediaSource||window.WebKitMediaSource||window.ManagedMediaSource;
      if(!source||!source.isTypeSupported('video/mp4; codecs="avc1.42E01E"')){setVideoStatus('This browser cannot decode H.264 video');return;}
      controller=new AbortController();
      const signal=controller.signal;
      let decoderError='',format='raw',receivedFrames=false;
      try{
        // The first IDR and MP4 initialization segment must not reach JMuxer
        // before sourceopen; otherwise it can discard the initialization segment.
        await new Promise((resolve,reject)=>{
          const timer=setTimeout(()=>reject(Error('Media buffer did not open')),5000);
          const abort=()=>{clearTimeout(timer);reject(new DOMException('Cancelled','AbortError'));};
          signal.addEventListener('abort',abort,{once:true});
          muxer=new JMuxer({node,mode:'video',live:true,flushingTime:0,maxDelay:150,fps:30,readFpsFromTrack:true,clearBuffer:true,
            onReady:()=>{clearTimeout(timer);signal.removeEventListener('abort',abort);resolve();},
            onUnsupportedCodec:codec=>{decoderError='Unsupported video codec: '+codec;controller.abort();},
            onError:error=>{decoderError='Video decoder: '+(error?.name||'buffer error');controller.abort();}});
        });
        if(!live||signal.aborted)return;
        const response=await fetch('/api/video',{method:'POST',headers:{'Content-Type':'application/json','X-Reeler-Request':'1'},body:JSON.stringify({fallback:forceRaw||packetFailures>=2}),signal:controller.signal});
        if(!response.ok){const error=await response.json();throw Error(error.error||'Video unavailable');}
        const token=Number(response.headers.get('X-Reeler-Stream'));
        if(!token||!response.body)throw Error('Invalid video stream');
        if(!live)return;
        format=response.headers.get('X-Reeler-Video-Format')||'raw';
        if(format==='raw')forceRaw=true;
        setVideoFormat(format);
        setStream(token);
        setVideoStatus('Waiting for video');
        const packets=format==='scrcpy'?screenMuxer(data=>muxer.feed(data)):null;
        startupTimer=setTimeout(()=>{if(!receivedFrames){decoderError='Screen encoder produced no playable video';controller.abort();}},6000);
        // Live display, not VOD: do not preserve an accumulating playout queue.
        let sampleAt=performance.now(),sampleFrames=0;
        catchup=setInterval(()=>{if(live){
          maintainLiveEdge(node);
          if(!receivedFrames&&node.readyState>=2&&node.videoWidth>0){receivedFrames=true;setPreviewReady(true);clearTimeout(startupTimer);}
          const now=performance.now();
          if(receivedFrames&&now-sampleAt>=1000){
            const quality=node.getVideoPlaybackQuality?.();
            const frames=quality?quality.totalVideoFrames-quality.droppedVideoFrames:0;
            const fps=quality?Math.max(0,Math.round((frames-sampleFrames)*1000/(now-sampleAt))):null;
            const queued=node.buffered.length?Math.max(0,Math.round((node.buffered.end(node.buffered.length-1)-node.currentTime)*1000)):null;
            setVideoStats({fps,queued});
            sampleAt=now;sampleFrames=frames;
          }
        }},100);
        const reader=response.body.getReader();
        try{
          while(live){
            const {done,value}=await reader.read();
            if(done)break;
            if(value?.length){if(packets)packets.push(value);else muxer.feed({video:value});}
          }
        }finally{reader.releaseLock();}
        if(live)throw Error('Video disconnected');
      }catch(e){
        if(live){
          if(format==='scrcpy'&&!receivedFrames)packetFailures++;
          else if(format==='scrcpy'&&receivedFrames)packetFailures=0;
          setVideoStatus(decoderError||(e.name==='AbortError'?'Reconnecting video':e.message));
        }
      }finally{
        cleanup();
        if(live)retry=setTimeout(connect,receivedFrames?250:1000);
      }
    }
    connect();
    return()=>{live=false;clearTimeout(retry);cleanup();setStream(0);setPreviewReady(false);};
  },[enabled,started,visible]);
  async function operation(body,after){
    if(!enabled||manual.current)return;
    if(['openApp','wake','desktopKey','gesture','teach','text'].includes(body.operation))setElements([]);
    manual.current=true;setWorking(true);onBusyChange?.(true);setMessage('');
    const controller=new AbortController(),timer=setTimeout(()=>controller.abort(),localWebView?95000:30000);
    const operationStarted=performance.now();
    try{
      const result=await api('desktop',body,controller.signal);
      if(['gesture','desktopKey','teach'].includes(body.operation))setInputMs(Math.round(performance.now()-operationStarted));
      if(!alive.current)return;
      after?.(result);setMessage(result.message||'Done');
      if(!localWebView)setStarted(true);
    }catch(e){if(alive.current)setMessage(e.name==='AbortError'?'Phone operation timed out':e.message);}
    finally{clearTimeout(timer);manual.current=false;if(alive.current){setWorking(false);onBusyChange?.(false);}}
  }
  function point(e){
    const rect=video.current.getBoundingClientRect();
    return {x:Math.max(0,Math.min(1,(e.clientX-rect.left)/rect.width)),
      y:Math.max(0,Math.min(1,(e.clientY-rect.top)/rect.height))};
  }
  function down(e){
    if(!enabled||manual.current||!stream||!previewReady||!video.current?.videoWidth||limitReached||e.button!==0){if(!previewReady)setMessage('Wait for the live screen to reconnect.');return;}
    e.preventDefault();
    pointer.current={...point(e),time:performance.now(),id:e.pointerId,stream,teaching};
    e.currentTarget.setPointerCapture(e.pointerId);
  }
  function up(e){
    const p=pointer.current;if(!p||p.id!==e.pointerId)return;
    pointer.current=null;
    if(p.stream!==stream||p.teaching!==teaching)return;
    const end=point(e),swipe=Math.hypot(end.x-p.x,end.y-p.y)>0.025;
    const selectElement=teaching==='ready'||(teaching&&recordMode==='element');
    if(selectElement&&swipe){setMessage('Click an element to select it, or switch to position / swipe recording.');return;}
    setElements([]);setChosen(0);
    operation({operation:selectElement?'inspectElements':teaching?'teach':'gesture',packageId,stream,
      x:p.x,y:p.y,toX:swipe?end.x:p.x,toY:swipe?end.y:p.y,swipe,semantic:false,ready:teaching==='ready',
      duration:Math.max(50,Math.min(1200,Math.round(performance.now()-p.time)))},
      result=>{if(result.elements){setElementStream(p.stream);setElements(result.elements);}if(result.step)onTeach?.(result.step);});
  }
  const recording=teaching&&teaching!=='ready';
  return <Card title="Phone screen" meta={!enabled?'Root or connection required':!started?'Stopped':videoStatus}>
    <div className="flex flex-wrap gap-2">
      {packageId&&!localWebView&&<Button disabled={!enabled||working} onClick={()=>operation({operation:'openApp',packageId})}>Open selected app</Button>}
      <Button disabled={!enabled||working} onClick={()=>operation({operation:'wake'})}>Wake screen</Button>
      {!localWebView&&<Button disabled={!enabled||working} onClick={()=>{setStarted(v=>!v);}}>{started?'Stop preview':'Start preview'}</Button>}
      {!localWebView&&!teaching&&[[4,'Back'],[3,'Home'],[187,'Recent apps']].map(([key,label])=><Button key={key} disabled={!enabled||working} onClick={()=>operation({operation:'desktopKey',key})}>{label}</Button>)}
    </div>
    {teaching==='ready'?<div className="space-y-2"><Muted>{localWebView?'Open the app and identify a distinctive control on the intended screen.':'Click a distinctive element in the video, then confirm it below.'}</Muted>
      {localWebView&&<Button disabled={!enabled||working} onClick={()=>operation({operation:'readyPhysical',packageId},r=>onReady?.(r.target))}>Identify on the physical phone</Button>}</div>:recording?
      <div className="space-y-2">
        <p className="font-semibold">Teaching {controls.find(([k])=>k===teaching)?.[1]||'action'}. {localWebView?'Record a touch in the selected app.':recordMode==='element'?'Click a UI element in the video to inspect it.':'Record a position tap or swipe on the video.'}</p>
        <div className="flex flex-wrap gap-2">
          <Button aria-pressed={recordMode==='element'} disabled={working} onClick={()=>{setRecordMode('element');setElements([]);}}>Select UI element</Button>
          <Button aria-pressed={recordMode==='position'} disabled={working} onClick={()=>{setRecordMode('position');setElements([]);}}>Record position / swipe</Button>
        </div>
        {localWebView&&<Button disabled={!enabled||working||limitReached} onClick={()=>operation({operation:'teachPhysical',packageId,semantic:recordMode==='element'},r=>onTeach?.(r.step))}>Record on the physical phone</Button>}
        {working&&<Muted>Complete the demonstration on the phone if prompted. Recording ends automatically.</Muted>}
      </div>:<Muted>{localWebView?'Select a button or startup navigation to begin teaching.':'Click or drag to control the actual phone.'}</Muted>}
    {!localWebView&&!teaching&&<div className="flex items-end gap-2">
      <Field label="Replace focused text"><Input value={text} onChange={setText} maxLength={512} autoComplete="off"/></Field>
      <Button disabled={!enabled||working||!text} onClick={()=>operation({operation:'text',text},()=>setText(''))}>Enter text</Button>
    </div>}
    {recording&&<div className="flex items-end gap-2">
      <Field label="Teach navigation key"><select className="field-input px-2 py-2" value={key} onChange={e=>setKey(Number(e.target.value))}>
        {[[4,'Back'],[19,'Up'],[20,'Down'],[21,'Left'],[22,'Right'],[23,'Select'],[62,'Space'],[66,'Enter'],[85,'Play/pause'],[87,'Next track'],[88,'Previous track']].map(([code,label])=><option key={code} value={code}>{label}</option>)}
      </select></Field>
      <Button disabled={!enabled||working||limitReached} onClick={()=>onTeach?.({kind:'KEY',key})}>Add key</Button>
    </div>}
    {message&&<p role="status" className="text-sm">{message}</p>}
    {limitReached&&<Muted>Five steps recorded. Remove a step or choose another action.</Muted>}
    {enabled&&started&&<div className="flex justify-center">
      <div className="relative inline-flex max-w-full">
      <video ref={video} aria-label="Live phone screen" data-stream={stream} aria-disabled={!previewReady||working||limitReached} autoPlay muted playsInline
        className="max-w-full max-h-[72vh] w-auto h-auto touch-none select-none cursor-crosshair"
        onPlaying={()=>setVideoStatus('Live video')} onWaiting={()=>setVideoStatus('Waiting for next frame')}
        onPointerDown={down} onPointerUp={up} onPointerCancel={()=>{pointer.current=null;}}/>
      {elements.length>0&&elementStream===stream&&<svg className="absolute inset-0 w-full h-full pointer-events-none" viewBox="0 0 1000 1000" preserveAspectRatio="none" aria-hidden="true">
        {elements.map((el,i)=><rect key={el.target} x={el.x*1000} y={el.y*1000} width={el.width*1000} height={el.height*1000} fill={i===chosen?"#22c55e33":"none"} stroke={i===chosen?"#22c55e":"#ffffff88"} strokeWidth={i===chosen?4:1} vectorEffect="non-scaling-stroke"/>)}
      </svg>}
      </div>
    </div>}
    {previewReady&&<Muted>{videoFormat==='scrcpy'?'Interactive encoder':'Compatibility encoder'}{videoStats?.fps!=null?' · '+videoStats.fps+' decoded FPS':''}{videoStats?.queued!=null?' · '+videoStats.queued+' ms browser queue':''}{inputMs!=null?' · last input '+inputMs+' ms':''}</Muted>}
    {!!elements.length&&teaching&&<div className="space-y-2" role="group" aria-label="Detected elements">
      <p className="font-semibold">Detected elements at selected point</p>
      {elementStream!==stream&&<Muted>Preview reconnected. The saved element identity remains usable; click the screen again to refresh its outline.</Muted>}
      {elements.map((el,i)=><button type="button" className="button-dark w-full px-3 py-2 text-left" aria-pressed={chosen===i} key={el.target} onClick={()=>setChosen(i)}>
        <div className="font-semibold">{el.label}</div><div className="text-xs break-all">{[el.role,el.id,el.text&&el.text!==el.label?el.text:"",el.scope].filter(Boolean).join(" · ")}</div>
        {el.count>1&&<Muted>Repeated element: occurrence {el.occurrence} of {el.count}. Will stop if the group size changes.</Muted>}
      </button>)}
      {elements[chosen]?.resourceTarget&&elements[chosen].resourceTarget!==elements[chosen].target&&<Check label="Match resource ID only (allow the element label to change)" checked={matchId} onChange={setMatchId}/>}
      <Button disabled={working||limitReached} onClick={()=>{const el=elements[chosen],target=matchId&&el.resourceTarget?el.resourceTarget:el.target;if(teaching==="ready")onReady?.(target);else onTeach?.({kind:"CLICK",target});setElements([]);setMessage("Selected "+el.label);}}>{teaching==="ready"?"Use element for readiness":"Add selected element"}</Button>
      <Button onClick={()=>setElements([])}>Cancel selection</Button>
    </div>}
    <Muted>{localWebView?'Record on the physical phone to open the selected app, prepare its screen and teach a touch. Reeler returns to this editor afterward.':'Remote desktop is independent of appliance operation. Maintenance is only needed for activity configuration.'}</Muted>
  </Card>;
}
function PhotoBoothSettings({value,onChange,capabilities,disabled}) {
  const edit=(key,v)=>onChange({...value,[key]:v});
  return <>
    <Card title="Photo Booth">
      <Muted>Front left changes the effect, front right takes a picture, and side selects the previous effect. No action teaching is required.</Muted>
      <Field label="Camera"><select className="field-input px-2 py-2" value={value.camera} disabled={disabled} onChange={e=>edit('camera',e.target.value)}>
        <option value="front">Front camera{capabilities?.front===false?' (unavailable)':''}</option>
        <option value="back">Rear camera{capabilities?.back===false?' (unavailable)':''}</option>
      </select></Field>
      {!capabilities?.permission&&<Muted>Waiting for automatic camera setup. Check Overview if it remains unavailable.</Muted>}
      <div className="grid grid-cols-2 gap-3">
        <Field label="Countdown (seconds)"><Input type="number" min={0} max={10} value={value.countdown} onChange={v=>edit('countdown',Number(v))}/></Field>
        <Field label="JPEG quality (%)"><Input type="number" min={50} max={100} value={value.quality} onChange={v=>edit('quality',Number(v))}/></Field>
      </div>
      <Field label="Pictures per capture"><select className="field-input px-2 py-2" value={value.stripCount||1} onChange={e=>edit('stripCount',Number(e.target.value))}>{[1,2,3,4].map(n=><option key={n} value={n}>{n===1?'Single photo':n+' photos'}</option>)}</select></Field>
      {(value.stripCount||1)>1&&<>
        <Field label="Seconds between pictures"><Input type="number" min={1} max={10} value={value.stripInterval||3} onChange={v=>edit('stripInterval',Number(v))}/></Field>
        <Check label="Grid instead of vertical strip" checked={!!value.stripGrid} onChange={v=>edit('stripGrid',v)}/>
      </>}
      <Check label="Include MRR server and active rover context" checked={!!value.sessionBranding} onChange={v=>edit('sessionBranding',v)}/>
      <Check label="Add capture timestamp" checked={!!value.timestamp} onChange={v=>edit('timestamp',v)}/>
      <Field label="Optional photo branding"><Input maxLength={60} value={value.branding} onChange={v=>edit('branding',v)} placeholder="Station name or event"/></Field>
      <Check label="Play countdown sounds" checked={value.countdownSound!==false} onChange={v=>edit('countdownSound',v)}/>
      <Check label="Play shutter sound" checked={value.shutter} onChange={v=>edit('shutter',v)}/>
      <p className="font-semibold">Available effects</p>
      <div className="grid grid-cols-2 gap-2">{photoEffects.map(([key,label])=><Check key={key} label={label} checked={value.effects.includes(key)} onChange={v=>{
        const next=v?[...value.effects,key]:value.effects.filter(k=>k!==key);if(next.length)edit('effects',next);
      }}/>)}</div>
    </Card>
    <Card title="Photo sharing">
      <Check label="Upload captured photos and post them in MRR chat" checked={value.sharing} onChange={v=>edit('sharing',v)}/>
      <Muted>Only photos taken by a physical capture press are saved or uploaded. Uploaded photos are publicly accessible by link. Every captured photo is also retained locally until you delete it.</Muted>
      {value.sharing&&<>
        <Field label="Hosting provider"><select className="field-input px-2 py-2" value={value.provider} onChange={e=>edit('provider',e.target.value)}><option value="catbox">Catbox (no account required)</option><option value="imgbb">ImgBB</option></select></Field>
        {value.provider==="catbox"?<Muted>Anonymous Catbox uploads have no configurable expiration and cannot be routinely deleted remotely. Only use for non-commercial sharing of photos you have permission to publish.</Muted>:<>
        <p className="text-sm">Get an API key from <a href="https://api.imgbb.com/" target="_blank" rel="noreferrer">api.imgbb.com</a>.</p>
        <Field label="ImgBB API key"><Input type="password" autoComplete="off" maxLength={128} value={value.apiKey} onChange={v=>edit('apiKey',v)}/></Field>
        <Field label="Hosted image lifetime"><select className="field-input px-2 py-2" value={value.expiration} onChange={e=>edit('expiration',Number(e.target.value))}>
          {[[3600,'1 hour'],[86400,'1 day'],[604800,'7 days'],[2592000,'30 days'],[15552000,'180 days'],[0,'No automatic expiry']].map(([v,label])=><option key={v} value={v}>{label}</option>)}
        </select></Field>
        {!value.apiKey&&<Muted>Enter an API key before saving with sharing enabled.</Muted>}
        </>}
      </>}
    </Card>
  </>;
}
function PhotoGallery({s,operate,busy,online}) {
  const [deleting,setDeleting]=useState(null),[retrying,setRetrying]=useState(null),[viewing,setViewing]=useState(null),[reupload,setReupload]=useState(false);
  const [offset,setOffset]=useState(0),[older,setOlder]=useState(null),[pageError,setPageError]=useState('');
  const photos=s?.photos;
  const pageSize=photos?.pageSize||24,total=photos?.total||0;
  const current=Math.min(offset,Math.max(0,Math.floor((total-1)/pageSize)*pageSize));
  const revision=photos?.revision;
  useEffect(()=>{
    if(!current||revision==null)return;
    const controller=new AbortController();
    setPageError('');
    fetch('/api/photos?offset='+current,{cache:'no-store',signal:controller.signal})
      .then(r=>{if(!r.ok)throw Error('Could not load photos');return r.json();})
      .then(data=>{if(!controller.signal.aborted)setOlder(data);})
      .catch(e=>{if(!controller.signal.aborted)setPageError(e.message);});
    return ()=>controller.abort();
  },[current,revision]);
  if(!photos)return null;
  const loaded=current===0||older?.offset===current;
  const items=current===0?(photos.items||[]):loaded?(older.items||[]):[];
  const canEdit=online&&!busy;
  const status={LOCAL:'Local only',QUEUED:'Waiting to upload',UPLOADING:'Uploading',UPLOADED:'Waiting for chat',POSTING:'Posting to chat',SHARED:'Shared',FAILED:'Failed',UNCERTAIN:'Check delivery'};
  return <Card title="Captured photos" meta={total+' photos'}>
    <Muted>{(photos.bytes/1048576).toFixed(1)} MB stored locally. No library quota. Local photos are never evicted automatically.</Muted>
    {photos.temporaryBytes>0&&<Muted>{(photos.temporaryBytes/1048576).toFixed(2)} MB temporarily in memory because local saving failed. Download or retry failed uploads before restarting Reeler.</Muted>}
    {s.station?.photoBooth?.lastCapture&&<Muted>Last capture: {s.station.photoBooth.lastCapture}</Muted>}
    {pageError&&current!==0&&<p role="alert">{pageError}</p>}
    {!loaded&&<Muted>Loading photos…</Muted>}
    {!total&&<Muted>No photos captured yet.</Muted>}
    <div className="grid grid-cols-1 sm:grid-cols-2 lg:grid-cols-3 gap-3">
      {items.map(photo=><div className="border border-neutral-700 rounded p-2 space-y-2" key={photo.id}>
        {(photo.downloadable||photo.url)&&<button type="button" className="block w-full" onClick={()=>setViewing(photo.downloadable?'/api/photos/'+photo.id+'.jpg':photo.url)}><img className="w-full max-h-64 object-contain bg-black" loading="lazy" alt="Captured booth photo" src={photo.downloadable?'/api/photos/'+photo.id+'.jpg':photo.url}/></button>}
        {!photo.downloadable&&<Muted>{photo.storage==='HOSTED'?'Hosted only. No local image was saved.':'No retained local image.'}</Muted>}
        <p className="text-sm">{photo.title} · {new Date(photo.created).toLocaleString()}</p>
        <p className="font-semibold">{status[photo.state]||photo.state}</p>
        {photo.storage==='MEMORY'&&<Muted>Temporary memory only. Not saved to disk.</Muted>}
        {photo.detail&&<Muted>{photo.detail}</Muted>}
        {photo.url&&<a className="text-sm break-all" href={photo.url} target="_blank" rel="noreferrer">Hosted image</a>}
        <div className="flex flex-wrap gap-2">
          {photo.downloadable&&<a className="button-dark px-3 py-2 text-sm" href={'/api/photos/'+photo.id+'.jpg?download=1'} download={'reeler-'+photo.id+'.jpg'}>Download</a>}
          {(photo.downloadable||photo.url)&&['LOCAL','FAILED','UNCERTAIN','QUEUED','UPLOADED','SHARED'].includes(photo.state)&&<Button disabled={!canEdit} onClick={()=>{setRetrying(photo.id);setReupload(false);}}>{photo.state==='SHARED'?'Send to chat again':'Share / retry'}</Button>}
          {!['UPLOADING','POSTING'].includes(photo.state)&&<Button disabled={!canEdit} onClick={()=>setDeleting(photo.id)}>{photo.downloadable?'Delete local copy':'Remove record'}</Button>}
        </div>
        {retrying===photo.id&&<div className="space-y-2"><Muted>Share to the currently configured MRR server using this activity's hosting settings. If delivery was uncertain, check the host and chat first; a retry could post a duplicate.</Muted>
          {photo.downloadable&&photo.url&&<Check label="Upload a new copy (if the hosted link expired)" checked={reupload} onChange={setReupload}/>}
          <Button disabled={!canEdit} onClick={async()=>{if(await operate('retryPhoto',{id:photo.id,reupload}))setRetrying(null);}}>Confirm share</Button> <Button onClick={()=>setRetrying(null)}>Cancel</Button></div>}
        {deleting===photo.id&&<div className="space-y-2"><Muted>Remove this photo from Reeler permanently? Hosted copies are not removed.</Muted><Button disabled={!canEdit} onClick={async()=>{if(await operate('deletePhoto',{id:photo.id}))setDeleting(null);}}>Confirm deletion</Button> <Button onClick={()=>setDeleting(null)}>Cancel</Button></div>}
      </div>)}
    </div>
    {viewing&&<div role="dialog" aria-label="Full-size photo" className="fixed inset-0 z-50 flex flex-col bg-black p-2">
      <Button onClick={()=>setViewing(null)}>Close photo</Button>
      <img className="min-h-0 flex-1 w-full object-contain" alt="Full-size captured photo" src={viewing}/>
    </div>}
    {total>pageSize&&<div className="flex flex-wrap items-center gap-2">
      <Button disabled={current===0} onClick={()=>setOffset(Math.max(0,current-pageSize))}>Newer photos</Button>
      <Muted>{current+1}–{Math.min(current+pageSize,total)} of {total}</Muted>
      <Button disabled={current+pageSize>=total} onClick={()=>setOffset(current+pageSize)}>Older photos</Button>
    </div>}
  </Card>;
}
function Activities({s, operate, busy, online}) {
  const station=s?.station;
  const [editing,setEditing]=useState(null),[profile,setProfile]=useState(null),[deleting,setDeleting]=useState(null);
  const [appSearch,setAppSearch]=useState(''),[teaching,setTeaching]=useState('');
  const [testing,setTesting]=useState(''),[testResult,setTestResult]=useState(null),[phoneBusy,setPhoneBusy]=useState(false);
  if(!station) return <Card title="Activities">Waiting for appliance service…</Card>;
  const apps=station.apps||[],profiles=station.available||[];
  const locked=busy||!online,canEdit=!locked&&station.maintenance&&!station.setupBusy&&!phoneBusy&&!testing;
  const start=p=>{
    setEditing(p?.id||'');setProfile(p?{...newProfile(),...p,buttons:{...p.buttons},sounds:{...p.sounds}}:newProfile());
    setAppSearch('');setDeleting(null);setTeaching('');setTestResult(null);
  };
  const change=(key,value)=>setProfile(p=>({...p,[key]:value}));
  const steps=(key,p=profile)=>key==='startup'?p.startup:(p.buttons[key]||[]);
  const setSteps=(key,list)=>setProfile(p=>key==='startup'?{...p,startup:list}:{...p,buttons:{...p.buttons,[key]:list}});
  const addStep=step=>{
    if(!controls.some(([key])=>key===teaching))return;
    setProfile(p=>{
      const list=steps(teaching,p);if(list.length>=5)return p;
      return teaching==='startup'?{...p,startup:[...list,step]}:{...p,buttons:{...p.buttons,[teaching]:[...list,step]}};
    });
  };
  async function testAction(key){
    setTesting(key);setTestResult(null);
    try{
      const result=await api('desktop',{operation:key==='startup'?'testStartup':'testAction',packageId:profile.packageId,steps:steps(key),readyTarget:profile.readyTarget});
      setTestResult({key,message:result.message});
    }catch(e){setTestResult({key,message:e.message});}
    finally{setTesting('');}
  }
  const native=profile?.kind==='PHOTO_BOOTH';
  const recorded=profile&&(native||Object.values(profile.buttons).some(list=>list.some(step=>step.kind!=='WAIT')));
  async function save(e){
    e.preventDefault();
    if(!canEdit||!profile)return;
    const {id,title,packageId,enabled,readyTarget,startup,buttons,sounds,kind,photo,idleSeconds}=profile;
    const ok=await operate('saveProfile',{previousId:editing,profile:{id,title,packageId,enabled:enabled&&!!recorded,readyTarget,startup,buttons,sounds,kind,idleSeconds:idleSeconds||0,photo:native?photo:undefined}});
    if(ok){setProfile(null);setTeaching('');setEditing(null);}
  }
  function chooseApp(packageId){
    const app=apps.find(a=>a.packageId===packageId);
    setProfile(p=>{
      const title=p.title||app?.label||'';
      const id=p.id||title.toLowerCase().replace(/[^a-z0-9]+/g,'-').replace(/^-|-$/g,'').slice(0,24);
      return {...p,packageId,title,id,readyTarget:'',startup:[],buttons:{},enabled:false};
    });setTeaching('');
  }
  return <>
    <Card title="Activities" meta={station.maintenance?'Maintenance':'Active'}>
      <p>{station.title}: {station.status}</p>
      {!station.accessibility&&<p role="status" className="text-sm">Reeler is setting up accessibility automatically. Check Root access in Overview if it remains disconnected.</p>}
      {!profiles.length&&<Muted>No activities yet. Add an app and teach its controls to get started.</Muted>}
      <div className="flex flex-wrap gap-2">
        {!station.maintenance&&<Button disabled={locked} onClick={()=>operate('maintenance')}>Enter maintenance</Button>}
        <Button disabled={!canEdit||profile!==null} onClick={()=>start(null)}>Add activity</Button>
        <Button disabled={!canEdit||profile!==null} onClick={()=>{start(null);setProfile({...newProfile(),kind:"PHOTO_BOOTH",id:profiles.some(p=>p.id==="photo")?"": "photo",title:"Photo Booth",enabled:true});}}>Add Photo Booth</Button>
      </div>
    </Card>
    {profile!==null&&<>
      <Card title={editing?'Edit activity':'Create activity'}>
        {!native&&<>
        <Field label="Find installed app"><Input value={appSearch} onChange={setAppSearch} placeholder="Search apps"/></Field>
        <Field label="Android app"><select className="field-input px-2 py-2" value={profile.packageId} disabled={!canEdit}
          onChange={e=>chooseApp(e.target.value)}>
          <option value="">Choose an app</option>
          {profile.packageId&&!apps.some(a=>a.packageId===profile.packageId)&&<option value={profile.packageId}>{profile.packageId} (unavailable)</option>}
          {apps.filter(a=>a.packageId===profile.packageId||(a.label+' '+a.packageId).toLowerCase().includes(appSearch.toLowerCase())).map(a=><option key={a.packageId} value={a.packageId}>{a.label}</option>)}
        </select></Field></>}
        <Field label="Activity name"><Input value={profile.title} maxLength={60} onChange={v=>change('title',v)}/></Field>
        <Field label="Chat command"><Input value={profile.id} maxLength={24} onChange={v=>change('id',v.toLowerCase())}/></Field>
        <Muted>{s.config.command} {profile.id||'activity'}</Muted>
        <Field label="Idle timeout (seconds, 0 = global default)"><Input type="number" min={0} max={86400} value={profile.idleSeconds||0} onChange={v=>change('idleSeconds',Number(v))}/></Field>
      </Card>
      {native&&<PhotoBoothSettings value={profile.photo||newPhoto()} onChange={v=>change("photo",v)} capabilities={station.photoBooth} disabled={!canEdit}/>}
      {!native&&profile.packageId&&<>
        <div className="grid grid-cols-1 lg:grid-cols-2 gap-3 items-start"><div id="teach-actions" className="space-y-3"><Card title="Activity actions">
          <Muted>Choose a button. Select actual UI elements on the live screen or add gestures and navigation actions. Single-swipe button actions are fast flicks; multi-step actions retain their taught timing. Test before saving.</Muted>
          <div className="flex flex-wrap gap-2">
            <Button disabled={phoneBusy||!!testing} aria-pressed={!teaching} onClick={()=>setTeaching('')}>Navigate normally</Button>
            <Button disabled={phoneBusy||!!testing} aria-pressed={teaching==='startup'} onClick={()=>setTeaching('startup')}>Teach startup</Button>
            <Button disabled={phoneBusy||!!testing} aria-pressed={teaching==='ready'} onClick={()=>setTeaching('ready')}>Teach ready screen</Button>
            {controls.slice(1).map(([key,label])=><Button key={key} disabled={phoneBusy||!!testing} aria-pressed={teaching===key} onClick={()=>setTeaching(key)}>Teach {label.toLowerCase()}</Button>)}
          </div>
          <p className="font-semibold">{teaching==='ready'?'Learning ready screen':teaching?'Adding actions to '+controls.find(([key])=>key===teaching)?.[1]:'Human navigation'}</p>
          {teaching==='startup'&&<Muted>Reeler launches the app automatically. Add only any extra navigation needed to reach the activity. Test startup launches the app and checks its ready screen, even with no additional actions.</Muted>}
          {teaching&&teaching!=='ready'&&<><p role="status">{steps(teaching).length} of 5 actions recorded</p>
            <div className="flex flex-wrap gap-2">{commonActions.map(([label,step])=><Button key={label}
              disabled={steps(teaching).length>=5||!canEdit} onClick={()=>addStep(step)}>Add {label.toLowerCase()}</Button>)}</div></>}
        </Card>
        <Card title="Ready screen" meta={profile.readyTarget?'Learned':'Any screen of app'}>
          <Muted>Optionally teach a visible control that identifies the intended screen.</Muted>
          <Button disabled={!profile.readyTarget} onClick={()=>change('readyTarget','')}>Use any screen of app</Button>
        </Card>
        {controls.filter(([key])=>teaching===key).map(([key,label])=><Card title={label} key={key} meta={steps(key).length+' steps'}>
          {steps(key).length===0&&<Muted>{key==='startup'?'No extra navigation needed':'Not taught yet'}</Muted>}
          <div className="flex flex-wrap gap-2">
            <Button disabled={!canEdit||!!testing||(key!=='startup'&&!steps(key).length)||!s.root||!station.accessibility}
              onClick={()=>testAction(key)}>{testing===key?'Testing…':key==='startup'?'Test startup':'Test '+label.toLowerCase()}</Button>
          </div>
          {testResult?.key===key&&<p role="status">{testResult.message}</p>}
          {steps(key).map((step,index)=><div key={index} className="flex items-center justify-between gap-2">
            <span>{index+1}. {stepName(step)}</span>
            <div className="flex gap-1"><Button disabled={!index||!canEdit} onClick={()=>setSteps(key,steps(key).map((s,i)=>i===index-1?step:i===index?steps(key)[index-1]:s))}>Move up</Button>
              <Button disabled={!canEdit} onClick={()=>setSteps(key,steps(key).filter((_,i)=>i!==index))}>Remove</Button></div>
          </div>)}
          {key!=='startup'&&<Field label={label+' sound'}><select className="field-input px-2 py-2" value={profile.sounds[key]||'default'}
            onChange={e=>change('sounds',{...profile.sounds,[key]:e.target.value})}>
            <option value="default">Default</option><option value="none">None</option><option value="beep">Beep</option><option value="ack">Confirmation</option>
          </select></Field>}
        </Card>)}
        <Card title="Mapping summary">{controls.map(([key,label])=><div className="flex items-center justify-between gap-2" key={key}><span>{label}</span><Button disabled={phoneBusy||!!testing} onClick={()=>setTeaching(key)}>{steps(key).length?steps(key).map(stepName).join(' → '):'Not assigned'}</Button></div>)}</Card>
        </div>
        <PhoneScreen key={profile.packageId} enabled={online&&s.root&&station.maintenance} packageId={profile.packageId}
          teaching={teaching} limitReached={!!teaching&&teaching!=='ready'&&steps(teaching).length>=5}
          onTeach={addStep} onBusyChange={setPhoneBusy} onReady={target=>{change('readyTarget',target);setTeaching('');}}/>
        </div>
      </>}
      <form onSubmit={save}>
        <Card title="Save activity">
          <Check label="Enable for rover use and MRR chat" checked={profile.enabled} onChange={v=>change('enabled',v&&!!recorded)}/>
          {!recorded&&<Muted>Teach at least one physical button before enabling this activity.</Muted>}
          <div className="flex gap-2">
            <Button type="submit" disabled={!canEdit||(!native&&!profile.packageId)||!profile.id||!profile.title||(native&&profile.photo.sharing&&profile.photo.provider==="imgbb"&&!profile.photo.apiKey)}>Save activity</Button>
            <Button disabled={phoneBusy||!!testing} onClick={()=>{setProfile(null);setEditing(null);setTeaching('');}}>Cancel</Button>
          </div>
        </Card>
      </form>
    </>}
    {profiles.map(m=><Card key={m.id} title={m.title} meta={!m.enabled?'Disabled':!m.installed?'App unavailable':!m.available?'Setup required':m.id===station.activity?'Selected':'Available'}>
      <p>{m.appLabel||m.packageId||'No app selected'}</p>
      <Muted>Chat: {s.config.command} {m.id}</Muted>
      {m.enabled&&!m.available&&<Muted>{m.unavailableReason||(!m.installed?"Choose an installed app using Edit activity.":"Teach at least one physical button before selecting this activity.")}</Muted>}
      <div className="flex flex-wrap gap-2">
        <Button disabled={locked||!m.available||station.activity===m.id} onClick={()=>operate('select',{activity:m.id})}>{station.activity===m.id?'Selected':'Select activity'}</Button>
        <Button disabled={!canEdit||profile!==null} onClick={()=>start(m)}>Edit activity</Button>
        <Button disabled={!canEdit||!s.root||!m.installed||(m.kind==="PHOTO_BOOTH"&&!station.photoBooth?.permission)} onClick={()=>operate('openApp',{activity:m.id})}>{m.kind==="PHOTO_BOOTH"?"Preview Photo Booth":"Open app for setup"}</Button>
        <Button disabled={!canEdit||!s.root||!m.installed||(m.kind!=="PHOTO_BOOTH"&&!station.accessibility)} onClick={()=>operate('checkActivity',{activity:m.id})}>Check readiness</Button>
        <Button disabled={!canEdit||!s.root||!m.installed||(m.kind!=="PHOTO_BOOTH"&&!station.accessibility)} onClick={()=>operate('testStartup',{activity:m.id})}>Test startup</Button>
        <Button disabled={!canEdit||profile!==null} onClick={()=>setDeleting(m.id)}>Remove activity</Button>
      </div>
      {deleting===m.id&&<div><p>Remove this profile? The Android app is not uninstalled.</p><Button disabled={!canEdit} onClick={async()=>{if(await operate('deleteProfile',{activity:m.id}))setDeleting(null);}}>Confirm removal</Button> <Button onClick={()=>setDeleting(null)}>Cancel</Button></div>}
      {station.setupProfile===m.id&&station.setupStatus&&<p role="status">{station.setupStatus}</p>}
    </Card>)}
  </>;
}
function RemoteDesktop({s,operate,busy,online}) {
  if(!s?.station)return <Card title="Phone screen">Waiting for appliance…</Card>;
  return <PhoneScreen enabled={online&&s.root}/>;
}
function Diagnostics({ s }) {
  if (!s) return <Card title="Diagnostics">Waiting for appliance service…</Card>;
  return <>
    <Card title="Detected input devices" meta={s.devices.length + ' detected'}>
      <Muted>Android device inventory. Use Controller to see the selected physical devices and capture status.</Muted>
      {s.devices.length ? s.devices.map((d, i) => <div key={d.descriptor + ':' + i} className="border-t border-neutral-700 pt-2 text-sm break-words">
        <div>{d.name}</div><Muted>{d.external ? 'External device' : 'Built-in device'}</Muted>
      </div>) : <Muted>No input devices reported.</Muted>}
    </Card>
    <Card title="Recent events">
      {s.events.length ? <div className="max-h-96 overflow-y-auto divide-y divide-neutral-700">
        {s.events.map((e, i) => <div key={e.time + ':' + i} className="py-2 text-sm break-words">
          <div className="text-xs text-slate-400">{new Date(e.time).toLocaleString()}</div><div>{e.message}</div>
        </div>)}
      </div> : <Muted>No recent events.</Muted>}
    </Card>
  </>;
}
function App() {
  const [s, setState] = useState(null), [draft, setDraft] = useState(null), [saved, setSaved] = useState(null);
  const [page, setPage] = useState('Overview'), [theme, setTheme] = useState(readTheme);
  const [error, setError] = useState(''), [notice, setNotice] = useState('');
  const [busy, setBusy] = useState(false), [checking, setChecking] = useState(false), [online, setOnline] = useState(false);
  // Polls cannot replace a local draft or revert a completed save.
  const generation = useRef(0), savedRef = useRef(null), saving = useRef(false);
  const loadedBuild=useRef(null), dirtyRef=useRef(false);
  const [newBuild,setNewBuild]=useState(false);
  function acceptConfig(config, force = false) {
    config = editable(config);
    const previous = savedRef.current;
    savedRef.current = config;
    setSaved(config);
    setDraft(current => force || current === null || JSON.stringify(current) === JSON.stringify(previous) ? { ...config } : current);
  }
  useEffect(() => {
    let live = true, inFlight = false, controller;
    async function poll() {
      if (inFlight || saving.current) return;
      inFlight = true;
      const epoch = generation.current;
      controller = new AbortController();
      const timeout = setTimeout(() => controller.abort(), 8000);
      try {
        const value = await api('state', undefined, controller.signal);
        if (!value.config) throw Error('Appliance is starting');
        if (!live || epoch !== generation.current) return;
        if(value.build?.revision){
          if(loadedBuild.current&&loadedBuild.current!==value.build.revision){
            if(!dirtyRef.current){window.location.reload();return;}
            setNewBuild(true);
          }else loadedBuild.current=value.build.revision;
        }
        setState(value); acceptConfig(value.config); setOnline(true); setError('');
      } catch (e) {
        if (live && epoch === generation.current) { setOnline(false); setError('Waiting for appliance service. ' + e.message); }
      } finally { clearTimeout(timeout); inFlight = false; }
    }
    poll();
    const timer = setInterval(poll, 2500);
    return () => { live = false; clearInterval(timer); controller?.abort(); };
  }, []);
  const dirty = draft !== null && JSON.stringify(draft) !== JSON.stringify(saved);
  dirtyRef.current=dirty;
  async function save(event) {
    event.preventDefault();
    if (saving.current || !online || !dirty || s?.configError) return;
    saving.current = true; generation.current++; setBusy(true); setNotice('');
    const controller = new AbortController(), timer = setTimeout(() => controller.abort(), 12000);
    try {
      const value = await api('config', draft, controller.signal);
      setState(value); acceptConfig(value.config, true); setNotice('Configuration saved.');
    } catch (e) { setNotice('Save failed: ' + e.message); }
    finally { clearTimeout(timer); saving.current = false; setBusy(false); }
  }
  async function operate(operation, fields = {}) {
    if (saving.current || !online) return;
    saving.current = true; generation.current++; setBusy(true); setNotice('');
    const controller = new AbortController(), timer = setTimeout(() => controller.abort(), 12000);
    try {
      const value = operation==='restoreConfig'?await api('config/restore',fields.backup,controller.signal):await api('station', {operation, ...fields}, controller.signal);
      setState(value); acceptConfig(value.config); setNotice(''); return true;
    } catch (e) { setNotice('Operation failed: ' + e.message); return false; }
    finally { clearTimeout(timer); saving.current = false; setBusy(false); }
  }
  async function rootCheck() {
    setChecking(true); setNotice('');
    const controller = new AbortController(), timer = setTimeout(() => controller.abort(), 8000);
    try { await api('root/check', {}, controller.signal); setNotice('Root check requested.'); }
    catch (e) { setNotice('Root check failed: ' + e.message); }
    finally { clearTimeout(timer); setChecking(false); }
  }
  function changeTheme(value) {
    setTheme(value);
    try { localStorage.setItem('reeler-theme', value); } catch {}
  }
  return <main className={getPageThemeClass(theme) + ' min-h-screen p-1 sm:p-2 text-slate-100'}>
    <div className={'max-w-5xl mx-auto flex flex-col ' + themeGapClass}>
      <CardFrame title="Rover Reeler" meta={s?.station?.maintenance ? "Maintenance" : "Appliance"} actions={<select aria-label="Page theme" className="field-input max-w-32 sm:max-w-none px-2 py-1 text-sm" value={theme} onChange={e => changeTheme(e.target.value)}>
        {PAGE_THEME_OPTIONS.map(t => <option key={t.key} value={t.key}>{t.label}</option>)}
      </select>}>
        <nav className="flex flex-wrap gap-1 p-1" aria-label="Configuration sections">
          {['Overview', 'Controller', 'Activities', 'Photos', 'Phone screen', 'Settings', 'Diagnostics'].map(p => <button key={p} type="button" aria-current={p === page ? 'page' : undefined}
            className={(p === page ? 'button-dark' : 'surface') + ' px-3 py-2 text-sm'} onClick={() => setPage(p)}>{p}{p === 'Settings' && dirty ? ' *' : ''}</button>)}
        </nav>
      </CardFrame>
      {newBuild&&<Card title="Updated interface"><Muted>A new Reeler build is running. Save or discard your edits, then reload the interface.</Muted><Button disabled={dirty||busy} onClick={()=>window.location.reload()}>Reload interface</Button></Card>}
      {error && <Card title="Connection error"><p role="alert" className="text-red-300 text-sm">{error}</p></Card>}
      {notice && <Card title="Configuration"><p role="status" className="text-sm">{notice}</p></Card>}
      {page === 'Overview' && <Overview s={s} rootCheck={rootCheck} checking={checking || !online} operate={operate} busy={busy} online={online} />}
      {page === 'Controller' && <Controller s={s} operate={operate} busy={busy} online={online} />}
      {page === 'Activities' && <Activities s={s} operate={operate} busy={busy} online={online} />}
      {page === 'Photos' && <PhotoGallery s={s} operate={operate} busy={busy} online={online}/>}
      {page === 'Phone screen' && <RemoteDesktop s={s} operate={operate} busy={busy} online={online} />}
      {page === 'Settings' && <Settings s={s} draft={draft} edit={(key, value) => setDraft(current => ({ ...current, [key]: value }))}
        save={save} discard={() => setDraft({ ...saved })} busy={busy} dirty={dirty} online={online} />}
      {page === 'Settings' && <ConfigBackup s={s} operate={operate} busy={busy} online={online} dirty={dirty}/>}
      {page === 'Settings' && <InstalledBuild s={s} operate={operate} busy={busy} online={online} dirty={dirty}/>}
      {page === 'Diagnostics' && <Diagnostics s={s} />}
      <footer className="panel-muted p-2 bg-neutral-900">Trusted local network only. Anyone who can reach this interface can change appliance settings.</footer>
    </div>
  </main>;
}
createRoot(document.getElementById('root')).render(<App />);
