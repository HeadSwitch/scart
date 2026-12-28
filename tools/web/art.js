// Malt die Beispielbilder fuer App-Vorschau und Webseite. Alles entsteht hier aus Formen und Rauschen,
// es steckt kein fremdes Bild darin. Jede Szene geht im Querformat (Hintergrund) und im Hochformat (Poster).

const TAU = Math.PI * 2
const mix = (a, b, k) => a + (b - a) * k
const hex = c => [1, 3, 5].map(i => parseInt(c.slice(i, i + 2), 16))
const tone = (a, b, k) => { const p = hex(a), q = hex(b); return '#' + p.map((v, i) => Math.round(mix(v, q[i], k)).toString(16).padStart(2, '0')).join('') }
const rgba = (c, a) => `rgba(${hex(c).join(',')},${a})`

class Stage {
  constructor(w, h, seed) {
    this.canvas = document.createElement('canvas')
    this.canvas.width = w; this.canvas.height = h
    this.c = this.canvas.getContext('2d')
    this.w = w; this.h = h
    this.tall = h > w
    this.u = this.tall ? h / 1300 : h / 1080   // Einheit: ein Punkt bei 1080 Zeilen
    this.f = this.tall ? .5 : .7               // Wo das Motiv steht. Im Querformat bleibt links Platz fuer Schrift.
    this.s = seed
  }
  r(a = 1, b) { this.s = (this.s * 16807) % 2147483647; const k = this.s / 2147483647; return b === undefined ? k * a : mix(a, b, k) }
  sky(...stops) {
    const g = this.c.createLinearGradient(0, 0, 0, this.h)
    stops.forEach(([k, col]) => g.addColorStop(k, col))
    this.c.fillStyle = g; this.c.fillRect(0, 0, this.w, this.h)
  }
  glow(x, y, r, col, a = 1, mode = 'screen') {
    const c = this.c, g = c.createRadialGradient(x, y, 0, x, y, r)
    for (let i = 0; i <= 8; i++) g.addColorStop(i / 8, rgba(col, a * Math.pow(1 - i / 8, 2.2)))
    c.save(); c.globalCompositeOperation = mode; c.fillStyle = g; c.fillRect(x - r, y - r, r * 2, r * 2); c.restore()
  }
  fog(y, size, col, a) {
    const c = this.c, g = c.createLinearGradient(0, y - size, 0, y + size)
    g.addColorStop(0, rgba(col, 0)); g.addColorStop(.5, rgba(col, a)); g.addColorStop(1, rgba(col, 0))
    c.fillStyle = g; c.fillRect(0, y - size, this.w, size * 2)
  }
  stars(n, down = .7, col = '#ffffff') {
    for (let i = 0; i < n; i++) {
      const near = this.r()
      this.dot(this.r(this.w), this.r(this.h * down), (.5 + near * near * 1.6) * this.u, col, .15 + .7 * near * this.r())
    }
  }
  dot(x, y, r, col, a = 1) { const c = this.c; c.fillStyle = rgba(col, a); c.beginPath(); c.arc(x, y, r, 0, TAU); c.fill() }
  noise(seed) {
    const v = Array.from({ length: 512 }, (_, i) => { const x = Math.sin(i * 127.1 + seed * 311.7) * 43758.5453; return x - Math.floor(x) })
    return x => { const i = Math.floor(x), k = x - i, s = k * k * (3 - 2 * k); return mix(v[i & 511], v[(i + 1) & 511], s) }
  }
  /** Hoehenlinie aus mehreren Lagen Rauschen, gefuellt bis zum unteren Rand. */
  ridge(y, amp, scale, col, seed, { sharp = 0, shape = () => 0, to = col } = {}) {
    const n = this.noise(seed), c = this.c, step = Math.max(1, this.w / 900)
    c.beginPath(); c.moveTo(0, this.h)
    let top = this.h
    const line = x => {
      const t = x / (this.u * scale)
      let v = 0, a = 1, f = 1, sum = 0
      for (let o = 0; o < 6; o++) { const k = n(t * f + o * 37); v += a * (sharp ? 1 - Math.abs(k * 2 - 1) : k); sum += a; a *= .5; f *= 2.05 }
      return y - (v / sum - .5) * 2 * amp * this.u - shape(x) * this.u
    }
    for (let x = 0; x <= this.w + step; x += step) { const v = line(x); top = Math.min(top, v); c.lineTo(x, v) }
    c.lineTo(this.w, this.h); c.closePath()
    const g = c.createLinearGradient(0, top, 0, Math.min(this.h, top + 520 * this.u))
    g.addColorStop(0, col); g.addColorStop(1, to)
    c.fillStyle = g; c.fill()
    return line
  }
  poly(col, ...p) { const c = this.c; c.fillStyle = col; c.beginPath(); p.forEach(([x, y], i) => i ? c.lineTo(x, y) : c.moveTo(x, y)); c.closePath(); c.fill() }
  line(col, width, ...p) { const c = this.c; c.strokeStyle = col; c.lineWidth = width * this.u; c.lineCap = c.lineJoin = 'round'; c.beginPath(); p.forEach(([x, y], i) => i ? c.lineTo(x, y) : c.moveTo(x, y)); c.stroke() }
  soft(px, draw, a = 1, mode = 'source-over') {
    // Eine Hilfsflaeche fuer alle, sonst geht dem Browser der Speicher aus. Schachteln braucht hier niemand.
    const l = Stage.spare ??= document.createElement('canvas'); l.width = this.w; l.height = this.h
    const keep = this.c
    this.c = l.getContext('2d'); draw(); this.c = keep
    keep.save(); keep.filter = `blur(${px * this.u}px)`; keep.globalAlpha = a; keep.globalCompositeOperation = mode; keep.drawImage(l, 0, 0); keep.restore()
  }
  tree(x, y, size, col, lean = 0) {
    const grow = (x, y, a, len, wide, depth) => {
      const x2 = x + Math.cos(a) * len, y2 = y + Math.sin(a) * len
      this.line(col, wide, [x, y], [x2, y2])
      if (depth) for (let i = 0; i < (depth > 3 ? 2 : 3); i++) grow(x2, y2, a + this.r(-.62, .62), len * this.r(.6, .86), wide * .64, depth - 1)
    }
    grow(x, y, -Math.PI / 2 + lean, size * .27 * this.u, size * .024, 6)
  }
  man(x, y, size, col, hat = true) {
    const s = size * this.u, c = this.c
    c.fillStyle = col
    c.beginPath(); c.arc(x, y - s * .9, s * .065, 0, TAU); c.fill()
    if (hat) { c.fillRect(x - s * .1, y - s * .945, s * .2, s * .022); c.fillRect(x - s * .062, y - s * 1.03, s * .124, s * .09) }
    c.beginPath(); c.moveTo(x - s * .05, y - s * .83); c.quadraticCurveTo(x - s * .17, y - s * .8, x - s * .15, y - s * .3)
    c.lineTo(x - s * .1, y); c.lineTo(x - s * .02, y); c.lineTo(x, y - s * .3); c.lineTo(x + s * .03, y); c.lineTo(x + s * .11, y)
    c.lineTo(x + s * .15, y - s * .3); c.quadraticCurveTo(x + s * .17, y - s * .8, x + s * .05, y - s * .83); c.fill()
  }
  /** Koernung gegen Streifen in den Verlaeufen, dazu etwas dunklere Ecken. */
  finish(amount = 7, dark = .5) {
    const c = this.c, g = c.createRadialGradient(this.w * this.f, this.h * .45, this.h * .25, this.w * this.f, this.h * .5, Math.max(this.w, this.h) * .85)
    g.addColorStop(0, 'rgba(0,0,0,0)'); g.addColorStop(1, `rgba(0,0,0,${dark})`)
    c.fillStyle = g; c.fillRect(0, 0, this.w, this.h)
    const d = c.getImageData(0, 0, this.w, this.h), p = d.data
    let s = 12345
    for (let i = 0; i < p.length; i += 4) { s = (s * 1103515245 + 12345) & 0x7fffffff; const n = ((s >> 16 & 255) / 255 - .5) * amount; p[i] += n; p[i + 1] += n; p[i + 2] += n }
    c.putImageData(d, 0, 0)
    return this.canvas
  }
}

const scenes = {
  // Stadt aus Licht, in der Mitte der grosse Turm.
  Metropolis(s) {
    const { w, h, u } = s, x = w * s.f
    s.sky([0, '#06121c'], [.45, '#0f3340'], [.78, '#c98d57'], [1, '#e9b777'])
    s.glow(x, h * .74, 900 * u, '#ffc98a', .75)
    s.soft(22, () => { for (const [a, b] of [[-.62, .07], [-.28, .05], [.22, .05], [.6, .07]]) s.poly(rgba('#ffe2b4', .22), [x, h * .3], [x + Math.sin(a - b) * h * 1.2, h * .3 - Math.cos(a - b) * h * 1.2], [x + Math.sin(a + b) * h * 1.2, h * .3 - Math.cos(a + b) * h * 1.2]) }, 1, 'screen')
    const block = (bx, by, bw, col, lit, k) => {
      const c = s.c, steps = 1 + Math.floor(s.r(3))
      c.fillStyle = col
      for (let i = 0; i <= steps; i++) { const n = bw * (1 - i * .24); c.fillRect(bx - n / 2, by - i * bw * .34, n, h) }
      if (s.r() < .3) c.fillRect(bx - u, by - steps * bw * .34 - 60 * u * k, 2 * u, 90 * u * k)
      const gap = 9 * u * k
      for (let yy = by + gap; yy < h; yy += gap) for (let xx = bx - bw * .4; xx < bx + bw * .4; xx += gap * .8) if (s.r() < lit) { c.fillStyle = rgba('#ffd89a', s.r(.25, .95)); c.fillRect(xx, yy, gap * .32, gap * .5) }
    }
    const row = (n, top, vary, bw, col, lit, k) => { for (let i = 0; i < n; i++) { const bx = (i + s.r(.2, .8)) / n * w; block(bx, top + s.r(vary) * h + Math.min(.13, Math.abs(bx - x) / w * .16) * h, bw * u * s.r(.7, 1.3), col, lit, k) } }
    row(34, h * .5, .16, 66, '#a8764f', .05, .6)
    s.fog(h * .82, 330 * u, '#e6ab6d', .55)
    const tower = (col, k) => { for (let i = 0; i < 7; i++) { const n = (300 - i * 40) * u * k; s.poly(col, [x - n / 2, h * (.62 - i * .068)], [x + n / 2, h * (.62 - i * .068)], [x + n / 2 + 10 * u, h], [x - n / 2 - 10 * u, h]) } }
    tower('#5a4236', 1)
    s.line('#5a4236', 5, [x, h * .24], [x, h * .1])
    for (let i = 0; i < 700; i++) { const ky = s.r(), hw = mix(28, 150, ky); s.c.fillStyle = rgba('#ffe0a6', s.r(.15, .9)); s.c.fillRect(x + Math.round(s.r(-hw, hw) / 9) * 9 * u, h * .24 + Math.round(ky * 60) * 10 * u, 3 * u, 5 * u) }
    s.glow(x, h * .1, 130 * u, '#fff0cf', .9)
    row(20, h * .6, .13, 110, '#4a3730', .12, .9)
    s.fog(h * .92, 260 * u, '#c78650', .4)
    row(12, h * .7, .12, 170, '#1d1b20', .13, 1.25)
    for (const [y, a] of [[.8, .06], [.87, -.05]]) s.line('#17161a', 9, [0, h * (y + a)], [w, h * (y - a)])
    row(7, h * .84, .08, 260, '#0b0c10', .1, 1.7)
    return s.finish(7, .5)
  },
  // Schloss vor dem Mond.
  Nosferatu(s) {
    const { w, h, u } = s, x = w * s.f
    s.sky([0, '#070d0f'], [.55, '#1d3436'], [1, '#6c8a7d'])
    s.stars(120, .5)
    s.glow(x - 90 * u, h * .34, 760 * u, '#cfe6d2', .6)
    s.dot(x - 90 * u, h * .34, 205 * u, '#dfe9d3')
    s.soft(16, () => { for (let i = 0; i < 9; i++) s.dot(x - 90 * u + s.r(-150, 150) * u, h * .34 + s.r(-150, 150) * u, s.r(18, 60) * u, '#9db4a2', .5) }, .7)
    s.soft(26, () => { for (let i = 0; i < 26; i++) { const c = s.c; c.fillStyle = rgba('#0f1e20', .5); c.beginPath(); c.ellipse(s.r(w), h * s.r(.38, .5), s.r(120, 420) * u, s.r(6, 24) * u, 0, 0, TAU); c.fill() } })
    s.ridge(h * .72, 90, 420, '#4c6a63', 4, { to: '#75938a' })
    s.fog(h * .8, 200 * u, '#8fae9f', .5)
    const hill = X => { const d = (X - x) / u; return 330 * Math.exp(-(d * d) / 52000) }
    s.ridge(h * .84, 60, 150, '#0c1618', 9, { sharp: 1, shape: hill, to: '#122022' })
    const by = h * .84 - 300 * u, col = '#0a1315'
    const spire = (dx, bw, bh, roof) => { const X = x + dx * u; s.poly(col, [X - bw * u, by + 90 * u], [X - bw * u, by - bh * u], [X + bw * u, by - bh * u], [X + bw * u, by + 90 * u]); s.poly(col, [X - bw * 1.35 * u, by - bh * u], [X, by - (bh + roof) * u], [X + bw * 1.35 * u, by - bh * u]) }
    spire(0, 26, 130, 120); spire(-62, 18, 70, 92); spire(58, 21, 88, 100); spire(104, 13, 30, 74); spire(-108, 14, 16, 66); spire(26, 9, 170, 66)
    s.poly(col, [x - 120 * u, by - 10 * u], [x + 116 * u, by - 14 * u], [x + 130 * u, by + 120 * u], [x - 140 * u, by + 120 * u])
    for (const [a, b] of [[0, -88], [56, -50]]) { s.c.fillStyle = '#f5d48e'; s.c.fillRect(x + (a - 3) * u, by + b * u, 6 * u, 13 * u); s.glow(x + a * u, by + (b + 6) * u, 46 * u, '#ffc870', .7) }
    s.fog(h * .9, 170 * u, '#5f7f74', .45)
    s.ridge(h * .97, 40, 260, '#04090a', 21)
    s.tree(w * (s.tall ? .1 : .47), h, 560, '#04090a', .12); s.tree(w * .97, h * 1.02, 720, '#04090a', -.12)
    return s.finish(8, .55)
  },
  // Dampflok auf der Holzbruecke.
  General(s) {
    const { w, h, u } = s, x = w * s.f, y = h * .62
    s.sky([0, '#3a4258'], [.35, '#a9705f'], [.62, '#f0b076'], [1, '#f6d3a0'])
    s.glow(x + 240 * u, h * .56, 700 * u, '#ffe3ad', .8)
    s.dot(x + 240 * u, h * .56, 62 * u, '#fff3d6')
    s.ridge(h * .6, 80, 520, '#b57d68', 3, { to: '#e5ae86' })
    s.ridge(h * .72, 90, 380, '#7f5450', 8, { to: '#c58d72' })
    s.fog(h * .86, 210 * u, '#f3c391', .6)
    s.soft(15, () => { for (let i = 0; i < 60; i++) { const k = i / 60; s.dot(x + (76 - k * 720) * u, y - (150 + Math.pow(k, .7) * 220 + s.r(-40, 40) * k) * u, (16 + 74 * k * s.r(.6, 1.1)) * u, tone('#fff0dc', '#8e6a66', k), .4 * (1 - k * .75)) } })
    const col = '#1c1416'
    s.line(col, 9, [0, y], [w, y]); s.line(col, 4, [0, y + 24 * u], [w, y + 24 * u])
    for (let X = (x % (74 * u)) - 74 * u; X < w + 80 * u; X += 74 * u) {
      const deep = h * .96; s.line(col, 6, [X, y], [X - 13 * u, deep])
      for (let k = 0; k < 4; k++) { const a = y + (24 + k * 92) * u; s.line(col, 2.6, [X, a], [X + 70 * u, a + 92 * u]); s.line(col, 2.6, [X + 74 * u, a], [X - 2 * u, a + 92 * u]); s.line(col, 3.4, [X, a + 92 * u], [X + 74 * u, a + 92 * u]) }
    }
    const c = s.c, box = (a, b, ww, hh) => { c.fillStyle = col; c.fillRect(x + a * u, y - b * u, ww * u, hh * u) }
    const wheel = (a, r) => { s.dot(x + a * u, y - (r + 4) * u, r * u, col); c.strokeStyle = '#e9ab78'; c.lineWidth = 1.6 * u; c.beginPath(); c.arc(x + a * u, y - (r + 4) * u, r * .68 * u, 0, TAU); c.stroke() }
    box(-120, 62, 210, 40); s.dot(x + 90 * u, y - 42 * u, 20 * u, col); box(-122, 112, 66, 92); box(-132, 118, 86, 9); box(-24, 82, 20, 24); box(18, 76, 14, 18)
    s.poly(col, [x + 58 * u, y - 62 * u], [x + 50 * u, y - 116 * u], [x + 96 * u, y - 116 * u], [x + 86 * u, y - 62 * u])
    s.poly(col, [x + 96 * u, y - 24 * u], [x + 134 * u, y - 3 * u], [x + 92 * u, y - 3 * u])
    c.fillStyle = '#ffd9a0'; c.fillRect(x - 108 * u, y - 98 * u, 34 * u, 26 * u)
    wheel(-86, 25); wheel(-28, 25); wheel(36, 13); wheel(72, 13)
    for (let i = 0; i < 3; i++) { const a = -250 - i * 134; box(a, 64, 118, 48); wheel(a + 24, 12); wheel(a + 92, 12) }
    s.ridge(h * .98, 60, 300, '#120d10', 31)
    return s.finish(7, .5)
  },
  // Schiefe Stadt, gemaltes Licht.
  Caligari(s) {
    const { w, h, u } = s, x = w * s.f
    s.sky([0, '#191512'], [.6, '#5b4c33'], [1, '#a08a55'])
    s.soft(3, () => { s.poly(rgba('#e8d49a', .5), [x + 40 * u, h * .18], [x + 560 * u, h], [x - 380 * u, h]); s.poly(rgba('#d9c185', .35), [x + 40 * u, h * .18], [w, 0], [w, h * .3]) })
    const house = (X, y, bw, bh, lean, col, win) => {
      const p = (a, b) => [x + (X + a * bw + lean * b * bh) * u, y - b * bh * u]
      s.poly(col, p(0, 0), p(-.06, .62), p(.38, 1.05), p(1.08, .7), p(1, 0))
      s.line('#0b0908', 5, p(-.12, .6), p(.38, 1.08), p(1.15, .68))
      for (const [a, b] of win) s.poly('#f0dfa9', p(a, b), p(a + .06, b + .17), p(a + .2, b + .14), p(a + .16, b - .02))
      for (const [a, b] of win) s.line('#0b0908', 3, p(a + .1, b + .16), p(a + .09, b - .01))
    }
    house(-330, h * .86, 240, 430, -.14, '#4a3d2a', [[.3, .5]])
    house(150, h * .84, 270, 560, .16, '#3d3224', [[.2, .55], [.6, .4]])
    house(-150, h * .9, 230, 520, .1, '#2a231b', [[.25, .6], [.55, .32]])
    house(330, h * .97, 260, 470, -.2, '#1e1914', [[.4, .5]])
    house(-470, h * 1.0, 270, 420, .2, '#191511', [[.35, .5], [.6, .2]])
    if (!s.tall) house(-820, h * 1.04, 300, 300, -.12, '#14110e', [])
    s.poly('#100d0b', [0, h], [0, h * .92], [x - 200 * u, h * .86], [x + 90 * u, h * .93], [w, h * .87], [w, h])
    for (let i = 0; i < 9; i++) s.line(rgba('#d8c285', .5), 4, [x + (i * 46 - 190) * u, h * .99], [x + (i * 24 - 90) * u, h * .885])
    s.tree(x + 90 * u, h * .92, 330, '#0b0908', .3)
    s.man(x - 70 * u, h * .955, 150, '#080605')
    return s.finish(12, .55)
  },
  // Der volle Mond und ein winziges Geschoss.
  Mond(s) {
    const { w, h, u } = s, x = w * s.f, y = h * (s.tall ? .4 : .5), R = (s.tall ? 330 : 400) * u
    s.sky([0, '#050a1a'], [.6, '#122148'], [1, '#2c3f73'])
    s.stars(420, 1)
    s.glow(x, y, R * 2.4, '#8fb0ff', .55)
    const c = s.c
    c.save(); c.beginPath(); c.arc(x, y, R, 0, TAU); c.clip()
    const g = c.createRadialGradient(x - R * .4, y - R * .4, R * .1, x, y, R * 1.1)
    g.addColorStop(0, '#fdf6e0'); g.addColorStop(.6, '#dfd3b4'); g.addColorStop(1, '#8d8a92'); c.fillStyle = g; c.fillRect(x - R, y - R, R * 2, R * 2)
    s.soft(9, () => { for (let i = 0; i < 26; i++) { const a = s.r(TAU), d = Math.sqrt(s.r()) * R; s.dot(x + Math.cos(a) * d, y + Math.sin(a) * d, s.r(20, 90) * u, '#a59b8d', .42) } })
    for (let i = 0; i < 46; i++) { const a = s.r(TAU), d = Math.sqrt(s.r()) * R * .97, r = s.r(4, 30) * u, X = x + Math.cos(a) * d, Y = y + Math.sin(a) * d; s.dot(X, Y, r, '#b9ad98', .55); c.strokeStyle = 'rgba(255,250,232,.5)'; c.lineWidth = 2 * u; c.beginPath(); c.arc(X, Y, r, .3, 2.8); c.stroke() }
    s.soft(60, () => { s.c.fillStyle = 'rgba(14,20,48,.86)'; s.c.beginPath(); s.c.arc(x, y, R * 1.35, 0, TAU); s.c.arc(x - R * .42, y - R * .3, R * 1.08, 0, TAU, true); s.c.fill() })
    c.restore()
    const X = x - R * (s.tall ? .55 : 1.12), Y = y + R * (s.tall ? 1.2 : .74)
    s.soft(5, () => s.line(rgba('#ffd9a0', .8), 9, [X - 8 * u, Y + 6 * u], [X - 300 * u, Y + 214 * u]), .75, 'screen')
    c.save(); c.translate(X, Y); c.rotate(-.62); c.fillStyle = '#f4dfb4'; c.beginPath(); c.moveTo(-34 * u, -12 * u); c.lineTo(8 * u, -12 * u); c.quadraticCurveTo(34 * u, -8 * u, 42 * u, 0); c.quadraticCurveTo(34 * u, 8 * u, 8 * u, 12 * u); c.lineTo(-34 * u, 12 * u); c.fill(); c.restore()
    s.soft(30, () => { for (let i = 0; i < 40; i++) s.dot(s.r(w), h * s.r(.96, 1.08), s.r(50, 130) * u, '#7387b8', .5) })
    return s.finish(6, .5)
  },
  // Nasse Strasse im Laternenlicht.
  Sherlock(s) {
    const { w, h, u } = s, x = w * s.f, y = h * .66
    s.sky([0, '#0d1215'], [.6, '#3c3a30'], [1, '#17181a'])
    s.glow(x, y - 40 * u, 760 * u, '#ffcf83', .7)
    const side = d => { for (let i = 0; i < 7; i++) { const k = Math.pow(.66, i), X = x + d * 900 * u * k, X2 = x + d * 900 * u * k * .66, t = tone('#0b0d0f', '#77603c', Math.min(1, i * .15)); s.poly(t, [X, y - 900 * k * u], [X2, y - 900 * k * .7 * u], [X2, y + 220 * k * .66 * u], [X, y + 220 * k * u]); for (let a = 0; a < 3; a++) for (let b = 0; b < 4; b++) if (s.r() < .32) { const m = .72 + a * .1, q = 160 + b * 170; s.poly(rgba('#ffd68c', .75), [x + d * 900 * u * k * m, y - q * k * m * u], [x + d * 900 * u * k * (m + .05), y - q * k * (m + .05) * u], [x + d * 900 * u * k * (m + .05), y - (q + 74) * k * (m + .05) * u], [x + d * 900 * u * k * m, y - (q + 74) * k * m * u]) } } }
    s.poly('#15171a', [0, h], [x - 40 * u, y], [x + 40 * u, y], [w, h])
    s.c.fillStyle = '#15171a'; s.c.fillRect(0, y + 30 * u, w, h)
    side(-1); side(1)
    s.soft(9, () => { for (let i = 0; i < 90; i++) { const k = s.r(); s.c.fillStyle = rgba('#ffc874', .28 * (1 - k)); s.c.fillRect(x + s.r(-1, 1) * (40 + 420 * k) * u, y + (24 + 340 * k) * u, s.r(30, 190) * (k + .2) * u, 3 * u) } }, 1, 'screen')
    for (const [d, k] of [[-1, .24], [1, .3], [-1, .42], [1, .62], [-1, .95]]) {
      const X = x + d * 400 * k * u, b = y + 200 * k * u, t = b - 520 * k * u
      s.line('#08090a', 11 * k, [X, b], [X, t], [X - d * 40 * k * u, t - 16 * k * u])
      s.glow(X - d * 40 * k * u, t, 260 * k * u, '#ffdc9c', 1); s.dot(X - d * 40 * k * u, t, 13 * k * u, '#fff4d8')
    }
    s.fog(y, 120 * u, '#d9a55f', .35)
    s.soft(5, () => s.poly('rgba(0,0,0,.6)', [x + 24 * u, y + 88 * u], [x + 70 * u, y + 88 * u], [x + 100 * u, h], [x - 40 * u, h]))
    s.man(x + 46 * u, y + 92 * u, 215, '#050607')
    return s.finish(10, .6)
  },
  // Glut hinter den Gipfeln.
  Faust(s) {
    const { w, h, u } = s, x = w * s.f
    s.sky([0, '#0f0709'], [.4, '#4d1417'], [.7, '#c2472a'], [1, '#f2a24f'])
    s.glow(x, h * .62, 780 * u, '#ff9a4d', .85)
    s.soft(34, () => { for (let i = 0; i < 46; i++) { const c = s.c, k = s.r(); c.fillStyle = rgba(tone('#14070a', '#a03a28', k), .5); c.beginPath(); c.ellipse(s.r(w), h * mix(.04, .46, k), s.r(150, 480) * u, s.r(16, 56) * u, s.r(-.12, .12), 0, TAU); c.fill() } })
    s.soft(8, () => { for (let i = 0; i < 26; i++) s.line(rgba('#ffd08a', .16), s.r(2, 9), [x + s.r(-60, 60) * u, h * .6], [x + s.r(-900, 900) * u, -40 * u]) }, .8, 'screen')
    s.ridge(h * .62, 170, 340, '#8e3626', 5, { sharp: 1, to: '#d8733c' })
    s.fog(h * .78, 150 * u, '#f0924a', .5)
    s.ridge(h * .74, 190, 300, '#4c1c1c', 12, { sharp: 1, to: '#9c4128' })
    s.fog(h * .9, 150 * u, '#c85a30', .45)
    s.ridge(h * .9, 120, 240, '#150a0c', 23, { sharp: 1, shape: X => { const d = (X - x) / u; return 170 * Math.exp(-(d * d) / 16000) } })
    s.man(x, h * .9 - 212 * u, 84, '#080405', false)
    for (let i = 0; i < 90; i++) s.dot(x + s.r(-700, 700) * u, h * s.r(.2, .95), s.r(1, 3.4) * u, '#ffc27a', s.r(.2, .9))
    return s.finish(8, .5)
  },
  // Rakete auf der Mondoberflaeche, am Himmel die Erde.
  Rakete(s) {
    const { w, h, u } = s, x = w * s.f, c = s.c
    s.sky([0, '#04060b'], [1, '#0d1626'])
    s.stars(500, .8)
    const ex = x - 330 * u * (s.tall ? .6 : 1), ey = h * .26, R = 118 * u
    s.glow(ex, ey, R * 2.6, '#6fb2ff', .6)
    c.save(); c.beginPath(); c.arc(ex, ey, R, 0, TAU); c.clip(); c.fillStyle = '#2f6fae'; c.fillRect(ex - R, ey - R, R * 2, R * 2)
    s.soft(5, () => { for (let i = 0; i < 9; i++) s.dot(ex + s.r(-90, 90) * u, ey + s.r(-90, 90) * u, s.r(14, 40) * u, '#5f8f5f', .8); for (let i = 0; i < 24; i++) { s.c.fillStyle = 'rgba(255,255,255,.55)'; s.c.beginPath(); s.c.ellipse(ex + s.r(-110, 110) * u, ey + s.r(-110, 110) * u, s.r(16, 60) * u, s.r(3, 10) * u, -.3, 0, TAU); s.c.fill() } })
    s.soft(26, () => s.dot(ex + R * .75, ey + R * .55, R * .95, '#04060b', .95)); c.restore()
    s.ridge(h * .72, 120, 420, '#6c7484', 6, { sharp: 1, to: '#3f4757' })
    s.ridge(h * .82, 50, 520, '#a9b0bb', 14, { to: '#4b5362' })
    for (let i = 0; i < 16; i++) { const k = s.r(), X = s.r(w), Y = h * mix(.86, .99, k), r = mix(18, 90, k) * u; c.fillStyle = 'rgba(38,44,56,.7)'; c.beginPath(); c.ellipse(X, Y, r, r * .22, 0, 0, TAU); c.fill(); c.strokeStyle = 'rgba(224,230,240,.6)'; c.lineWidth = 2.4 * u; c.beginPath(); c.ellipse(X, Y + 2 * u, r, r * .22, 0, .2, 2.9); c.stroke() }
    const b = h * .885, body = (dx, col) => { c.fillStyle = col; c.beginPath(); c.moveTo(x + dx, b - 470 * u); c.bezierCurveTo(x + 74 * u, b - 350 * u, x + 62 * u, b - 150 * u, x + 40 * u, b - 48 * u); c.lineTo(x + dx, b - 48 * u); c.fill() }
    s.soft(5, () => s.poly('rgba(4,6,11,.75)', [x - 60 * u, b], [x + 60 * u, b], [x + 640 * u, b + 74 * u], [x + 420 * u, b + 74 * u]))
    c.fillStyle = '#eceff3'; c.beginPath(); c.moveTo(x, b - 470 * u); c.bezierCurveTo(x - 74 * u, b - 350 * u, x - 62 * u, b - 150 * u, x - 40 * u, b - 48 * u); c.lineTo(x + 40 * u, b - 48 * u); c.bezierCurveTo(x + 62 * u, b - 150 * u, x + 74 * u, b - 350 * u, x, b - 470 * u); c.fill()
    body(14 * u, 'rgba(20,28,44,.72)')
    s.poly('#c8563c', [x - 50 * u, b - 170 * u], [x - 120 * u, b - 20 * u], [x - 112 * u, b], [x - 40 * u, b - 60 * u]); s.poly('#6e2a22', [x + 50 * u, b - 170 * u], [x + 120 * u, b - 20 * u], [x + 112 * u, b], [x + 40 * u, b - 60 * u])
    s.poly('#c8563c', [x - 7 * u, b - 150 * u], [x + 7 * u, b - 150 * u], [x + 9 * u, b - 4 * u], [x - 9 * u, b - 4 * u])
    s.dot(x - 6 * u, b - 320 * u, 20 * u, '#26313f'); s.dot(x - 6 * u, b - 320 * u, 14 * u, '#ffd894'); s.glow(x - 6 * u, b - 320 * u, 80 * u, '#ffd080', .6)
    s.man(x - 210 * u, b + 22 * u, 74, '#10141d', false)
    return s.finish(6, .5)
  },
  // Steile Giebel, eng aneinander.
  Golem(s) {
    const { w, h, u } = s, x = w * s.f, c = s.c
    s.sky([0, '#0d0b1c'], [.6, '#3b2d57'], [1, '#8b5f7c'])
    s.stars(200, .55)
    s.glow(x, h * .2, 330 * u, '#fff1c4', .7)
    for (let i = 0; i < 4; i++) { const a = i * Math.PI / 4, l = (i % 2 ? 60 : 120) * u; s.line(rgba('#fff4d4', .9), 2.4, [x - Math.cos(a) * l, h * .2 - Math.sin(a) * l], [x + Math.cos(a) * l, h * .2 + Math.sin(a) * l]) }
    const row = (base, bw, bh, col, lit, seed) => {
      s.s = seed
      for (let X = -bw * u; X < w + bw * u;) {
        const n = bw * s.r(.7, 1.15) * u, k = bh * s.r(.65, 1.2) * u, skew = s.r(-.12, .12) * n, near = 1 - Math.min(1, Math.abs(X + n / 2 - x) / (560 * u))
        const top = base - k * (.72 + .5 * near)
        s.poly(col, [X, h], [X + skew * .4, top + n * 1.15], [X + n / 2 + skew, top - n * .25], [X + n + skew * .4, top + n * 1.15], [X + n, h])
        s.line(col, bw * .06, [X + n * .74 + skew, top + n * .5], [X + n * .74 + skew, top + n * .02])
        for (let a = 0; a < 5; a++) if (s.r() < lit) { const wx = X + n * s.r(.22, .66), wy = top + n * (1 + a * .55); c.fillStyle = '#ffcf7d'; c.beginPath(); c.moveTo(wx, wy + n * .22); c.lineTo(wx, wy); c.quadraticCurveTo(wx + n * .06, wy - n * .1, wx + n * .12, wy); c.lineTo(wx + n * .12, wy + n * .22); c.fill(); s.glow(wx + n * .06, wy + n * .1, n * .5, '#ffb35c', .55) }
        X += n * .97
      }
    }
    row(h * .82, 92, 270, '#4f3c63', .12, 77); s.fog(h * .78, 190 * u, '#9a6a86', .4)
    row(h * .94, 132, 330, '#2b2140', .26, 53); s.fog(h * .92, 150 * u, '#6b4a70', .35)
    row(h * 1.1, 190, 330, '#110d1e', .3, 131)
    return s.finish(8, .5)
  },
  // Weit oben an der Uhr.
  Uhr(s) {
    const { w, h, u } = s, x = w * s.f, y = h * .43, R = 250 * u, c = s.c
    s.sky([0, '#5f7f8c'], [.55, '#c9b89a'], [1, '#ecd2a4'])
    s.glow(w * .3, h * .5, 800 * u, '#ffe9bf', .6)
    const row = (n, top, col) => { for (let i = 0; i < n; i++) { const bw = w / n * s.r(.8, 1.3), X = i / n * w; c.fillStyle = col; c.fillRect(X, top + s.r(.16) * h, bw, h) } }
    row(26, h * .66, '#b3a58f'); s.fog(h * .92, 240 * u, '#e9cf9f', .6); row(16, h * .77, '#8b8074'); s.fog(h * 1, 220 * u, '#e2c294', .7)
    const l = x - 330 * u
    const g = c.createLinearGradient(l, 0, w, 0); g.addColorStop(0, '#6b5747'); g.addColorStop(1, '#2d2522'); c.fillStyle = g; c.fillRect(l, 0, w, h)
    s.poly('#8a7159', [l, 0], [l - 26 * u, 0], [l - 26 * u, h], [l, h])
    for (let i = 0; i < 26; i++) s.line('rgba(25,18,16,.35)', 2, [l, i * 46 * u], [w, i * 46 * u])
    c.fillStyle = '#9d8367'; c.fillRect(l - 46 * u, h * .84, w, 26 * u); c.fillStyle = 'rgba(20,14,12,.5)'; c.fillRect(l, h * .84 + 26 * u, w, 22 * u)
    s.soft(16, () => s.dot(x + 22 * u, y + 26 * u, R * 1.12, '#120c0a', .8))
    s.dot(x, y, R * 1.12, '#b08b52'); s.dot(x, y, R * 1.04, '#2a211c'); s.dot(x, y, R, '#f5ead0')
    for (let i = 0; i < 60; i++) { const a = i / 60 * TAU, k = i % 5 ? .93 : .84; s.line('#2a211c', i % 5 ? 2.4 : 9, [x + Math.cos(a) * R * k, y + Math.sin(a) * R * k], [x + Math.cos(a) * R * .96, y + Math.sin(a) * R * .96]) }
    const hx = x + Math.cos(.5) * R * .8, hy = y + Math.sin(.5) * R * .8
    s.line('#1d1613', 13, [x, y], [x + Math.cos(-2.2) * R * .5, y + Math.sin(-2.2) * R * .5]); s.line('#1d1613', 9, [x, y], [hx, hy]); s.dot(x, y, 17 * u, '#1d1613')
    const m = '#120d0c', X = hx - 6 * u
    s.line(m, 11, [X, hy], [X - 4 * u, hy + 62 * u]); s.line(m, 11, [X - 26 * u, hy - 8 * u], [X - 8 * u, hy + 62 * u]); s.dot(X - 14 * u, hy + 34 * u, 15 * u, m)
    s.line(m, 27, [X - 6 * u, hy + 68 * u], [X + 2 * u, hy + 124 * u]); s.line(m, 12, [X - 2 * u, hy + 128 * u], [X - 24 * u, hy + 178 * u], [X - 10 * u, hy + 222 * u]); s.line(m, 12, [X + 6 * u, hy + 128 * u], [X + 30 * u, hy + 174 * u], [X + 52 * u, hy + 212 * u])
    s.line('#c9a35f', 4, [X - 33 * u, hy + 22 * u], [X + 4 * u, hy + 18 * u])
    return s.finish(10, .45)
  },
  // Ein Saal voller Kerzen.
  Kerzen(s) {
    const { w, h, u } = s, x = w * s.f, c = s.c
    s.sky([0, '#0a0605'], [.5, '#1f0f08'], [1, '#0c0705'])
    s.glow(x, h * .55, 820 * u, '#d9762b', .5)
    for (let i = 0; i < 5; i++) for (const d of [-1, 1]) { const X = x + d * (90 + i * i * 34 + i * 60) * u, b = (12 + i * 9) * u; c.fillStyle = tone('#5a2f17', '#120905', i / 4); c.fillRect(X - b / 2, 0, b, h * .8) }
    const list = Array.from({ length: s.tall ? 110 : 210 }, () => ({ k: Math.pow(s.r(), 1.5), x: s.r(-.05, 1.05) * w })).sort((a, b) => a.k - b.k)
    for (const { k, x: X } of list) {
      const y = h * mix(.6, 1.08, k), size = mix(12, 92, k) * s.r(.7, 1.2) * u, t = mix(3, 18, k) * u
      const g = c.createLinearGradient(0, y - size, 0, y); g.addColorStop(0, '#ffd9a0'); g.addColorStop(.35, '#b9743f'); g.addColorStop(1, '#2c150b')
      c.fillStyle = g; c.fillRect(X - t / 2, y - size, t, size + 90 * u * k)
      const f = mix(7, 32, k) * u, fy = y - size - f * .55
      s.glow(X, fy, f * 5, '#ff9c40', .5)
      c.fillStyle = '#fff1c6'; c.beginPath(); c.moveTo(X, fy - f * .7); c.quadraticCurveTo(X + f * .36, fy + f * .1, X, fy + f * .5); c.quadraticCurveTo(X - f * .36, fy + f * .1, X, fy - f * .7); c.fill()
    }
    s.man(x, h * .72, 270, '#070403', false)
    return s.finish(9, .55)
  },
  // Lichtstrahlen im hohen Wald.
  Wald(s) {
    const { w, h, u } = s, x = w * s.f, c = s.c
    s.sky([0, '#dfe6bd'], [.5, '#90ab82'], [1, '#2d4a3b'])
    s.glow(x, h * .2, 760 * u, '#fff9d8', .8)
    const layer = (n, wide, col, seed, fog) => { s.s = seed; for (let i = 0; i < n; i++) { const X = (i + s.r(.1, .9)) / n * w, b = wide * s.r(.6, 1.3) * u, l = s.r(-14, 14) * u; s.poly(col, [X - b * .4 + l, 0], [X + b * .4 + l, 0], [X + b * .55, h * .94], [X + b, h], [X - b, h], [X - b * .55, h * .94]); for (let q = 0; q < 5; q++) { const y = s.r(.02, .5) * h, d = s.r() < .5 ? -1 : 1; s.line(col, wide * .06, [X + l * (1 - y / h), y], [X + d * wide * s.r(1, 2.4) * u, y - s.r(20, 90) * u]) } } if (fog) s.fog(h * fog[0], fog[1] * u, fog[2], fog[3]) }
    layer(38, 17, '#9db38c', 5, [.7, 380, '#cfdcae', .55]); layer(24, 32, '#6b8a6a', 17, [.8, 330, '#a9c096', .5]); layer(14, 56, '#3a5a48', 29, [.92, 240, '#7d9c7c', .4])
    s.soft(18, () => { for (let i = 0; i < 12; i++) { const a = mix(-.75, .55, i / 11) + s.r(-.04, .04), b = s.r(.012, .045), L = h * 1.5; s.poly(rgba('#fffbdc', s.r(.12, .3)), [x + 60 * u, -80 * u], [x + 60 * u + Math.sin(a - b) * L, Math.cos(a - b) * L], [x + 60 * u + Math.sin(a + b) * L, Math.cos(a + b) * L]) } }, .9, 'screen')
    s.ridge(h * .9, 26, 300, '#1b3329', 8)
    const X = x - 20 * u, y = h * .895, m = '#0c1a15'
    c.fillStyle = m; c.beginPath(); c.ellipse(X, y - 74 * u, 52 * u, 23 * u, -.05, 0, TAU); c.fill()
    s.poly(m, [X + 30 * u, y - 88 * u], [X + 62 * u, y - 140 * u], [X + 104 * u, y - 116 * u], [X + 98 * u, y - 106 * u], [X + 72 * u, y - 108 * u], [X + 54 * u, y - 62 * u])
    for (const [a, b] of [[-40, -46], [-28, -18], [32, 26], [42, 50]]) s.line(m, 8, [X + a * u, y - 66 * u], [X + b * u, y + 4 * u])
    s.line(m, 6, [X - 50 * u, y - 82 * u], [X - 72 * u, y - 36 * u]); s.poly(m, [X - 24 * u, y - 80 * u], [X - 12 * u, y - 156 * u], [X + 14 * u, y - 156 * u], [X + 18 * u, y - 78 * u]); s.dot(X + 2 * u, y - 172 * u, 13 * u, m); s.line(m, 4, [X + 40 * u, y - 240 * u], [X - 4 * u, y - 60 * u])
    layer(s.tall ? 3 : 5, 120, '#10211a', 43)
    return s.finish(8, .45)
  },
  // Ueber den Daechern von Paris.
  Vampires(s) {
    const { w, h, u } = s, x = w * s.f, c = s.c
    s.sky([0, '#0a0918'], [.55, '#2b2a56'], [1, '#75618f'])
    s.stars(240, .5)
    s.glow(x + 150 * u, h * .33, 620 * u, '#d8c8ff', .65); s.dot(x + 150 * u, h * .33, 128 * u, '#f1ebff')
    s.soft(10, () => { for (let i = 0; i < 8; i++) s.dot(x + 150 * u + s.r(-90, 90) * u, h * .33 + s.r(-90, 90) * u, s.r(12, 36) * u, '#b8addb', .5) }, .7)
    const roofs = (base, bw, col, lit, seed) => {
      s.s = seed
      for (let X = -bw * u; X < w + bw * u;) {
        const n = bw * s.r(.8, 1.5) * u, y = base + s.r(-40, 40) * u, k = bw * .42 * u
        s.poly(col, [X, h], [X, y], [X + n * .1, y - k], [X + n * .9, y - k], [X + n, y], [X + n, h])
        const m = X + n * s.r(.2, .7), mh = bw * s.r(.3, .5) * u; c.fillStyle = col; c.fillRect(m, y - k - mh, n * .17, mh + 2)
        for (let i = 0; i < 4; i++) c.fillRect(m + n * .17 * (i / 4) + n * .008, y - k - mh - bw * .09 * u, n * .026, bw * .1 * u)
        for (let i = 0; i < 4; i++) { const q = X + n * (.18 + i * .18); c.fillStyle = s.r() < lit ? '#ffd591' : tone(col, '#000000', .35); c.fillRect(q, y - k * .72, n * .07, k * .5); for (let r = 0; r < 4; r++) { c.fillStyle = s.r() < lit ? rgba('#ffd591', .9) : tone(col, '#000000', .3); c.fillRect(q, y + (r * .5 + .22) * bw * .8 * u, n * .07, bw * .24 * u) } }
        X += n * 1.01
      }
    }
    roofs(h * .72, 90, '#57507f', .08, 11); s.fog(h * .78, 200 * u, '#8775a8', .45)
    roofs(h * .82, 150, '#312d52', .16, 23); s.fog(h * .92, 160 * u, '#5a4f80', .35)
    const y = h * .84, m = '#0c0a18'
    s.poly(m, [0, h], [0, h * .99], [x - 340 * u, y + 40 * u], [x - 280 * u, y], [w, y - 26 * u], [w, h])
    c.fillStyle = m; c.fillRect(x + 230 * u, y - 130 * u, 96 * u, 140 * u); for (let i = 0; i < 4; i++) c.fillRect(x + (236 + i * 23) * u, y - 164 * u, 14 * u, 40 * u)
    const X = x - 40 * u, Y = y - 8 * u
    s.poly(m, [X - 6 * u, Y - 150 * u], [X - 118 * u, Y - 46 * u], [X - 92 * u, Y - 34 * u], [X - 104 * u, Y - 6 * u], [X - 40 * u, Y - 26 * u], [X + 10 * u, Y - 60 * u])
    s.line(m, 15, [X - 6 * u, Y - 78 * u], [X - 30 * u, Y - 36 * u], [X - 26 * u, Y]); s.line(m, 15, [X, Y - 78 * u], [X + 36 * u, Y - 46 * u], [X + 40 * u, Y - 2 * u]); s.line(m, 30, [X - 4 * u, Y - 84 * u], [X + 12 * u, Y - 134 * u]); s.line(m, 10, [X + 12 * u, Y - 134 * u], [X + 52 * u, Y - 104 * u]); s.dot(X + 24 * u, Y - 164 * u, 15 * u, m)
    return s.finish(8, .5)
  },
  // Bruecke, Laternen, der Fluss.
  Fantomas(s) {
    const { w, h, u } = s, x = w * s.f, y = h * .7, c = s.c
    s.sky([0, '#081319'], [.5, '#1d3f4b'], [.7, '#4c7674'], [1, '#0a161b'])
    s.glow(x - 120 * u, h * .56, 640 * u, '#a5d4c4', .5)
    for (let i = 0; i < 40; i++) { const bw = s.r(40, 110) * u; c.fillStyle = '#2f5557'; const X = i / 40 * w; c.fillRect(X, y - s.r(60, 150) * u, bw, 200 * u) }
    s.poly('#2f5557', [x - 330 * u, y], [x - 330 * u, y - 270 * u], [x - 300 * u, y - 270 * u], [x - 296 * u, y - 190 * u], [x - 254 * u, y - 190 * u], [x - 250 * u, y - 270 * u], [x - 220 * u, y - 270 * u], [x - 220 * u, y])
    s.fog(y - 30 * u, 170 * u, '#88b3a8', .5)
    const g = c.createLinearGradient(0, y, 0, h); g.addColorStop(0, '#5d8a86'); g.addColorStop(1, '#071015'); c.fillStyle = g; c.fillRect(0, y, w, h)
    const m = '#0a1519', t = y - 96 * u
    c.fillStyle = m; c.beginPath(); c.moveTo(0, t); c.lineTo(w, t); c.lineTo(w, y + 26 * u)
    for (let i = 9; i >= -9; i--) { const X = x + i * 250 * u; c.lineTo(X + 105 * u, y + 26 * u); c.bezierCurveTo(X + 95 * u, t + 10 * u, X - 95 * u, t + 10 * u, X - 105 * u, y + 26 * u) }
    c.lineTo(0, y + 26 * u); c.fill(); c.fillRect(0, t - 20 * u, w, 9 * u)
    for (let X = x % (14 * u); X < w; X += 14 * u) c.fillRect(X, t - 20 * u, 3 * u, 22 * u)
    for (let i = -8; i <= 4; i++) { const X = x + (i * 250 + 125) * u; s.line(m, 5, [X, t], [X, t - 120 * u]); s.glow(X, t - 128 * u, 170 * u, '#ffdf9e', .85); s.dot(X, t - 128 * u, 10 * u, '#fff5d9'); s.soft(6, () => { for (let k = 0; k < 14; k++) { s.c.fillStyle = rgba('#ffd993', .5 * (1 - k / 14)); s.c.fillRect(X - s.r(8, 26) * u, y + (44 + k * 21) * u, s.r(18, 52) * u, 5 * u) } }, 1, 'screen') }
    s.man(x + 10 * u, t + 2 * u, 176, m); s.poly(m, [x - 14 * u, t - 146 * u], [x + 34 * u, t - 146 * u], [x + 62 * u, t], [x - 40 * u, t])
    return s.finish(8, .55)
  },
  // Leuchtturm ueber der Brandung.
  Judex(s) {
    const { w, h, u } = s, x = w * s.f + 90 * u, c = s.c, top = h * .3
    s.sky([0, '#0a1220'], [.55, '#2c4560'], [.74, '#7f94a0'], [1, '#0b1520'])
    s.soft(40, () => { for (let i = 0; i < 40; i++) { s.c.fillStyle = rgba(s.r() < .5 ? '#0c1624' : '#5c7488', .4); s.c.beginPath(); s.c.ellipse(s.r(w), h * s.r(0, .55), s.r(160, 460) * u, s.r(18, 60) * u, 0, 0, TAU); s.c.fill() } })
    s.soft(12, () => { s.poly(rgba('#fff2c9', .5), [x, top], [x - 1600 * u, top - 250 * u], [x - 1600 * u, top + 20 * u]); s.poly(rgba('#fff2c9', .3), [x, top], [x + 1200 * u, top + 60 * u], [x + 1200 * u, top + 210 * u]) }, .9, 'screen')
    const g = c.createLinearGradient(0, h * .72, 0, h); g.addColorStop(0, '#6d8593'); g.addColorStop(1, '#0a141d'); c.fillStyle = g; c.fillRect(0, h * .72, w, h)
    s.soft(1.5, () => { for (let i = 0; i < 260; i++) { const k = s.r(); s.c.fillStyle = rgba('#d7e4ea', .05 + .2 * s.r()); s.c.fillRect(s.r(w), h * mix(.73, 1, k), mix(20, 170, k) * u, mix(1.4, 4, k) * u) } })
    s.ridge(h * .97, 60, 170, '#0b1219', 12, { sharp: 1, shape: X => { const d = (X - x) / u; return 250 / (1 + Math.exp(-(d + 190) / 26)) - (s.tall ? 0 : 20) } })
    const b = h * .8
    s.poly('#dfe3e2', [x - 24 * u, top + 34 * u], [x + 24 * u, top + 34 * u], [x + 44 * u, b], [x - 44 * u, b]); s.poly('rgba(10,18,30,.6)', [x + 2 * u, top + 34 * u], [x + 24 * u, top + 34 * u], [x + 44 * u, b], [x + 6 * u, b])
    for (const k of [.24, .62]) s.poly('#a83f36', [x - mix(24, 44, k) * u, mix(top + 34 * u, b, k)], [x + mix(24, 44, k) * u, mix(top + 34 * u, b, k)], [x + mix(24, 44, k + .17) * u, mix(top + 34 * u, b, k + .17)], [x - mix(24, 44, k + .17) * u, mix(top + 34 * u, b, k + .17)])
    c.fillStyle = '#10171f'; c.fillRect(x - 34 * u, top + 26 * u, 68 * u, 10 * u); c.fillRect(x - 20 * u, top - 24 * u, 40 * u, 50 * u); s.poly('#10171f', [x - 28 * u, top - 22 * u], [x, top - 58 * u], [x + 28 * u, top - 22 * u])
    s.dot(x, top, 15 * u, '#fffbe6'); s.glow(x, top, 330 * u, '#fff0c0', .95)
    return s.finish(8, .5)
  },
}

/** Szene, Titel je Sprache und Schrift auf dem Poster. */
const films = {
  1: ['Metropolis', 'Metropolis', 'Metropolis', '700 74px Bahnschrift', 6], 2: ['Nosferatu', 'Nosferatu', 'Nosferatu', '400 84px "Palatino Linotype"', 2],
  3: ['General', 'Der General', 'The General', '700 84px Rockwell, Georgia', 0], 4: ['Caligari', 'Das Cabinet des Dr. Caligari', 'The Cabinet of Dr. Caligari', '700 58px Georgia', 0],
  5: ['Mond', 'Die Reise zum Mond', 'A Trip to the Moon', 'italic 400 76px Georgia', 0], 6: ['Sherlock', 'Sherlock Jr.', 'Sherlock Jr.', '700 80px Bahnschrift', 0],
  7: ['Faust', 'Faust', 'Faust', '700 150px "Palatino Linotype"', 4], 8: ['Rakete', 'Frau im Mond', 'Woman in the Moon', '300 74px "Segoe UI"', 1],
  9: ['Golem', 'Der Golem', 'The Golem', '700 92px Georgia', 1], 10: ['Uhr', 'Safety Last!', 'Safety Last!', '900 78px "Segoe UI Black"', 0],
  11: ['Kerzen', 'Der müde Tod', 'Destiny', '400 80px "Palatino Linotype"', 2], 12: ['Wald', 'Die Nibelungen', 'Die Nibelungen', '700 72px "Palatino Linotype"', 1],
  20: ['Vampires', 'Les Vampires', 'Les Vampires', '700 80px Georgia', 1], 21: ['Fantomas', 'Fantômas', 'Fantômas', '700 88px Bahnschrift', 3], 22: ['Judex', 'Judex', 'Judex', '300 128px "Segoe UI"', 6],
}

const raised = { Rakete: .14, Vampires: .13, Wald: .12, General: .06, Caligari: .1, Golem: .04 }
const seeds = Object.fromEntries(Object.keys(scenes).map((k, i) => [k, 1000 + i * 731]))
const paint = (name, w, h) => scenes[name](new Stage(w, h, seeds[name]))

function poster(id, language, w = 400, h = 600) {
  const [scene, de, en, font, space] = films[id], picture = paint(scene, w, h), k = w / 600
  const canvas = document.createElement('canvas'), c = canvas.getContext('2d'); canvas.width = w; canvas.height = h
  // Steht das Motiv unten, rueckt es fuer den Titel etwas hoeher.
  c.drawImage(picture, 0, -h * (raised[scene] || 0))
  const g = c.createLinearGradient(0, h * .6, 0, h); g.addColorStop(0, 'rgba(0,0,0,0)'); g.addColorStop(.7, 'rgba(0,0,0,.72)'); g.addColorStop(1, 'rgba(0,0,0,.8)')
  c.fillStyle = '#050506'; c.fillRect(0, h * (1 - (raised[scene] || 0)), w, h)
  c.fillStyle = g; c.fillRect(0, h * .6, w, h)
  c.save(); c.scale(k, k); c.font = font; c.letterSpacing = space + 'px'; c.fillStyle = '#fbf7ee'; c.textAlign = 'center'; c.shadowColor = 'rgba(0,0,0,.5)'; c.shadowBlur = 16
  const size = +font.match(/(\d+)px/)[1], lines = [''], title = language === 'de' ? de : en
  for (const word of title.split(' ')) { const next = (lines.at(-1) + ' ' + word).trim(); if (lines.at(-1) && c.measureText(next).width > 520) lines.push(word); else lines[lines.length - 1] = next }
  lines.forEach((t, i) => c.fillText(t, 300, 852 - (lines.length - 1 - i) * size * 1.02, 540))
  c.restore()
  return canvas
}
