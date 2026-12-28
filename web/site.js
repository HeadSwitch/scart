// Beim Scrollen schaltet jedes Kapitel den Fernseher auf seine Ansicht. Danach gehoert er dem Besucher, bis zum naechsten Kapitel.
const { state } = TV, chapters = $$('.chapter')
let chapter = 'top'
const enter = {
  top: () => { state.kids = false; TV.show('home') },
  resume: () => TV.show('detail', { film: 's1' }),
  guide: () => { TV.guide.reset(); TV.show('guide') },
  look: () => { if (!state.picked) TV.skin(Skins.season(), false); TV.show('look', { key: root.dataset.skin }) },
  family: () => TV.show('profiles', { key: 'anna' }),
  vpn: () => { state.vpn = state.kill = true; TV.show('vpn', { key: 'connect' }) },
}
function go(name) {
  if (name === chapter) return
  // Wer selbst keine Jahreszeit gewaehlt hat, bekommt danach wieder Standard.
  if (chapter === 'look' && !state.picked) TV.skin('Standard', false)
  chapter = name
  enter[name]()
}
// Am Rechner zaehlt die Mitte des Fensters, am Handy die Mitte unter dem Fernseher.
const wide = matchMedia('(min-width: 900px)')
let watch
function follow() {
  watch?.disconnect()
  watch = new IntersectionObserver(seen => seen.forEach(e => e.isIntersecting && go(e.target.id)), { rootMargin: wide.matches ? '-50% 0px -50% 0px' : '-68% 0px -32% 0px' })
  chapters.forEach(c => watch.observe(c))
}
wide.addEventListener('change', follow)
follow()

// Die Knoepfe neben dem Text fuehren am Fernseher vor, wovon der Text spricht.
const act = {
  resume: () => state.screen === 'player' ? TV.show('detail', { film: 's1' }) : TV.episode(3, TV.D.left.s1[0]),
  guide: () => { if (state.screen !== 'guide') TV.show('guide'); TV.guide.jump() },
  family: () => { state.kids = !(state.kids && state.screen === 'home'); state.kids ? TV.show('home', { key: 'm3' }) : TV.show('profiles', { key: 'mia' }) },
  vpn: () => { state.vpn = !state.vpn; state.screen === 'vpn' ? TV.vpn() : TV.show('vpn') },
}
const second = { resume: s => s.screen === 'player', guide: () => TV.guide.later, family: s => s.kids && s.screen !== 'profiles', vpn: s => !s.vpn }
$$('[data-act]').forEach(b => {
  const name = b.dataset.act
  b.addEventListener('click', act[name])
  TV.listen(s => { const text = second[name](s) ? b.dataset.b : b.dataset.a; if (b.textContent !== text) b.textContent = text })
})
const seasons = $$('.seasons button')
seasons.forEach(b => b.addEventListener('click', () => { TV.skin(b.dataset.skin); if (state.screen === 'look') TV.show('look', { key: b.dataset.skin }) }))
TV.listen(() => seasons.forEach(b => b.setAttribute('aria-pressed', b.dataset.skin === root.dataset.skin)))

const copy = $('#copy')
let reset
copy.addEventListener('click', async () => {
  const say = text => { copy.classList.add('swap'); setTimeout(() => { copy.textContent = text; copy.classList.remove('swap') }, 90) }
  let text = copy.dataset.done
  try { await navigator.clipboard.writeText(copy.dataset.text) } catch { text = copy.dataset.failed }
  clearTimeout(reset)
  if (copy.textContent !== text) say(text)
  reset = setTimeout(say, 2400, copy.dataset.label)
})
