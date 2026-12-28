// Farben und Motive der Jahreszeiten, eins zu eins aus der App (Skins.kt).
const Skins = (() => {
  const accent = { Spring: '195,226,180', Summer: '243,219,155', Autumn: '232,175,137', Winter: '186,220,244' }
  const south = ['Australia/', 'Antarctica/', 'Pacific/Auckland', 'Pacific/Fiji', 'America/Argentina', 'America/Buenos_Aires', 'America/Sao_Paulo', 'America/Santiago', 'America/Montevideo', 'America/Asuncion', 'Africa/Johannesburg', 'Africa/Harare', 'Africa/Maputo', 'Africa/Windhoek']
  function season(date = new Date(), zone = Intl.DateTimeFormat().resolvedOptions().timeZone || '') {
    const month = (date.getMonth() + (south.some(s => zone.startsWith(s)) ? 6 : 0)) % 12
    return ['Winter', 'Spring', 'Summer', 'Autumn'][Math.floor((month + 1) % 12 / 3)]
  }
  const { sin, cos, abs, floor, min, max } = Math, TAU = Math.PI * 2
  const clamp = k => max(0, min(1, k))
  const chance = (i, salt) => { const x = sin(i * 127.1 + salt * 311.7) * 43758.5453; return x - floor(x) }
  const edge = k => clamp(k / .12) * clamp((1 - k) / .2)
  const clear = x => clamp((x - .5) / .22)
  function draw(c, w, h, skin, t) {
    c.clearRect(0, 0, w, h)
    if (!accent[skin]) return
    const u = max(w, 700) / 960, ink = a => `rgba(${accent[skin]},${a})`
    c.lineCap = 'round'
    if (skin === 'Spring') for (let i = 0; i < 46; i++) {
      const x = w * (.56 + .46 * (i + chance(i, 1)) / 46)
      const tall = h * (.10 + .28 * chance(i, 2)) * (.35 + .65 * clamp((x / w - .56) / .44))
      const lean = (sin(t * .5 + i * .35) * .5 + chance(i, 3) - .35) * 34 * u, a = (.10 + .18 * chance(i, 4)) * clear(x / w)
      c.strokeStyle = ink(a); c.lineWidth = 1.2 * u
      c.beginPath(); c.moveTo(x, h); c.quadraticCurveTo(x, h - tall * .6, x + lean, h - tall); c.stroke()
      if (i % 3 === 0) { c.fillStyle = ink(a * 1.9); c.beginPath(); c.arc(x + lean, h - tall, 1.7 * u, 0, TAU); c.fill() }
    }
    if (skin === 'Summer') for (let i = 0; i < 13; i++) {
      const y = h * (.60 + .034 * i), a = .05 + .17 * max(0, 1 - abs(i - 5) / 8)
      const g = c.createLinearGradient(0, 0, w, 0); g.addColorStop(.5, ink(0)); g.addColorStop(1, ink(a))
      c.strokeStyle = g; c.lineWidth = 1.2 * u; c.beginPath()
      for (let x = w * .3; x < w + 12 * u; x += 12 * u) c.lineTo(x, y + sin(x / (74 * u) + t * .55 + i * .8) * cos(x / (190 * u) - t * .2 + i) * 7.5 * u * clamp((x / w - .3) / .7))
      c.stroke()
    }
    if (skin === 'Autumn') for (let i = 0; i < 24; i++) {
      const fall = (chance(i, 1) + t * (.012 + .014 * chance(i, 2))) % 1
      const x = w * (.50 + .56 * chance(i, 3)) + sin(t * .4 + i) * 26 * u - fall * 60 * u, y = h * (fall * 1.1 - .05)
      const turn = t * (.35 + .5 * chance(i, 4)) + i, half = (6 + 7 * chance(i, 5)) * u, dx = cos(turn) * half, dy = sin(turn) * half
      const wide = .35 + .65 * abs(cos(t * .45 + i * 2.1))
      c.strokeStyle = ink((.14 + .30 * chance(i, 6)) * edge(fall) * clear(x / w)); c.lineWidth = 1.1 * u
      c.beginPath(); c.moveTo(x - dx, y - dy); c.quadraticCurveTo(x - dy * wide, y + dx * wide, x + dx, y + dy); c.quadraticCurveTo(x + dy * wide, y - dx * wide, x - dx, y - dy)
      c.moveTo(x - dx * 1.55, y - dy * 1.55); c.lineTo(x + dx * .55, y + dy * .55); c.stroke()
    }
    if (skin === 'Winter') for (let i = 0; i < 70; i++) {
      const near = chance(i, 1), fall = (chance(i, 2) + t * (.010 + .022 * near)) % 1
      const x = w * (.44 + .58 * chance(i, 3)) + sin(t * .3 + i * 1.7) * (6 + 12 * near) * u
      c.fillStyle = ink((.14 + .34 * near) * edge(fall) * clear(x / w)); c.beginPath(); c.arc(x, h * fall, (.7 + 1.3 * near * near) * u, 0, TAU); c.fill()
    }
  }
  return { season, draw }
})()
