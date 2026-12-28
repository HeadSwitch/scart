// Rechnet aus der freien Weltkarte von Natural Earth die Punkte der Weltkugel auf der VPN-Seite.
//   node tools/weltkugel.js <land-110m.json> <ausgabe>
// Karte: https://cdn.jsdelivr.net/npm/world-atlas@2.0.2/land-110m.json (Natural Earth, gemeinfrei)
// Ergebnis: zwei Raster hintereinander, ein Bit je Punkt, gesetzt heisst Land. Die Punkte selbst berechnet ui/Globe.kt nach derselben Formel.
const fs = require('fs');
const [, , source, target] = process.argv;
// Grob fuer die ganze Kugel, fein zum Herangehen. Aus dem feinen Raster nur jeden dritten zu nehmen saehe koernig aus.
const FAR = 12000, NEAR = 40000;
const map = JSON.parse(fs.readFileSync(source, 'utf8'));
const { scale, translate } = map.transform;
const arcs = map.arcs.map(a => { let x = 0, y = 0; return a.map(([dx, dy]) => { x += dx; y += dy; return [x * scale[0] + translate[0], y * scale[1] + translate[1]]; }); });
const ring = list => list.flatMap((i, n) => { const a = i < 0 ? arcs[~i].slice().reverse() : arcs[i]; return n ? a.slice(1) : a; });
const shapes = map.objects.land.type === 'GeometryCollection' ? map.objects.land.geometries : [map.objects.land];
const polygons = shapes.flatMap(g => (g.type === 'Polygon' ? [g.arcs] : g.arcs)).map(p => p.map(ring));
const inside = (r, x, y) => { let hit = false; for (let i = 0, j = r.length - 1; i < r.length; j = i++) { const [a, b] = r[i], [c, d] = r[j]; if (b > y !== d > y && x < (c - a) * (y - b) / (d - b) + a) hit = !hit; } return hit; };
const land = (x, y) => polygons.some(p => p.filter(r => inside(r, x, y)).length % 2 === 1);
const dots = N => {
  const out = Buffer.alloc(N / 8);
  for (let i = 0; i < N; i++) {
    const lat = Math.asin(1 - 2 * (i + .5) / N) * 180 / Math.PI, lon = (i * 137.50776405003785) % 360 - 180;
    if (land(lon, lat)) out[i >> 3] |= 1 << (i & 7);
  }
  return out;
};
// Stichproben, damit eine kaputte Karte auffaellt.
const checks = { Berlin: [13.4, 52.5, true], Sahara: [10, 23, true], Brasilien: [-55, -10, true], Sibirien: [100, 62, true], Australien: [134, -25, true], Atlantik: [-35, 30, false], Pazifik: [-150, 0, false], Mittelmeer: [18, 35, false] };
for (const [name, [x, y, want]] of Object.entries(checks)) if (land(x, y) !== want) throw new Error('Karte falsch: ' + name);
fs.writeFileSync(target, Buffer.concat([dots(FAR), dots(NEAR)]));
console.log(fs.statSync(target).size + ' Byte');
