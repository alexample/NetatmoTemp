'use strict';
// Web en directo: los datos con clave los deja GitHub Actions en data/*.json cada ~10 min;
// el tiempo previsto, los terremotos del mundo y las cámaras se piden aquí en directo.

const $ = (id) => document.getElementById(id);
const esc = (s) => String(s ?? '').replace(/[&<>"']/g, (c) => ({ '&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;', "'": '&#39;' }[c]));
const TZ = 'Europe/Madrid';
const hm = (t) => new Date(t).toLocaleTimeString('es-ES', { hour: '2-digit', minute: '2-digit', timeZone: TZ });
const dhm = (t) => new Date(t).toLocaleString('es-ES', { day: 'numeric', month: 'short', hour: '2-digit', minute: '2-digit', timeZone: TZ });
const num = (v, d = 1) => (v == null || isNaN(v) ? '–' : Number(v).toLocaleString('es-ES', { minimumFractionDigits: d, maximumFractionDigits: d }));
const ago = (t) => { const m = Math.round((Date.now() - t) / 60000); return m < 1 ? 'ahora' : m < 60 ? `hace ${m} min` : m < 1440 ? `hace ${Math.round(m / 60)} h` : `hace ${Math.round(m / 1440)} d`; };
const cls = (min, a = 3, b = 10) => (min >= b ? 'bad' : min >= a ? 'warn' : 'ok');
let CFG = null;
const D = {};

async function getJSON(url, bust = true) {
  const r = await fetch(url + (bust ? (url.includes('?') ? '&' : '?') + '_=' + Date.now() : ''), { cache: 'no-store' });
  if (!r.ok) throw new Error('HTTP ' + r.status);
  return r.json();
}
function staleNote(d) {
  if (!d) return '';
  if (d.stale) return `<div class="stale">⚠️ Sin conexión con la fuente (${esc(d.error)}). Datos de ${dhm(d.t)}.</div>`;
  if (d.ok === false) return `<div class="stale">⚠️ ${esc(d.error)}</div>`;
  return '';
}

// ---------------- Tiempo ----------------
const WMO = { 0: ['☀️', 'Despejado'], 1: ['🌤️', 'Casi despejado'], 2: ['⛅', 'Parcialmente nuboso'], 3: ['☁️', 'Nublado'], 45: ['🌫️', 'Niebla'], 48: ['🌫️', 'Niebla helada'], 51: ['🌦️', 'Llovizna débil'], 53: ['🌦️', 'Llovizna'], 55: ['🌧️', 'Llovizna intensa'], 56: ['🌧️', 'Llovizna helada'], 57: ['🌧️', 'Llovizna helada'], 61: ['🌦️', 'Lluvia débil'], 63: ['🌧️', 'Lluvia'], 65: ['🌧️', 'Lluvia fuerte'], 66: ['🌧️', 'Lluvia helada'], 67: ['🌧️', 'Lluvia helada'], 71: ['🌨️', 'Nieve débil'], 73: ['🌨️', 'Nieve'], 75: ['❄️', 'Nieve fuerte'], 77: ['🌨️', 'Granos de nieve'], 80: ['🌦️', 'Chubascos'], 81: ['🌧️', 'Chubascos'], 82: ['⛈️', 'Chubascos fuertes'], 85: ['🌨️', 'Chubascos de nieve'], 86: ['🌨️', 'Chubascos de nieve'], 95: ['⛈️', 'Tormenta'], 96: ['⛈️', 'Tormenta con granizo'], 99: ['⛈️', 'Tormenta con granizo'] };
const wmo = (c) => WMO[c] || ['🌡️', ''];
const DIRS = ['N', 'NE', 'E', 'SE', 'S', 'SO', 'O', 'NO'];

function renderTiempo() {
  const n = D.tiempo, f = D.meteo;
  const el = $('tNow');
  if (!n && !f) return;
  const a = n?.actual;
  const temp = a ? a.temp : f?.current?.temperature_2m;
  const [ico, txt] = f ? wmo(f.current.weather_code) : ['🌡️', ''];
  const chips = [];
  if (n?.hoy?.muestras) chips.push(`<span class="chip">⬆️ máx ${num(n.hoy.max)}° · ⬇️ mín ${num(n.hoy.min)}°</span>`);
  if (n?.ayer) chips.push(`<span class="chip">${n.ayer.diff > 0 ? '🔺' : n.ayer.diff < 0 ? '🔻' : '⏸️'} ${num(Math.abs(n.ayer.diff))}° ${n.ayer.diff >= 0 ? 'más' : 'menos'} que ayer</span>`);
  const hum = a?.hum ?? f?.current?.relative_humidity_2m;
  if (hum != null) chips.push(`<span class="chip">💧 ${Math.round(hum)} %</span>`);
  if (a?.pres) chips.push(`<span class="chip">🧭 ${Math.round(a.pres)} hPa</span>`);
  const wind = a?.wind ?? f?.current?.wind_speed_10m;
  if (wind != null) chips.push(`<span class="chip">💨 ${Math.round(wind)} km/h${a?.windDir != null ? ' ' + DIRS[Math.round(a.windDir / 45) % 8] : ''}${a?.gust ? ` (rachas ${Math.round(a.gust)})` : ''}</span>`);
  if (a?.rain1h > 0 || a?.rain24h > 0) chips.push(`<span class="chip">🌧️ ${num(a.rain1h)} mm/h · ${num(a.rain24h)} mm hoy</span>`);
  else if (f?.current?.precipitation > 0) chips.push(`<span class="chip">🌧️ ${num(f.current.precipitation)} mm</span>`);
  el.innerHTML = `
    <div class="big">${num(temp)}<sup>°C</sup></div>
    <div class="side">
      <div style="font-size:22px">${ico} ${esc(txt)}</div>
      <div class="muted">${a ? `Netatmo · estación a ${a.dist} m · ${hm(a.ts)}` : 'Open-Meteo (sin Netatmo)'}</div>
      ${f?.daily ? `<div class="muted">☀️ ${f.daily.sunrise[0].slice(11)} · 🌙 ${f.daily.sunset[0].slice(11)}</div>` : ''}
    </div>
    <div class="chips">${chips.join('')}</div>${staleNote(n)}`;

  // Historial 24 h
  const h = n?.hist || [];
  if (h.length > 2) {
    const W = 600, H = 110, P = 18;
    const t0 = h[0][0], t1 = h[h.length - 1][0];
    const vs = h.map((x) => x[1]), lo = Math.min(...vs) - 0.5, hi = Math.max(...vs) + 0.5;
    const X = (t) => P + ((t - t0) / Math.max(1, t1 - t0)) * (W - 2 * P), Y = (v) => H - P - ((v - lo) / (hi - lo)) * (H - 2 * P);
    const pts = h.map((x) => `${X(x[0]).toFixed(1)},${Y(x[1]).toFixed(1)}`).join(' ');
    const iMax = vs.indexOf(Math.max(...vs)), iMin = vs.indexOf(Math.min(...vs));
    $('tHist').innerHTML = `<svg viewBox="0 0 ${W} ${H}" preserveAspectRatio="none">
      <defs><linearGradient id="g" x1="0" x2="0" y1="0" y2="1"><stop offset="0" stop-color="#f0b429" stop-opacity=".35"/><stop offset="1" stop-color="#f0b429" stop-opacity="0"/></linearGradient></defs>
      <polygon points="${X(t0)},${H - P} ${pts} ${X(t1)},${H - P}" fill="url(#g)"/>
      <polyline points="${pts}" fill="none" stroke="#f0b429" stroke-width="2.5" vector-effect="non-scaling-stroke"/>
      <text x="${X(h[iMax][0])}" y="${Y(vs[iMax]) - 5}" fill="#e6edf3" font-size="12" text-anchor="middle">${num(vs[iMax])}°</text>
      <text x="${X(h[iMin][0])}" y="${Y(vs[iMin]) + 14}" fill="#8b949e" font-size="12" text-anchor="middle">${num(vs[iMin])}°</text>
      <text x="${P}" y="${H - 3}" fill="#8b949e" font-size="11">${hm(t0)}</text><text x="${W - P}" y="${H - 3}" fill="#8b949e" font-size="11" text-anchor="end">${hm(t1)}</text></svg>`;
  } else $('tHist').innerHTML = '<div class="muted">Se irá llenando con cada actualización.</div>';

  if (f) {
    const now = Date.now();
    const hrs = [];
    for (let i = 0; i < f.hourly.time.length && hrs.length < 24; i++) {
      const t = new Date(f.hourly.time[i] + ':00').getTime();
      if (t < now - 3600000) continue;
      hrs.push(`<div>${f.hourly.time[i].slice(11, 13)}h<br>${wmo(f.hourly.weather_code[i])[0]}<b>${Math.round(f.hourly.temperature_2m[i])}°</b><span class="p">${f.hourly.precipitation_probability[i] ? f.hourly.precipitation_probability[i] + '%' : '&nbsp;'}</span></div>`);
    }
    $('tHours').innerHTML = hrs.join('');
    const d = f.daily, lo = Math.min(...d.temperature_2m_min), hi = Math.max(...d.temperature_2m_max);
    $('tWeek').innerHTML = d.time.map((t, i) => {
      const day = i === 0 ? 'Hoy' : new Date(t + 'T12:00').toLocaleDateString('es-ES', { weekday: 'short' });
      const l = ((d.temperature_2m_min[i] - lo) / (hi - lo)) * 100, w = ((d.temperature_2m_max[i] - d.temperature_2m_min[i]) / (hi - lo)) * 100;
      return `<div><span>${day}</span><span>${wmo(d.weather_code[i])[0]}</span><span style="display:flex;align-items:center;gap:8px"><small class="muted">${Math.round(d.temperature_2m_min[i])}°</small><span class="bar" style="flex:1"><i style="left:${l}%;width:${Math.max(4, w)}%"></i></span><b>${Math.round(d.temperature_2m_max[i])}°</b></span><span class="muted" style="text-align:right;white-space:nowrap;font-size:13px">${d.precipitation_probability_max[i] ? '💧' + d.precipitation_probability_max[i] + '%' : ''}</span></div>`;
    }).join('');
  }
}
async function loadMeteo() {
  const z = CFG.zona;
  D.meteo = await getJSON(`https://api.open-meteo.com/v1/forecast?latitude=${z.lat}&longitude=${z.lon}&current=temperature_2m,relative_humidity_2m,weather_code,wind_speed_10m,precipitation&hourly=temperature_2m,precipitation_probability,weather_code&daily=weather_code,temperature_2m_max,temperature_2m_min,precipitation_probability_max,sunrise,sunset&timezone=Europe%2FMadrid&forecast_days=7`, false);
}

// ---------------- Tráfico ----------------
let map, flowLayer, incLayer;
function osm(m) { return L.tileLayer('https://tile.openstreetmap.org/{z}/{x}/{y}.png', { maxZoom: 18, className: 'osm', attribution: '© OpenStreetMap' }).addTo(m); }
// ---------------- Atascos en 3D (MapLibre) ----------------
let m3d = null, m3dT = 0, m3dSpin = false, m3dLoading = null;
function loadScript(src, css) {
  if (css) { const l = document.createElement('link'); l.rel = 'stylesheet'; l.href = css; document.head.appendChild(l); }
  return new Promise((ok, ko) => { const s = document.createElement('script'); s.src = src; s.onload = ok; s.onerror = ko; document.head.appendChild(s); });
}
const LVL_COL = (l, c) => (c ? '#7a1010' : l >= 0.8 ? '#22c55e' : l >= 0.6 ? '#eab308' : l >= 0.4 ? '#f97316' : l >= 0.2 ? '#ef4444' : '#7a1010');
/** Cada tramo, en una cinta de ~W m a su derecha (sentido de la marcha), para extruirla. */
function ribbons(segs) {
  const feats = [];
  for (const sg of segs) {
    const W = sg.r <= 1 ? 22 : sg.r <= 3 ? 16 : 11;
    const pts = sg.p, L = [], R = [];
    for (let i = 0; i < pts.length; i++) {
      const a = pts[Math.max(0, i - 1)], b = pts[Math.min(pts.length - 1, i + 1)];
      const kx = 111320 * Math.cos(pts[i][1] * Math.PI / 180), ky = 110540;
      let dx = (b[0] - a[0]) * kx, dy = (b[1] - a[1]) * ky;
      const n = Math.hypot(dx, dy) || 1; dx /= n; dy /= n;
      // Normal derecha (dy, -dx). Si el valor es de un solo sentido, la cinta va a la derecha; si no, centrada.
      const o0 = sg.s ? 2 : -W / 2, o1 = sg.s ? W : W / 2;
      L.push([pts[i][0] + dy * o0 / kx, pts[i][1] - dx * o0 / ky]);
      R.push([pts[i][0] + dy * o1 / kx, pts[i][1] - dx * o1 / ky]);
    }
    const ring = L.concat(R.reverse()); ring.push(ring[0]);
    const slow = sg.c ? 1 : Math.max(0, 1 - sg.l);
    feats.push({ type: 'Feature', properties: { h: 8 + Math.pow(slow, 1.2) * 650, col: LVL_COL(sg.l, sg.c) }, geometry: { type: 'Polygon', coordinates: [ring] } });
  }
  // Los más altos al final, para que se dibujen encima.
  feats.sort((a, b) => a.properties.h - b.properties.h);
  return { type: 'FeatureCollection', features: feats };
}
async function render3D(d) {
  if (!d || !d.flow3d) { $('m3dCard').style.display = 'none'; return; }
  $('m3dCard').style.display = '';
  if (m3dT === d.t) return;
  if (!window.maplibregl) {
    m3dLoading ||= loadScript('https://cdnjs.cloudflare.com/ajax/libs/maplibre-gl/4.7.1/maplibre-gl.min.js', 'https://cdnjs.cloudflare.com/ajax/libs/maplibre-gl/4.7.1/maplibre-gl.min.css');
    try { await m3dLoading; } catch { $('m3dCard').style.display = 'none'; return; }
  }
  let f;
  try { f = await getJSON('data/flow3d.json?v=' + d.t, false); } catch { return; }
  m3dT = d.t;
  const gj = ribbons(f.segs || []);
  const c = d.centro || [CFG.zona.lat, CFG.zona.lon];
  if (!m3d) {
    m3d = new maplibregl.Map({
      container: 'map3d', center: [c[1], c[0]], zoom: 12.6, pitch: 62, bearing: -25, maxPitch: 80, attributionControl: { compact: true },
      style: { version: 8, sources: { base: { type: 'raster', tiles: ['https://a.basemaps.cartocdn.com/dark_all/{z}/{x}/{y}.png', 'https://b.basemaps.cartocdn.com/dark_all/{z}/{x}/{y}.png'], tileSize: 256, attribution: '© OpenStreetMap © CARTO · tráfico TomTom' } },
        layers: [{ id: 'base', type: 'raster', source: 'base', paint: { 'raster-opacity': 0.85 } }] },
    });
    m3d.addControl(new maplibregl.NavigationControl({ visualizePitch: true }), 'bottom-right');
    m3d.on('load', () => {
      m3d.addSource('flow', { type: 'geojson', data: gj });
      m3d.addLayer({ id: 'flow3d', type: 'fill-extrusion', source: 'flow', paint: {
        'fill-extrusion-color': ['get', 'col'], 'fill-extrusion-height': ['get', 'h'], 'fill-extrusion-base': 0, 'fill-extrusion-opacity': 0.9 } });
      new maplibregl.Marker({ color: '#2D7DFF', scale: 0.7 }).setLngLat([c[1], c[0]]).addTo(m3d);
    });
    $('m3dSpin').onclick = () => { m3dSpin = !m3dSpin; $('m3dSpin').classList.toggle('on', m3dSpin); if (m3dSpin) spin3d(); };
    m3d.on('mousedown', () => stopSpin()); m3d.on('touchstart', () => stopSpin());
  } else if (m3d.getSource('flow')) m3d.getSource('flow').setData(gj);
  $('m3dT').textContent = 'tráfico ' + hm(f.t);
}
function stopSpin() { m3dSpin = false; $('m3dSpin').classList.remove('on'); }
function spin3d() { if (!m3dSpin || !m3d) return; m3d.easeTo({ bearing: m3d.getBearing() + 30, duration: 3000, easing: (t) => t }); setTimeout(spin3d, 2950); }

function renderTrafico() {
  const d = D.trafico;
  // Cámaras: las fijas de config.json y las de la A-5 / M-40 cercanas que encuentra el recolector.
  const idOf = (u) => (String(u).match(/(\d+)\.jpg/) || [])[1] || u;
  const list = CFG.camaras.map((u) => ({ id: idOf(u), img: u, label: 'DGT ' + idOf(u) }));
  for (const c of d?.camaras || []) {
    const lab = `${c.road}${c.km ? ' km ' + c.km : ''}`;
    const f = list.find((x) => x.id === c.id);
    if (f) f.label = lab; else list.push({ id: c.id, img: c.img, label: lab });
  }
  const sig = list.map((c) => c.id + c.label).join();
  if ($('cams').dataset.sig !== sig) {
    $('cams').dataset.sig = sig;
    $('cams').innerHTML = list.map((c) => `<div class="cam"><img data-src="${esc(c.img)}" alt="Cámara DGT ${esc(c.label)}" referrerpolicy="no-referrer" loading="lazy" onerror="this.parentNode.style.display='none'"><span>📷 ${esc(c.label)}</span></div>`).join('');
    refreshCams();
  }
  if (!d) return;
  render3D(d);
  if (!map) {
    map = L.map('map', { zoomControl: false, attributionControl: true }).setView(d.centro || [CFG.zona.lat, CFG.zona.lon], 13);
    osm(map);
    L.control.zoom({ position: 'bottomright' }).addTo(map);
    incLayer = L.layerGroup().addTo(map);
  }
  if (flowLayer) map.removeLayer(flowLayer);
  if (d.flow?.length) {
    const set = new Set(d.flow.map((t) => t.join('/')));
    flowLayer = L.tileLayer('data/flow/{z}/{x}/{y}.png?v=' + d.t, { minZoom: 11, maxZoom: 16, minNativeZoom: 12, maxNativeZoom: 13, opacity: 0.95 });
    flowLayer.getTileUrl = function (c) { const z = this._getZoomForUrl(); return set.has(`${z}/${c.x}/${c.y}`) ? `data/flow/${z}/${c.x}/${c.y}.png?v=${d.t}` : 'data:image/gif;base64,R0lGODlhAQABAAAAACH5BAEKAAEALAAAAAABAAEAAAICTAEAOw=='; };
    flowLayer.addTo(map);
    $('flowT').textContent = 'tráfico ' + hm(d.t);
  }
  incLayer.clearLayers();
  for (const i of d.incidencias || []) {
    const col = i.retraso >= 10 || i.icono === '⛔' ? '#f85149' : '#f0b429';
    if (i.linea?.length > 1) L.polyline(i.linea, { color: col, weight: 6, opacity: 0.8 }).addTo(incLayer);
    L.marker([i.lat, i.lon], { icon: L.divIcon({ html: `<div style="font-size:22px;line-height:22px">${i.icono}</div>`, className: '', iconSize: [22, 22], iconAnchor: [11, 11] }) })
      .bindPopup(`<b>${esc(i.carretera)}</b> · ${esc(i.tipo || '')}${i.que ? ' · ' + esc(i.que) : ''}<br>${esc(i.tramo)}<br>+${i.retraso} min`).addTo(incLayer);
  }
  $('incR').textContent = `a menos de ${d.radioKm} km · ${hm(d.t)}`;
  const incs = d.incidencias || [];
  $('incs').innerHTML = (incs.length ? incs.map((i) => `
    <div class="inc"><div class="ic">${i.icono}</div>
      <div><span class="road ${/^M/i.test(i.carretera) ? 'm' : ''}">${esc(i.carretera)}</span><b>${esc(i.tipo || '')}</b>${i.que ? ' · ' + esc(i.que) : ''}${i.gravedad ? ' <span class="muted">(' + esc(i.gravedad) + ')</span>' : ''}<div class="muted" style="font-size:13px">${esc(i.tramo)} · a ${num(i.distKm)} km${i.desde ? ' · desde ' + hm(i.desde) : ''}</div></div>
      <div class="d ${cls(i.retraso, 1, 10)}">+${i.retraso} min</div>
      ${i.camara ? `<img src="${esc(i.camara.img)}?t=${Date.now()}" referrerpolicy="no-referrer" alt="Cámara DGT ${esc(i.camara.road)} km ${esc(i.camara.km)}" loading="lazy">` : ''}
    </div>`).join('') : '<div class="ok">✅ Sin incidencias con retraso en las carreteras vigiladas.</div>') + staleNote(d);
  const rs = d.rutas || [];
  $('rutT').textContent = d.rutasT ? 'calculados ' + hm(d.rutasT) : '';
  const cell = (r) => (r ? `<td class="n ${cls(r.retraso)}">${r.min} min${r.retraso ? ` <small>+${r.retraso}</small>` : ''}</td>` : '<td class="n muted">–</td>');
  $('rutas').innerHTML = `<table class="rt"><tr><th>Destino</th><th>Ida</th><th>Vuelta</th></tr>${rs.map((r) => `<tr><td>${esc(r.nombre)}</td>${r.error ? '<td class="n muted" colspan="2">sin dato</td>' : cell(r.ida) + cell(r.vuelta)}</tr>`).join('')}</table>`;
}
function refreshCams() {
  document.querySelectorAll('.cam img').forEach((img) => { img.src = img.dataset.src + '?t=' + Date.now(); });
}

// ---------------- Cercanías ----------------
function renderCercanias() {
  const d = D.cercanias;
  if (!d) return;
  const chips = [`<span class="chip">🚆 ${d.enCirculacion} trenes circulando</span>`];
  chips.push(`<span class="chip ${d.conRetraso ? 'warn' : 'ok'}">⏱️ ${d.conRetraso} con +5 min${d.maxRetraso ? ` (máx. ${d.maxRetraso})` : ''}</span>`);
  if (d.cancelados) chips.push(`<span class="chip bad">❌ ${d.cancelados} cancelados</span>`);
  chips.push(`<span class="chip muted">Renfe ${hm(d.t)}</span>`);
  $('cSum').innerHTML = `<div class="sum">${chips.join('')}</div>${d.aviso ? `<div class="muted" style="margin-top:6px">${esc(d.aviso)}</div>` : ''}${staleNote(d)}`;
  $('cAvisos').innerHTML = (d.avisos || []).map((a) => `
    <div class="aviso"><div class="tipo">${a.causa ? `<span>🛠️ ${esc(a.causa)}</span>` : ''}${a.efecto ? `<span>📉 ${esc(a.efecto)}</span>` : ''}${a.desde ? `<span>desde ${dhm(a.desde)}</span>` : ''}</div>
    ${a.titulo && a.titulo !== a.texto ? `<b>${esc(a.titulo)}</b><br>` : ''}${esc(a.texto)}</div>`).join('');
  const now = Date.now();
  const pasos = (d.pasos || []).filter((p) => p.eta > now - 60000);
  $('cPasos').innerHTML = (d.estaciones || []).map((st) => {
    const list = pasos.filter((p) => p.estacion === st).slice(0, 10);
    return `<div class="card"><h3>🚉 ${esc(st)}</h3>${list.length ? list.map((p) => {
      const late = p.retrasoMin;
      const state = p.cancelado ? '<span class="bad">cancelado</span>' : !p.tiempoReal ? '<span class="muted">programado</span>' : late >= 1 ? `<span class="${cls(late, 3, 10)}">+${late} min</span>` : '<span class="ok">a su hora</span>';
      const mins = Math.round((p.eta - now) / 60000);
      return `<div class="tr ${p.cancelado ? 'cancel' : ''}"><div class="h ${p.tiempoReal && !p.cancelado ? cls(late, 3, 10) : ''}">${hm(p.eta)}</div>
        <div><div class="dest">→ ${esc(p.destino || 'tren ' + p.tren)}</div><div class="num">tren ${esc(p.tren)}${late >= 1 && !p.cancelado ? ` · <span class="sched">${hm(p.hora)}</span>` : ''}</div></div>
        <div class="st">${state}<div class="num">${mins <= 0 ? 'llegando' : 'en ' + mins + ' min'}</div></div></div>`;
    }).join('') : '<div class="muted">Sin trenes en la próxima hora y media.</div>'}</div>`;
  }).join('');
}

// ---------------- Gasolina ----------------
function renderGasolina() {
  const d = D.gasolina;
  if (!d) return;
  $('gR').textContent = `a menos de ${(d.radioM / 1000).toLocaleString('es-ES')} km · ${d.fecha ? 'precios del ' + d.fecha : hm(d.t)}${d.directo ? ' · directo del Ministerio' : ''}${d.origen === 'app' ? ' · subidos por la app ' + dhm(d.t) : ''}`;
  for (const k of ['g95', 'goa']) {
    const list = (d[k] || []).slice(0, 8);
    $(k).innerHTML = list.length ? list.map((s, i) => {
      let tr = '';
      if (s.anterior) {
        const diff = s.precio - s.anterior;
        tr = `<small class="${diff > 0 ? 'bad' : 'ok'}">${diff > 0 ? '▲' : '▼'} ${num(Math.abs(diff) * 100, 1)} cts</small>`;
      } else tr = '<small class="muted">=</small>';
      return `<div class="gs ${i === 0 ? 'best' : ''}"><div class="pos">${i + 1}</div><div><b>${esc(s.marca || 'Gasolinera')}</b><div class="w">${esc(s.dir)} · ${esc(s.muni)} · ${num(s.distM / 1000)} km</div></div><div class="p">${num(s.precio, 3)} €${tr}</div></div>`;
    }).join('') + staleNote(d) : '<div class="muted">Sin datos.</div>' + staleNote(d);
  }
}

// Si GitHub no llega al Ministerio (bloquea servidores de fuera de España), se pide desde el navegador.
async function loadGasolinaDirecta() {
  const d = D.gasolina;
  if (d && d.ok && !d.stale && Date.now() - d.t < 3 * 3600000) return false;
  let j = null;
  for (const h of ['https://sedeaplicaciones.minetur.gob.es/ServiciosRESTCarburantes/PreciosCarburantes/', 'https://energia.serviciosmin.gob.es/ServiciosRestCarburantes/PreciosCarburantes/']) {
    try { j = await getJSON(h + 'EstacionesTerrestres/FiltroProvincia/28', false); break; } catch { /* siguiente */ }
  }
  if (!j) return false;
  const n = (s) => { const v = parseFloat(String(s || '').replace(',', '.')); return isFinite(v) && v > 0 ? v : NaN; };
  const z = CFG.zona, R = CFG.gasolinaRadioM || 3000;
  const rad = Math.PI / 180, dist = (a, b, c, e) => 12742000 * Math.asin(Math.sqrt(Math.sin((c - a) * rad / 2) ** 2 + Math.cos(a * rad) * Math.cos(c * rad) * Math.sin((e - b) * rad / 2) ** 2));
  let prev = {};
  try { prev = JSON.parse(localStorage.getItem('gasPrev') || '{}'); } catch { /* sin almacenamiento */ }
  const out = { t: Date.now(), ok: true, directo: true, radioM: R, fecha: j.Fecha, g95: [], goa: [] };
  for (const o of j.ListaEESSPrecio || []) {
    const lat = n(o['Latitud']), lon = n(o['Longitud (WGS84)']);
    if (!isFinite(lat)) continue;
    const dm = dist(z.lat, z.lon, lat, lon);
    if (dm > R) continue;
    for (const [k, f] of [['g95', 'Precio Gasolina 95 E5'], ['goa', 'Precio Gasoleo A']]) {
      const p = n(o[f]); if (!isFinite(p)) continue;
      const key = o['IDEESS'] + k, h = prev[key];
      if (!h) prev[key] = { p, prev: null };
      else if (Math.abs(h.p - p) > 0.0005) prev[key] = { p, prev: h.p };
      out[k].push({ marca: (o['Rótulo'] || '').trim(), dir: (o['Dirección'] || '').trim(), muni: (o['Municipio'] || '').trim(), distM: Math.round(dm), precio: p, anterior: prev[key].prev });
    }
  }
  try { localStorage.setItem('gasPrev', JSON.stringify(prev)); } catch { /* sin almacenamiento */ }
  out.g95.sort((a, b) => a.precio - b.precio); out.goa.sort((a, b) => a.precio - b.precio);
  D.gasolina = out;
  return true;
}

// ---------------- Terremotos ----------------
let qmap, qLayer;
const magCol = (m) => (m >= 6 ? '#f85149' : m >= 4.5 ? '#ff7b3d' : m >= 3.5 ? '#f0b429' : '#3fb950');
function renderTerremotos() {
  const es = (D.terremotos?.ign || []).filter((q) => q.espana && q.mag >= CFG.terremotos.espanaMin);
  const w = D.usgs || [];
  if (!qmap) {
    qmap = L.map('qmap', { zoomControl: false, worldCopyJump: true }).setView([38.5, -4], 5);
    osm(qmap);
    L.control.zoom({ position: 'bottomright' }).addTo(qmap);
    qLayer = L.layerGroup().addTo(qmap);
  }
  qLayer.clearLayers();
  const pin = (lat, lon, m, html) => L.circleMarker([lat, lon], { radius: 3 + m * 2.2, color: magCol(m), fillColor: magCol(m), fillOpacity: 0.45, weight: 1.5 }).bindPopup(html).addTo(qLayer);
  es.forEach((q) => pin(q.lat, q.lon, q.mag, `<b>M ${num(q.mag)}</b> · ${esc(q.lugar)}<br>${q.t ? dhm(q.t) : ''}`));
  w.forEach((q) => pin(q.lat, q.lon, q.mag, `<b>M ${num(q.mag)}</b> · ${esc(q.lugar)}<br>${dhm(q.t)} · ${Math.round(q.prof)} km${q.tsunami ? '<br>🌊 aviso de tsunami' : ''}`));
  $('qEsMin').textContent = `M ≥ ${num(CFG.terremotos.espanaMin)} · IGN`;
  $('qWMin').textContent = `M ≥ ${num(CFG.terremotos.mundoMin)} · USGS, 7 días`;
  const row = (q, extra) => `<div class="q"><div class="m" style="background:${magCol(q.mag)}33;color:${magCol(q.mag)}">${num(q.mag)}</div><div><a href="${esc(q.link)}" target="_blank" rel="noopener">${esc(q.lugar)}</a><div class="w">${q.t ? dhm(q.t) + ' · ' + ago(q.t) : ''}${extra || ''}</div></div></div>`;
  $('qEs').innerHTML = (es.length ? es.slice(0, 12).map((q) => row(q)).join('') : '<div class="muted">Sin terremotos recientes.</div>') + staleNote(D.terremotos);
  $('qW').innerHTML = w.length ? w.slice(0, 12).map((q) => row(q, ` · ${Math.round(q.prof)} km${q.tsunami ? ' · 🌊 tsunami' : ''}`)).join('') : '<div class="muted">Sin terremotos fuertes esta semana.</div>';
}
async function loadUsgs() {
  const j = await getJSON('https://earthquake.usgs.gov/earthquakes/feed/v1.0/summary/4.5_week.geojson', false);
  D.usgs = j.features.filter((f) => f.properties.mag >= CFG.terremotos.mundoMin)
    .map((f) => ({ mag: f.properties.mag, lugar: f.properties.place, t: f.properties.time, lat: f.geometry.coordinates[1], lon: f.geometry.coordinates[0], prof: f.geometry.coordinates[2], tsunami: f.properties.tsunami, link: f.properties.url }))
    .sort((a, b) => b.t - a.t);
}

// ---------------- Ciclo ----------------
const RENDER = { tiempo: renderTiempo, trafico: renderTrafico, cercanias: renderCercanias, gasolina: renderGasolina, terremotos: renderTerremotos };
async function loadData() {
  const names = ['tiempo', 'trafico', 'cercanias', 'gasolina', 'terremotos', 'estado'];
  await Promise.all(names.map(async (n) => {
    try {
      const d = await getJSON(`data/${n}.json`);
      if (n === 'gasolina' && D.gasolina?.directo && !d.ok) return;
      if (!D[n] || D[n].t !== d.t) { D[n] = d; RENDER[n]?.(); }
    } catch { /* aún no hay datos */ }
  }));
  const ts = names.map((n) => D[n]?.t).filter(Boolean);
  $('act').textContent = ts.length ? 'datos ' + ago(Math.max(...ts)) : 'esperando la primera recogida de datos…';
  const st = D.estado?.secciones;
  if (st) $('estado').innerHTML = Object.entries(st).map(([k, v]) => `${v.ok ? '🟢' : '🔴'} ${k}${v.ok ? '' : ': ' + esc(v.error)}`).join(' · ');
}
async function safe(fn, after) { try { await fn(); after?.(); } catch (e) { console.warn(e); } }

function navSpy() {
  const links = [...document.querySelectorAll('nav a')];
  const obs = new IntersectionObserver((es) => es.forEach((e) => {
    if (e.isIntersecting) links.forEach((a) => a.classList.toggle('on', a.getAttribute('href') === '#' + e.target.id));
  }), { rootMargin: '-120px 0px -60% 0px' });
  document.querySelectorAll('section').forEach((s) => obs.observe(s));
}

(async function start() {
  CFG = await getJSON('config.json');
  $('titulo').textContent = CFG.titulo || $('titulo').textContent;
  const tick = () => { $('reloj').textContent = new Date().toLocaleTimeString('es-ES', { hour: '2-digit', minute: '2-digit', timeZone: TZ }); };
  tick(); setInterval(tick, 10000);
  navSpy();
  renderTrafico();
  await Promise.all([loadData(), safe(loadMeteo, renderTiempo), safe(loadUsgs, renderTerremotos)]);
  const gas = () => safe(async () => { if (await loadGasolinaDirecta()) renderGasolina(); });
  gas(); setInterval(gas, 30 * 60000);
  renderTiempo(); renderTerremotos();
  setInterval(loadData, 60000);                       // nuevos datos de GitHub
  setInterval(() => safe(loadMeteo, renderTiempo), 15 * 60000);
  setInterval(() => safe(loadUsgs, renderTerremotos), 5 * 60000);
  setInterval(refreshCams, 60000);                    // cámaras DGT
  setInterval(renderCercanias, 30000);                // quita los trenes que ya han pasado
  document.addEventListener('visibilitychange', () => { if (!document.hidden) { loadData(); refreshCams(); } });
})();
