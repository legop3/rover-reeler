import React, { useEffect, useRef, useState } from 'react';
import { createRoot } from 'react-dom/client';
import CardFrame from '@mrr/components/CardFrame/index.jsx';
import { PAGE_THEME_OPTIONS, getPageThemeClass, normalizePageThemeKey } from '@mrr/themes/catalog.js';
import { themeGapClass } from '@mrr/themes/layout.js';
import { api } from './api.js';
import './style.css';

const Button = ({ children, ...props }) => <button type="button" className="button-dark px-3 py-2 disabled:opacity-50" {...props}>{children}</button>;
const Card = ({ children, ...props }) => <CardFrame bodyClassName="p-3 space-y-3" {...props}>{children}</CardFrame>;
const Field = ({ label, children }) => <label className="flex min-w-0 flex-col gap-1 text-sm"><span className="text-slate-300">{label}</span>{children}</label>;
const Input = ({ value, onChange, ...props }) => <input className="field-input min-w-0 w-full px-2 py-2" value={value} onChange={e => onChange(e.target.value)} {...props} />;
const Check = ({ label, checked, onChange }) => <label className="flex items-center gap-2 text-sm"><input type="checkbox" className="size-5" checked={checked} onChange={e => onChange(e.target.checked)} />{label}</label>;
const Muted = ({ children }) => <p className="text-sm text-slate-400">{children}</p>;
function readTheme() {
  try { return normalizePageThemeKey(localStorage.getItem('reeler-theme')); } catch { return 'black'; }
}

function Overview({ s, rootCheck, checking }) {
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
        <Muted>Chat commands: {draft.command} help, {draft.command} status, {draft.command} modes.</Muted>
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
      <Card title="Onscreen controls">
        <Check label="Show floating settings button" checked={draft.overlay} onChange={v => edit('overlay', v)} />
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
function Diagnostics({ s }) {
  if (!s) return <Card title="Diagnostics">Waiting for appliance service…</Card>;
  return <>
    <Card title="Detected input devices" meta={s.devices.length + ' detected'}>
      <Muted>Android device inventory. Devices are not intercepted or assigned to buttons yet.</Muted>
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
      <CardFrame title="Rover Reeler" meta="Setup" actions={<select aria-label="Page theme" className="field-input max-w-32 sm:max-w-none px-2 py-1 text-sm" value={theme} onChange={e => changeTheme(e.target.value)}>
        {PAGE_THEME_OPTIONS.map(t => <option key={t.key} value={t.key}>{t.label}</option>)}
      </select>}>
        <nav className="flex flex-wrap gap-1 p-1" aria-label="Configuration sections">
          {['Overview', 'Settings', 'Diagnostics'].map(p => <button key={p} type="button" aria-current={p === page ? 'page' : undefined}
            className={(p === page ? 'button-dark' : 'surface') + ' px-3 py-2 text-sm'} onClick={() => setPage(p)}>{p}{p === 'Settings' && dirty ? ' *' : ''}</button>)}
        </nav>
      </CardFrame>
      <Card title="Development build"><p className="text-amber-300 text-sm">Media activities, button mapping and remote desktop are not available yet.</p></Card>
      {error && <Card title="Connection error"><p role="alert" className="text-red-300 text-sm">{error}</p></Card>}
      {notice && <Card title="Configuration"><p role="status" className="text-sm">{notice}</p></Card>}
      {page === 'Overview' && <Overview s={s} rootCheck={rootCheck} checking={checking || !online} />}
      {page === 'Settings' && <Settings s={s} draft={draft} edit={(key, value) => setDraft(current => ({ ...current, [key]: value }))}
        save={save} discard={() => setDraft({ ...saved })} busy={busy} dirty={dirty} online={online} />}
      {page === 'Diagnostics' && <Diagnostics s={s} />}
      <footer className="panel-muted p-2 bg-neutral-900">Trusted local network only. Anyone who can reach this interface can change appliance settings.</footer>
    </div>
  </main>;
}
createRoot(document.getElementById('root')).render(<App />);
