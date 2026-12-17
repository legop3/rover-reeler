"use strict";
const $ = id => document.getElementById(id);
const form = $("config");
let loaded = false, saving = false, polling = false;
const element = (tag, text, cls) => {
  const node = document.createElement(tag);
  if (text !== undefined) node.textContent = text;
  if (cls) node.className = cls;
  return node;
};
function fill(config) {
  for (const [key, value] of Object.entries(config)) {
    const input = form.elements.namedItem(key);
    if (!input) continue;
    if (input.type === "checkbox") input.checked = value;
    else input.value = value;
  }
}
function render(s) {
  if (!s.config) return;
  if (!loaded) { fill(s.config); loaded = true; }
  $("save").disabled = saving || Boolean(s.configError);
  $("root-status").textContent = s.rootStatus + (s.configError ? " | " + s.configError : "");
  $("overlay-status").textContent = s.overlayAvailable ? "Overlay permission granted." : "Overlay permission unavailable. Check root.";
  const battery = s.battery === null ? "Unknown" : s.battery + "%";
  const values = [
    ["Root", s.root ? "Granted" : "Required"], ["MRR", s.mrr],
    ["Battery", battery + (s.charging ? " · Charging" : s.plugged ? " · Plugged in" : "")],
    ["Temperature", s.temperature === null ? "Unknown" : s.temperature + " °C"],
    ["Activity", s.activity], ["Display", s.screenOn ? "On" : "Asleep"],
    ["Server mode", s.serverMode || "Unknown"], ["Phone uptime", Math.floor(s.uptime / 3600) + "h " + Math.floor(s.uptime / 60) % 60 + "m"]
  ];
  $("overview").replaceChildren(...values.map(([label,value]) => {
    const box = element("div",undefined,"metric"); box.append(element("small",label),element("strong",value)); return box;
  }));
  $("addresses").textContent = s.addresses.length ? "Remote access: " + s.addresses.map(ip => "http://" + ip + ":8080").join(" · ") : "No LAN address detected.";
  $("devices").replaceChildren(...(s.devices.length ? s.devices.map(d => {
    const row = element("div",d.name,"entry"); row.append(element("small",d.external ? "External device" : "Built-in device")); return row;
  }) : [element("p","No input devices reported.")]));
  $("events").replaceChildren(...(s.events.length ? s.events.map(e => {
    const row = element("div",undefined,"entry"); row.append(element("small",new Date(e.time).toLocaleString()),element("span",e.message)); return row;
  }) : [element("p","No recent events.")]));
}
async function post(path, body) {
  const response = await fetch(path,{method:"POST",headers:{"Content-Type":"application/json","X-Reeler-Request":"1"},body:JSON.stringify(body)});
  const value = await response.json();
  if (!response.ok) throw new Error(value.error || "Request failed");
  return value;
}
async function refresh() {
  if (polling || saving) return;
  polling = true;
  try {
    const res = await fetch("/api/state",{cache:"no-store"});
    if (!res.ok) throw new Error("Unavailable");
    render(await res.json());
  } catch (_) { $("root-status").textContent = "Waiting for appliance service…"; $("save").disabled = true; }
  finally { polling = false; }
}
form.addEventListener("submit", async event => {
  event.preventDefault();
  if (saving) return;
  saving = true; $("save").disabled = true;
  try {
    const value = {};
    for (const input of form.querySelectorAll("input[name]")) {
      value[input.name] = input.type === "checkbox" ? input.checked : input.type === "number" ? Number(input.value) : input.value;
    }
    const s = await post("/api/config",value);
    fill(s.config); render(s); $("result").textContent = "Saved.";
  } catch (e) { $("result").textContent = e.message; }
  finally { saving = false; refresh(); }
});
$("root-check").addEventListener("click",async () => {
  $("root-check").disabled = true;
  try { await post("/api/root/check",{}); $("result").textContent = "Root check requested."; }
  catch (e) { $("result").textContent = e.message; }
  finally { $("root-check").disabled = false; refresh(); }
});
refresh(); setInterval(refresh,2500);
