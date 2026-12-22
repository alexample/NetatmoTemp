// Recolector de la web: se ejecuta en GitHub Actions cada ~10 min y deja los datos en web/data/*.json.
// Las claves (Netatmo, TomTom) llegan como secretos del repositorio y nunca se escriben en la web.
// Estado entre ejecuciones (token de Netatmo, historial, precios anteriores…) en STATE_DIR (caché de Actions).
import fs from 'node:fs';
import path from 'node:path';
import readline from 'node:readline';

const WEB = path.resolve(path.dirname(new URL(import.meta.url).pathname), '..');
const DATA = path.join(WEB, 'data');
const STATE_DIR = path.resolve(process.env.STATE_DIR || 'state');
const GTFS_DIR = process.env.GTFS_DIR ? path.resolve(process.env.GTFS_DIR) : '';
const cfg = JSON.parse(fs.readFileSync(path.join(WEB, 'config.json'), 'utf8'));
fs.mkdirSync(DATA, { recursive: true });
fs.mkdirSync(STATE_DIR, { recursive: true });

const STATE_FILE = path.join(STATE_DIR, 'state.json');
let state = {};
try { state = JSON.parse(fs.readFileSync(STATE_FILE, 'utf8')); } catch { state = {}; }
state.geo ??= {}; state.last ??= {}; state.hist ??= []; state.fuel ??= {};

const NOW = Date.now();
const env = (k) => (process.env[k] || '').trim();
const log = (...a) => console.log(new Date().toISOString().slice(11, 19), ...a);
const status = {};

// ---------- utilidades ----------
const BROWSER_UA = 'Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0 Safari/537.36';
async function http(url, { method = 'GET', body, headers = {}, timeout = 45000, as = 'text' } = {}) {
  const ctl = new AbortController();
  const t = setTimeout(() => ctl.abort(), timeout);
  try {
    const r = await fetch(url, { method, body, headers: { 'User-Agent': BROWSER_UA, 'Accept-Language': 'es-ES,es;q=0.9', ...headers }, signal: ctl.signal });
    if (!r.ok) {
      const txt = await r.text().catch(() => '');
      const e = new Error(`HTTP ${r.status} ${new URL(url).host}${txt ? ': ' + txt.slice(0, 120).replace(/\s+/g, ' ') : ''}`);
      e.status = r.status;
      throw e;
    }
    if (as === 'json') return await r.json();
    if (as === 'bytes') return Buffer.from(await r.arrayBuffer());
    return await r.text();
  } finally { clearTimeout(t); }
}
const sleep = (ms) => new Promise((r) => setTimeout(r, ms));
function distM(aLat, aLon, bLat, bLon) {
  const R = 6371000, r = Math.PI / 180;
  const dLat = (bLat - aLat) * r, dLon = (bLon - aLon) * r;
  const h = Math.sin(dLat / 2) ** 2 + Math.cos(aLat * r) * Math.cos(bLat * r) * Math.sin(dLon / 2) ** 2;
  return 2 * R * Math.asin(Math.sqrt(h));
}
function madrid(ms = NOW) {
  const f = new Intl.DateTimeFormat('en-GB', { timeZone: 'Europe/Madrid', year: 'numeric', month: '2-digit', day: '2-digit', hour: '2-digit', minute: '2-digit', second: '2-digit', hour12: false, weekday: 'short' });
  const p = Object.fromEntries(f.formatToParts(new Date(ms)).map((x) => [x.type, x.value]));
  const h = +p.hour % 24, m = +p.minute, s = +p.second;
  return { ymd: `${p.year}${p.month}${p.day}`, wd: p.weekday, h, m, s, midnight: ms - ((h * 3600 + m * 60 + s) * 1000) - (ms % 1000) };
}
const norm = (s) => (s || '').normalize('NFD').replace(/\p{M}/gu, '').toLowerCase().replace(/[^a-z0-9]/g, '');
const roadNorm = (s) => (s || '').replace(/[-\s]/g, '').toUpperCase();
function writeData(name, obj) {
  fs.writeFileSync(path.join(DATA, name + '.json'), JSON.stringify({ t: NOW, ...obj }));
}
async function section(name, fn) {
  const t0 = Date.now();
  try {
    const r = await fn();
    if (r) { state.last[name] = r; writeData(name, { ok: true, ...r }); }
    status[name] = { ok: true, ms: Date.now() - t0 };
    log(`✔ ${name} (${Date.now() - t0} ms)`);
  } catch (e) {
    status[name] = { ok: false, error: String(e.message || e) };
    log(`✘ ${name}: ${e.message || e}`);
    // Se publica lo último bueno, marcado como antiguo.
    const prev = state.last[name];
    writeData(name, prev ? { ok: false, stale: true, error: String(e.message || e), ...prev } : { ok: false, error: String(e.message || e) });
  }
}

// ---------- TomTom ----------
const TT = env('TOMTOM_KEY');
let ttLast = 0;
async function tt(url, as = 'json') {
  for (let i = 0; i < 3; i++) {
    const wait = ttLast + 400 - Date.now();
    if (wait > 0) await sleep(wait);
    ttLast = Date.now();
    try { return await http(url, { as }); } catch (e) {
      if (e.status === 429 && i < 2) { await sleep(2000 * (i + 1)); continue; }
      throw e;
    }
  }
}
async function locate(q, near) {
  const m = q.match(/^\s*(-?\d+\.\d+)\s*,\s*(-?\d+\.\d+)\s*$/);
  if (m) return [+m[1], +m[2]];
  const k = q.trim().toLowerCase();
  if (state.geo[k]) return state.geo[k];
  let at = null;
  if (TT) {
    try {
      const u = `https://api.tomtom.com/search/2/search/${encodeURIComponent(q)}.json?key=${TT}&countrySet=ES&language=es-ES&limit=1`
        + (near ? `&lat=${near[0]}&lon=${near[1]}&radius=15000` : '');
      const r = await tt(u);
      const p = r.results?.[0]?.position;
      if (p) at = [p.lat, p.lon];
    } catch (e) { log('buscador TomTom', q, e.message); }
  }
  if (!at) {
    const r = await http(`https://nominatim.openstreetmap.org/search?format=json&limit=1&countrycodes=es&q=${encodeURIComponent(q)}`, { as: 'json', headers: { 'User-Agent': 'NetatmoTemp-web/1.0 (github actions)' } });
    if (r[0]) at = [+r[0].lat, +r[0].lon];
  }
  if (!at) throw new Error('No encuentro «' + q + '»');
  state.geo[k] = at;
  return at;
}

// ---------- 1) Tiempo: Netatmo ----------
async function netatmoToken() {
  const id = env('NETATMO_CLIENT_ID'), secret = env('NETATMO_CLIENT_SECRET');
  if (!id || !secret) throw new Error('Faltan los secretos NETATMO_CLIENT_ID / NETATMO_CLIENT_SECRET');
  const rtFile = path.join(STATE_DIR, 'netatmo_rt.txt');
  const saved = fs.existsSync(rtFile) ? fs.readFileSync(rtFile, 'utf8').trim() : '';
  const fromSecret = env('NETATMO_REFRESH_TOKEN');
  const lastSecret = state.netatmoSecretSeen || '';
  // Si has cambiado el secreto, manda el secreto; si no, el token rotado que se guardó.
  const order = fromSecret && fromSecret !== lastSecret ? [fromSecret, saved] : [saved, fromSecret];
  let lastErr;
  for (const rt of [...new Set(order.filter(Boolean))]) {
    try {
      const body = new URLSearchParams({ grant_type: 'refresh_token', refresh_token: rt, client_id: id, client_secret: secret });
      const j = await http('https://api.netatmo.com/oauth2/token', { method: 'POST', body, headers: { 'Content-Type': 'application/x-www-form-urlencoded' }, as: 'json' });
      fs.writeFileSync(rtFile, j.refresh_token || rt);
      if (fromSecret) state.netatmoSecretSeen = fromSecret;
      return j.access_token;
    } catch (e) { lastErr = e; }
  }
  throw new Error('Token de Netatmo: ' + (lastErr ? lastErr.message : 'no hay refresh token (secreto NETATMO_REFRESH_TOKEN)'));
}
async function tiempo() {
  const home = await locate(cfg.ref).catch(() => [cfg.zona.lat, cfg.zona.lon]);
  const at = await netatmoToken();
  const R = cfg.netatmoRadioM || 1000;
  const dLat = (R * 1.6) / 111000, dLon = dLat / Math.cos(home[0] * Math.PI / 180);
  const u = `https://api.netatmo.com/api/getpublicdata?lat_ne=${home[0] + dLat}&lon_ne=${home[1] + dLon}&lat_sw=${home[0] - dLat}&lon_sw=${home[1] - dLon}&required_data=temperature&filter=true`;
  const j = await http(u, { headers: { Authorization: 'Bearer ' + at }, as: 'json' });
  const st = [];
  for (const b of j.body || []) {
    const loc = b.place?.location; if (!loc) continue;
    const d = distM(home[0], home[1], loc[1], loc[0]);
    const o = { d: Math.round(d), alt: b.place?.altitude };
    for (const mod of Object.values(b.measures || {})) {
      if (mod.res && mod.type) {
        const [ts, vals] = Object.entries(mod.res).sort((a, b) => +b[0] - +a[0])[0] || [];
        if (!ts) continue;
        mod.type.forEach((ty, i) => {
          if (ty === 'temperature') { o.temp = vals[i]; o.ts = +ts * 1000; }
          if (ty === 'humidity') o.hum = vals[i];
          if (ty === 'pressure') o.pres = vals[i];
        });
      }
      if (mod.rain_60min !== undefined) { o.rain1h = mod.rain_60min; o.rain24h = mod.rain_24h; o.rainLive = mod.rain_live; }
      if (mod.wind_strength !== undefined) { o.wind = mod.wind_strength; o.gust = mod.gust_strength; o.windDir = mod.wind_angle; }
    }
    if (typeof o.temp === 'number' && NOW - (o.ts || 0) < 90 * 60000) st.push(o);
  }
  const inR = st.filter((s) => s.d <= R).sort((a, b) => a.d - b.d);
  if (!inR.length) throw new Error(`Ninguna estación Netatmo con dato reciente a menos de ${R} m`);
  // La más cercana, salvo que se aparte más de 3 °C de la mediana de las demás (sensor al sol, etc.).
  const temps = inR.map((s) => s.temp).sort((a, b) => a - b);
  const med = temps[Math.floor(temps.length / 2)];
  const pick = inR.find((s) => inR.length < 3 || Math.abs(s.temp - med) <= 3) || inR[0];
  // Los datos que no tenga la elegida, de la más cercana que los tenga.
  const fill = (k) => pick[k] ?? inR.find((s) => s[k] !== undefined)?.[k];
  const cur = { temp: pick.temp, hum: fill('hum'), pres: fill('pres'), rain1h: fill('rain1h'), rain24h: fill('rain24h'), wind: fill('wind'), gust: fill('gust'), windDir: fill('windDir'), ts: pick.ts, dist: pick.d, n: inR.length };

  // Historial propio (48 h) para máx./mín. de hoy y la comparación con ayer.
  state.hist = state.hist.filter((h) => NOW - h.t < 50 * 3600000);
  if (!state.hist.length || NOW - state.hist[state.hist.length - 1].t > 4 * 60000) state.hist.push({ t: NOW, v: cur.temp });
  const mid = madrid().midnight;
  const today = state.hist.filter((h) => h.t >= mid).map((h) => h.v);
  const y = state.hist.filter((h) => Math.abs(h.t - (NOW - 86400000)) < 25 * 60000).sort((a, b) => Math.abs(a.t - (NOW - 86400000)) - Math.abs(b.t - (NOW - 86400000)))[0];
  return {
    actual: cur,
    hoy: { max: Math.max(...today), min: Math.min(...today), muestras: today.length },
    ayer: y ? { v: y.v, diff: +(cur.temp - y.v).toFixed(1) } : null,
    hist: state.hist.filter((h) => NOW - h.t < 26 * 3600000).map((h) => [h.t, h.v]),
  };
}

// ---------- 2) Tráfico: TomTom ----------
const ROAD_RE = /^(A|AP|M|R|N|E|C|CM|AV|TO|GU|SG)-?\d+[A-Z]?$/i;
function ttIcon(cat) {
  return { 1: '💥', 6: '🚗', 7: '🚧', 8: '⛔', 9: '🚧', 2: '🌫️', 3: '⚠️', 4: '🌧️', 5: '🧊', 10: '💨', 11: '🌊', 14: '🚙' }[cat] || '⚠️';
}
function ttCat(cat) {
  return { 1: 'Accidente', 6: 'Retención', 7: 'Carril cortado', 8: 'Carretera cortada', 9: 'Obras', 14: 'Vehículo averiado', 2: 'Niebla', 3: 'Condiciones peligrosas', 4: 'Lluvia', 5: 'Hielo', 10: 'Viento fuerte', 11: 'Inundación' }[cat] || 'Incidencia';
}
async function dgtCams(home) {
  // Catálogo DATEX2 de cámaras DGT: una vez por semana, solo las de alrededor (40 km).
  if (state.cams && NOW - state.cams.t < 7 * 86400000) return state.cams.list;
  const xml = await http('https://nap.dgt.es/datex2/v3/dgt/DevicePublication/camaras_datex2_v36.xml', { timeout: 120000 });
  const img = /https?:\/\/[^<"\s]*camarasEtraffic\/(\d+)\.jpg/g;
  const lastOf = (re, s) => { let v = null, m; re.lastIndex = 0; while ((m = re.exec(s))) v = m[1]; return v; };
  const reLat = /latitude>\s*(-?\d+\.\d+)\s*</g, reLon = /longitude>\s*(-?\d+\.\d+)\s*</g;
  const reRoad = /(?:roadName|roadNumber|roadIdentifier)>\s*(?:<[^>]*>\s*)*([A-Za-z]{1,3}-?\d+[A-Za-z]?)\s*</g;
  const reKm = /(?:kilometerPoint|referencePointDistance|distanceAlong|pk)>\s*(\d+(?:\.\d+)?)\s*</g;
  const list = [];
  let m, prev = 0;
  while ((m = img.exec(xml))) {
    const seg = xml.slice(prev, img.lastIndex); prev = img.lastIndex;
    const la = lastOf(reLat, seg), lo = lastOf(reLon, seg);
    if (!la || !lo) continue;
    if (distM(home[0], home[1], +la, +lo) > 40000) continue;
    list.push({ id: m[1], img: m[0], lat: +la, lon: +lo, road: (lastOf(reRoad, seg) || '').toUpperCase(), km: lastOf(reKm, seg) || '' });
  }
  state.cams = { t: NOW, list };
  log(`cámaras DGT alrededor: ${list.length}`);
  return list;
}
async function route(a, b) {
  const u = `https://api.tomtom.com/routing/1/calculateRoute/${a[0]},${a[1]}:${b[0]},${b[1]}/json?key=${TT}&traffic=true&travelMode=car&routeType=fastest&computeTravelTimeFor=all`;
  const s = (await tt(u)).routes[0].summary;
  const live = s.liveTrafficIncidentsTravelTimeInSeconds ?? s.travelTimeInSeconds;
  // Retraso frente al trayecto sin tráfico (el «habitual» de TomTom ya incluye la hora punta).
  const usual = s.noTrafficTravelTimeInSeconds ?? s.historicTrafficTravelTimeInSeconds;
  const lm = Math.max(1, Math.round(live / 60)), um = Math.max(1, Math.round(usual / 60));
  return { min: lm, habitual: um, retraso: Math.max(0, lm - um), km: +(s.lengthInMeters / 1000).toFixed(1) };
}
function lon2tile(lon, z) { return Math.floor(((lon + 180) / 360) * 2 ** z); }
function lat2tile(lat, z) { const r = lat * Math.PI / 180; return Math.floor(((1 - Math.log(Math.tan(r) + 1 / Math.cos(r)) / Math.PI) / 2) * 2 ** z); }
async function trafico() {
  if (!TT) throw new Error('Falta el secreto TOMTOM_KEY');
  const home = await locate(cfg.ref);
  const center = await locate(cfg.mapaCentro, home);
  const out = { centro: center, carreteras: cfg.carreteras };

  // Tiempos de viaje (ida y vuelta), cada "rutasCadaMin" para no gastar la cuota gratuita de TomTom.
  const every = (cfg.rutasCadaMin || 30) * 60000;
  if (state.rutas && NOW - state.rutas.t < every - 120000) {
    out.rutas = state.rutas.list; out.rutasT = state.rutas.t;
  } else {
    const list = [];
    for (const [name, q] of cfg.destinos) {
      try {
        const to = await locate(q, home);
        const ida = await route(home, to), vuelta = await route(to, home);
        list.push({ nombre: name, ida, vuelta });
      } catch (e) { list.push({ nombre: name, error: e.message }); }
    }
    state.rutas = { t: NOW, list };
    out.rutas = list; out.rutasT = NOW;
  }

  // Incidencias: círculo de "incidenciasKm" desde casa; solo carreteras vigiladas y con retraso.
  const rKm = cfg.incidenciasKm || 8;
  const dLat = rKm / 111, dLon = rKm / (111 * Math.cos(home[0] * Math.PI / 180));
  const fields = '{incidents{type,geometry{type,coordinates},properties{id,iconCategory,magnitudeOfDelay,events{description,code},from,to,length,delay,roadNumbers,startTime}}}';
  const u = `https://api.tomtom.com/traffic/services/5/incidentDetails?key=${TT}&bbox=${home[1] - dLon},${home[0] - dLat},${home[1] + dLon},${home[0] + dLat}&language=es-ES&timeValidityFilter=present&fields=${encodeURIComponent(fields)}`;
  const j = await tt(u);
  const roads = new Set(cfg.carreteras.split(/[,;\s]+/).filter(Boolean).map(roadNorm));
  let cams = [];
  try { cams = await dgtCams(home); } catch (e) { log('cámaras DGT:', e.message); }
  const incs = [];
  for (const f of j.incidents || []) {
    const p = f.properties || {};
    const road = (p.roadNumbers || [])[0] || '';
    if (!ROAD_RE.test(road.trim())) continue;
    const delayMin = Math.round((p.delay || 0) / 60);
    if (delayMin < 1 || (roads.size && !roads.has(roadNorm(road)))) continue;
    let co = f.geometry?.coordinates || [];
    if (!Array.isArray(co[0])) co = [co];
    let best = Infinity, pt = null;
    for (const c of co) { const d = distM(home[0], home[1], c[1], c[0]); if (d < best) { best = d; pt = c; } }
    if (best > rKm * 1000) continue;
    const cat = p.iconCategory || 0;
    const from = p.from || '', to = p.to || '';
    const inc = {
      icono: ttIcon(cat), tipo: ttCat(cat), que: [...new Set((p.events || []).map((e) => (e.description || '').trim()).filter((t) => t && t.toLowerCase() !== ttCat(cat).toLowerCase()))].join(', '),
      gravedad: ({ 1: 'leve', 2: 'moderada', 3: 'grave' })[p.magnitudeOfDelay] || '', carretera: road,
      tramo: !from ? to : (!to || to === from ? from : `${from} → ${to}`),
      retraso: delayMin, magnitud: p.magnitudeOfDelay || 0, distKm: +(best / 1000).toFixed(1), lat: pt[1], lon: pt[0],
      desde: p.startTime || null, linea: co.map((c) => [+c[1].toFixed(5), +c[0].toFixed(5)]),
    };
    // Cámara de la misma carretera a menos de 3 km.
    let bc = null, bd = Infinity;
    for (const cam of cams) {
      if (roadNorm(cam.road) !== roadNorm(road)) continue;
      const d = distM(inc.lat, inc.lon, cam.lat, cam.lon);
      if (d < bd && d <= (cfg.camaraIncidenciaM || 3000)) { bd = d; bc = cam; }
    }
    if (bc) inc.camara = { img: bc.img, km: bc.km, road: bc.road };
    inc.importante = ['💥', '⛔', '🚙'].includes(inc.icono) || delayMin >= 5 || inc.magnitud >= 3;
    incs.push(inc);
  }
  // Cámaras DGT de las carreteras elegidas (A-5, M-40…) cerca de casa, ordenadas por carretera y punto kilométrico.
  const camRoads = (cfg.camarasCarreteras || []).map(roadNorm);
  const camKm = cfg.camarasKm || 8;
  out.camaras = cams
    .filter((c) => camRoads.includes(roadNorm(c.road)) && distM(home[0], home[1], c.lat, c.lon) <= camKm * 1000)
    .map((c) => ({ id: c.id, img: c.img, road: c.road, km: c.km, distKm: +(distM(home[0], home[1], c.lat, c.lon) / 1000).toFixed(1) }))
    .sort((a, b) => camRoads.indexOf(roadNorm(a.road)) - camRoads.indexOf(roadNorm(b.road)) || (parseFloat(a.km) || 0) - (parseFloat(b.km) || 0));
  log(`cámaras ${cfg.camarasCarreteras} a menos de ${camKm} km: ${out.camaras.map((c) => c.road + ' km ' + c.km + ' #' + c.id).join(', ')}`);
  const pri = (i) => (i.icono === '⛔' ? 5 : i.icono === '💥' ? 4 : i.magnitud);
  incs.sort((a, b) => pri(b) - pri(a) || b.retraso - a.retraso || a.distKm - b.distKm);
  out.incidencias = incs;
  out.radioKm = rKm;

  // Capa de tráfico (TomTom flow) descargada aquí: la clave no va a la web.
  const flowDir = path.join(DATA, 'flow');
  fs.rmSync(flowDir, { recursive: true, force: true });
  const tiles = [];
  for (const [z, n] of [[12, 1], [13, 2]]) {
    const cx = lon2tile(center[1], z), cy = lat2tile(center[0], z);
    for (let x = cx - n; x <= cx + n; x++) for (let yy = cy - n; yy <= cy + n; yy++) {
      try {
        const b = await http(`https://api.tomtom.com/traffic/map/4/tile/flow/relative0-dark/${z}/${x}/${yy}.png?key=${TT}`, { as: 'bytes' });
        fs.mkdirSync(path.join(flowDir, String(z), String(x)), { recursive: true });
        fs.writeFileSync(path.join(flowDir, String(z), String(x), yy + '.png'), b);
        tiles.push([z, x, yy]);
      } catch (e) { log('tesela', z, x, yy, e.message); }
    }
  }
  out.flow = tiles;
  // Vista 3D: tramos con su nivel de tráfico (teselas vectoriales TomTom, decodificadas aquí).
  try {
    const segs = [];
    const z = 13, n = 2, cx = lon2tile(center[1], z), cy = lat2tile(center[0], z);
    for (let x = cx - n; x <= cx + n; x++) for (let yy = cy - n; yy <= cy + n; yy++) {
      try {
        const b = await http(`https://api.tomtom.com/traffic/map/4/tile/flow/relative/${z}/${x}/${yy}.pbf?key=${TT}&margin=0&roadTypes=[0,1,2,3,4,5]`, { as: 'bytes' });
        for (const f of mvtLines(new Uint8Array(b), z, x, yy)) segs.push(f);
      } catch (e) { log('tesela 3D', z, x, yy, e.message); }
    }
    fs.writeFileSync(path.join(DATA, 'flow3d.json'), JSON.stringify({ t: NOW, segs }));
    out.flow3d = segs.length;
    log(`3D: ${segs.length} tramos`);
  } catch (e) { log('3D', e.message); }
  return out;
}

// ---- Decodificador mínimo de Mapbox Vector Tiles (solo líneas y etiquetas) ----
function pbf(buf) {
  let pos = 0;
  const varint = () => { let r = 0, s = 1, b; do { b = buf[pos++]; r += (b & 0x7f) * s; s *= 128; } while (b & 0x80); return r; };
  return {
    end: () => pos >= buf.length,
    tag() { const t = varint(); return [t >>> 3, t & 7]; },
    varint,
    bytes() { const l = varint(); const v = buf.subarray(pos, pos + l); pos += l; return v; },
    double() { const v = new DataView(buf.buffer, buf.byteOffset + pos, 8).getFloat64(0, true); pos += 8; return v; },
    float() { const v = new DataView(buf.buffer, buf.byteOffset + pos, 4).getFloat32(0, true); pos += 4; return v; },
    skip(w) { if (w === 0) varint(); else if (w === 1) pos += 8; else if (w === 2) pos += varint(); else if (w === 5) pos += 4; },
  };
}
function packed(b) { const r = pbf(b), out = []; while (!r.end()) out.push(r.varint()); return out; }
function mvtValue(b) {
  const r = pbf(b);
  while (!r.end()) {
    const [f, w] = r.tag();
    if (f === 1) return new TextDecoder().decode(r.bytes());
    if (f === 2) return r.float();
    if (f === 3) return r.double();
    if (f === 4 || f === 5) return r.varint();
    if (f === 6) { const v = r.varint(); return (v % 2 ? -(v + 1) : v) / 2; }
    if (f === 7) return !!r.varint();
    r.skip(w);
  }
  return null;
}
function mvtLines(buf, z, tx, ty) {
  const out = [], top = pbf(buf);
  while (!top.end()) {
    const [f, w] = top.tag();
    if (f !== 3) { top.skip(w); continue; }
    const L = pbf(top.bytes());
    const keys = [], vals = [], feats = [];
    let extent = 4096;
    while (!L.end()) {
      const [g, ww] = L.tag();
      if (g === 2) feats.push(L.bytes());
      else if (g === 3) keys.push(new TextDecoder().decode(L.bytes()));
      else if (g === 4) vals.push(mvtValue(L.bytes()));
      else if (g === 5) extent = L.varint();
      else L.skip(ww);
    }
    const toLL = (gx, gy) => {
      const px = (tx + gx / extent) / 2 ** z, py = (ty + gy / extent) / 2 ** z;
      return [+(px * 360 - 180).toFixed(5), +(Math.atan(Math.sinh(Math.PI * (1 - 2 * py))) * 180 / Math.PI).toFixed(5)];
    };
    for (const fb of feats) {
      const F = pbf(fb);
      let tags = [], geom = [], type = 0;
      while (!F.end()) {
        const [g, ww] = F.tag();
        if (g === 2) tags = packed(F.bytes());
        else if (g === 3) type = F.varint();
        else if (g === 4) geom = packed(F.bytes());
        else F.skip(ww);
      }
      if (type !== 2) continue;
      const p = {};
      for (let i = 0; i + 1 < tags.length; i += 2) p[keys[tags[i]]] = vals[tags[i + 1]];
      const lvl = typeof p.traffic_level === 'number' ? +p.traffic_level.toFixed(2) : null;
      if (lvl === null && !p.road_closure) continue;
      let x = 0, y = 0, i = 0, line = null;
      const flush = () => { if (line && line.length > 1) out.push({ l: lvl ?? 0, c: p.road_closure ? 1 : 0, s: p.traffic_road_coverage === 'one_side' ? 1 : 0, r: +(p.road_type ?? 9), p: line }); };
      while (i < geom.length) {
        const cmd = geom[i] & 7, cnt = geom[i] >> 3; i++;
        if (cmd === 7) continue;
        for (let k = 0; k < cnt; k++) {
          const dx = geom[i++], dy = geom[i++];
          x += (dx >> 1) ^ -(dx & 1); y += (dy >> 1) ^ -(dy & 1);
          if (cmd === 1) { flush(); line = [toLL(x, y)]; } else if (line) line.push(toLL(x, y));
        }
      }
      flush();
    }
  }
  return out;
}

// ---------- 3) Gasolina ----------
async function gasolina() {
  const home = await locate(cfg.ref);
  const hosts = ['https://sedeaplicaciones.minetur.gob.es/ServiciosRESTCarburantes/PreciosCarburantes/',
    'https://energia.serviciosmin.gob.es/ServiciosRestCarburantes/PreciosCarburantes/'];
  let j, lastErr;
  for (let a = 0; a < 2 && !j; a++) {
    for (const h of hosts) {
      try { j = JSON.parse(await http(h + 'EstacionesTerrestres/FiltroProvincia/28', { headers: { Accept: 'application/json' }, timeout: 90000 })); break; } catch (e) {
        lastErr = new Error(`${new URL(h).host}: ${e.message}${e.cause ? ' (' + (e.cause.code || e.cause.message) + ')' : ''}`);
        log('gasolina', lastErr.message);
      }
    }
    if (!j && a === 0) await sleep(10000);
  }
  if (!j) {
    // El Ministerio bloquea a GitHub: se usan los precios que sube la app del móvil (rama "datos").
    const f = process.env.APP_DATA_DIR && path.join(process.env.APP_DATA_DIR, 'gasolina.json');
    if (f && fs.existsSync(f)) {
      const a = JSON.parse(fs.readFileSync(f, 'utf8'));
      log(`gasolina: uso los datos subidos por la app (${new Date(a.t).toISOString()})`);
      return { ...a, origen: 'app' };
    }
    throw lastErr;
  }
  const num = (s) => { const v = parseFloat(String(s || '').replace(',', '.')); return isFinite(v) && v > 0 ? v : NaN; };
  const R = cfg.gasolinaRadioM || 3000;
  const fuels = { g95: 'Precio Gasolina 95 E5', goa: 'Precio Gasoleo A' };
  const res = { g95: [], goa: [], radioM: R, fecha: j.Fecha };
  for (const o of j.ListaEESSPrecio || []) {
    const lat = num(o['Latitud']), lon = num(o['Longitud (WGS84)']);
    if (!isFinite(lat) || !isFinite(lon)) continue;
    const d = distM(home[0], home[1], lat, lon);
    if (d > R) continue;
    for (const [k, f] of Object.entries(fuels)) {
      const p = num(o[f]);
      if (!isFinite(p)) continue;
      const id = o['IDEESS'];
      const s = (state.fuel[id] ??= {});
      const h = s[k];
      if (!h) s[k] = { p, since: NOW, prev: null };
      else if (Math.abs(h.p - p) > 0.0005) s[k] = { p, since: NOW, prev: h.p };
      res[k].push({ marca: (o['Rótulo'] || '').trim(), dir: (o['Dirección'] || '').trim(), muni: (o['Municipio'] || '').trim(), horario: o['Horario'] || '', distM: Math.round(d), lat, lon, precio: p, anterior: s[k].prev, desde: s[k].since });
    }
  }
  for (const k of Object.keys(fuels)) res[k].sort((a, b) => a.precio - b.precio || a.distM - b.distM);
  return res;
}

// ---------- 4) Cercanías ----------
const CAUSE = { UNKNOWN_CAUSE: 'Causa desconocida', OTHER_CAUSE: 'Otra causa', TECHNICAL_PROBLEM: 'Problema técnico', STRIKE: 'Huelga', DEMONSTRATION: 'Manifestación', ACCIDENT: 'Accidente', HOLIDAY: 'Festivo', WEATHER: 'Meteorología', MAINTENANCE: 'Mantenimiento', CONSTRUCTION: 'Obras', POLICE_ACTIVITY: 'Actuación policial', MEDICAL_EMERGENCY: 'Emergencia médica' };
const CAUSE_N = [null, 'UNKNOWN_CAUSE', 'OTHER_CAUSE', 'TECHNICAL_PROBLEM', 'STRIKE', 'DEMONSTRATION', 'ACCIDENT', 'HOLIDAY', 'WEATHER', 'MAINTENANCE', 'CONSTRUCTION', 'POLICE_ACTIVITY', 'MEDICAL_EMERGENCY'];
const EFFECT = { NO_SERVICE: 'Sin servicio', REDUCED_SERVICE: 'Servicio reducido', SIGNIFICANT_DELAYS: 'Retrasos importantes', DETOUR: 'Desvío', ADDITIONAL_SERVICE: 'Servicio adicional', MODIFIED_SERVICE: 'Servicio modificado', OTHER_EFFECT: 'Otro efecto', UNKNOWN_EFFECT: 'Efecto desconocido', STOP_MOVED: 'Parada trasladada', NO_EFFECT: 'Sin efecto', ACCESSIBILITY_ISSUE: 'Problema de accesibilidad' };
const EFFECT_N = [null, 'NO_SERVICE', 'REDUCED_SERVICE', 'SIGNIFICANT_DELAYS', 'DETOUR', 'ADDITIONAL_SERVICE', 'MODIFIED_SERVICE', 'OTHER_EFFECT', 'UNKNOWN_EFFECT', 'STOP_MOVED', 'NO_EFFECT', 'ACCESSIBILITY_ISSUE'];
function enumName(v, list) { return typeof v === 'number' ? list[v] : v; }
const trText = (o) => { const t = o?.translation || []; return ((t.find((x) => /^es/i.test(x.language || '')) || t[0])?.text || '').trim(); };
async function csvRead(file, onRow) {
  const rl = readline.createInterface({ input: fs.createReadStream(file, 'utf8'), crlfDelay: Infinity });
  let head = null;
  for await (const line of rl) {
    if (!head) { head = line.replace(/^﻿/, '').split(',').map((s) => s.replace(/"/g, '').trim()); continue; }
    if (onRow(line, head) === false) break;
  }
}
const cols = (line) => line.split(',').map((s) => s.replace(/"/g, '').trim());
async function cercanias() {
  const line = cfg.cercanias.linea.toUpperCase();
  const pat = new RegExp('^10.*' + line + '$');
  const [alertsJ, tripsJ] = await Promise.all([
    http('https://gtfsrt.renfe.com/alerts.json', { as: 'json' }),
    http('https://gtfsrt.renfe.com/trip_updates.json', { as: 'json' }),
  ]);
  const avisos = [];
  for (const e of alertsJ.entity || []) {
    const a = e.alert; if (!a) continue;
    const ours = (a.informedEntity || []).some((o) => pat.test(o.routeId || '') || pat.test(o.trip?.tripId || ''));
    if (!ours) continue;
    const cause = enumName(a.cause, CAUSE_N), effect = enumName(a.effect, EFFECT_N);
    avisos.push({
      id: e.id, texto: trText(a.descriptionText) || trText(a.headerText), titulo: trText(a.headerText),
      causa: CAUSE[cause] && !/UNKNOWN|OTHER/.test(cause) ? CAUSE[cause] : null,
      efecto: EFFECT[effect] && !/UNKNOWN|OTHER/.test(effect) ? EFFECT[effect] : null,
      desde: (a.activePeriod?.[0]?.start || 0) * 1000 || null, hasta: (a.activePeriod?.[0]?.end || 0) * 1000 || null,
    });
  }
  const rt = new Map();
  for (const e of tripsJ.entity || []) {
    const tu = e.tripUpdate; const id = tu?.trip?.tripId || '';
    if (!pat.test(id)) continue;
    const rel = tu.trip.scheduleRelationship || '';
    const st = (tu.stopTimeUpdate || [])[0] || {};
    rt.set(id, { delay: tu.delay ?? st.arrival?.delay ?? st.departure?.delay ?? 0, canceled: /CANCEL/.test(rel), next: st.stopId || '' });
  }
  const trenes = [...rt.entries()].map(([id, r]) => ({ id, delay: r.delay, canceled: r.canceled }));
  const res = { linea: line, avisos, enCirculacion: rt.size, conRetraso: trenes.filter((t) => t.delay >= 300).length, maxRetraso: Math.max(0, ...trenes.map((t) => Math.round(t.delay / 60))), cancelados: trenes.filter((t) => t.canceled).length };

  if (!GTFS_DIR || !fs.existsSync(path.join(GTFS_DIR, 'stop_times.txt'))) { res.aviso = 'Sin horario GTFS: solo resumen de la línea'; return res; }
  // Horario: paradas vigiladas, viajes de la línea activos hoy, orden de paradas.
  const want = cfg.cercanias.estaciones.map(norm);
  const allStops = new Map(), target = new Map();
  await csvRead(path.join(GTFS_DIR, 'stops.txt'), (l, h) => {
    const f = cols(l); const id = f[h.indexOf('stop_id')], name = f[h.indexOf('stop_name')];
    allStops.set(id, name);
    const n = norm(name);
    for (let i = 0; i < want.length; i++) if (n === want[i] || n.includes(want[i])) target.set(id, cfg.cercanias.estaciones[i]);
  });
  const m = madrid();
  const wdCol = { Mon: 'monday', Tue: 'tuesday', Wed: 'wednesday', Thu: 'thursday', Fri: 'friday', Sat: 'saturday', Sun: 'sunday' }[m.wd];
  const active = new Set(); let haveCal = false;
  if (fs.existsSync(path.join(GTFS_DIR, 'calendar.txt'))) {
    await csvRead(path.join(GTFS_DIR, 'calendar.txt'), (l, h) => {
      haveCal = true;
      const f = cols(l);
      if (f[h.indexOf(wdCol)] === '1' && f[h.indexOf('start_date')] <= m.ymd && f[h.indexOf('end_date')] >= m.ymd) active.add(f[h.indexOf('service_id')]);
    });
  }
  if (fs.existsSync(path.join(GTFS_DIR, 'calendar_dates.txt'))) {
    await csvRead(path.join(GTFS_DIR, 'calendar_dates.txt'), (l, h) => {
      haveCal = true;
      const f = cols(l);
      if (f[h.indexOf('date')] !== m.ymd) return;
      if (f[h.indexOf('exception_type')] === '1') active.add(f[h.indexOf('service_id')]); else active.delete(f[h.indexOf('service_id')]);
    });
  }
  const trips = new Map();
  await csvRead(path.join(GTFS_DIR, 'trips.txt'), (l, h) => {
    const f = cols(l); const id = f[h.indexOf('trip_id')];
    if (!pat.test(id)) return;
    if (haveCal && !active.has(f[h.indexOf('service_id')]) && !rt.has(id)) return;
    trips.set(id, { hs: h.includes('trip_headsign') ? f[h.indexOf('trip_headsign')] : '', seq: new Map(), at: new Map(), last: [-1, ''] });
  });
  await csvRead(path.join(GTFS_DIR, 'stop_times.txt'), (l, h) => {
    const id = l.slice(0, l.indexOf(',')).replace(/"/g, '').trim();
    const t = trips.get(id); if (!t) return;
    const f = cols(l);
    const stop = f[h.indexOf('stop_id')], sq = +f[h.indexOf('stop_sequence')];
    t.seq.set(stop, sq);
    if (sq > t.last[0]) t.last = [sq, stop];
    if (target.has(stop)) {
      const tm = f[h.indexOf('departure_time')] || f[h.indexOf('arrival_time')];
      const p = tm.split(':').map(Number);
      if (p.length >= 2) t.at.set(stop, p[0] * 3600 + p[1] * 60 + (p[2] || 0));
    }
  });
  const shortName = (n) => (n || '').replace(/\s*cercan[ií]as\s*/gi, ' ').replace(/\s+/g, ' ').trim();
  const win = (cfg.cercanias.ventanaMin || 90) * 60000;
  const pasos = [];
  for (const [id, t] of trips) {
    const r = rt.get(id);
    const nextSeq = r ? t.seq.get(r.next) : undefined;
    for (const [stop, secs] of t.at) {
      if (r && nextSeq !== undefined && t.seq.get(stop) < nextSeq) continue; // ya pasó por ahí
      const sched = m.midnight + secs * 1000;
      const delay = r ? r.delay : 0;
      const eta = sched + delay * 1000;
      if (eta < NOW - 120000 || eta > NOW + win) continue;
      const num = (id.match(/(\d{4,5})[A-Z]\d*$/) || [])[1] || id;
      pasos.push({ estacion: target.get(stop), destino: t.hs || shortName(allStops.get(t.last[1])), tren: num, hora: sched, eta, retrasoMin: Math.round(delay / 60), cancelado: !!r?.canceled, tiempoReal: !!r });
    }
  }
  pasos.sort((a, b) => a.eta - b.eta);
  res.pasos = pasos;
  log(`cercanías: ${trips.size} viajes hoy, paradas vigiladas ${[...new Set(target.values())].join('/')} (${[...target.keys()].join(',')}), ${pasos.length} pasos, ${rt.size} en tiempo real, ${avisos.length} avisos`);
  res.estaciones = cfg.cercanias.estaciones;
  return res;
}

// ---------- 5) Terremotos (IGN) ----------
async function terremotos() {
  const xml = await http('https://www.ign.es/ign/RssTools/sismologia.xml');
  const tag = (s, t) => { const r = new RegExp(`<${t}[^>]*>([\\s\\S]*?)</${t}>`).exec(s); return r ? r[1].replace(/<!\[CDATA\[|\]\]>/g, '').trim() : ''; };
  const list = [];
  for (const it of xml.match(/<item>[\s\S]*?<\/item>/g) || []) {
    const desc = tag(it, 'description');
    const mm = /magnitud\s+([0-9]+[.,]?[0-9]*)/i.exec(desc); if (!mm) continue;
    const place = (/magnitud\s+[0-9.,]+\s+en\s+([\s\S]*?)\s+en la fecha/i.exec(desc) || [])[1] || '';
    const dm = /(\d{1,2})\/(\d{1,2})\/(\d{4})\s+(\d{1,2}):(\d{2}):(\d{2})/.exec(tag(it, 'title') + ' ' + desc);
    const lat = parseFloat(tag(it, 'geo:lat').replace(',', '.')), lon = parseFloat(tag(it, 'geo:long').replace(',', '.'));
    if (!isFinite(lat) || !isFinite(lon)) continue;
    const P = place.toUpperCase();
    const foreign = /ARGELIA|MARRUECOS|PORTUGAL|FRANCIA|ANDORRA|AZORES|MADEIRA|MOROCCO|ALGERIA|FRANCE|TUNISIA|\.(ARG|MAR|POR|FRA|AND|TUN)$/.test(P);
    const espana = !foreign && (/\.[A-ZÑ]{1,2}$/.test(P) || (lat >= 35 && lat <= 44.5 && lon >= -10.5 && lon <= 5) || (lat >= 27 && lat <= 30 && lon >= -19 && lon <= -12.5));
    list.push({ mag: parseFloat(mm[1].replace(',', '.')), lugar: place.trim(), t: dm ? Date.UTC(+dm[3], +dm[2] - 1, +dm[1], +dm[4], +dm[5], +dm[6]) : null, lat, lon, espana, link: tag(it, 'link') });
  }
  list.sort((a, b) => (b.t || 0) - (a.t || 0));
  return { ign: list };
}

// ---------- ejecución ----------
const only = (process.argv[2] || '').split(',').filter(Boolean);
const run = (n) => !only.length || only.includes(n);
if (run('tiempo')) await section('tiempo', tiempo);
if (run('trafico')) await section('trafico', trafico);
if (run('gasolina')) await section('gasolina', gasolina);
if (run('cercanias')) await section('cercanias', cercanias);
if (run('terremotos')) await section('terremotos', terremotos);

// La caché de cámaras y la de rutas no van a la web; el resto del estado es privado de Actions.
fs.writeFileSync(STATE_FILE, JSON.stringify(state));
writeData('estado', { secciones: status });
log('Hecho', JSON.stringify(status));
