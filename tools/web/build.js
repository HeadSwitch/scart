// Baut die Webseite aus einer Vorlage und den Texten in zwei Sprachen: web/index.html (Englisch) und web/de/index.html.
//   node tools/web/build.js
const fs = require('fs'), path = require('path')
const out = path.resolve(__dirname, '../../web')
const REPO = 'https://github.com/HeadSwitch/scart'
// Wo die Seite steht. Aendert sich die Adresse, genuegt diese Zeile und ein neuer Lauf.
const SITE = 'https://headswitch.github.io/scart/'
const APK = 'github.com/HeadSwitch/scart/raw/app/scart.apk'
// Kurzcode fuer die App Downloader (aftv.news). Er zeigt auf APK, die Adresse darf sich deshalb nie aendern.
const CODE = '9527707'

// Kennung aus dem Inhalt: Browser merken sich Dateien zehn Minuten lang. Ohne sie traefe nach einer Aenderung die neue Seite
// auf die alte Gestaltung. Nach jeder Aenderung an web/*.css oder web/*.js deshalb diese Datei neu laufen lassen.
const stamp = file => file + '?v=' + require('crypto').createHash('sha256').update(fs.readFileSync(path.join(out, file), 'utf8').replace(/\r\n/g, '\n')).digest('hex').slice(0, 10)

const texts = {
  en: {
    title: 'Scart, the calm free player for Fire TV',
    description: 'Your movies, shows and live channels in one calm place. Free, without ads and without an account with us.',
    skip: 'Skip to content', get: 'Get Scart', other: 'Deutsch',
    top: ['Your movies, shows and channels in one calm place.', 'Scart is a free player for your Fire TV. No ads, and no account with us.', 'Put it on your Fire TV'],
    tv: 'Scart to try out. Use the arrow keys, Enter for OK and Escape to go back.',
    remote: 'Remote', keys: { back: 'Back', left: 'Left', up: 'Up', down: 'Down', right: 'Right', ok: 'OK' },
    hint: 'Go ahead, it works. Your arrow keys do too.', hintTouch: 'Go ahead, it works.',
    chapters: [
      ['resume', 'Right where you left off', 'Press OK and the episode goes on at the same second. The next one follows by itself. Scart also remembers the audio track and subtitles for each show.', 'Resume episode 3', 'Stop'],
      ['guide', 'See what comes next', 'The TV guide shows what is on now and later, up to 36 hours ahead. A small arrow next to a channel means you can go back and play what you missed.', 'Two hours later', 'Back to now', 'How far it reaches, forward and back, depends on your source.'],
      ['look', 'It changes with the seasons', 'Pick one and this page joins in. Or choose Automatic in Scart and it follows the calendar by itself.'],
      ['family', 'Everyone gets their own', 'Favorites and history stay separate. A kids profile starts out empty and only shows the categories you allow. A PIN is there if you want one.', 'Watch as Mia', 'Switch profile'],
      ['vpn', 'No VPN, no connection', 'Works with every provider that offers WireGuard files. With the kill switch on, nothing leaves Scart without the VPN.', 'Cut the VPN', 'Connect again', 'It covers Scart only, not the rest of your Fire TV. Your VPN provider can still see your connections.'],
    ],
    skins: { Standard: 'Standard', Spring: 'Spring', Summer: 'Summer', Autumn: 'Autumn', Winter: 'Winter', Auto: 'Automatic' }, skinsLabel: 'Look',
    sources: ['Scart comes empty. You plug in what you have.', 'The name comes from the SCART plug, once the one cable that connected everything to the TV.'],
    sourceList: [['Xtream login', 'Movies, shows and live channels from your provider'], ['M3U list', 'With a TV guide if you have an EPG link'], ['Cloud account', 'TorBox, Real-Debrid, AllDebrid or Premiumize, neatly sorted'], ['Media server', 'Jellyfin, Emby or Plex. Stop on the TV and continue on your phone'], ['WebDAV', 'Your own files from a server or cloud storage'], ['Torrents', 'Paste a magnet link on your phone. Off until you turn them on, and only with a VPN']],
    plug: 'Line drawing of a SCART plug with its two rows of ten contacts',
    more: 'Also in there',
    moreList: [['Catch up', 'Missed a program? Go back in the TV guide and play it, if your provider keeps it'], ['Sleep timer', 'Stops after 15 to 90 minutes or after this episode'], ['Search', 'Finds movies, shows and channels at once. You can also say the title into your phone'], ['Daily top 10', 'Only what you can actually watch. Needs a free TMDB key'], ['Versions', 'Several copies of a movie? You choose which one plays'], ['Smooth picture', 'Your TV switches to the frame rate of the movie'], ['Google Drive', 'Keeps a torrent while you watch it and plays it from there later. Needs your own free access at Google'], ['Leak test', 'Shows which address your torrents use and whether it is the one of your VPN'], ['Privacy', 'No statistics, no crash reports, no device ID'], ['Updates', 'Scart tells you when there is a new version']],
    install: 'On your TV in three steps',
    steps: [['Get Downloader', 'It is a free app in the Amazon Appstore on your Fire TV.'], ['Enter this code', null], ['Allow and open', 'Fire TV asks once whether Downloader may install apps. Say yes, then open Scart.']],
    long: 'Or the full address:', copy: 'Copy address', copied: 'Copied', failed: 'Select the address and copy it',
    works: 'Runs on Fire TV devices with Fire OS 6 or newer. It does not run on the newest sticks with Vega OS.',
    legal: 'Scart is only a player. It comes without any movies, shows, channels or torrents. Only load what you are allowed to.',
    tmdb: 'This product uses the TMDB API but is not endorsed or certified by TMDB. Scart is not affiliated with Amazon. Fire TV is a trademark of Amazon.com, Inc. or its affiliates.',
    privacy: 'This page sets no cookies and counts nobody. It is hosted on GitHub Pages, so GitHub sees your IP address. The TV above is a replica for your browser, its movie pictures were drawn for Scart and its channels are made up.',
    links: [['Source code', REPO], ['Help', REPO + '/blob/main/docs/help.md'], ['Privacy in the app', REPO + '/blob/main/docs/privacy.md'], ["What's new", REPO + '/releases'], ['Licenses', REPO + '/blob/main/docs/licenses.md']],
    app: {
      menu: { home: 'Home', search: 'Search', movies: 'Movies', series: 'Series', guide: 'Live TV', debrid: 'Debrid', favorites: 'Favorites', profiles: 'Profiles', vpn: 'VPN', settings: 'Settings' },
      hint: 'Movie, series, channel', speak: 'Speak', phone: 'Phone', space: 'Space', clear: 'Clear', nothing: 'Nothing found', said: ['metropolis', 'moon'],
      empty: 'No favorites yet. Open a movie and choose the heart.', only: 'You will find this in the real app',
      settings: {
        source: 'Source', where: 'example.com  ·  encrypted  ·  valid until Jan 1, 2030', counts: '12 movies  ·  3 series  ·  6 channels', loading: 'Loading movies', refresh: 'Refresh now', categories: 'Categories', lists: 'M3U and EPG',
        out: 'Sign out', sure: 'Yes, sign out', outText: 'This also deletes history, favorites and profiles.', version: 'Version', check: 'Check for updates', update: 'Update', current: 'Scart is up to date',
        general: 'General', rateText: 'Matching the TV frame rate to the movie keeps camera pans smooth. The screen goes black for a moment at the start.', rate: ['Match frame rate: off', 'Match frame rate: on'], own: 'My media', language: 'Language: English', profiles: 'Profiles', look: 'Look', torrents: 'Torrents',
        tmdb: 'Artwork and cast from TMDB', tmdbText: 'With a free key from themoviedb.org the app loads title logos, backdrops and cast. TMDB can see which titles you browse.', key: 'Remove key',
      },
      hello: ['Hello.', 'Nice to have you here. A few short steps and Scart is ready. You can skip most of them and change everything later.', "Let's go", 'Deutsch'],
      shelves: { movies: [['Science fiction and fantasy', ['m1', 'm5', 'm8', 'm12']], ['Horror', ['m2', 'm4', 'm7', 'm9', 'm11']], ['Comedy', ['m3', 'm6', 'm10']]], series: [['Crime', ['s1', 's2', 's3']]], debrid: [['Movies', ['m11', 'm9', 'm10', 'm7']], ['Series', ['s3']]] },
      continue: 'Continue watching', fresh: 'New movies', resume: 'Resume', play: 'Play', again: 'Start over', favorite: 'Favorite', mark: 'S1 E3', season: 'Season', episode: 'Episode',
      audio: 'Audio', subs: 'Subtitles', next: 'Next episode', line: 'Whoever holds the red book knows every name.', live: 'Live', now: 'Now', guide: 'TV guide', group: 'All channels', guideHelp: 'Up / down for channels  ·  Left / right for time  ·  OK to watch live', guideArchive: 'Up / down for channels  ·  Left for past programs  ·  OK to watch live', guidePast: 'OK plays this program from the start  ·  Left / right for time', watchAgain: 'Watch again',
      seen: 'Watched', unseen: 'Already seen', sleep: 'Sleep timer', sleepLeft: '% min left',
      look: 'Look', lookText: 'Scart in the mood of the season. OK keeps the one you are on.', motionOn: 'Motion: on', motionOff: 'Motion: off', autoText: 'Automatic changes with the season.',
      who: "Who's watching?", kids: 'Kids', connect: 'Connect', disconnect: 'Disconnect', kill: 'Kill switch', killText: 'Nothing gets out without VPN',
      facts: ['Visible address', 'Location'], stops: { home: 'Home', vpn: 'Iceland', source: 'Source' },
      vpn: {
        safe: ['Protected', 'Scart only runs through the VPN. If it drops, everything stops at once.', ['203.0.113.7', 'Iceland']],
        open: ['Connected', 'The VPN is running. Without the kill switch, Scart carries on unprotected if it drops.', ['203.0.113.7', 'Iceland']],
        blocked: ['Blocked', 'No VPN active. The kill switch lets nothing out until you are connected.', ['hidden', '–']],
        off: ['Not protected', 'Scart uses your normal internet connection. Your address is visible.', ['198.51.100.24', 'Home']],
      },
    },
    films: {
      m1: ['Metropolis', 'Science Fiction  ·  1927  ·  2 h 33 min', 'In the city of the future the rich live in towers of light, while workers far below keep the machines running. Then the ruler\'s son follows a stranger down.', 9180],
      m2: ['Nosferatu', 'Horror  ·  1922  ·  1 h 34 min', 'A young clerk travels to a lonely castle in the mountains. His host only shows himself at night, and he wants to move to town.', 5640],
      m8: ['Woman in the Moon', 'Science Fiction  ·  1929  ·  2 h 45 min', 'A professor is sure there is gold on the moon. A rocket sets out, and not everyone on board has good intentions.', 9900],
      s1: ['Les Vampires', 'Crime  ·  1915  ·  2 seasons', 'A reporter hunts a criminal gang through Paris at night.', 2400],
      m3: ['The General', 'Comedy  ·  1926  ·  1 h 18 min', 'An engineer loves two things: his locomotive and Annabelle. When both are stolen, he goes after them alone.', 4680],
      m5: ['A Trip to the Moon', 'Science Fiction  ·  1902  ·  13 min', 'A few brave astronomers have themselves shot at the moon. It is not amused.', 780],
      m6: ['Sherlock Jr.', 'Comedy  ·  1924  ·  45 min', 'A projectionist falls asleep at work and walks straight into the movie.', 2700],
      m10: ['Safety Last!', 'Comedy  ·  1923  ·  1 h 13 min', 'To impress his girlfriend, a salesman climbs a high-rise. The clock is in the way.', 4380],
      m12: ['Die Nibelungen', 'Fantasy  ·  1924', 'Siegfried rides through the deep forest, towards a dragon and his fate.', 8580],
      m4: ['The Cabinet of Dr. Caligari', 'Horror  ·  1920  ·  1 h 16 min', 'A showman presents a sleepwalker who knows the future. The next morning a man is dead.', 4560],
      m7: ['Faust', 'Horror  ·  1926  ·  1 h 47 min', 'An old scholar signs a contract he should have read more closely.', 6420],
      m9: ['The Golem', 'Horror  ·  1920  ·  1 h 26 min', 'A rabbi brings a giant of clay to life. At first it helps, then it stops listening.', 5160],
      m11: ['Destiny', 'Fantasy  ·  1921  ·  1 h 45 min', 'Three candles, three stories: a young woman bargains with Death for the man she loves.', 6300],
      s2: ['Fantômas', 'Crime  ·  1913  ·  1 season', 'Nobody knows his face. The inspector only ever arrives a moment too late.', 2400],
      s3: ['Judex', 'Crime  ·  1916  ·  1 season', 'A man in a black cloak brings a crooked banker to justice.', 2400],
    },
    left: { m1: '1 h 40 min left', m2: '1 h 12 min left', m8: '1 h 20 min left', s1: 'Season 1, episode 3' },
    episodes: ['The Head', 'The Ring', 'The Red Book', 'The Ghost', 'The Escape', 'Eyes'],
    channels: [
      ['Channel One', [['Evening news', 30], ['The lighthouse keeper', 90], ['Late edition', 30], ['Night train', 60]]], ['City TV', [['Around town', 60], ['Kitchen at eight', 45], ['Harbour stories', 75]]],
      ['Nature HD', [['Under the ice', 90], ['Forest year', 45], ['The great migration', 60]]], ['Arena', [['Warm-up', 60], ['Match of the day', 120], ['Highlights', 30]]],
      ['Classic Film', [['Shorts', 40], ['The silent hour', 110], ['Behind the camera', 30]]], ['Kids Club', [['Moon mouse', 90], ['Good night, bear', 30], ['Music box', 60]]],
    ],
  },
  de: {
    title: 'Scart, der ruhige kostenlose Player für Fire TV',
    description: 'Deine Filme, Serien und Sender an einem ruhigen Ort. Kostenlos, ohne Werbung und ohne Konto bei uns.',
    skip: 'Zum Inhalt', get: 'Scart holen', other: 'English',
    top: ['Deine Filme, Serien und Sender an einem ruhigen Ort.', 'Scart ist ein kostenloser Player für deinen Fire TV. Ohne Werbung und ohne Konto bei uns.', 'Auf den Fire TV holen'],
    tv: 'Scart zum Ausprobieren. Mit den Pfeiltasten steuern, Enter ist OK, Escape geht zurück.',
    remote: 'Fernbedienung', keys: { back: 'Zurück', left: 'Links', up: 'Hoch', down: 'Runter', right: 'Rechts', ok: 'OK' },
    hint: 'Probier ruhig, er geht. Auch mit deinen Pfeiltasten.', hintTouch: 'Probier ruhig, er geht.',
    chapters: [
      ['resume', 'Genau da, wo du warst', 'Drück OK, und die Folge läuft an derselben Sekunde weiter. Die nächste kommt danach von selbst. Ton und Untertitel merkt sich Scart für jede Serie.', 'Folge 3 fortsetzen', 'Anhalten'],
      ['guide', 'Sieh, was gleich kommt', 'Der TV-Guide zeigt, was jetzt und später läuft, bis zu 36 Stunden im Voraus. Ein kleiner Pfeil am Sender heißt: Du kannst zurückgehen und Verpasstes abspielen.', 'Zwei Stunden später', 'Zurück zu jetzt', 'Wie weit er vor und zurück reicht, hängt von deiner Quelle ab.'],
      ['look', 'Geht mit den Jahreszeiten', 'Such dir eine aus, und diese Seite macht mit. Oder stell in Scart Automatisch ein, dann wechselt es selbst mit dem Kalender.'],
      ['family', 'Jeder hat seins', 'Favoriten und Verlauf bleiben getrennt. Ein Kinderprofil ist am Anfang leer und zeigt nur Kategorien, die du freigibst. Wenn du willst, mit PIN.', 'Als Mia schauen', 'Profil wechseln'],
      ['vpn', 'Ohne VPN keine Verbindung', 'Geht mit jedem Anbieter, der WireGuard-Dateien hat. Mit dem Kill-Switch verlässt nichts Scart ohne VPN.', 'VPN kappen', 'Wieder verbinden', 'Das gilt nur für Scart, nicht für den Rest deines Fire TV. Dein VPN-Anbieter kann deine Verbindungen weiter sehen.'],
    ],
    skins: { Standard: 'Standard', Spring: 'Frühling', Summer: 'Sommer', Autumn: 'Herbst', Winter: 'Winter', Auto: 'Automatisch' }, skinsLabel: 'Aussehen',
    sources: ['Scart kommt leer. Du steckst an, was du hast.', 'Der Name kommt vom SCART-Stecker, früher das eine Kabel, das alles mit dem Fernseher verband.'],
    sourceList: [['Xtream-Login', 'Filme, Serien und Sender von deinem Anbieter'], ['M3U-Liste', 'Mit TV-Guide, wenn du einen EPG-Link hast'], ['Cloud-Konto', 'TorBox, Real-Debrid, AllDebrid oder Premiumize, sauber sortiert'], ['Medienserver', 'Jellyfin, Emby oder Plex. Am Fernseher anhalten, am Handy weiterschauen'], ['WebDAV', 'Deine eigenen Dateien von Server oder Cloud-Speicher'], ['Torrents', 'Magnet-Link am Handy einfügen. Ab Werk aus und nur mit VPN']],
    plug: 'Strichzeichnung eines SCART-Steckers mit zwei Reihen zu je zehn Kontakten',
    more: 'Auch mit drin',
    moreList: [['Sendungen nachholen', 'Etwas verpasst? Geh im TV-Guide zurück und spiel es ab, wenn dein Anbieter es aufhebt'], ['Einschlaf-Timer', 'Schluss nach 15 bis 90 Minuten oder nach dieser Folge'], ['Suche', 'Findet Filme, Serien und Sender auf einmal. Den Titel kannst du auch ins Handy sprechen'], ['Top 10 des Tages', 'Nur, was du auch schauen kannst. Braucht einen kostenlosen TMDB-Schlüssel'], ['Fassungen', 'Ein Film ist mehrfach da? Du wählst, welche läuft'], ['Ruhiges Bild', 'Dein Fernseher stellt sich auf die Bildrate des Films ein'], ['Google Drive', 'Speichert einen Torrent beim Schauen und spielt ihn später von dort. Braucht deinen eigenen kostenlosen Zugang bei Google'], ['Leak-Test', 'Zeigt, welche Adresse deine Torrents nutzen und ob es die deines VPN ist'], ['Datenschutz', 'Keine Statistik, keine Absturzberichte, keine Gerätekennung'], ['Updates', 'Scart sagt dir, wenn es eine neue Version gibt']],
    install: 'In drei Schritten auf deinem Fernseher',
    steps: [['Downloader holen', 'Die App gibt es kostenlos im Amazon Appstore auf deinem Fire TV.'], ['Diesen Code eingeben', null], ['Erlauben und öffnen', 'Fire TV fragt einmal, ob Downloader Apps installieren darf. Sag ja und öffne dann Scart.']],
    long: 'Oder die ganze Adresse:', copy: 'Adresse kopieren', copied: 'Kopiert', failed: 'Bitte markieren und kopieren',
    works: 'Läuft auf Fire-TV-Geräten mit Fire OS 6 oder neuer. Auf den neuesten Sticks mit Vega OS läuft es nicht.',
    legal: 'Scart ist nur ein Player. Filme, Serien, Sender oder Torrents bringt es nicht mit. Lade nur, was du laden darfst.',
    tmdb: 'Dieses Produkt nutzt die API von TMDB, wird von TMDB aber weder unterstützt noch zertifiziert. Scart gehört nicht zu Amazon. Fire TV ist eine Marke von Amazon.com, Inc. oder verbundenen Unternehmen.',
    privacy: 'Diese Seite setzt keine Cookies und zählt niemanden. Sie liegt bei GitHub Pages, GitHub sieht also deine IP-Adresse. Der Fernseher oben ist ein Nachbau für den Browser, seine Filmbilder sind für Scart gezeichnet und die Sender erfunden.',
    links: [['Quellcode', REPO], ['Hilfe (Englisch)', REPO + '/blob/main/docs/help.md'], ['Datenschutz der App (Englisch)', REPO + '/blob/main/docs/privacy.md'], ['Neuerungen (Englisch)', REPO + '/releases'], ['Lizenzen (Englisch)', REPO + '/blob/main/docs/licenses.md']],
    app: {
      menu: { home: 'Start', search: 'Suche', movies: 'Filme', series: 'Serien', guide: 'Live TV', debrid: 'Debrid', favorites: 'Favoriten', profiles: 'Profile', vpn: 'VPN', settings: 'Einstellungen' },
      hint: 'Film, Serie, Sender', speak: 'Sprechen', phone: 'Handy', space: 'Leerzeichen', clear: 'Leeren', nothing: 'Nichts gefunden', said: ['metropolis', 'mond'],
      empty: 'Noch keine Favoriten. Öffne einen Film und wähle das Herz.', only: 'Das findest du in der echten App',
      settings: {
        source: 'Quelle', where: 'beispiel.de  ·  verschlüsselt  ·  gültig bis 01.01.2030', counts: '12 Filme  ·  3 Serien  ·  6 Sender', loading: 'Filme werden geladen', refresh: 'Jetzt aktualisieren', categories: 'Kategorien', lists: 'M3U und EPG',
        out: 'Abmelden', sure: 'Ja, abmelden', outText: 'Das löscht auch Verlauf, Favoriten und Profile.', version: 'Version', check: 'Nach Updates sehen', update: 'Update', current: 'Scart ist aktuell',
        general: 'Allgemein', rateText: 'Die Bildrate des Fernsehers dem Film anzupassen verhindert Ruckeln bei Schwenks. Das Bild ist dabei zu Beginn kurz schwarz.', rate: ['Bildrate anpassen: aus', 'Bildrate anpassen: an'], own: 'Eigene Medien', language: 'Sprache: Deutsch', profiles: 'Profile', look: 'Aussehen', torrents: 'Torrents',
        tmdb: 'Bilder und Besetzung von TMDB', tmdbText: 'Mit einem kostenlosen Schlüssel von themoviedb.org lädt die App Titel-Logos, Hintergründe und Besetzung. TMDB sieht dabei, welche Titel du ansteuerst.', key: 'Schlüssel entfernen',
      },
      hello: ['Hallo.', 'Schön, dass du da bist. Ein paar kurze Schritte, dann ist Scart bereit. Das meiste kannst du überspringen und alles später ändern.', "Los geht's", 'English'],
      shelves: { movies: [['Science-Fiction und Fantasy', ['m1', 'm5', 'm8', 'm12']], ['Horror', ['m2', 'm4', 'm7', 'm9', 'm11']], ['Komödie', ['m3', 'm6', 'm10']]], series: [['Krimi', ['s1', 's2', 's3']]], debrid: [['Filme', ['m11', 'm9', 'm10', 'm7']], ['Serien', ['s3']]] },
      continue: 'Weiterschauen', fresh: 'Neue Filme', resume: 'Fortsetzen', play: 'Abspielen', again: 'Von vorn', favorite: 'Favorit', mark: 'S1 F3', season: 'Staffel', episode: 'Folge',
      audio: 'Tonspur', subs: 'Untertitel', next: 'Nächste Folge', line: 'Wer das rote Buch hat, kennt jeden Namen.', live: 'Live', now: 'Jetzt', guide: 'TV-Guide', group: 'Alle Sender', guideHelp: 'Hoch / runter für Sender  ·  Links / rechts für die Zeit  ·  OK für Live-TV', guideArchive: 'Hoch / runter für Sender  ·  Links für vergangene Sendungen  ·  OK für Live-TV', guidePast: 'OK spielt die Sendung von Anfang an  ·  Links / rechts für die Zeit', watchAgain: 'Nachholen',
      seen: 'Gesehen', unseen: 'Schon gesehen', sleep: 'Einschlafen', sleepLeft: 'Noch % min',
      look: 'Aussehen', lookText: 'Scart in der Stimmung der Jahreszeit. OK übernimmt, was du ansteuerst.', motionOn: 'Bewegung: an', motionOff: 'Bewegung: aus', autoText: 'Automatisch wechselt mit der Jahreszeit.',
      who: 'Wer schaut?', kids: 'Kinder', connect: 'Verbinden', disconnect: 'Trennen', kill: 'Kill-Switch', killText: 'Ohne VPN geht nichts hinaus',
      facts: ['Sichtbare Adresse', 'Standort'], stops: { home: 'Zuhause', vpn: 'Island', source: 'Quelle' },
      vpn: {
        safe: ['Geschützt', 'Scart läuft nur über das VPN. Fällt es aus, stoppt alles sofort.', ['203.0.113.7', 'Island']],
        open: ['Verbunden', 'Das VPN läuft. Ohne Kill-Switch geht Scart bei einem Ausfall aber ungeschützt weiter.', ['203.0.113.7', 'Island']],
        blocked: ['Blockiert', 'Kein VPN aktiv. Der Kill-Switch lässt nichts hinaus, bis du verbunden bist.', ['verborgen', '–']],
        off: ['Nicht geschützt', 'Scart nutzt deine normale Internetverbindung. Dein Anschluss ist sichtbar.', ['198.51.100.24', 'Zuhause']],
      },
    },
    films: {
      m1: ['Metropolis', 'Science-Fiction  ·  1927  ·  2 Std. 33 Min.', 'In der Stadt der Zukunft leben die Reichen in Türmen aus Licht, tief darunter halten Arbeiter die Maschinen am Laufen. Dann folgt der Sohn des Herrschers einer Unbekannten hinab.', 9180],
      m2: ['Nosferatu', 'Horror  ·  1922  ·  1 Std. 34 Min.', 'Ein junger Makler reist zu einem einsamen Schloss in den Bergen. Sein Gastgeber zeigt sich nur nachts, und er will in die Stadt ziehen.', 5640],
      m8: ['Frau im Mond', 'Science-Fiction  ·  1929  ·  2 Std. 45 Min.', 'Ein Professor ist sicher, dass es auf dem Mond Gold gibt. Eine Rakete startet, und nicht jeder an Bord meint es gut.', 9900],
      s1: ['Les Vampires', 'Krimi  ·  1915  ·  2 Staffeln', 'Ein Reporter jagt eine Verbrecherbande durch das nächtliche Paris.', 2400],
      m3: ['Der General', 'Komödie  ·  1926  ·  1 Std. 18 Min.', 'Ein Lokführer liebt zwei Dinge: seine Lok und Annabelle. Als beide entführt werden, fährt er allein hinterher.', 4680],
      m5: ['Die Reise zum Mond', 'Science-Fiction  ·  1902  ·  13 Min.', 'Ein paar mutige Astronomen lassen sich zum Mond schießen. Der ist davon nicht begeistert.', 780],
      m6: ['Sherlock Jr.', 'Komödie  ·  1924  ·  45 Min.', 'Ein Filmvorführer schläft bei der Arbeit ein und läuft geradewegs in den Film hinein.', 2700],
      m10: ['Safety Last!', 'Komödie  ·  1923  ·  1 Std. 13 Min.', 'Um seine Freundin zu beeindrucken, klettert ein Verkäufer an einem Hochhaus hinauf. Die Uhr ist im Weg.', 4380],
      m12: ['Die Nibelungen', 'Fantasy  ·  1924', 'Siegfried reitet durch den tiefen Wald, einem Drachen und seinem Schicksal entgegen.', 8580],
      m4: ['Das Cabinet des Dr. Caligari', 'Horror  ·  1920  ·  1 Std. 16 Min.', 'Ein Schausteller führt einen Schlafwandler vor, der die Zukunft kennt. Am nächsten Morgen ist ein Mann tot.', 4560],
      m7: ['Faust', 'Horror  ·  1926  ·  1 Std. 47 Min.', 'Ein alter Gelehrter unterschreibt einen Vertrag, den er besser genauer gelesen hätte.', 6420],
      m9: ['Der Golem', 'Horror  ·  1920  ·  1 Std. 26 Min.', 'Ein Rabbi erweckt einen Riesen aus Lehm zum Leben. Erst hilft er, dann hört er nicht mehr.', 5160],
      m11: ['Der müde Tod', 'Fantasy  ·  1921  ·  1 Std. 45 Min.', 'Drei Kerzen, drei Geschichten: Eine junge Frau verhandelt mit dem Tod um ihren Liebsten.', 6300],
      s2: ['Fantômas', 'Krimi  ·  1913  ·  1 Staffel', 'Niemand kennt sein Gesicht. Der Kommissar kommt immer einen Moment zu spät.', 2400],
      s3: ['Judex', 'Krimi  ·  1916  ·  1 Staffel', 'Ein Mann im schwarzen Umhang bringt einen betrügerischen Bankier vor Gericht.', 2400],
    },
    left: { m1: 'Noch 1 Std. 40 Min.', m2: 'Noch 1 Std. 12 Min.', m8: 'Noch 1 Std. 20 Min.', s1: 'Staffel 1, Folge 3' },
    episodes: ['Der Kopf', 'Der Ring', 'Das rote Buch', 'Das Gespenst', 'Die Flucht', 'Augen'],
    channels: [
      ['Kanal Eins', [['Abendnachrichten', 30], ['Der Leuchtturmwärter', 90], ['Spätausgabe', 30], ['Nachtzug', 60]]], ['Stadt TV', [['Rund um die Stadt', 60], ['Küche um acht', 45], ['Hafengeschichten', 75]]],
      ['Natur HD', [['Unter dem Eis', 90], ['Ein Jahr im Wald', 45], ['Die große Wanderung', 60]]], ['Arena', [['Vor dem Anpfiff', 60], ['Spiel des Tages', 120], ['Höhepunkte', 30]]],
      ['Filmklassiker', [['Kurzfilme', 40], ['Die stille Stunde', 110], ['Hinter der Kamera', 30]]], ['Kinderclub', [['Mondmaus', 90], ['Gute Nacht, Bär', 30], ['Spieluhr', 60]]],
    ],
  },
}
// Bilder je Film und Folge (web/img/b-*.webp) und die Stelle zum Weiterschauen in Sekunden.
const art = { m1: 1, m2: 2, m8: 8, s1: 20, m3: 3, m5: 5, m6: 6, m10: 10, m12: 12, m4: 4, m7: 7, m9: 9, m11: 11, s2: 21, s3: 22 }, episodeArt = [20, 21, 6, 9, 4, 12], channelArt = [1, 21, 12, 3, 4, 5]
// Sender, deren vergangene Sendungen sich nachholen lassen.
const keeps = [0, 1, 2, 4]
const seen = { m1: [3200, 9180], m2: [1300, 5640], m8: [5100, 9900], s1: [1500, 2400] }
const posters = { m3: '3-', m5: '5-', m6: '6', m10: '10', m12: '12', m4: '4-' }
// Alle Poster, fuer die uebrigen Ansichten. Sie laden erst, wenn jemand dort hingeht.
const covers = { ...posters, m1: '1', m2: '2', m7: '7', m8: '8-', m9: '9-', m11: '11-', s1: '20', s2: '21', s3: '22' }
const version = '1.' + parseInt(fs.readFileSync(path.resolve(__dirname, '../../version.txt'), 'utf8'))

const logo = `<g transform="translate(-41.5 -61.5)"><path fill="none" stroke="currentColor" stroke-width="9" d="M76,66h-18a12,12 0,0 0,0 24h6a12,12 0,0 1,0 24h-18M126,66h-10a24,24 0,0 0,0 48h10M196,118.5v-52.5h16a13,13 0,0 1,0 26h-16M238,66h36M256,66v52.5"/><path fill="currentColor" fill-rule="evenodd" d="M137,118.5L155.5,61.5h9L183,118.5h-9.6l-4.2,-13h-18.4l-4.2,13zM153.7,96.5h12.6L160,77.2zM206,94h10.5L233,118.5h-10.5z"/></g>`
const wordmark = label => `<svg class="mark" viewBox="0 0 232.5 57" ${label ? 'role="img" aria-label="Scart"' : 'aria-hidden="true"'}>${logo}</svg>`

// Dieselben Symbole wie in der App (Icons in ui/Kit.kt).
const icons = {
  home: 'M4,11L12,4L20,11V20H14.5V14.5H9.5V20H4Z', live: 'M12,11.9V12.1M8.8,8.8A4.5,4.5 0 0,0 8.8,15.2M15.2,8.8A4.5,4.5 0 0,1 15.2,15.2M5.8,5.8A8.8,8.8 0 0,0 5.8,18.2M18.2,5.8A8.8,8.8 0 0,1 18.2,18.2',
  person: 'M12,4A4,4 0 1,0 12,12A4,4 0 1,0 12,4M4.5,20C4.5,16.5 7.8,14.5 12,14.5C16.2,14.5 19.5,16.5 19.5,20', shield: 'M12,3.5L19,6V11.5C19,16 16,19 12,20.5C8,19 5,16 5,11.5V6Z',
  look: 'M12,3.5A8.5,8.5 0 1,0 12,20.5A8.5,8.5 0 1,0 12,3.5M12,3.5V20.5M12,7.5H19.2M12,12H20.5M12,16.5H19.2', heart: 'M12,19.5C5,15 3.5,11.5 3.5,9A4.3,4.3 0 0,1 12,7.5A4.3,4.3 0 0,1 20.5,9C20.5,11.5 19,15 12,19.5Z',
  restart: 'M5,5V10H10M5.5,10A7,7 0 1,1 5,13.5', audio: 'M4,9.5V14.5H7.5L12,18.5V5.5L7.5,9.5ZM15.5,9A4,4 0 0,1 15.5,15M18,6.5A8,8 0 0,1 18,17.5', subs: 'M3.5,5.5H20.5V18.5H3.5ZM7,12H11M14,12H17M7,15H14',
  left: 'M15,5L8,12L15,19', right: 'M9,5L16,12L9,19', up: 'M5,15L12,8L19,15', down: 'M5,9L12,16L19,9', back: 'M9,6L4.5,10.5L9,15M5,10.5H15A4.5,4.5 0 0,1 15,19.5H12', check: 'M5,12.5L10,17.5L19,7', search: 'M10.5,4.5A6,6 0 1,0 10.5,16.5A6,6 0 1,0 10.5,4.5M15,15L20,20', movies: 'M4,5H20V19H4ZM8,5V19M16,5V19M4,12H8M16,12H20', series: 'M3.5,7.5H20.5V19.5H3.5ZM8,3.5L12,7.5L16,3.5',
  debrid: 'M7.5,18.5H17A4,4 0 0,0 17.8,10.6A6,6 0 0,0 6.3,9.8A4.4,4.4 0 0,0 7.5,18.5M10.7,11V15.4L14.3,13.2Z', settings: 'M4,7H13M17,7H20M4,17H7M11,17H20M15,5V9M9,15V19', folder: 'M3.5,6H10L12,8.5H20.5V19H3.5Z', swarm: 'M12,4.2A2.3,2.3 0 1,0 12,8.8A2.3,2.3 0 1,0 12,4.2M5.8,15A2.3,2.3 0 1,0 5.8,19.6A2.3,2.3 0 1,0 5.8,15M18.2,15A2.3,2.3 0 1,0 18.2,19.6A2.3,2.3 0 1,0 18.2,15M10.8,8.5L7,15.3M13.2,8.5L17,15.3M8.1,17.3H15.9',
  globe: 'M12,3.5A8.5,8.5 0 1,0 12,20.5A8.5,8.5 0 1,0 12,3.5M3.5,12H20.5M12,3.5C8,7.5 8,16.5 12,20.5M12,3.5C16,7.5 16,16.5 12,20.5', mic: 'M12,3.5A3,3 0 0,0 9,6.5V11.5A3,3 0 0,0 15,11.5V6.5A3,3 0 0,0 12,3.5M5.5,11.5A6.5,6.5 0 0,0 18.5,11.5M12,18V21',
  phone: 'M7.5,3.5H16.5V20.5H7.5ZM11,17.5H13', erase: 'M9,6H20V18H9L3.5,12ZM12,9.5L17,14.5M17,9.5L12,14.5', moon: 'M19.5,14.2A8,8 0 1,1 9.8,4.5A6.3,6.3 0 0,0 19.5,14.2Z',
}
const solid = { play: 'M7,4.5L19.5,12L7,19.5Z', pause: 'M6.5,5H10V19H6.5ZM14,5H17.5V19H14Z', next: 'M5,5L15,12L5,19ZM16.5,5H19V19H16.5Z' }
const icon = (n, cls = '') => `<svg class="i ${solid[n] ? 'solid ' : ''}${cls}" viewBox="0 0 24 24" aria-hidden="true"><path d="${solid[n] || icons[n]}"/></svg>`

// Zwei Reihen zu je zehn flachen Kontakten, dazu der Rahmen mit der schraegen Ecke.
const pins = y => Array.from({ length: 10 }, (_, i) => `<rect x="${62 + i * 46 + (y > 100 ? 23 : 0)}" y="${y}" width="9" height="34" rx="1.5"/>`).join('')
const plug = label => `<svg class="plug" viewBox="12 12 576 176" role="img" aria-label="${label}"><path d="M14,14H536L586,64V186H14Z"/><path d="M34,34H527L566,73V166H34Z"/>${pins(56)}${pins(112)}</svg>`

const tv = (l, t, up) => {
  const a = t.app, img = (name, w, h) => `<img src="${up}img/${name}.webp" width="${w}" height="${h}" alt="">`
  // Das ganze Menue steht nur einmal in der Seite, tv.js setzt es in die uebrigen Ansichten.
  const places = { home: 'home', search: 'search', movies: 'movies', series: 'series', guide: 'live', debrid: 'debrid', favorites: 'heart', profiles: 'person', vpn: 'shield', settings: 'settings' }
  const bar = here => `<div class="side-bar" data-here="${here}">${here === 'home' ? Object.entries(places).map(([go, i]) => `<div data-row><b data-key="to-${go}" data-go="${go}"${go === here ? ' class="here"' : ''} data-say="${a.menu[go]}">${icon(i)}<span>${a.menu[go]}</span></b></div>`).join('') : ''}</div>`
  const pill = (key, text, i) => `<b data-key="${key}">${i ? icon(i) : ''}<span>${text}</span></b>`, o = a.settings
  const screen = (name, body) => `<div class="screen ${name}${name === 'home' ? ' on' : ''}${body.includes('side-bar') ? ' with' : ''}" data-screen="${name}">${body}</div>`
  const film = id => `data-key="${id}" data-film="${id}" data-say="${t.films[id][0]}"`
  const words = '<div class="title"></div><div class="meta"></div><div class="plot"></div>'
  return `<div class="glass" data-screen="home" aria-hidden="true">
        <div class="pics"><img class="on" data-id="1" src="${up}img/b-1.webp" width="1280" height="720" alt="" fetchpriority="high"></div>
        <canvas class="motif"></canvas>
        ${screen('home', `${bar('home')}
          <div class="words"><div class="title">${t.films.m1[0]}</div><div class="meta">${t.films.m1[1]}</div><div class="plot">${t.films.m1[2]}</div></div>
          <div class="deck" data-second="false">
            <div class="shelf resume"><h4>${a.continue}</h4><div class="strip" data-row>${Object.keys(seen).map((id, i) => `<div class="tile${i ? '' : ' at'}" ${film(id)}><div class="pic">${img(`b-${art[id]}-s`, 480, 270)}<u class="p-${id}"><i></i></u></div><p>${t.films[id][0]}</p><small>${t.left[id]}</small></div>`).join('')}</div></div>
            <div class="shelf posters"><h4>${a.fresh}</h4><div class="strip" data-row>${Object.entries(posters).map(([id, p]) => `<div class="tile" ${film(id)}><div class="pic">${img('p-' + p + (p.endsWith('-') ? l : ''), 240, 360)}</div></div>`).join('')}</div></div>
          </div>`)}
        ${screen('detail', `<div class="words">${words}</div>
          <div class="buttons" data-row><b data-key="play">${icon('play')}<span></span></b><b data-key="again">${icon('restart')}<span>${a.again}</span></b><b data-key="heart">${icon('heart')}<span>${a.favorite}</span></b><b data-key="seen">${icon('check')}<span>${a.unseen}</span></b></div>
          <div class="episodes"><div class="strip" data-row>${t.episodes.map((n, i) => `<div class="tile" data-key="e${i + 1}" data-say="${i + 1}. ${n}"><div class="pic">${img(`b-${episodeArt[i]}-s`, 480, 270)}${i === 2 ? '<u class="p-s1"><i></i></u>' : ''}</div><p>${i + 1}. ${n}</p></div>`).join('')}</div></div>`)}
        ${screen('player', `<div class="shade"></div><div class="caption"><span>${a.line}</span></div>
          <div class="controls"><div class="head"><div class="name"></div><div class="sub"></div></div>
            <div class="track" data-row><b data-key="pause" data-say="Pause">${icon('pause')}${icon('play')}</b><span class="passed"></span><div class="line"><i></i></div><span class="remains"></span></div>
            <div class="buttons" data-row><b data-key="subs">${icon('subs')}<span>${a.subs}</span></b><b data-key="next">${icon('next')}<span>${a.next}</span></b><b data-key="sleep">${icon('moon')}<span>${a.sleep}</span></b></div></div>`)}
        ${screen('guide', `<div class="head"><strong>${a.guide}</strong><em>‹  ${a.group}  ›</em><span class="clock"></span></div>
          <div class="info"><span class="when"></span><em class="again" hidden>${a.watchAgain}</em><strong class="what"></strong></div>
          <div class="hours"><i></i><span></span><span></span><span></span><span></span></div>
          <div class="channels">${t.channels.map(([n], i) => `<div class="channel"><strong>${n}${keeps.includes(i) ? icon('restart') : ''}</strong><div class="shows"></div></div>`).join('')}<div class="lane"><div class="now"></div></div></div>
          <div class="help">${a.guideHelp}</div>`)}
        ${screen('look', `${bar('settings')}<div class="title">${a.look}</div><div class="plot">${a.lookText}</div>
          <div class="skins" data-row>${Object.entries(t.skins).map(([k, v]) => `<div class="skin s-${k}" data-key="${k}" data-skin="${k}"><div class="mini"><i></i><i></i><s></s><s></s><s></s><s></s></div><p>${icon('check')}<span>${v}</span></p></div>`).join('')}</div>
          <div class="buttons" data-row><b data-key="motion">${a.motionOn}</b><small>${a.autoText}</small></div>`)}
        ${screen('profiles', `${bar('profiles')}<div class="title">${a.who}</div>
          <div class="people" data-row>${[['anna', 'Anna'], ['ben', 'Ben'], ['mia', 'Mia', a.kids]].map(([k, n, s]) => `<div class="person" data-key="${k}"><b>${n[0]}</b><p>${n}</p>${s ? `<small>${s}</small>` : ''}</div>`).join('')}</div>`)}
        ${['movies', 'series', 'debrid'].map(n => screen(n, `${bar(n)}<div class="words">${words}</div><div class="deck"></div>`)).join('')}
        ${screen('favorites', `${bar('favorites')}<div class="title">${a.menu.favorites}</div><div class="plot">${a.empty}</div><div class="cards"></div>`)}
        ${screen('search', `${bar('search')}<div class="typing"><div class="field">${icon('search')}<span></span></div>
          <div class="keys">${pill('speak', a.speak, 'mic')}${pill('phone', a.phone, 'phone')}</div>
          <div class="keys">${[...'abcdefghijklmnopqrstuvwxyz0123456789'].map(c => `<b data-key="k-${c}">${c}</b>`).join('')}<b data-key="space">${a.space}</b><b data-key="clear">${a.clear}</b><b data-key="erase" data-say="⌫">${icon('erase')}</b></div></div>
          <div class="plot">${a.nothing}</div><div class="cards"></div>`)}
        ${screen('settings', `${bar('settings')}<div class="sheet"><div class="title">${a.menu.settings}</div>
          <div class="pair" data-row><div><h4>${o.source}</h4><small>${o.where}</small><small class="state">${o.counts}</small><div class="buttons">${pill('refresh', o.refresh, 'restart')}${pill('categories', o.categories)}${pill('lists', o.lists)}${pill('out', o.out)}</div></div>
            <div><h4>Scart</h4><small>${o.version} ${version}</small><small>${o.check}</small><div class="buttons">${pill('update', o.update)}</div></div></div>
          <h4>${o.general}</h4><small class="long">${o.rateText}</small>
          <div class="buttons" data-row>${pill('rate', o.rate[1])}${pill('own', o.own, 'folder')}${pill('language', o.language, 'globe')}${pill('people', o.profiles, 'person')}${pill('skins', o.look, 'look')}${pill('torrents', o.torrents, 'swarm')}</div>
          <h4>${o.tmdb}</h4><small class="long">${o.tmdbText}</small><div class="buttons" data-row>${pill('tmdb', o.key)}</div></div>`)}
        ${screen('hello', `<div class="light"></div><svg class="stecker" viewBox="0 0 300 124"><path d="M3,3H258L297,42V121H3Z"/><g transform="translate(34 33.5)">${logo}</g></svg><div class="title">${a.hello[0]}</div><div class="plot">${a.hello[1]}</div>
          <div class="buttons" data-row>${pill('start', a.hello[2])}${pill('language', a.hello[3], 'globe')}</div>`)}
        ${screen('vpn', `${bar('vpn')}<div class="left"><div class="title"></div><div class="plot"></div>
          <div class="buttons" data-row><b data-key="connect"><span></span></b></div>
          <div class="rowline" data-row><div data-key="kill" class="switch on" data-say="${a.kill}"><div><p>${a.kill}</p><small>${a.killText}</small></div><u><i></i></u></div></div></div>
          <canvas class="globe"></canvas><div class="facts">${a.facts.map(f => `<div><small>${f}</small><b></b></div>`).join('')}</div>`)}
        <div class="toast"></div>
      </div>`
}

const page = (l, t) => {
  const up = l === 'de' ? '../' : '', other = l === 'de' ? '../' : 'de/'
  const data = {
    up, other, covers: Object.fromEntries(Object.entries(covers).map(([id, p]) => [id, p + (p.endsWith('-') ? l : '')])), text: t.app, left: seen, channels: t.channels.map((c, i) => [...c, channelArt[i], keeps.includes(i)]), episodes: t.episodes.map((n, i) => [n, episodeArt[i]]),
    films: Object.fromEntries(Object.entries(t.films).map(([id, [name, meta, plot, long]]) => [id, { name, meta, plot, long, art: art[id] }])),
  }
  return `<!doctype html>
<html lang="${l}" data-skin="Standard">
<head>
<meta charset="utf-8">
<meta name="viewport" content="width=device-width, initial-scale=1">
<meta http-equiv="Content-Security-Policy" content="default-src 'none'; img-src 'self'; style-src 'self'; script-src 'self'; font-src 'self'; base-uri 'none'; form-action 'none'">
<meta name="referrer" content="no-referrer">
<meta name="color-scheme" content="dark">
<title>${t.title}</title>
<meta name="description" content="${t.description}">
<link rel="canonical" href="${SITE}${l === 'de' ? 'de/' : ''}">
<link rel="alternate" hreflang="en" href="${SITE}">
<link rel="alternate" hreflang="de" href="${SITE}de/">
<link rel="alternate" hreflang="x-default" href="${SITE}">
<meta property="og:type" content="website">
<meta property="og:url" content="${SITE}${l === 'de' ? 'de/' : ''}">
<meta property="og:title" content="${t.title}">
<meta property="og:description" content="${t.description}">
<meta property="og:image" content="${SITE}img/og.jpg">
<meta property="og:image:width" content="1200">
<meta property="og:image:height" content="630">
<meta name="twitter:card" content="summary_large_image">
<link rel="icon" href="${up}icon.svg" type="image/svg+xml">
<link rel="preload" href="${up}fonts/roboto-medium.woff" as="font" type="font/woff" crossorigin>
<link rel="stylesheet" href="${up}${stamp('style.css')}">
<link rel="stylesheet" href="${up}${stamp('tv.css')}">
<script type="application/json" id="data">${JSON.stringify(data).replace(/</g, '\\u003c')}</script>
${['skins', 'land', 'globe', 'tv', 'site'].map(s => `<script src="${up}${stamp(s + '.js')}" defer></script>`).join('\n')}
</head>
<body>
<a class="skip" href="#content">${t.skip}</a>
<header class="bar">
  <a href="#top" aria-label="Scart">${wordmark()}</a>
  <nav><a href="${other}" lang="${l === 'de' ? 'en' : 'de'}" hreflang="${l === 'de' ? 'en' : 'de'}">${t.other}</a><a class="pill small-pill" href="#install">${t.get}</a></nav>
</header>

<main id="content">
<div class="stage">
  <div class="room">
    <div class="set">
      <div class="glow" aria-hidden="true"></div>
      <div class="tv" tabindex="0" role="application" aria-label="${t.tv}">
      ${tv(l, t, up)}
      </div>
      <div class="under">
        <div class="remote" role="group" aria-label="${t.remote}">
          ${['back', 'left', 'up', 'down', 'right', 'ok'].map(k => `<button type="button" data-press="${k}" aria-label="${t.keys[k]}">${k === 'ok' ? 'OK' : icon(k)}</button>`).join('')}
        </div>
        <p><span class="fine">${t.hint}</span><span class="coarse">${t.hintTouch}</span></p>
      </div>
      <p class="hidden" id="spoken" aria-live="polite"></p>
    </div>
  </div>
  <div class="story">
    <section class="chapter" id="top">
      <h1>${t.top[0]}</h1>
      <p>${t.top[1]}</p>
      <p class="do"><a class="pill" href="#install">${t.top[2]}</a></p>
    </section>
    ${t.chapters.map(([id, h, text, a, b, note]) => `<section class="chapter" id="${id}">
      <h2>${h}</h2>
      <p>${text}</p>
      ${id === 'look' ? `<div class="seasons" role="group" aria-label="${t.skinsLabel}">${Object.entries(t.skins).filter(([k]) => k !== 'Auto').map(([k, v]) => `<button type="button" data-skin="${k}" aria-pressed="${k === 'Standard'}"><i></i>${v}</button>`).join('')}</div>` : `<p class="do"><button type="button" class="pill quiet" data-act="${id}" data-a="${a}" data-b="${b}">${a}</button></p>`}
      ${note ? `<p class="small">${note}</p>` : ''}
    </section>`).join('\n    ')}
  </div>
</div>

<section class="sources" id="sources">
  <div class="words-top"><h2>${t.sources[0].replace('. ', '.<br>')}</h2><p>${t.sources[1]}</p></div>
  ${plug(t.plug)}
  <dl class="inputs">${t.sourceList.map(([a, b]) => `<div><dt>${a}</dt><dd>${b}</dd></div>`).join('')}</dl>
</section>

<section class="more">
  <h2>${t.more}</h2>
  <dl class="lines">${t.moreList.map(([a, b]) => `<div><dt>${a}</dt><dd>${b}</dd></div>`).join('')}</dl>
</section>

<section class="install" id="install">
  <h2>${t.install}</h2>
  <ol>
    ${t.steps.map(([a, b]) => `<li><h3>${a}</h3>${b ? `<p>${b}</p>` : `<div><p class="code">${CODE}</p><p class="address"><span>${t.long} <code>${APK.replace(/\//g, '/<wbr>')}</code></span><button type="button" class="pill" id="copy" data-text="${APK}" data-label="${t.copy}" data-done="${t.copied}" data-failed="${t.failed}">${t.copy}</button></p></div>`}</li>`).join('\n    ')}
  </ol>
  <p class="small">${t.works}</p>
</section>
</main>

<footer>
  ${wordmark(true)}
  <p>${t.legal}</p>
  <p class="links">${t.links.map(([a, b]) => `<a href="${b}">${a}</a>`).join('\n  ')}</p>
  <p class="small">${t.tmdb} ${t.privacy}</p>
</footer>
</body>
</html>
`
}

// Das grobe Raster der Landkarte, dasselbe wie in der App.
const land = fs.readFileSync(path.resolve(__dirname, '../../app/src/main/res/raw/land.bin')).subarray(0, 1500)
fs.writeFileSync(path.join(out, 'land.js'), `// Erzeugt von tools/web/build.js aus Natural Earth, gemeinfrei.\nconst LAND = '${land.toString('base64')}'\n`)
// Dasselbe Licht wie auf der Kachel der App (tools/web/logo.html).
const glow = (id, x, y, r, c) => `<radialGradient id="${id}" gradientUnits="userSpaceOnUse" cx="${x}" cy="${y}" r="${r}"><stop stop-color="${c}"/><stop offset=".5" stop-color="${c}" stop-opacity=".5"/><stop offset="1" stop-color="${c}" stop-opacity="0"/></radialGradient>`
const lit = id => `<rect width="64" height="64" rx="14" fill="url(#${id})"/>`
fs.writeFileSync(path.join(out, 'icon.svg'), `<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 64 64"><defs>${glow('a', 6, 68, 52, '#d67a3a')}${glow('b', 61, 67, 54, '#1e8096')}${glow('c', 32, 72, 31, '#fae2be')}</defs><rect width="64" height="64" rx="14" fill="#0b0b0c"/>${lit('a')}${lit('b')}${lit('c')}<path fill="none" stroke="#f4f4f5" stroke-width="7" d="M46,14h-18a9,9 0,0 0,0 18h8a9,9 0,0 1,0 18h-18"/></svg>\n`)

// Zuletzt die Seiten: Ihre Kennungen gehoeren zu den fertigen Dateien.
for (const l in texts) {
  const file = path.join(out, l === 'de' ? 'de/index.html' : 'index.html')
  fs.mkdirSync(path.dirname(file), { recursive: true })
  fs.writeFileSync(file, page(l, texts[l]))
}
