//! Was es zu sehen gibt und was man davon schon gesehen hat.

use regex::Regex;
use serde::{Deserialize, Serialize};
use std::collections::{BTreeMap, HashMap, HashSet};
use std::path::{Path, PathBuf};
use std::sync::LazyLock;
use std::time::{SystemTime, UNIX_EPOCH};

/// Woher ein Bild kommt.
#[derive(Clone, PartialEq, Eq, Hash, Debug)]
pub enum Pic {
    /// Gemaltes Beispielbild, steckt im Programm.
    Demo(String),
    /// Bilddatei neben dem Video.
    File(PathBuf),
    /// Standbild aus dem Video selbst.
    Still(PathBuf),
}

#[derive(Clone, Debug)]
pub struct Episode {
    pub key: String,
    pub season: u32,
    pub number: u32,
    pub name: String,
    pub path: Option<PathBuf>,
}

#[derive(Clone, Debug)]
pub struct Title {
    pub key: String,
    pub name: String,
    pub year: Option<i32>,
    pub genre: String,
    pub minutes: u32,
    pub plot: String,
    pub wide: Pic,
    pub poster: Option<Pic>,
    pub episodes: Vec<Episode>,
    /// null beim Beispiel, dort laeuft immer derselbe kleine Film.
    pub path: Option<PathBuf>,
    pub folder: Option<PathBuf>,
    pub added: u64,
}

impl Title {
    pub fn series(&self) -> bool {
        !self.episodes.is_empty()
    }

    pub fn seasons(&self) -> Vec<u32> {
        let mut all: Vec<u32> = self.episodes.iter().map(|e| e.season).collect();
        all.dedup();
        all
    }

    pub fn length(&self) -> String {
        if self.series() {
            let n = self.seasons().len();
            return if n == 1 { "1 Staffel".into() } else { format!("{n} Staffeln") };
        }
        if self.minutes == 0 { String::new() } else { minutes(self.minutes) }
    }
}

pub fn minutes(m: u32) -> String {
    if m >= 60 { format!("{} Std. {} Min.", m / 60, m % 60) } else { format!("{m} Min.") }
}

#[derive(Clone, Copy, Serialize, Deserialize, Debug)]
pub struct Progress {
    pub position: f64,
    pub duration: f64,
    pub at: u64,
}

impl Progress {
    pub fn fraction(&self) -> f32 {
        if self.duration > 0.0 { (self.position / self.duration).clamp(0.0, 1.0) as f32 } else { 0.0 }
    }
}

/// Alles, was zwischen zwei Starts erhalten bleibt.
#[derive(Clone, Serialize, Deserialize)]
#[serde(default)]
pub struct Store {
    pub folders: Vec<PathBuf>,
    pub progress: HashMap<String, Progress>,
    pub seen: HashSet<String>,
    pub favorites: HashSet<String>,
    pub volume: f64,
    pub size: f32,
    pub list: bool,
    pub window: [f32; 2],
    pub examples: bool,
}

impl Default for Store {
    fn default() -> Self {
        let now = now();
        let some = |f: f64, minutes: f64, ago: u64| Progress { position: f * minutes * 60.0, duration: minutes * 60.0, at: now - ago };
        Store {
            folders: vec![],
            progress: [("m1", some(0.35, 153.0, 0)), ("s1-1-3", some(0.62, 40.0, 60)), ("m2", some(0.23, 94.0, 120)), ("m8", some(0.51, 165.0, 180))].map(|(k, p)| (k.to_owned(), p)).into(),
            seen: ["s1-1-1", "s1-1-2", "m5"].map(String::from).into(),
            favorites: ["m6", "s2"].map(String::from).into(),
            volume: 100.0,
            size: 164.0,
            list: false,
            window: [1320.0, 860.0],
            examples: true,
        }
    }
}

pub fn now() -> u64 {
    SystemTime::now().duration_since(UNIX_EPOCH).map_or(0, |d| d.as_secs())
}

fn base(var: &str, fallback: &str) -> PathBuf {
    std::env::var_os(var).map(PathBuf::from).filter(|p| p.is_absolute()).unwrap_or_else(|| PathBuf::from(std::env::var_os("HOME").unwrap_or_default()).join(fallback)).join("scart")
}

pub fn cache() -> PathBuf {
    base("XDG_CACHE_HOME", ".cache")
}

impl Store {
    fn file() -> PathBuf {
        base("XDG_CONFIG_HOME", ".config").join("stand.json")
    }

    pub fn load() -> Self {
        std::fs::read_to_string(Self::file()).ok().and_then(|t| serde_json::from_str(&t).ok()).unwrap_or_default()
    }

    /// Erst daneben schreiben, dann tauschen: Ein Absturz mittendrin soll den Verlauf nicht kosten.
    pub fn save(&self) {
        let file = Self::file();
        let _ = file.parent().map(std::fs::create_dir_all);
        let next = file.with_extension("neu");
        if let Ok(text) = serde_json::to_string_pretty(self)
            && std::fs::write(&next, text).is_ok()
        {
            let _ = std::fs::rename(next, file);
        }
    }

    /// Angefangen und noch nicht zu Ende.
    pub fn open(&self, key: &str) -> Option<&Progress> {
        self.progress.get(key).filter(|p| !self.seen.contains(key) && p.position > 0.0)
    }

    /// Womit es bei einer Serie weitergeht: die zuletzt angefangene Folge, sonst die erste ungesehene.
    pub fn current<'a>(&self, t: &'a Title) -> Option<&'a Episode> {
        let last = t.episodes.iter().filter_map(|e| self.open(&e.key).map(|p| (p.at, e))).max_by_key(|(at, _)| *at);
        last.map(|(_, e)| e).or_else(|| t.episodes.iter().find(|e| !self.seen.contains(&e.key))).or(t.episodes.first())
    }

    /// Angefangene Stelle eines Films oder der laufenden Folge.
    pub fn going(&self, t: &Title) -> Option<&Progress> {
        if t.series() { self.current(t).and_then(|e| self.open(&e.key)) } else { self.open(&t.key) }
    }

    pub fn done(&self, t: &Title) -> bool {
        if t.series() { t.episodes.iter().all(|e| self.seen.contains(&e.key)) } else { self.seen.contains(&t.key) }
    }

    pub fn mark(&mut self, key: &str, on: bool) {
        if on { self.seen.insert(key.to_owned()); } else { self.seen.remove(key); }
        self.progress.remove(key);
    }

    pub fn mark_title(&mut self, t: &Title, on: bool) {
        if t.series() { t.episodes.iter().for_each(|e| self.mark(&e.key, on)) } else { self.mark(&t.key, on) }
    }

    pub fn note(&self, t: &Title) -> String {
        if t.series() {
            return self.current(t).map_or(String::new(), |e| format!("Staffel {}, Folge {}", e.season, e.number));
        }
        match self.open(&t.key) {
            Some(p) => format!("Noch {}", minutes((((p.duration - p.position) / 60.0) as u32).max(1))),
            None => t.year.map_or(String::new(), |y| y.to_string()),
        }
    }

    pub fn remember(&mut self, key: &str, position: f64, duration: f64) {
        if duration <= 0.0 {
            return;
        }
        // Hoechstens die letzten drei Minuten gelten als Abspann, wie am Fernseher.
        if duration - position <= (duration / 20.0).min(180.0) {
            self.mark(key, true);
        } else if position > 5.0 {
            self.seen.remove(key);
            self.progress.insert(key.to_owned(), Progress { position, duration, at: now() });
        }
    }
}

#[derive(Deserialize)]
struct Demo {
    titles: Vec<DemoTitle>,
    episodes: Vec<(String, u32)>,
}

#[derive(Deserialize)]
struct DemoTitle {
    key: String,
    name: String,
    year: i32,
    genre: String,
    minutes: u32,
    plot: String,
    wide: String,
    poster: String,
    seasons: u32,
}

/// Beispiele aus der Stummfilmzeit, solange noch kein eigener Ordner da ist.
pub fn examples() -> Vec<Title> {
    let demo: Demo = serde_json::from_str(include_str!("../assets/demo.json")).expect("Beispiele");
    let count = demo.titles.len() as u64;
    demo.titles.into_iter().enumerate().map(|(i, t)| Title {
        episodes: (1..=t.seasons).flat_map(|s| demo.episodes.iter().enumerate().map(move |(n, e)| (s, n as u32 + 1, e))).map(|(season, number, (name, _))| Episode {
            key: format!("{}-{season}-{number}", t.key), season, number, name: if season == 1 { name.clone() } else { String::new() }, path: None,
        }).collect(),
        key: t.key, name: t.name, year: Some(t.year), genre: t.genre, minutes: t.minutes, plot: t.plot, wide: Pic::Demo(t.wide), poster: Some(Pic::Demo(t.poster)), path: None, folder: None,
        added: count - i as u64,
    }).collect()
}

const VIDEOS: [&str; 10] = ["mkv", "mp4", "m4v", "mov", "avi", "webm", "ts", "m2ts", "mpg", "mpeg"];

fn extension(p: &Path) -> String {
    p.extension().map_or(String::new(), |e| e.to_string_lossy().to_lowercase())
}

pub fn is_video(p: &Path) -> bool {
    VIDEOS.contains(&extension(p).as_str())
}

pub fn is_subtitle(p: &Path) -> bool {
    ["srt", "ass", "ssa", "vtt", "sub"].contains(&extension(p).as_str())
}

/// Was ein Dateipfad verraet, nach denselben Regeln wie in der App fuer Fire TV (OwnNames.kt).
#[derive(Debug, PartialEq)]
pub struct Name {
    pub name: String,
    pub year: Option<i32>,
    pub part: Option<(u32, u32)>,
    pub episode: String,
}

static CODE: LazyLock<Regex> = LazyLock::new(|| Regex::new(r"(?i)(?:^|[ \[(])(?:s(\d{1,2}) ?e(\d{1,4})|(\d{1,2})x(\d{2,3}))(?:\D|$)").unwrap());
static SEASON: LazyLock<Regex> = LazyLock::new(|| Regex::new(r"(?i)^(?:season|staffel|s) ?(\d{1,2})$").unwrap());
static SEASON_IN: LazyLock<Regex> = LazyLock::new(|| Regex::new(r"(?i) (?:season|staffel|s) ?\d{1,2}(?: .*)?$").unwrap());
static NUMBER: LazyLock<Regex> = LazyLock::new(|| Regex::new(r"(?i)^(?:(?:episode|folge|ep?) ?)?(\d{1,3})(?: |$)").unwrap());
static TECH: LazyLock<Regex> = LazyLock::new(|| {
    Regex::new(r"(?i)^(?:(?:480|576|720|1080|2160)[pi]|uhd|bluray|blu-ray|bdrip|brrip|remux|web-?dl|web-?rip|hdtv|hdrip|dvd(?:rip)?|[xh]26[45]|hevc|avc|av1|xvid|divx|aac.*|e?ac3|ddp?\d*|dts.*|truehd|atmos|hdr.*|10bit|proper|repack)$").unwrap()
});
const SOFT: [&str; 14] = ["german", "english", "multi", "dl", "dual", "web", "4k", "dubbed", "subbed", "complete", "extended", "uncut", "internal", "nf"];
static EXTRA: LazyLock<Regex> = LazyLock::new(|| Regex::new(r"(?i)(?:^|[ ._-])(?:sample|trailer|featurettes?|extras?|bonus)(?:$|[ ._-])").unwrap());

fn spaced(s: &str) -> String {
    let t = s.replace('_', " ");
    // Punkte trennen nur, wenn es sonst keine Leerzeichen gibt: "Dr. Seltsam" bleibt, wie es ist.
    let t = if t.contains(' ') { t } else { t.replace('.', " ") };
    t.split_whitespace().collect::<Vec<_>>().join(" ")
}

/// Ab welchem Wort die technischen Angaben beginnen.
fn cut(words: &[&str], from: usize) -> usize {
    let bare = |w: &str| w.trim_matches(['(', ')', '[', ']']).to_owned();
    let hard = |w: &str| TECH.is_match(&bare(w)) || bare(w).split_once('-').is_some_and(|(a, _)| TECH.is_match(a));
    let soft = |w: &str| SOFT.contains(&bare(w).to_lowercase().as_str());
    (from..words.len()).find(|&i| hard(words[i]) || soft(words[i]) && words.get(i + 1).is_some_and(|n| hard(n) || soft(n))).unwrap_or(words.len())
}

fn title(text: &str) -> (String, Option<i32>) {
    let words: Vec<&str> = text.split(' ').filter(|w| !w.is_empty()).collect();
    let head = &words[..cut(&words, 1)];
    let year = |w: &str| {
        let n = w.trim_matches(['(', ')', '[', ']']);
        (n.len() == 4).then(|| n.parse::<i32>().ok()).flatten().filter(|y| (1900..2040).contains(y))
    };
    // "Urlaub 2019 Kroatien" ist kein Film "Urlaub" von 2019: Die Zahl zaehlt nur am Ende oder in Klammern.
    let at = (1..head.len()).rev().find(|&i| year(head[i]).is_some() && (i == head.len() - 1 || !head[i].starts_with(|c: char| c.is_ascii_digit())));
    let name = head[..at.unwrap_or(head.len())].join(" ").trim_matches([' ', '-', '(', '[']).to_owned();
    let nice = if name.chars().any(char::is_uppercase) { name } else {
        name.split(' ').map(|w| w.chars().next().map_or(String::new(), |c| c.to_uppercase().collect::<String>() + &w[c.len_utf8()..])).collect::<Vec<_>>().join(" ")
    };
    (if nice.is_empty() { text.to_owned() } else { nice }, at.and_then(|i| year(head[i])))
}

pub fn parse(path: &Path) -> Name {
    let file = spaced(&path.file_stem().unwrap_or_default().to_string_lossy());
    let folders: Vec<String> = path.parent().into_iter().flat_map(|p| p.components()).map(|c| spaced(&c.as_os_str().to_string_lossy())).collect();
    let season = folders.iter().rev().find_map(|f| SEASON.captures(f).and_then(|c| c[1].parse::<u32>().ok()));
    let (part, before, after) = if let Some(c) = CODE.captures(&file) {
        let n = |i: usize, j: usize| c.get(i).or(c.get(j)).and_then(|m| m.as_str().parse().ok()).unwrap_or(1);
        let end = c.get(2).or(c.get(4)).map_or(0, |m| m.end());
        ((n(1, 3), n(2, 4)), file[..c.get(0).unwrap().start()].to_owned(), file[end..].to_owned())
    } else if let (Some(s), Some(c)) = (season, NUMBER.captures(&file)) {
        ((s, c[1].parse().unwrap_or(1)), String::new(), file[c.get(1).unwrap().end()..].to_owned())
    } else {
        let own = title(&file);
        // Der Ordner weiss es oft besser: "Dune (2021)/film.mkv".
        let (name, year) = if own.1.is_none() { folders.last().map(|f| title(f)).filter(|f| f.1.is_some()).unwrap_or(own) } else { own };
        return Name { name, year, part: None, episode: String::new() };
    };
    let above = folders.iter().rev().find(|f| !SEASON.is_match(f)).map(|f| SEASON_IN.replace(f, "").into_owned());
    let before = before.trim_matches([' ', '-', '[', '(']).to_owned();
    let (name, year) = title(&if before.is_empty() { above.unwrap_or(file.clone()) } else { before });
    let after = after.trim_matches([' ', '-', ']', ')']).to_owned();
    let words: Vec<&str> = after.split(' ').collect();
    Name { name, year, part: Some(part), episode: words[..cut(&words, 0)].join(" ").trim_matches([' ', '-']).to_owned() }
}

fn walk(dir: &Path, depth: u32, out: &mut Vec<PathBuf>) {
    let Ok(all) = std::fs::read_dir(dir) else { return };
    for e in all.flatten() {
        let p = e.path();
        let name = e.file_name().to_string_lossy().into_owned();
        if name.starts_with('.') || EXTRA.is_match(p.file_stem().map_or("".into(), |s| s.to_string_lossy()).as_ref()) {
            continue;
        }
        if p.is_dir() {
            if depth < 8 { walk(&p, depth + 1, out) }
        } else if is_video(&p) {
            out.push(p);
        }
    }
}

/// Ein Poster, wie es Kodi, Jellyfin und andere neben das Video legen.
fn poster(video: &Path) -> Option<Pic> {
    let dir = video.parent()?;
    let own = video.file_stem()?.to_string_lossy().into_owned();
    [format!("{own}-poster"), own, "poster".into(), "folder".into(), "cover".into()].iter().flat_map(|n| ["jpg", "jpeg", "png"].map(|e| dir.join(format!("{n}.{e}")))).find(|p| p.is_file()).map(Pic::File)
}

/// Liest einen Ordner mit Videos und macht daraus Filme und Serien.
pub fn scan(folder: &Path) -> Vec<Title> {
    let mut files = vec![];
    walk(folder, 0, &mut files);
    files.sort();
    let mut out = vec![];
    let mut shows: BTreeMap<String, Title> = BTreeMap::new();
    for path in files {
        let n = parse(path.strip_prefix(folder).unwrap_or(&path));
        // Liegt die Serie direkt im gewaehlten Ordner, steht ihr Name nur dort.
        let n = if n.part.is_some() && n.name.is_empty() { parse(&path) } else { n };
        let added = path.metadata().and_then(|m| m.modified()).ok().and_then(|t| t.duration_since(UNIX_EPOCH).ok()).map_or(0, |d| d.as_secs());
        let key = path.to_string_lossy().into_owned();
        let Some((season, number)) = n.part else {
            out.push(Title {
                key, name: n.name, year: n.year, genre: String::new(), minutes: 0, plot: String::new(), wide: Pic::Still(path.clone()), poster: poster(&path), episodes: vec![],
                path: Some(path), folder: Some(folder.into()), added,
            });
            continue;
        };
        let show = shows.entry(n.name.to_lowercase()).or_insert_with(|| Title {
            key: format!("{}#{}", folder.display(), n.name.to_lowercase()), name: n.name.clone(), year: n.year, genre: String::new(), minutes: 0, plot: String::new(),
            wide: Pic::Still(path.clone()), poster: poster(&path).filter(|p| !matches!(p, Pic::File(f) if f.file_stem() == path.file_stem())), episodes: vec![], path: None, folder: Some(folder.into()), added: 0,
        });
        show.added = show.added.max(added);
        // "dark" und "Dark": der schoener geschriebene Name gewinnt.
        if n.name.chars().filter(|c| c.is_uppercase()).count() > show.name.chars().filter(|c| c.is_uppercase()).count() { show.name = n.name }
        if !show.episodes.iter().any(|e| (e.season, e.number) == (season, number)) {
            show.episodes.push(Episode { key, season, number, name: n.episode, path: Some(path) });
        }
    }
    for mut s in shows.into_values() {
        s.episodes.sort_by_key(|e| (e.season == 0, e.season, e.number));
        out.push(s);
    }
    out
}

#[cfg(test)]
mod tests {
    use super::*;

    fn film(name: &str, year: Option<i32>) -> Name {
        Name { name: name.into(), year, part: None, episode: String::new() }
    }

    fn part(name: &str, s: u32, e: u32, episode: &str) -> Name {
        Name { name: name.into(), year: None, part: Some((s, e)), episode: episode.into() }
    }

    /// Dieselben Beispiele wie im Test der App fuer Fire TV.
    #[test]
    fn dateinamen() {
        for (path, want) in [
            ("Filme/Dune.2021.German.DL.2160p.UHD.BluRay.x265-GRP.mkv", film("Dune", Some(2021))),
            ("Dune (2021)/film.mkv", film("Dune", Some(2021))),
            ("Blade.Runner.2049.2017.1080p.mkv", film("Blade Runner 2049", Some(2017))),
            ("1917.2019.1080p.mkv", film("1917", Some(2019))),
            ("Dr. Seltsam (1964).mkv", film("Dr. Seltsam", Some(1964))),
            ("The.German.Doctor.2013.mkv", film("The German Doctor", Some(2013))),
            ("Urlaub 2019 Kroatien.mp4", film("Urlaub 2019 Kroatien", None)),
            ("Dark.S01E03.Gestern.und.Heute.1080p.WEB-DL.mkv", part("Dark", 1, 3, "Gestern und Heute")),
            ("Serien/Dark/Staffel 2/05 - Verloren.mkv", part("Dark", 2, 5, "Verloren")),
            ("The.Office.3x07.mkv", part("The Office", 3, 7, "")),
            ("dark.s01.german.1080p.web/dark.s01e01.german.1080p.web.h264.mkv", part("Dark", 1, 1, "")),
        ] {
            assert_eq!(parse(Path::new(path)), want, "{path}");
        }
    }

    #[test]
    fn ordner_wird_zur_bibliothek() {
        let dir = std::env::temp_dir().join(format!("scart-test-{}", std::process::id()));
        for f in ["Metropolis (1927).mkv", "Metropolis (1927)-poster.jpg", "Serien/Dark/Staffel 1/02 - Lügen.mkv", "Serien/Dark/Staffel 1/01 - Geheimnisse.mkv", "Serien/dark.s02e01.mkv", "Sample/sample.mkv", ".versteckt/x.mkv", "liesmich.txt"] {
            let p = dir.join(f);
            std::fs::create_dir_all(p.parent().unwrap()).unwrap();
            std::fs::write(p, "x").unwrap();
        }
        let all = scan(&dir);
        assert_eq!(all.iter().map(|t| t.name.as_str()).collect::<Vec<_>>(), ["Metropolis", "Dark"]);
        assert_eq!(all[0].poster, Some(Pic::File(dir.join("Metropolis (1927)-poster.jpg"))));
        assert_eq!(all[1].episodes.iter().map(|e| (e.season, e.number, e.name.as_str())).collect::<Vec<_>>(), [(1, 1, "Geheimnisse"), (1, 2, "Lügen"), (2, 1, "")]);
        std::fs::remove_dir_all(dir).unwrap();
    }

    #[test]
    fn weiter_geht_es_an_der_richtigen_stelle() {
        let all = examples();
        let show = all.iter().find(|t| t.key == "s1").unwrap();
        let mut s = Store::default();
        assert_eq!(s.current(show).unwrap().number, 3);
        s.remember("s1-1-3", 2390.0, 2400.0);
        assert!(s.seen.contains("s1-1-3"), "der Abspann zaehlt als gesehen");
        assert_eq!(s.current(show).unwrap().number, 4);
        s.remember("s1-2-5", 600.0, 2400.0);
        assert_eq!(s.current(show).map(|e| (e.season, e.number)), Some((2, 5)), "zuletzt angefangen geht vor");
        s.mark_title(show, true);
        assert!(s.done(show) && s.going(show).is_none());
        s.mark_title(show, false);
        assert_eq!(s.current(show).unwrap().number, 1);
        s.remember("m1", 2.0, 9000.0);
        assert!(s.progress["m1"].position > 100.0, "ein Versehen ueberschreibt nichts");
    }
}
