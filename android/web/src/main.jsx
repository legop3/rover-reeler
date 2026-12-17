import React, { useEffect, useId, useRef, useState } from 'react';
import { createRoot } from 'react-dom/client';
import CardFrame from '@mrr/components/CardFrame/index.jsx';
import { PAGE_THEME_OPTIONS, getPageThemeClass, normalizePageThemeKey } from '@mrr/themes/catalog.js';
import { themeGapClass } from '@mrr/themes/layout.js';
import { api } from './api.js';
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
const Check = ({ label, checked, onChange }) => <label className="flex items-center gap-2 text-sm"><input type="checkbox" className="size-5" checked={checked} onChange={e => onChange(e.target.checked)} />{label}</label>;
const Muted = ({ children }) => <p className="text-sm text-slate-400">{children}</p>;
const editable = config => Object.fromEntries(['server', 'nickname', 'command', 'alerts', 'lowBattery',
  'criticalBattery', 'hotBattery', 'overlay', 'idleSeconds', 'feedback'].map(key => [key, config[key] ??
    ({ idleSeconds: 120, feedback: true })[key]]));
function readTheme() {
  try { return normalizePageThemeKey(localStorage.getItem('reeler-theme')); } catch { return 'black'; }
}

function Overview({ s, rootCheck, checking, operate, busy, online }) {
  if (!s) return <Card title="Overview">Waiting for appliance service…</Card>;
  const values = [
    ['Root', s.root ? 'Granted' : 'Required'], ['MRR', s.mrr],
    ['Battery', (s.battery == null ? 'Unknown' : s.battery + '%') + (s.charging ? ' · Charging' : s.plugged ? ' · Plugged in' : '')],
    ['Temperature', s.temperature == null ? 'Unknown' : s.temperature + ' °C'],
    ['Activity', s.activity], ['Display', s.screenOn ? 'On' : 'Asleep'],
    ['Server mode', s.serverMode || 'Unknown'],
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
      <Muted>{s.station.accessibility ? 'Media accessibility connected' : 'Waiting for media accessibility. Check root.'}</Muted>
      <div className="flex flex-wrap gap-2">
        {s.station.maintenance
          ? <Button disabled={busy || !online || !s.root || !s.station.accessibility || s.station.bindings.some(b => !b.binding) || !s.station.available.some(m => m.id === s.station.activity && m.available)} onClick={() => operate('resume')}>Resume appliance</Button>
          : <Button disabled={busy || !online} onClick={() => operate('maintenance')}>Enter maintenance</Button>}
      </div>
      <Muted>Maintenance releases controller grabs and stops automatic foreground and display management.</Muted>
      <Muted>{s.station.stats}</Muted>
    </Card>}
    <Card title="Root access" actions={<Button onClick={rootCheck} disabled={checking}>{checking ? 'Checking…' : 'Check root again'}</Button>}>
      <p className={s.root ? 'text-green-300 text-sm' : 'text-amber-300 text-sm'}>{s.rootStatus}</p>
      <Muted>Approve the root request on the phone. Root is required for operation.</Muted>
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
        <Muted>Chat commands: {draft.command} help, status, modes, stats, and each enabled activity's configured command. Button actions require a physical press.</Muted>
      </Card>
      <Card title="Health alerts">
        <Check label="Announce battery and charging transitions in MRR chat" checked={draft.alerts} onChange={v => edit('alerts', v)} />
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
        <Muted>The timer measures physical rover input, not video playback. The next accepted press wakes the display and performs its action when ready.</Muted>
        <Check label="Play sound feedback on accepted physical presses" checked={draft.feedback} onChange={v => edit('feedback', v)} />
      </Card>
      <Card title="Onscreen controls">
        <Check label="Show floating maintenance / resume button" checked={draft.overlay} onChange={v => edit('overlay', v)} />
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
function Controller({ s, operate, busy, online }) {
  const station = s?.station;
  const [device, setDevice] = useState('');
  const devices = station?.controllers || [];
  const selected = devices.some(d => d.id === device) ? device : devices[0]?.id || '';
  if (!station) return <Card title="Controller">Waiting for controller service…</Card>;
  const disabled = busy || !online || !s.root;
  return <>
    <Card title="Physical controller" meta={station.maintenance ? 'Maintenance' : 'Active'}>
      <Muted>Choose a dedicated rover controller. While it is learned, tested or active, its selected Linux input node is exclusively intercepted. Other devices remain available to Android. Do not select your human keyboard.</Muted>
      {!station.maintenance && <Button disabled={disabled} onClick={() => operate('maintenance')}>Enter maintenance to edit controls</Button>}
      <Field label="Connected external controller">
        <select className="field-input px-2 py-2" value={selected} onChange={e => setDevice(e.target.value)} disabled={disabled || !station.maintenance || !!station.learning}>
          {!devices.length && <option value="">No compatible controller detected</option>}
          {devices.map(d => <option key={d.id} value={d.id}>{d.name}{d.captured ? ' (intercepted)' : ''}</option>)}
        </select>
      </Field>
      {station.controllerError && <p className="text-amber-300 text-sm">{station.controllerError}</p>}
      <p role="status" className="text-sm">{station.learnStatus}</p>
      {station.lastTest && <p className="text-green-300 text-sm">{station.lastTest}</p>}
    </Card>
    {station.bindings.map(b => <Card key={b.control} title={b.label} meta={b.binding ? b.captured ? 'Intercepted' : b.connected ? 'Connected' : 'Disconnected' : 'Not learned'}>
      <Muted>{({NEXT:'Front left',LIKE:'Front right',PREVIOUS:'Side'})[b.control]}</Muted>
      {b.binding && <p className="text-sm">{b.binding.name} · {b.binding.type === 1 ? 'Button ' + b.binding.code : 'Direction ' + b.binding.code + ' / ' + b.binding.direction}</p>}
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
      <Muted>Disable Key Mapper's mappings for this controller before resuming the appliance.</Muted>
    </Card>
  </>;
}
const controls = [['NEXT','Front left'],['LIKE','Front right'],['PREVIOUS','Side']];
const stepKinds = [['CLICK','Click visible UI control'],['TAP','Tap screen position'],['SWIPE','Swipe'],['KEY','Navigation/media key'],['WAIT','Wait']];
const keyChoices = [[4,'Back'],[19,'Up'],[20,'Down'],[21,'Left'],[22,'Right'],[23,'Select'],[62,'Space'],[66,'Enter'],[85,'Play/pause'],[86,'Stop playback'],[87,'Next track'],[88,'Previous track'],[126,'Play'],[127,'Pause']];
const newStep = kind => ({kind,target:'',x:50,y:75,toX:50,toY:25,duration:200,key:66});
const newProfile = () => ({id:'',title:'',packageId:'',enabled:true,readyTarget:'',startup:[],buttons:{},sounds:{}});
function TargetField({label,value,onChange,targets}) {
  return <Field label={label}>
    <Input value={value} onChange={onChange} placeholder="Exact label or id:resource_name" maxLength={180}/>
    {targets.length>0 && <select className="field-input px-2 py-2" aria-label={label+' from inspected screen'} value="" onChange={e=>{if(e.target.value) onChange(e.target.value);}}>
      <option value="">Choose from inspected screen…</option>
      {targets.map(t=><option key={t.target} value={t.target}>{t.label} ({t.target})</option>)}
    </select>}
  </Field>;
}
function SequenceEditor({steps,onChange,startup=false,targets=[]}) {
  const kinds=startup?stepKinds.filter(k=>['CLICK','WAIT'].includes(k[0])):stepKinds;
  const edit=(index,changes)=>onChange(steps.map((step,i)=>i===index?{...step,...changes}:step));
  const number=(index,key,label,min,max)=><Field label={label}><Input type="number" min={min} max={max} required value={steps[index][key]} onChange={v=>edit(index,{[key]:v===''?'':Number(v)})}/></Field>;
  return <div className="space-y-2">
    {!steps.length && <Muted>{startup?'No extra navigation.':'No action assigned.'}</Muted>}
    {steps.map((step,index)=><div key={index} className="border border-neutral-700 rounded p-2 space-y-2">
      <div className="flex flex-wrap items-end gap-2">
        <Field label={'Step '+(index+1)}><select className="field-input px-2 py-2" value={step.kind} onChange={e=>edit(index,newStep(e.target.value))}>{kinds.map(k=><option key={k[0]} value={k[0]}>{k[1]}</option>)}</select></Field>
        <Button disabled={!index} onClick={()=>onChange(steps.map((s,i)=>i===index-1?step:i===index?steps[index-1]:s))}>Move up</Button>
        <Button onClick={()=>onChange(steps.filter((_,i)=>i!==index))}>Remove step</Button>
      </div>
      {step.kind==='CLICK'&&<TargetField label="Control label or resource ID" value={step.target} targets={targets} onChange={target=>edit(index,{target})}/>}
      {['TAP','SWIPE'].includes(step.kind)&&<div className="grid grid-cols-2 gap-2">
        {number(index,'x','X (%)',1,99)}{number(index,'y','Y (%)',1,99)}
        {step.kind==='SWIPE'&&<>{number(index,'toX','End X (%)',1,99)}{number(index,'toY','End Y (%)',1,99)}</>}
      </div>}
      {['SWIPE','WAIT'].includes(step.kind)&&number(index,'duration','Duration (ms)',50,3000)}
      {step.kind==='KEY'&&<Field label="Key"><select className="field-input px-2 py-2" value={step.key} onChange={e=>edit(index,{key:Number(e.target.value)})}>{keyChoices.map(k=><option key={k[0]} value={k[0]}>{k[1]}</option>)}</select></Field>}
    </div>)}
    <Button disabled={steps.length>=5} onClick={()=>onChange([...steps,newStep(startup?'CLICK':'SWIPE')])}>Add step</Button>
  </div>;
}
function Activities({s, operate, busy, online}) {
  const station=s?.station;
  const [editing,setEditing]=useState(null),[profile,setProfile]=useState(null),[deleting,setDeleting]=useState(null);
  const [appSearch,setAppSearch]=useState('');
  if(!station) return <Card title="Activities">Waiting for appliance service…</Card>;
  const apps=station.apps||[], profiles=station.available||[];
  const locked=busy||!online, canEdit=!locked&&station.maintenance&&!station.setupBusy;
  const start=p=>{setEditing(p?.id||'');setProfile(p?{...newProfile(),...p,buttons:{...p.buttons},sounds:{...p.sounds}}:newProfile());setAppSearch('');setDeleting(null);};
  const change=(key,value)=>setProfile(p=>({...p,[key]:value}));
  const targets=station.setupProfile===editing&&profiles.some(m=>m.id===editing&&m.packageId===profile?.packageId)?station.targets||[]:[];
  async function save(e) {
    e.preventDefault();
    if(!canEdit||!profile) return;
    const {id,title,packageId,enabled,readyTarget,startup,buttons,sounds}=profile;
    const ok=await operate('saveProfile',{previousId:editing,profile:{id,title,packageId,enabled,readyTarget,startup,buttons,sounds}});
    if(ok){setEditing(id.trim().toLowerCase());setProfile(null);}
  }
  const setupDisabled=locked||!station.maintenance||!s.root||station.setupBusy;
  return <>
    <Card title="Activities" meta={station.maintenance?'Maintenance':'Active'}>
      <Muted>Create an activity for any installed launchable Android app. Activities share the same three physical controls, but each profile has its own actions and chat command. Edit in maintenance mode.</Muted>
      <div className="flex flex-wrap gap-2">
        {!station.maintenance&&<Button disabled={locked} onClick={()=>operate('maintenance')}>Enter maintenance</Button>}
        <Button disabled={!canEdit||profile!==null} onClick={()=>start(null)}>Add activity</Button>
      </div>
      <p>{station.title}: {station.status}</p>
    </Card>
    {profile!==null&&<form className={'flex flex-col '+themeGapClass} onSubmit={save}>
      <Card title={editing?'Edit activity':'Add activity'}>
        <fieldset disabled={!canEdit} className="space-y-3 min-w-0">
          <Field label="Activity name"><Input value={profile.title} required maxLength={60} onChange={v=>change('title',v)}/></Field>
          <Field label="Chat command"><Input value={profile.id} required pattern="[a-z0-9][a-z0-9_\-]{0,23}" maxLength={24} onChange={v=>change('id',v.toLowerCase())}/></Field>
          <Muted>{s.config.command} {profile.id||'activity'}</Muted>
          <Field label="Find installed app"><Input value={appSearch} onChange={setAppSearch} placeholder="Search apps"/></Field>
          <Field label="Android app"><select required className="field-input px-2 py-2" value={profile.packageId} onChange={e=>change('packageId',e.target.value)}>
            <option value="">Choose an app</option>
            {profile.packageId&&!apps.some(a=>a.packageId===profile.packageId)&&<option value={profile.packageId}>{profile.packageId} (unavailable)</option>}
            {apps.filter(a=>a.packageId===profile.packageId||(a.label+' '+a.packageId).toLowerCase().includes(appSearch.toLowerCase())).map(a=><option key={a.packageId} value={a.packageId}>{a.label} ({a.packageId})</option>)}
          </select></Field>
          <Check label="Enabled for activity selection and MRR chat" checked={profile.enabled} onChange={v=>change('enabled',v)}/>
          <TargetField label="Ready-screen target (optional)" value={profile.readyTarget} onChange={v=>change('readyTarget',v)} targets={targets}/>
          <Muted>Leave readiness blank to accept any screen of the chosen app. For a specific screen, choose a visible control unique to it. Use a remote browser to inspect the phone while the app is foreground.</Muted>
        </fieldset>
      </Card>
      <Card title="Startup navigation"><Muted>Optional named UI clicks and waits to reach the activity screen. Startup navigation runs once when preparing the activity screen; failed navigation requires attention, not repeated blind clicks.</Muted>
        <fieldset disabled={!canEdit}><SequenceEditor startup steps={profile.startup} onChange={v=>change('startup',v)} targets={targets}/></fieldset>
      </Card>
      {controls.map(([key,label])=><Card title={label} key={key}>
        <fieldset disabled={!canEdit} className="space-y-2">
          <SequenceEditor steps={profile.buttons[key]||[]} onChange={v=>change('buttons',{...profile.buttons,[key]:v})} targets={targets}/>
          <Field label={label+' sound'}><select className="field-input px-2 py-2" value={profile.sounds[key]||'default'} onChange={e=>change('sounds',{...profile.sounds,[key]:e.target.value})}>
            <option value="default">Default</option><option value="none">None</option><option value="beep">Beep</option><option value="ack">Confirmation</option>
          </select></Field>
        </fieldset>
      </Card>)}
      <Card title="Save profile"><div className="flex flex-wrap gap-2">
        <Button type="submit" disabled={!canEdit}>Save activity</Button><Button onClick={()=>{setProfile(null);setEditing(null);}}>Cancel</Button>
      </div></Card>
    </form>}
    {profiles.map(m=><Card key={m.id} title={m.title} meta={!m.enabled?'Disabled':!m.installed?'App unavailable':m.id===station.activity?'Selected':'Available'}>
      <p className="text-sm">{m.appLabel||m.packageId||'No app selected'}</p>
      <Muted>Chat: {s.config.command} {m.id}</Muted>
      {!m.installed&&<Muted>Select the correct installed app using Edit activity.</Muted>}
      <div className="flex flex-wrap gap-2">
        <Button disabled={locked||!m.available||station.activity===m.id} onClick={()=>operate('select',{activity:m.id})}>{station.activity===m.id?'Selected':'Select activity'}</Button>
        <Button disabled={!canEdit} onClick={()=>start(m)}>Edit activity</Button>
        <Button disabled={setupDisabled||!m.installed} onClick={()=>operate('openApp',{activity:m.id})}>Open app for setup</Button>
        <Button disabled={setupDisabled||!m.installed||!station.accessibility} onClick={()=>operate('inspectApp',{activity:m.id})}>Inspect app screen</Button>
        <Button disabled={setupDisabled||!m.installed||!station.accessibility} onClick={()=>operate('checkActivity',{activity:m.id})}>Check readiness</Button>
        <Button disabled={setupDisabled||!m.installed||!station.accessibility||!m.startup?.length} onClick={()=>operate('testStartup',{activity:m.id})}>Test startup</Button>
        <Button disabled={!canEdit} onClick={()=>setDeleting(m.id)}>Remove activity</Button>
      </div>
      {deleting===m.id&&<div className="space-y-2"><p>Remove this saved profile? The Android app is not uninstalled.</p><Button disabled={!canEdit} onClick={async()=>{if(await operate('deleteProfile',{activity:m.id})){setDeleting(null);if(editing===m.id)setProfile(null);}}}>Confirm removal</Button> <Button onClick={()=>setDeleting(null)}>Cancel</Button></div>}
      {station.setupProfile===m.id&&station.setupStatus&&<p role="status">{station.setupStatus}</p>}
      {station.setupProfile===m.id&&station.targets?.length>0&&<Muted>{station.targets.length} visible controls inspected. Edit activity to select one for readiness or a click step.</Muted>}
    </Card>)}
  </>;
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
      const value = await api('station', {operation, ...fields}, controller.signal);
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
          {['Overview', 'Controller', 'Activities', 'Settings', 'Diagnostics'].map(p => <button key={p} type="button" aria-current={p === page ? 'page' : undefined}
            className={(p === page ? 'button-dark' : 'surface') + ' px-3 py-2 text-sm'} onClick={() => setPage(p)}>{p}{p === 'Settings' && dirty ? ' *' : ''}</button>)}
        </nav>
      </CardFrame>
      <Card title="Development build"><p className="text-amber-300 text-sm">Controller and activity operation need verification on actual hardware. Photo Booth and remote desktop are not available yet.</p></Card>
      {error && <Card title="Connection error"><p role="alert" className="text-red-300 text-sm">{error}</p></Card>}
      {notice && <Card title="Configuration"><p role="status" className="text-sm">{notice}</p></Card>}
      {page === 'Overview' && <Overview s={s} rootCheck={rootCheck} checking={checking || !online} operate={operate} busy={busy} online={online} />}
      {page === 'Controller' && <Controller s={s} operate={operate} busy={busy} online={online} />}
      {page === 'Activities' && <Activities s={s} operate={operate} busy={busy} online={online} />}
      {page === 'Settings' && <Settings s={s} draft={draft} edit={(key, value) => setDraft(current => ({ ...current, [key]: value }))}
        save={save} discard={() => setDraft({ ...saved })} busy={busy} dirty={dirty} online={online} />}
      {page === 'Diagnostics' && <Diagnostics s={s} />}
      <footer className="panel-muted p-2 bg-neutral-900">Trusted local network only. Anyone who can reach this interface can change appliance settings.</footer>
    </div>
  </main>;
}
createRoot(document.getElementById('root')).render(<App />);
