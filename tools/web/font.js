// Macht aus einer TrueType-Schrift eine kleine WOFF-Datei nur mit den Zeichen, die die Seite braucht.
//   node tools/web/font.js Roboto-Bold.ttf web/fonts/roboto-bold.woff
// Unbenutzte Zeichen werden geleert, die Nummern bleiben. So muss keine andere Tabelle umgeschrieben werden.
const fs = require('fs'), path = require('path'), zlib = require('zlib')
const [from, to] = process.argv.slice(2)
const b = fs.readFileSync(from)
const tables = {}
for (let i = 0; i < b.readUInt16BE(4); i++) { const o = 12 + i * 16; tables[b.toString('latin1', o, o + 4)] = b.subarray(b.readUInt32BE(o + 8), b.readUInt32BE(o + 8) + b.readUInt32BE(o + 12)) }

// Zeichen zu Nummern, Format 4 der cmap-Tabelle.
const cmap = tables.cmap
let sub
for (let i = 0; i < cmap.readUInt16BE(2); i++) { const o = cmap.readUInt32BE(4 + i * 8 + 4); if (cmap.readUInt16BE(o) === 4) sub = cmap.subarray(o) }
const segments = sub.readUInt16BE(6) / 2
function glyph(code) {
  for (let i = 0; i < segments; i++) {
    const end = sub.readUInt16BE(14 + i * 2), start = sub.readUInt16BE(16 + segments * 2 + i * 2)
    if (code > end) continue
    if (code < start) return 0
    const delta = sub.readUInt16BE(16 + segments * 4 + i * 2), at = 16 + segments * 6 + i * 2, range = sub.readUInt16BE(at)
    if (!range) return (code + delta) & 0xffff
    const g = sub.readUInt16BE(at + range + (code - start) * 2)
    return g ? (g + delta) & 0xffff : 0
  }
  return 0
}

const codes = [0x20ac, 0x2013, 0x2014, 0x2018, 0x2019, 0x201a, 0x201c, 0x201d, 0x201e, 0x2026, 0x00a0]
for (let c = 0x20; c < 0x7f; c++) codes.push(c)
for (let c = 0xa1; c < 0x100; c++) codes.push(c)
const long = tables.head.readUInt16BE(50) === 1, count = tables.maxp.readUInt16BE(4)
const at = i => long ? tables.loca.readUInt32BE(i * 4) : tables.loca.readUInt16BE(i * 2) * 2
const keep = new Set([0])
const add = g => {
  if (keep.has(g)) return
  keep.add(g)
  const o = at(g)
  if (at(g + 1) === o || tables.glyf.readInt16BE(o) >= 0) return
  // Zusammengesetzte Zeichen wie ä brauchen ihre Teile.
  for (let p = o + 10, flags = 32; flags & 32;) { flags = tables.glyf.readUInt16BE(p); add(tables.glyf.readUInt16BE(p + 2)); p += 4 + (flags & 1 ? 4 : 2) + (flags & 8 ? 2 : flags & 64 ? 4 : flags & 128 ? 8 : 0) }
}
codes.map(glyph).forEach(add)

const loca = Buffer.alloc((count + 1) * 4), parts = []
let size = 0
for (let g = 0; g < count; g++) {
  loca.writeUInt32BE(size, g * 4)
  if (keep.has(g)) { const d = tables.glyf.subarray(at(g), at(g + 1)), pad = Buffer.alloc((4 - d.length % 4) % 4); parts.push(d, pad); size += d.length + pad.length }
}
loca.writeUInt32BE(size, count * 4)
tables.glyf = Buffer.concat(parts); tables.loca = loca
tables.head = Buffer.from(tables.head); tables.head.writeUInt16BE(1, 50); tables.head.writeUInt32BE(0, 8)
// Ohne Glyphennamen und ohne Signatur, beides nutzt im Browser niemand.
const post = Buffer.from(tables.post.subarray(0, 32)); post.writeUInt32BE(0x00030000, 0); tables.post = post
for (const t of ['DSIG', 'GSUB', 'GDEF', 'hdmx', 'VDMX', 'LTSH', 'kern']) delete tables[t]

const names = Object.keys(tables).sort(), pad4 = n => (n + 3) & ~3
const sum = d => { const p = Buffer.concat([d, Buffer.alloc(pad4(d.length) - d.length)]); let s = 0; for (let i = 0; i < p.length; i += 4) s = (s + p.readUInt32BE(i)) >>> 0; return s }
let offset = 44 + names.length * 20
const directory = Buffer.alloc(names.length * 20), out = []
names.forEach((n, i) => {
  const raw = tables[n], z = zlib.deflateSync(raw, { level: 9 }), d = z.length < raw.length ? z : raw
  directory.write(n, i * 20, 'latin1'); directory.writeUInt32BE(offset, i * 20 + 4); directory.writeUInt32BE(d.length, i * 20 + 8); directory.writeUInt32BE(raw.length, i * 20 + 12); directory.writeUInt32BE(sum(raw), i * 20 + 16)
  out.push(d, Buffer.alloc(pad4(d.length) - d.length)); offset += pad4(d.length)
})
const head = Buffer.alloc(44)
head.write('wOFF', 0, 'latin1'); head.writeUInt32BE(0x00010000, 4); head.writeUInt32BE(offset, 8); head.writeUInt16BE(names.length, 12)
head.writeUInt32BE(12 + names.length * 16 + names.reduce((s, n) => s + pad4(tables[n].length), 0), 16); head.writeUInt16BE(1, 20)
fs.mkdirSync(path.dirname(to), { recursive: true })
fs.writeFileSync(to, Buffer.concat([head, directory, ...out]))
console.log(to, keep.size + ' Zeichen', Math.round(offset / 1024) + ' KB')
