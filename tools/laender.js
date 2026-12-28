// Baut die Tabelle, mit der Scart auf dem Geraet selbst zu einer IPv4-Adresse das Land findet.
//   node tools/laender.js <dbip-country-lite.csv.gz> <countries.json> <ausgabe>
// Quellen: https://db-ip.com/db/download/ip-to-country-lite (CC BY 4.0, "IP Geolocation by DB-IP")
//          https://cdn.jsdelivr.net/npm/world-countries@5.1.0/countries.json (ODbL)
// Aufbau: Anzahl Laender (1 Byte), je Land Kuerzel (2 Byte), Breite und Laenge mal 100 (je int16), dann Bereiche:
// Abstand zum vorigen Anfang als Varint, Land (1 Byte, 255 heisst unbekannt). Gelesen von data/GeoTable.kt.
const fs = require('fs'), zlib = require('zlib');
const [, , ranges, places, target] = process.argv;
const num = s => s.split('.').reduce((n, x) => n * 256 + Number(x), 0);
const spots = new Map(JSON.parse(fs.readFileSync(places, 'utf8')).map(c => [c.cca2, c.latlng]));
const codes = [...spots.keys()].filter(c => /^[A-Z]{2}$/.test(c)).sort();
if (codes.length > 254) throw new Error('Zu viele Laender');
const index = new Map(codes.map((c, i) => [c, i]));

const list = [];
for (const line of zlib.gunzipSync(fs.readFileSync(ranges)).toString('utf8').split('\n')) {
  const [from, to, code] = line.trim().replace(/"/g, '').split(',');
  if (!from || from.includes(':')) continue;
  list.push([num(from), num(to), index.has(code) ? index.get(code) : 255]);
}
list.sort((a, b) => a[0] - b[0]);
const starts = [];
let next = 0;
const add = (at, land) => { if (!starts.length || starts[starts.length - 1][1] !== land) starts.push([at, land]); };
for (const [from, to, land] of list) {
  if (from > next) add(next, 255);
  add(from, land);
  next = to + 1;
}
const out = [codes.length];
for (const c of codes) {
  const [lat, lon] = spots.get(c).map(v => Math.round(v * 100));
  out.push(c.charCodeAt(0), c.charCodeAt(1), (lat >> 8) & 255, lat & 255, (lon >> 8) & 255, lon & 255);
}
let last = 0;
for (const [at, land] of starts) {
  let d = at - last;
  last = at;
  while (d > 127) { out.push((d % 128) | 128); d = Math.floor(d / 128); }
  out.push(d, land);
}
fs.writeFileSync(target, Buffer.from(out));

// Stichproben gegen bekannte Adressen, damit eine kaputte Tabelle auffaellt.
const find = ip => { const n = num(ip); let hit = 255; for (const [at, land] of starts) { if (at > n) break; hit = land; } return codes[hit] || '?'; };
for (const [ip, want] of Object.entries({ '8.8.8.8': 'US', '193.0.6.139': 'NL', '141.1.1.1': 'DE', '133.11.0.1': 'JP', '10.0.0.1': '?' })) {
  console.log(ip, find(ip), find(ip) === want ? 'ok' : 'erwartet ' + want);
}
console.log(`${codes.length} Laender, ${starts.length} Bereiche, ${out.length} Byte, gepackt ${zlib.gzipSync(Buffer.from(out)).length}`);
