// Die Weltkugel der VPN-Seite, nachgebaut nach ui/Globe.kt. LAND kommt aus res/raw/land.bin (tools/web/build.js schreibt land.js).
const Globe = (() => {
  const { sin, cos, asin, atan2, acos, sqrt, hypot, abs, min, max, PI } = Math, RAD = PI / 180, W = 392, H = 280
  const vec = (lat, lon) => { const a = lat * RAD, o = lon * RAD; return [cos(a) * cos(o), cos(a) * sin(o), sin(a)] }
  const dot = (a, b) => a[0] * b[0] + a[1] * b[1] + a[2] * b[2]
  const apart = (a, b) => acos(max(-1, min(1, dot(a, b))))
  const between = (a, b, t) => { const w = apart(a, b), p = sin((1 - t) * w) / sin(w), q = sin(t * w) / sin(w); return a.map((x, i) => x * p + b[i] * q) }
  // Zuhause, VPN in Island, Quelle in Kanada: weit genug auseinander, dass man den Weg sieht.
  const spots = { home: vec(52.5, 13.4), vpn: vec(64.1, -21.9), source: vec(45.5, -73.6) }

  let dots
  function land() {
    if (dots) return dots
    const bits = Uint8Array.from(atob(LAND), c => c.charCodeAt(0)), all = bits.length * 8
    dots = []
    for (let i = 0; i < all; i++) if (bits[i >> 3] >> (i & 7) & 1) {
      const up = 1 - 2 * (i + .5) / all, lon = (i * 137.50776405003785 % 360 - 180) * RAD, r = sqrt(1 - up * up)
      dots.push([r * cos(lon), r * sin(lon), up])
    }
    return dots
  }

  return function (canvas, labels) {
    const pen = canvas.getContext('2d'), ground = document.createElement('canvas'), brush = ground.getContext('2d')
    const eye = { lat: 30, lon: -70, zoom: 1 }, calm = matchMedia('(prefers-reduced-motion: reduce)')
    let from = { ...eye }, to = { ...eye }, turned = 1, grow = 0, time = 0, last = 0, k = 1, dirty = true, running, state = 'safe', kill = true, accent, ink

    const goals = { safe: { lat: 42, lon: -25, zoom: 1.04 }, blocked: { lat: 38, lon: 8, zoom: 1 } }
    const goal = () => state === 'blocked' ? goals.blocked : goals.safe
    const view = () => {
      const a = eye.lat * RAD, o = eye.lon * RAD, r = H * .46 * eye.zoom
      const front = [cos(a) * cos(o), cos(a) * sin(o), sin(a)], east = [-sin(o), cos(o), 0], north = [-sin(a) * cos(o), -sin(a) * sin(o), cos(a)]
      return { r, front, east, north, at(v, high = 1) {
        const x = dot(v, east) * high, y = dot(v, north) * high
        return dot(v, front) < 0 && x * x + y * y < 1 ? null : [W / 2 + x * r, H / 2 - y * r]
      } }
    }
    function paintLand(v) {
      brush.setTransform(k, 0, 0, k, 0, 0); brush.clearRect(0, 0, W, H); brush.fillStyle = '#fff'
      const s = 1.05 + .25 * eye.zoom
      for (const p of land()) {
        const depth = dot(p, v.front)
        if (depth < .04) continue
        const x = dot(p, v.east) * v.r, y = dot(p, v.north) * v.r
        if (abs(x) > W / 2 || abs(y) > H / 2) continue
        const edge = 1 - max(abs(x) / W * 2, abs(y) / H * 2) ** 4
        brush.globalAlpha = (24 + 23 * min(4, max(0, min(depth, edge * 1.1) * 5 | 0))) / 255
        brush.fillRect(W / 2 + x - s / 2, H / 2 - y - s / 2, s, s)
      }
      brush.globalAlpha = 1
      brush.strokeStyle = accent; brush.globalAlpha = max(0, 1.6 - eye.zoom) * .4
      brush.beginPath(); brush.arc(W / 2, H / 2, v.r, 0, PI * 2); brush.stroke(); brush.globalAlpha = 1
      dirty = false
    }
    function draw() {
      const v = view()
      if (dirty) paintLand(v)
      pen.setTransform(1, 0, 0, 1, 0, 0); pen.clearRect(0, 0, canvas.width, canvas.height); pen.drawImage(ground, 0, 0)
      pen.setTransform(k, 0, 0, k, 0, 0); pen.lineCap = 'round'
      const leg = (a, b) => t => {
        const far = apart(a, b), p = v.at(between(a, b, t), 1 + min(.4, .05 + far * .22) / sqrt(eye.zoom) * sin(PI * t))
        const f = v.at(a), g = v.at(b)
        if (!p || !f || !g) return p
        const long = hypot(g[0] - f[0], g[1] - f[1]) || 1, nx = -(g[1] - f[1]) / long, ny = (g[0] - f[0]) / long
        const hop = min(46, 10 + v.r * far * .3) * sin(PI * t) * (ny > 0 ? -1 : 1)
        return [p[0] + nx * hop, p[1] + ny * hop]
      }
      const arc = (way, until, alpha, width, dash = []) => {
        if (until <= 0) return
        const path = new Path2D(); let open = false
        for (let i = 0; i <= 48; i++) { const p = way(until * i / 48); if (!p) { open = false; continue } open ? path.lineTo(...p) : path.moveTo(...p); open = true }
        pen.setLineDash([]); pen.globalAlpha = width > 4 ? 0 : .85; pen.strokeStyle = ink; pen.lineWidth = width + 6; pen.stroke(path)
        pen.setLineDash(dash); pen.lineCap = dash.length ? 'butt' : 'round'; pen.globalAlpha = alpha; pen.strokeStyle = accent; pen.lineWidth = width; pen.stroke(path)
        pen.setLineDash([]); pen.lineCap = 'round'
      }
      const comets = (way, until, width) => {
        if (calm.matches) return
        for (let n = 0; n < 2; n++) {
          const head = (time * .42 + n / 2) % 1 * 1.25; let old
          for (let i = 0; i <= 12; i++) {
            const s = head - .22 * (1 - i / 12), p = s < 0 || s > until ? null : way(s), f = i / 12
            if (old && p) { pen.globalAlpha = f * f; pen.lineWidth = width * (.35 + .65 * f); pen.beginPath(); pen.moveTo(...old); pen.lineTo(...p); pen.stroke() }
            old = p
          }
          if (old && head <= until) { pen.fillStyle = accent; pen.globalAlpha = 1; pen.beginPath(); pen.arc(...old, width * .85, 0, PI * 2); pen.fill() }
        }
      }
      const { home, vpn, source } = spots, tunnel = leg(home, vpn), onward = leg(vpn, source), direct = leg(home, source)
      pen.strokeStyle = accent
      const through = state === 'safe' || state === 'open', a = min(1, grow * 2), b = max(0, grow * 2 - 1)
      if (through) {
        if (!kill) arc(direct, 1, .6 * grow, 2, [6, 5])
        arc(onward, b, .8, 2)
        for (const [w, alpha] of [[18, .07], [11, .11], [6, .18]]) arc(tunnel, a, alpha, w)
        arc(tunnel, a, .9, 2.2)
        comets(tunnel, a, 3.6); comets(onward, b, 2.8)
      } else if (state === 'off') { arc(direct, grow, .8, 2); comets(direct, grow, 2.8) } else arc(direct, 1, .6 * grow, 2, [6, 5])

      const mark = (s, bright, label, up, show = 1) => {
        const p = v.at(s)
        if (!p || dot(s, v.front) < 0 || show <= 0) return
        pen.globalAlpha = 1; pen.fillStyle = ink; pen.beginPath(); pen.arc(...p, 6.5, 0, PI * 2); pen.fill()
        pen.fillStyle = accent; pen.globalAlpha = bright ? 1 : .65; pen.beginPath(); pen.arc(...p, 4, 0, PI * 2); pen.fill()
        pen.globalAlpha = 1; pen.font = '500 13px Roboto, sans-serif'; pen.textAlign = 'center'; pen.lineWidth = 4; pen.strokeStyle = ink; pen.lineJoin = 'round'
        const y = p[1] + (up ? -16 : 27)
        pen.strokeText(label, p[0], y); pen.fillText(label, p[0], y); pen.strokeStyle = accent
      }
      mark(source, false, labels.source, false, through ? b * 4 - 2.4 : 1)
      if (through) mark(vpn, true, labels.vpn, true, grow - .4)
      mark(home, state === 'off', labels.home, false)
      const h = v.at(home)
      if (kill && h) {
        pen.fillStyle = accent
        if (state === 'blocked') for (let i = 0; i < 12; i++) { const t = (24 + i * 30) * RAD; pen.globalAlpha = .75; pen.beginPath(); pen.arc(h[0] + cos(t) * 7.7, h[1] + sin(t) * 7.7, 1.3, 0, PI * 2); pen.fill() }
        pen.globalAlpha = .9; pen.lineWidth = 1.5; pen.beginPath(); pen.arc(...h, 11, 0, PI * 2); pen.stroke()
      }
      pen.globalAlpha = 1
    }
    const ease = t => t < .5 ? 4 * t ** 3 : 1 - (-2 * t + 2) ** 3 / 2
    function frame(now) {
      running = requestAnimationFrame(frame)
      const busy = turned < 1 || grow < 1
      if (!busy && now - last < 30) return
      const step = min(100, now - last) / 1000
      last = now; time += step
      if (turned < 1) {
        turned = min(1, turned + step / 1.3)
        const e = ease(turned)
        for (const n in eye) eye[n] = from[n] + (to[n] - from[n]) * e
        dirty = true
      }
      grow = min(1, grow + step / 1.6)
      draw()
      if (calm.matches && !busy) { cancelAnimationFrame(running); running = 0 }
    }
    function colors() {
      const s = getComputedStyle(document.documentElement)
      accent = s.getPropertyValue('--accent').trim(); ink = s.getPropertyValue('--ink').trim(); dirty = true
    }
    const api = {
      size() {
        const w = canvas.clientWidth
        if (!w) return
        k = w / W * min(devicePixelRatio, 2)
        for (const c of [canvas, ground]) { c.width = W * k; c.height = H * k }
        dirty = true
        if (!running && accent) draw()
      },
      set(next, withKill) {
        if (next !== state) { grow = 0; state = next }
        kill = withKill
        // Dreht vom gerade sichtbaren Stand aus weiter, auch mitten in einer Drehung.
        from = { ...eye }; to = goal(); turned = 0
        if (calm.matches) { Object.assign(eye, to); turned = grow = 1; dirty = true }
        if (canvas.isConnected && accent && !running) draw()
      },
      run(on) {
        cancelAnimationFrame(running); running = 0
        if (!on) return
        colors(); api.size(); last = performance.now()
        running = requestAnimationFrame(frame)
      },
    }
    return api
  }
})()
