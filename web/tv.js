// Der Fernseher auf der Seite: Scart zum Ausprobieren, mit Pfeiltasten, Fernbedienung, Maus oder Finger.
const $ = (q, from = document) => from.querySelector(q), $$ = (q, from = document) => [...from.querySelectorAll(q)]
const root = document.documentElement, calm = matchMedia('(prefers-reduced-motion: reduce)')

const TV = (() => {
  const box = $('.tv'), glass = $('.glass'), D = JSON.parse($('#data').textContent), T = D.text, up = D.up
  const screens = Object.fromEntries($$('.screen', glass).map(s => [s.dataset.screen, s])), spoken = $('#spoken')
  const place = {}, state = { screen: 'home', film: 'm1', episode: 3, kids: false, vpn: true, kill: true, picked: false, favorites: new Set(), seen: new Set(), sleep: 0 }
  const listeners = []
  const tell = () => listeners.forEach(f => f(state))

  // ---- Bild und Licht: Beides wechselt zusammen, das alte bleibt, bis das neue geladen ist.
  const pics = $('.pics'), glow = $('.glow'), shades = {}
  let wanted
  function light(id, img) {
    // Winzig gemalt und gross gezogen: ein weicher Schein ohne teuren Weichzeichner.
    const c = document.createElement('canvas'), g = c.getContext('2d')
    c.width = 48; c.height = 27; g.globalAlpha = .035; g.imageSmoothingQuality = 'high'
    const small = document.createElement('canvas'); small.width = 32; small.height = 18
    small.getContext('2d').drawImage(img, 0, 0, 32, 18)
    for (let i = 0; i < 110; i++) { const r = 7.5 * Math.sqrt(i / 110), a = i * 2.4; g.drawImage(small, 8 + Math.cos(a) * r, 4.5 + Math.sin(a) * r * .6) }
    glow.append(shades[id] = c)
  }
  function picture(id) {
    if (wanted === id) return
    wanted = id
    const show = img => {
      if (wanted !== id) return
      if (img && !shades[id]) { light(id, img); shades[id].getBoundingClientRect() }
      $$('img', pics).forEach(x => x.classList.toggle('on', x === img))
      glow.classList.toggle('bare', !img)
      for (const n in shades) shades[n].classList.toggle('on', n === String(id))
    }
    if (!id) return show(null)
    let img = $(`img[data-id="${id}"]`, pics)
    if (!img) { img = new Image(); img.alt = ''; img.dataset.id = id; img.src = `${up}img/b-${id}.webp`; pics.append(img); img.getBoundingClientRect() }
    img.decode().then(() => show(img), () => show(img.naturalWidth ? img : null))
  }

  // ---- Fokus: Zeilen und Spalten je Ansicht, wie auf dem Fernseher.
  const rows = () => $$('[data-row]', screens[state.screen]).filter(r => r.offsetParent && !r.closest('[hidden]')).map(r => $$('[data-key]', r).filter(e => e.offsetParent)).filter(r => r.length)
  const at = () => $('.at', screens[state.screen])
  function focus(el, how = {}) {
    const s = screens[state.screen]
    if (!el || !s.contains(el)) return
    const old = at()
    if (old !== el) { old?.classList.remove('at'); el.classList.add('at') }
    place[state.screen] = el.dataset.key
    if (!how.still) reveal(el)
    if (state.screen === 'home' && el.dataset.film) hero(el.dataset.film, how.slow)
    // Als gewaehlt gilt eine Jahreszeit nur, wenn der Besucher sie angesteuert hat.
    if (state.screen === 'look' && el.dataset.skin) skin(el.dataset.skin, !how.auto)
    if (how.say) spoken.textContent = el.dataset.say || el.textContent.trim()
  }
  /** Schiebt die Reihe so, dass das Angesteuerte vorn steht. */
  function reveal(el) {
    const strip = el.closest('.strip')
    if (strip) {
      const unit = glass.clientWidth / 960, most = Math.max(0, strip.scrollWidth / unit - (960 - strip.offsetLeft / unit) + 40)
      strip.style.transform = `translateX(calc(var(--u) * ${-Math.min(el.offsetLeft / unit, most)}))`
    }
    const deck = el.closest('.deck')
    if (deck) deck.dataset.second = el.closest('[data-row]') !== $('[data-row]', deck)
  }
  const middle = el => { const r = el.getBoundingClientRect(); return [r.left + r.width / 2, r.top + r.height / 2] }

  function key(name, how = {}) {
    const all = rows(), now = at(), r = Math.max(0, all.findIndex(x => x.includes(now))), c = all[r]?.indexOf(now) ?? 0, step = { left: -1, right: 1 }[name]
    how = { say: true, slow: true, ...how }
    if (name === 'back') return back()
    if (name === 'ok') return now && press(now)
    if (state.screen === 'guide') return guide.key(name)
    if (state.screen === 'player') wake()
    const side = now?.closest('.side-bar')
    if (step) {
      if (side) return step > 0 && focus($('[data-key]:not(.side-bar *)', screens[state.screen]), how)
      if (all[r]?.[c + step]) return focus(all[r][c + step], how)
      const bar = $('.side-bar', screens[state.screen])
      if (step < 0 && bar) focus($('.here', bar) || $('[data-key]', bar), how)
      return
    }
    if (side) return focus($$('[data-key]', side.closest('.side-bar'))[$$('[data-key]', side.closest('.side-bar')).indexOf(now) + (name === 'down' ? 1 : -1)], how)
    const list = all.filter(x => !x[0].closest('.side-bar')), next = list[list.findIndex(x => x.includes(now)) + (name === 'down' ? 1 : -1)]
    if (!next) return
    // Reihen merken sich ihre Stelle nicht, gesucht wird das Naechste darunter oder darueber.
    const x = middle(now)[0]
    focus(next.reduce((a, b) => Math.abs(middle(b)[0] - x) < Math.abs(middle(a)[0] - x) - 1 ? b : a), how)
  }

  // ---- Startseite und Detailseite
  let rest
  const fill = (s, film) => { $('.title', s).textContent = film.name; $('.meta', s).textContent = film.meta; $('.plot', s).textContent = film.plot }
  function hero(id, slow) {
    state.film = id
    fill(screens.home, D.films[id])
    clearTimeout(rest)
    if (slow) rest = setTimeout(picture, 120, D.films[id].art); else picture(D.films[id].art)
  }
  function detail(id) {
    const s = screens.detail, film = D.films[id], show = id === 's1', left = D.left[id]
    state.film = id
    fill(s, film)
    s.classList.toggle('film', !show)
    $('[data-key=play] span', s).textContent = left ? T.resume + (show ? '  ' + T.mark : '') : T.play
    $('[data-key=again]', s).hidden = !left
    heart(); watched()
  }
  const heart = () => $('[data-key=heart]', screens.detail).classList.toggle('full', state.favorites.has(state.film))
  function watched() {
    const b = $('[data-key=seen]', screens.detail), on = state.seen.has(state.film)
    b.classList.toggle('set', on); $('span', b).textContent = on ? T.seen : T.unseen
  }

  // ---- Player
  const player = screens.player
  let clock = 0, long = 2400, ticking, sleeping, playing = true, live = false, home = 'detail'
  const mmss = s => { const h = s / 3600 | 0, m = s / 60 % 60 | 0; return (h ? h + ':' + String(m).padStart(2, '0') : m) + ':' + String(s % 60 | 0).padStart(2, '0') }
  function time() {
    $('.passed', player).textContent = live ? T.live : mmss(clock); $('.remains', player).textContent = live ? '' : '−' + mmss(long - clock)
    $('.line i', player).style.transform = `scaleX(${live ? 1 : clock / long})`
  }
  function wake() { player.classList.remove('quiet'); clearTimeout(sleeping); sleeping = setTimeout(() => player.classList.add('quiet'), 4500) }
  function play(what) {
    live = !!what.channel; home = what.home || 'detail'
    long = what.long || 2400; clock = what.from || 0; playing = true
    $('.name', player).textContent = what.name; $('.sub', player).textContent = what.sub
    $('[data-key=next]', player).hidden = !what.episode
    if (what.episode) state.episode = what.episode
    player.classList.remove('paused')
    place.player = 'pause'
    show('player', { art: what.art })
    time(); wake()
  }
  // Der Einschlaf-Timer: jedes OK stellt ihn weiter, nach 90 Minuten ist er wieder aus.
  const naps = [15, 30, 45, 60, 90]
  const nap = () => { $('[data-key=sleep] span', player).textContent = state.sleep ? T.sleepLeft.replace('%', Math.ceil(state.sleep / 60)) : T.sleep }
  const episode = (n, from = 0) => play({ name: D.films.s1.name, sub: `${T.season} 1, ${T.episode} ${n}  ·  ${D.episodes[n - 1][0]}`, art: D.episodes[n - 1][1], from, episode: n })
  function resume(again) {
    const id = state.film, film = D.films[id], left = D.left[id]
    if (id === 's1') return episode(3, again ? 0 : left[0])
    play({ name: film.name, sub: film.meta, art: film.art, from: again || !left ? 0 : left[0], long: left?.[1] || film.long })
  }
  setInterval(() => {
    if (state.screen !== 'player' || !playing || document.hidden || !visible) return
    clock++
    if (state.sleep) { nap(); if (!--state.sleep) { playing = false; player.classList.add('paused'); nap() } }
    if (!live && clock >= long && state.episode < 6) return episode(state.episode + 1)
    time()
  }, 1000)

  // ---- TV-Guide: Zeiten von jetzt an, die Sendungen sind erfunden.
  const guide = (() => {
    const HALF = 30, SPAN = 4 * HALF, s = screens.guide, body = $('.channels', s), start = new Date()
    const now = start.getHours() * 60 + start.getMinutes(), base = Math.floor(now / HALF) * HALF, minutes = now - base
    const clockOf = m => { const t = (base + m + 2880) % 1440; return `${String(Math.floor(t / 60)).padStart(2, '0')}:${String(t % 60).padStart(2, '0')}` }
    // Jeder Sender beginnt irgendwo vor jetzt und laeuft sechs Stunden weiter.
    const plan = D.channels.map(([, list], n) => {
      const begin = -[20, 45, 0, 30, 10, 60][n], out = []
      for (let i = 0, t = begin; t < 3 * SPAN; i++) { const [title, long] = list[i % list.length]; out.push({ title, from: t, to: t += long }) }
      // Und was vorher lief, zwei Seiten weit zurueck.
      for (let i = list.length - 1, t = begin; t > -2 * SPAN; i += list.length - 1) { const [title, long] = list[i % list.length]; out.unshift({ title, to: t, from: t -= long }) }
      return out
    })
    const keeps = n => D.channels[n][3], past = p => p.to <= minutes
    let row = 0, when = minutes, page = -1
    const chosen = () => plan[row].find(p => when >= p.from && when < p.to)
    function draw(say) {
      const first = Math.floor(when / SPAN) * SPAN
      if (first !== page) {
        page = first
        $$('.hours span', s).forEach((e, i) => { e.textContent = clockOf(first + i * HALF) })
        $$('.shows', body).forEach((cell, n) => cell.replaceChildren(...plan[n].filter(p => p.from < first + SPAN && p.to > first).map(p => {
          const e = document.createElement('div'), l = Math.max(0, p.from - first), r = Math.min(SPAN, p.to - first)
          e.style.left = l / SPAN * 100 + '%'; e.style.width = (r - l) / SPAN * 100 + '%'
          e.classList.toggle('gone', past(p) && !keeps(n)); e.dataset.from = p.from; e.append(Object.assign(document.createElement('span'), { textContent: p.title }))
          return e
        })))
        const line = $('.now', s)
        line.hidden = first !== 0
        line.style.left = minutes / SPAN * 100 + '%'
      }
      const p = chosen()
      $$('.channel', body).forEach((c, n) => { c.classList.toggle('at', n === row); $$('.shows div', c).forEach(e => e.classList.toggle('on', n === row && +e.dataset.from === p.from)) })
      $('.when', s).textContent = when === minutes ? T.now : `${clockOf(p.from)} – ${clockOf(p.to)}`
      $('.what', s).textContent = p.title
      $('.again', s).hidden = !past(p)
      $('.help', s).textContent = past(p) ? T.guidePast : keeps(row) ? T.guideArchive : T.guideHelp
      $('.clock', s).textContent = clockOf(when)
      if (say) spoken.textContent = `${D.channels[row][0]}, ${p.title}, ${clockOf(p.from)}`
      tell()
    }
    return {
      draw, get later() { return when >= SPAN },
      jump() { when = when >= SPAN ? minutes : minutes + SPAN; draw() },
      reset() { row = 0; when = minutes; draw() },
      key(name) {
        if (name === 'up') row = Math.max(0, row - 1)
        if (name === 'down') row = Math.min(plan.length - 1, row + 1)
        if (when < minutes && !keeps(row)) when = minutes
        const p = chosen(), before = plan[row].find(q => q.to === p.from), running = q => q.from <= minutes && q.to > minutes
        if (name === 'right') when = when < minutes && running(plan[row].find(q => q.from === p.to)) ? minutes : Math.min(3 * SPAN - 1, p.to)
        if (name === 'left' && before) when = when > minutes ? running(p) || running(before) ? minutes : before.from : keeps(row) ? before.from : minutes
        draw(true)
      },
      point(channel, from) {
        row = channel
        const p = from === undefined ? chosen() : plan[row].find(q => q.from === from)
        when = past(p) ? keeps(row) ? p.from : minutes : p.from <= minutes ? minutes : from ?? when
        draw()
      },
      open() {
        const [name, , art] = D.channels[row], p = chosen()
        if (past(p)) return play({ name: p.title, sub: `${name}  ·  ${clockOf(p.from)}`, art, long: (p.to - p.from) * 60, home: 'guide' })
        play({ name, sub: plan[row].find(q => minutes >= q.from && minutes < q.to).title, art, channel: true, home: 'guide' })
      },
    }
  })()

  // ---- Jahreszeiten
  const motif = $('.motif'), pen = motif.getContext('2d')
  let motion = !calm.matches, wind = 40, last = 0, blowing, visible = true
  const paint = () => { const k = motif.width / 960; pen.setTransform(k, 0, 0, k, 0, 0); Skins.draw(pen, 960, 540, root.dataset.skin, wind) }
  function blow(now) {
    blowing = requestAnimationFrame(blow)
    if (now - last < 48) return
    wind += Math.min(now - last, 100) / 1000; last = now
    paint()
  }
  function run() {
    cancelAnimationFrame(blowing)
    const awake = visible && !document.hidden
    if (motion && awake && root.dataset.skin !== 'Standard' && state.screen !== 'player' && state.screen !== 'guide') blowing = requestAnimationFrame(blow)
    globe.run(awake && state.screen === 'vpn')
  }
  function skin(name, picked = true) {
    if (picked) state.picked = true
    const real = name === 'Auto' ? Skins.season() : name
    if (root.dataset.skin !== real) { root.dataset.skin = real; paint(); run() }
    $$('.skin', screens.look).forEach(e => e.classList.toggle('set', e.dataset.skin === name))
    tell()
  }

  // ---- VPN
  const globe = Globe($('.globe'), T.stops)
  function vpn() {
    const s = screens.vpn, now = state.vpn ? state.kill ? 'safe' : 'open' : state.kill ? 'blocked' : 'off', t = T.vpn[now]
    $('.title', s).textContent = t[0]; $('.plot', s).textContent = t[1]
    $('[data-key=connect] span', s).textContent = state.vpn ? T.disconnect : T.connect
    $('.switch', s).classList.toggle('on', state.kill)
    $$('.facts b', s).forEach((e, i) => { e.textContent = t[2][i] })
    globe.set(now, state.kill)
    tell()
  }

  // ---- Ansichten wechseln
  const first = { home: 'm1', detail: 'play', player: 'pause', look: 'Winter', profiles: 'anna', vpn: 'connect' }
  function show(name, how = {}) {
    if (name === 'home') $('.deck', screens.home).classList.toggle('kids', state.kids)
    if (name !== state.screen) {
      state.from = state.screen
      screens[state.screen].classList.remove('on'); screens[name].classList.add('on')
      state.screen = name
    }
    glass.dataset.screen = name
    if (name === 'home') {
      const el = $(`[data-key="${how.key || place.home || 'm1'}"]`, screens.home)
      focus(el?.offsetParent ? el : $('.posters [data-key]', screens.home))
    }
    else if (name === 'detail') { detail(how.film || state.film); picture(D.films[state.film].art); const el = $(`[data-key="${how.key || 'play'}"]`, screens.detail); focus(el); focus($('[data-key=e3]', screens.detail)); focus(el) }
    else if (name === 'player') { picture(how.art || wanted); focus($('[data-key=pause]', player)) }
    else {
      picture(null)
      if (name === 'guide') guide.draw(); else focus($(`[data-key="${how.key || place[name] || first[name]}"]`, screens[name]) || $('[data-key]', screens[name]), { auto: true })
      if (name === 'vpn') vpn()
    }
    run(); tell()
  }
  function back() {
    const to = { player: home, detail: 'home', home: 'profiles' }[state.screen] || 'home'
    if (to === 'home' && state.screen === 'home') return
    show(to, to === 'home' ? { key: state.film } : {})
  }

  function press(el) {
    const k = el.dataset.key
    el.classList.add('down'); setTimeout(() => el.classList.remove('down'), 110)
    if (el.dataset.go) { if (el.dataset.go !== state.screen) show(el.dataset.go); return }
    if (state.screen === 'guide') return guide.open()
    if (state.screen === 'home') return show('detail', { film: el.dataset.film })
    if (state.screen === 'look') return k === 'motion' ? (motion = !motion, el.textContent = motion ? T.motionOn : T.motionOff, run()) : focus(el)
    if (state.screen === 'profiles') { state.kids = k === 'mia'; place.home = undefined; return show('home') }
    if (state.screen === 'vpn') { if (k === 'connect') state.vpn = !state.vpn; if (k === 'kill') state.kill = !state.kill; return vpn() }
    if (state.screen === 'detail') {
      if (k === 'play' || k === 'again') return resume(k === 'again')
      if (k === 'heart') { state.favorites.has(state.film) ? state.favorites.delete(state.film) : state.favorites.add(state.film); return heart() }
      if (k === 'seen') { state.seen.has(state.film) ? state.seen.delete(state.film) : state.seen.add(state.film); return watched() }
      if (k[0] === 'e') return episode(+k.slice(1), k === 'e3' ? D.left.s1[0] : 0)
      return
    }
    wake()
    if (k === 'pause') { playing = !playing; player.classList.toggle('paused', !playing) }
    if (k === 'next') episode(state.episode % 6 + 1)
    if (k === 'subs') player.classList.toggle('subs')
    if (k === 'sleep') { state.sleep = (naps.find(n => n * 60 > state.sleep) || 0) * 60; nap() }
  }

  // ---- Maus, Finger, Fernbedienung, Tasten
  const target = e => e.target.closest('[data-key]')
  glass.addEventListener('pointermove', e => {
    if (e.pointerType !== 'mouse') return
    if (state.screen === 'player') wake()
    const el = target(e)
    if (el && !el.classList.contains('at') && state.screen !== 'look') focus(el, { still: true, slow: true })
  })
  glass.addEventListener('click', e => {
    if (state.screen === 'guide') {
      const row = e.target.closest('.channel')
      if (!row) return
      const again = row.classList.contains('at') && (e.target.closest('.shows div')?.classList.contains('on') ?? true)
      guide.point($$('.channel', row.parentNode).indexOf(row), e.target.closest('.shows div') ? +e.target.closest('.shows div').dataset.from : undefined)
      if (again) guide.open()
      return
    }
    const el = target(e)
    if (!el) return state.screen === 'player' && key('ok')
    const ready = el.classList.contains('at')
    focus(el, { still: ready })
    // Auf der Startseite waehlt der erste Fingertipp nur aus, sonst saehe man das Bild nie.
    if (ready || state.screen !== 'home' || el.dataset.go) press(el)
  })
  const names = { ArrowLeft: 'left', ArrowRight: 'right', ArrowUp: 'up', ArrowDown: 'down', Enter: 'ok', Escape: 'back', Backspace: 'back' }
  const lamps = Object.fromEntries($$('.remote [data-press]').map(b => [b.dataset.press, b]))
  document.addEventListener('keydown', e => {
    const name = names[e.key], mine = document.activeElement === box, free = document.activeElement === document.body
    if (!name || e.altKey || e.ctrlKey || e.metaKey || e.shiftKey) return
    // Hoch und runter scrollen die Seite, solange der Fernseher nicht angewaehlt ist.
    if (!mine && !(free && visible && (name === 'left' || name === 'right'))) return
    e.preventDefault()
    // Geht ein Loslassen verloren, leuchtet trotzdem nur die letzte Taste.
    for (const n in lamps) lamps[n].classList.toggle('down', n === name)
    if (e.repeat && (name === 'ok' || name === 'back')) return
    key(name)
  })
  document.addEventListener('keyup', e => lamps[names[e.key]]?.classList.remove('down'))
  addEventListener('blur', () => Object.values(lamps).forEach(b => b.classList.remove('down')))
  for (const n in lamps) lamps[n].addEventListener('click', () => key(n))

  // ---- Groesse und Sichtbarkeit
  function size() {
    motif.width = Math.round(glass.clientWidth * Math.min(devicePixelRatio, 1.5)); motif.height = Math.round(motif.width * 9 / 16)
    paint(); globe.size()
  }
  new ResizeObserver(size).observe(glass)
  new IntersectionObserver(([e]) => { visible = e.isIntersecting; run() }).observe(box)
  document.addEventListener('visibilitychange', run)

  if (!motion) $('[data-key=motion]', screens.look).textContent = T.motionOff
  hero('m1')
  return { show, key, skin, state, listen: f => { listeners.push(f); f(state) }, guide, episode, vpn, D }
})()
