// Der Fernseher auf der Seite: Scart zum Ausprobieren, mit Pfeiltasten, Fernbedienung, Maus oder Finger.
const $ = (q, from = document) => from.querySelector(q), $$ = (q, from = document) => [...from.querySelectorAll(q)]
const root = document.documentElement, calm = matchMedia('(prefers-reduced-motion: reduce)')

const TV = (() => {
  const box = $('.tv'), glass = $('.glass'), D = JSON.parse($('#data').textContent), T = D.text, up = D.up
  const screens = Object.fromEntries($$('.screen', glass).map(s => [s.dataset.screen, s])), spoken = $('#spoken')
  const state = { screen: 'home', film: 'm1', episode: 3, kids: false, vpn: true, kill: true, picked: false, favorites: new Set(['m2', 'm6']), seen: new Set(), sleep: 0, show: 's1', typed: '' }
  const listeners = []
  const tell = () => listeners.forEach(f => f(state))
  // Das Menue ist ueberall dasselbe.
  const menu = $('.side-bar', screens.home)
  $$('.side-bar', glass).forEach(b => {
    if (b === menu) return
    b.append(...[...menu.children].map(x => x.cloneNode(true)))
    $$('b', b).forEach(e => e.classList.toggle('here', e.dataset.go === b.dataset.here))
  })
  const walls = ['movies', 'series', 'debrid'], heroes = ['home', ...walls]
  let origin = 'home', toasting
  const toast = $('.toast', glass)
  /** Was es nur in der echten App gibt, sagt das auch. */
  function say(text) { toast.textContent = spoken.textContent = text; toast.classList.add('on'); clearTimeout(toasting); toasting = setTimeout(() => toast.classList.remove('on'), 2200) }

  // ---- Poster fuer Filme, Serien, Debrid, Favoriten und Suche. Kinder sehen nur Freigegebenes.
  const safe = $$('.posters [data-key]', screens.home).map(e => e.dataset.key)
  const allowed = ids => state.kids ? ids.filter(id => safe.includes(id)) : ids
  function card(id) {
    const e = document.createElement('div'), pic = document.createElement('div'), img = new Image(240, 360)
    e.className = 'tile'; e.dataset.key = id; e.dataset.film = id; e.dataset.say = D.films[id].name
    pic.className = 'pic'; img.alt = ''; img.src = `${up}img/p-${D.covers[id]}.webp`
    pic.append(img); e.append(pic)
    return e
  }
  const row = (cards, cls) => { const e = document.createElement('div'); e.className = cls; e.dataset.row = ''; e.append(...cards); return e }
  const rack = (cards, wide) => Array.from({ length: Math.ceil(cards.length / wide) }, (_, i) => row(cards.slice(i * wide, i * wide + wide), 'line-up'))
  function station(n) {
    const e = document.createElement('div'), pic = document.createElement('div')
    e.className = 'tile station'; e.dataset.key = 'c' + n; e.dataset.say = D.channels[n][0]
    pic.className = 'pic'; pic.textContent = D.channels[n][0]; e.append(pic)
    return e
  }
  const plain = s => s.toLowerCase().normalize('NFD').replace(/[\u0300-\u036f]/g, '')
  const render = {
    favorites() {
      const ids = allowed([...state.favorites]).reverse().slice(0, 12)
      $('.cards', screens.favorites).replaceChildren(...rack(ids.map(card), 6)); $('.plot', screens.favorites).hidden = ids.length > 0
    },
    search() {
      const s = screens.search, q = plain(state.typed.trim()), field = $('.field span', s)
      const films = q ? allowed(Object.keys(D.films)).filter(id => plain(D.films[id].name).split(/[ .-]+/).some((_, i, w) => w.slice(i).join(' ').startsWith(q))) : []
      const stations = q ? D.channels.map((_, n) => n).filter(n => plain(D.channels[n][0]).split(' ').some(w => w.startsWith(q))) : []
      field.textContent = state.typed || T.hint; field.classList.toggle('empty', !state.typed)
      $('.cards', s).replaceChildren(...rack([...films.map(card), ...stations.map(station)].slice(0, 8), 4))
      $('.plot', s).hidden = !q || films.length + stations.length > 0
    },
  }
  for (const n of walls) render[n] = () => $('.deck', screens[n]).replaceChildren(...T.shelves[n].map(([name, ids]) => [name, allowed(ids)]).filter(x => x[1].length).map(([name, ids]) => {
    const e = document.createElement('div'), h = document.createElement('h4')
    e.className = 'shelf posters'; h.textContent = name; e.append(h, row(ids.map(card), 'strip'))
    return e
  }))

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
    if (!el.closest('.side-bar')) spot[state.screen] = el.dataset.key
    if (!how.still) reveal(el)
    // Im Menue klappen die Namen aus.
    glass.classList.toggle('menu', !!el.closest('.side-bar'))
    if (state.screen === 'settings' && el.dataset.key !== 'out') leaving(false)
    if (heroes.includes(state.screen) && el.dataset.film) hero(el.dataset.film, how.slow)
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
    if (!deck) return
    const shelves = $$('.shelf', deck), n = shelves.indexOf(el.closest('.shelf'))
    if (state.screen === 'home') deck.dataset.second = n > 0
    else { deck.style.setProperty('--row', n); shelves.forEach((e, i) => e.classList.toggle('gone', i < n)) }
  }
  const middle = el => { const r = el.getBoundingClientRect(); return [r.left + r.width / 2, r.top + r.height / 2] }

  function key(name, how = {}) {
    const all = rows(), now = at(), r = Math.max(0, all.findIndex(x => x.includes(now))), c = all[r]?.indexOf(now) ?? 0, step = { left: -1, right: 1 }[name]
    how = { say: true, slow: true, ...how }
    if (name === 'back') return back()
    if (name === 'ok') return now && press(now)
    if (state.screen === 'guide') return guide.key(name)
    if (state.screen === 'player') wake()
    if (state.screen === 'search' && !now?.closest('.side-bar')) return roam(now, name, how)
    const side = now?.closest('.side-bar')
    if (step) {
      if (side) return step > 0 && inside(how)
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

  /** Aus dem Menue zurueck dorthin, wo man in der Ansicht war. */
  function inside(how) {
    const s = screens[state.screen], old = [...$$('[data-key]:not(.side-bar *)', s)].filter(e => e.offsetParent)
    focus(old.find(e => e.dataset.key === spot[state.screen]) || old[0], { auto: true, ...how })
  }
  /** In der Suche liegen Tastatur und Treffer nebeneinander: Es geht zum Naechsten in dieser Richtung. */
  function roam(now, name, how) {
    const a = now.getBoundingClientRect(), cross = name === 'left' || name === 'right'
    let best, least = Infinity
    for (const e of $$('[data-key]:not(.side-bar *)', screens.search)) {
      if (e === now || !e.offsetParent) continue
      const b = e.getBoundingClientRect(), ahead = { left: a.left - b.right, right: b.left - a.right, up: a.top - b.bottom, down: b.top - a.bottom }[name]
      if (ahead < -2) continue
      const off = cross ? Math.max(0, b.top - a.bottom, a.top - b.bottom) * 9 + Math.abs(b.top - a.top) : Math.max(0, b.left - a.right, a.left - b.right) * 9 + Math.abs(b.left - a.left)
      if (ahead * 3 + off < least) { least = ahead * 3 + off; best = e }
    }
    // Hoch und runter bleiben in ihrer Haelfte.
    if (best && !cross && !best.closest('.cards') !== !now.closest('.cards')) return
    if (best) focus(best, how); else if (name === 'left') focus($('.side-bar .here', screens.search), how)
  }

  // ---- Suche und Einstellungen
  let speaking
  function type(text) { clearInterval(speaking); state.typed = text.slice(0, 24); render.search() }
  function dictate(text) { type(''); let n = 0; speaking = setInterval(() => { state.typed = text.slice(0, ++n); render.search(); if (n >= text.length) clearInterval(speaking) }, 70) }
  const O = T.settings, sheet = screens.settings
  const label = (k, text) => { $(`[data-key=${k}] span`, sheet).textContent = text }
  let sure = false, rate = true, loading
  function leaving(on) { if (sure !== on) { sure = on; label('out', on ? O.sure : O.out); $('.state', sheet).textContent = on ? O.outText : O.counts } }

  // ---- Startseite und Detailseite
  let rest
  const fill = (s, film) => { $('.title', s).textContent = film.name; $('.meta', s).textContent = film.meta; $('.plot', s).textContent = film.plot }
  function hero(id, slow) {
    state.film = id
    fill(screens[state.screen], D.films[id])
    clearTimeout(rest)
    if (slow) rest = setTimeout(picture, 120, D.films[id].art); else picture(D.films[id].art)
  }
  function detail(id) {
    const s = screens.detail, film = D.films[id], show = id[0] === 's', left = D.left[id]
    state.film = id
    fill(s, film)
    s.classList.toggle('film', !show)
    if (show) {
      state.show = id
      $$('.episodes .tile', s).forEach((e, i) => { e.dataset.say = $('p', e).textContent = titled(i + 1) })
      $('.episodes u', s).hidden = !left
    }
    $('[data-key=play] span', s).textContent = left ? T.resume + (show ? '  ' + T.mark : '') : T.play
    $('[data-key=again]', s).hidden = !left
    heart(); watched()
  }
  /** Nur die erste Serie hat eigene Folgennamen. */
  const titled = n => state.show === 's1' ? `${n}. ${D.episodes[n - 1][0]}` : `${T.episode} ${n}`
  const heart = () => $('[data-key=heart]', screens.detail).classList.toggle('full', state.favorites.has(state.film))
  function watched() {
    const b = $('[data-key=seen]', screens.detail), on = state.seen.has(state.film)
    b.classList.toggle('chosen', on); $('span', b).textContent = on ? T.seen : T.unseen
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
    show('player', { art: what.art })
    time(); wake()
  }
  // Der Einschlaf-Timer: jedes OK stellt ihn weiter, nach 90 Minuten ist er wieder aus.
  const naps = [15, 30, 45, 60, 90]
  const nap = () => { $('[data-key=sleep] span', player).textContent = state.sleep ? T.sleepLeft.replace('%', Math.ceil(state.sleep / 60)) : T.sleep }
  const episode = (n, from = 0, show = 's1') => { state.show = show; play({ name: D.films[show].name, sub: `${T.season} 1, ${T.episode} ${n}` + (show === 's1' ? `  ·  ${D.episodes[n - 1][0]}` : ''), art: show === 's1' ? D.episodes[n - 1][1] : D.films[show].art, from, episode: n }) }
  function resume(again) {
    const id = state.film, film = D.films[id], left = D.left[id]
    if (id[0] === 's') return left ? episode(3, again ? 0 : left[0], id) : episode(1, 0, id)
    play({ name: film.name, sub: film.meta, art: film.art, from: again || !left ? 0 : left[0], long: left?.[1] || film.long })
  }
  setInterval(() => {
    if (state.screen !== 'player' || !playing || document.hidden || !visible) return
    clock++
    if (state.sleep) { nap(); if (!--state.sleep) { playing = false; player.classList.add('paused'); nap() } }
    if (!live && clock >= long && state.episode < 6 && home === 'detail' && state.film[0] === 's') return episode(state.episode + 1, 0, state.show)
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
      channel(n) { row = n; when = minutes; draw(); this.open() },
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
    $$('.skin', screens.look).forEach(e => e.classList.toggle('chosen', e.dataset.skin === name))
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
  const first = { home: 'm1', detail: 'play', player: 'pause', look: 'Winter', profiles: 'anna', vpn: 'connect', settings: 'refresh', search: 'k-a', hello: 'start' }, spot = {}
  function show(name, how = {}) {
    if (name === 'home') $('.deck', screens.home).classList.toggle('kids', state.kids)
    if (name === 'detail' && state.screen !== 'player' && state.screen !== 'detail') origin = [...heroes, 'favorites', 'search'].includes(state.screen) ? state.screen : 'home'
    glass.classList.remove('menu'); glass.classList.toggle('young', state.kids)
    if (name !== state.screen) {
      screens[state.screen].classList.remove('on'); screens[name].classList.add('on')
      state.screen = name
    }
    glass.dataset.screen = name
    render[name]?.()
    if (name === 'home') {
      const el = $(`[data-key="${how.key || spot.home || 'm1'}"]`, screens.home)
      focus(el?.offsetParent ? el : $('.posters [data-key]', screens.home))
    }
    else if (walls.includes(name)) inside({ slow: false })
    else if (name === 'detail') { detail(how.film || state.film); picture(D.films[state.film].art); const el = $(`[data-key="${how.key || 'play'}"]`, screens.detail); focus(el); focus($('[data-key=e3]', screens.detail)); focus(el) }
    else if (name === 'player') { picture(how.art || wanted); focus($('[data-key=pause]', player)) }
    else {
      picture(null)
      if (name === 'guide') guide.draw(); else { const s = screens[name], el = $(`[data-key="${how.key || spot[name] || first[name]}"]`, s); focus(el || $('[data-key]:not(.side-bar *)', s) || $('.side-bar .here', s), { auto: true }) }
      if (name === 'vpn') vpn()
    }
    run(); tell()
  }
  function back() {
    const to = { player: home, detail: origin, look: 'settings', home: 'profiles' }[state.screen] || 'home'
    if (to === 'home' && state.screen === 'home') return
    show(to, to === 'home' && state.screen === 'detail' ? { key: state.film } : {})
  }

  function press(el) {
    const k = el.dataset.key
    el.classList.add('down'); setTimeout(() => el.classList.remove('down'), 110)
    if (el.dataset.go) return el.dataset.go !== state.screen ? show(el.dataset.go) : inside({ say: true })
    if (state.screen === 'guide') return guide.open()
    if (el.dataset.film) return show('detail', { film: el.dataset.film })
    if (state.screen === 'search') {
      if (k[0] === 'c' && k !== 'clear') return guide.channel(+k.slice(1))
      if (k === 'speak' || k === 'phone') return dictate(T.said[k === 'phone' ? 1 : 0])
      return type(k === 'clear' ? '' : k === 'erase' ? state.typed.slice(0, -1) : state.typed + (k === 'space' ? ' ' : k.slice(2)))
    }
    if (state.screen === 'settings') {
      if (k === 'people') return show('profiles')
      if (k === 'skins') return show('look', { key: state.picked ? root.dataset.skin : 'Standard' })
      if (k === 'language') return location.assign(D.other)
      if (k === 'rate') return label('rate', O.rate[+(rate = !rate)])
      if (k === 'update') return say(O.current)
      if (k === 'refresh') { clearTimeout(loading); $('.state', sheet).textContent = O.loading; loading = setTimeout(() => { if (!sure) $('.state', sheet).textContent = O.counts }, 1200); return }
      if (k === 'out') return sure ? show('hello') : leaving(true)
      return say(T.only)
    }
    if (state.screen === 'hello') return k === 'language' ? location.assign(D.other) : (state.kids = false, show('home', { key: 'm1' }))
    if (state.screen === 'look') return k === 'motion' ? (motion = !motion, el.textContent = motion ? T.motionOn : T.motionOff, run()) : focus(el)
    if (state.screen === 'profiles') { state.kids = k === 'mia'; spot.home = undefined; return show('home') }
    if (state.screen === 'vpn') { if (k === 'connect') state.vpn = !state.vpn; if (k === 'kill') state.kill = !state.kill; return vpn() }
    if (state.screen === 'detail') {
      if (k === 'play' || k === 'again') return resume(k === 'again')
      if (k === 'heart') { state.favorites.has(state.film) ? state.favorites.delete(state.film) : state.favorites.add(state.film); return heart() }
      if (k === 'seen') { state.seen.has(state.film) ? state.seen.delete(state.film) : state.seen.add(state.film); return watched() }
      if (k[0] === 'e') return episode(+k.slice(1), k === 'e3' ? D.left[state.film]?.[0] : 0, state.film)
      return
    }
    wake()
    if (k === 'pause') { playing = !playing; player.classList.toggle('paused', !playing) }
    if (k === 'next') episode(state.episode % 6 + 1, 0, state.show)
    if (k === 'subs') player.classList.toggle('subs')
    if (k === 'sleep') { state.sleep = (naps.find(n => n * 60 > state.sleep) || 0) * 60; nap() }
  }

  // ---- Maus, Finger, Fernbedienung, Tasten
  const target = e => e.target.closest('[data-key]')
  const open = () => glass.classList.contains('menu')
  // Nach einem Klick im Menue bleibt es zu, bis die Maus es verlassen hat: Sonst laege es gleich wieder ueber der neuen Ansicht.
  let finger = false, settled = false
  glass.addEventListener('pointerdown', e => { finger = e.pointerType !== 'mouse' })
  glass.addEventListener('pointerleave', e => { settled = false; if (e.pointerType === 'mouse' && open()) inside({ still: true }) })
  glass.addEventListener('pointermove', e => {
    if (e.pointerType !== 'mouse') return
    if (state.screen === 'player') wake()
    const el = target(e), bar = e.target.closest('.side-bar')
    if (bar) { if (settled) return } else { settled = false; if (open()) return inside({ still: true }) }
    if (el && !el.classList.contains('at') && (bar || state.screen !== 'look')) focus(el, { still: true, slow: true })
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
    // Der erste Fingertipp klappt das Menue auf, der zweite waehlt.
    if (finger && el.closest('.side-bar') && !open()) return focus(el, { still: true })
    if (el.closest('.side-bar')) settled = !finger
    const ready = el.classList.contains('at')
    focus(el, { still: ready })
    // Auf der Startseite waehlt der erste Fingertipp nur aus, sonst saehe man das Bild nie.
    if (ready || !heroes.includes(state.screen) || el.dataset.go) press(el)
  })
  const names = { ArrowLeft: 'left', ArrowRight: 'right', ArrowUp: 'up', ArrowDown: 'down', Enter: 'ok', Escape: 'back', Backspace: 'back' }
  const lamps = Object.fromEntries($$('.remote [data-press]').map(b => [b.dataset.press, b]))
  document.addEventListener('keydown', e => {
    const mine = document.activeElement === box, free = document.activeElement === document.body, typing = mine && state.screen === 'search' && !e.altKey && !e.ctrlKey && !e.metaKey
    // In der Suche schreibt auch die echte Tastatur.
    if (typing && (/^[a-z0-9äöüß]$/i.test(e.key) || e.key === ' ' || e.key === 'Backspace' && state.typed)) { e.preventDefault(); return type(e.key === 'Backspace' ? state.typed.slice(0, -1) : state.typed + e.key.toLowerCase()) }
    const name = names[e.key]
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
