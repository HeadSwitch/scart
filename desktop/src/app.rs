//! Der Zustand des Fensters und alles, was man darin tun kann.

use crate::library::{self, Episode, Store, Title, is_subtitle, is_video, scan};
use crate::mpv::Mpv;
use crate::pictures::{Pictures, shade};
use crate::system::System;
use crate::theme::{self, Icon};
use eframe::egui::{self, Key, Modifiers, TextureHandle, ViewportCommand, WindowLevel, vec2};
use souvlaki::{MediaControlEvent, SeekDirection};
use std::path::{Path, PathBuf};
use std::sync::Arc;
use std::sync::mpsc::{Receiver, Sender, channel};

#[derive(Clone, Copy, PartialEq, Debug)]
pub enum Place {
    Start,
    Movies,
    Series,
    Favorites,
    Folder(usize),
}

#[derive(Clone, Copy, PartialEq, Debug)]
pub enum Sort {
    Added,
    Name,
    Year,
    Genre,
    Length,
}

/// Wo der laufende Film zu sehen ist.
#[derive(Clone, Copy, PartialEq, Debug)]
pub enum View {
    Big,
    /// Klein in der Ecke, waehrend man weiterstoebert.
    Corner,
    /// Das ganze Fenster schrumpft auf den Film und bleibt vor allen anderen.
    Pinned,
}

#[derive(Clone, Debug)]
pub struct Now {
    pub name: String,
    pub sub: String,
    /// Unter welchem Schluessel die Stelle gemerkt wird.
    pub key: String,
    pub title: Option<String>,
}

pub struct Palette {
    pub query: String,
    pub at: usize,
    pub fresh: bool,
}

pub struct App {
    pub store: Store,
    pub titles: Vec<Arc<Title>>,
    pub pictures: Pictures,
    pub shade: TextureHandle,
    pub mpv: Option<Mpv>,
    pub system: System,
    pub place: Place,
    pub sort: Sort,
    pub reverse: bool,
    pub genre: Option<String>,
    pub unseen: bool,
    pub chosen: Vec<String>,
    /// Von hier aus waehlt Umschalt einen Bereich.
    pub anchor: Option<String>,
    pub panel: bool,
    pub season: Option<u32>,
    pub now: Option<Now>,
    pub view: View,
    pub full: bool,
    pub palette: Option<Palette>,
    pub help: bool,
    pub toast: Option<(String, f64, bool)>,
    undo: Vec<Store>,
    /// Reihenfolge und Spalten der letzten Ansicht, fuer die Pfeiltasten.
    pub shown: Vec<String>,
    pub columns: usize,
    pub follow: bool,
    /// Wann zuletzt gewaehlt wurde und ob im Raster selbst.
    pub picked_at: (f64, bool),
    /// Rechter Rand des Rasters, dort sitzt der kleine Player.
    pub edge: f32,
    pub moved: f64,
    pub scanning: usize,
    scans: Receiver<(PathBuf, Vec<Title>)>,
    send: Sender<(PathBuf, Vec<Title>)>,
    picked: Receiver<Picked>,
    pick: Sender<Picked>,
    saved: f64,
    demo: Option<PathBuf>,
    old_size: Option<egui::Vec2>,
}

enum Picked {
    Folder(PathBuf),
    Video(PathBuf),
}

impl App {
    pub fn new(cc: &eframe::CreationContext, files: Vec<PathBuf>) -> Self {
        theme::setup(&cc.egui_ctx);
        let store = Store::load();
        let (send, scans) = channel();
        let (pick, picked) = channel();
        let mut mpv = cc.get_proc_address.as_ref().zip(cc.gl.as_ref()).and_then(|(f, gl)| Mpv::new(&cc.egui_ctx, gl, &|name| f(name)));
        if let Some(m) = &mut mpv { m.volume(store.volume) }
        let mut app = App {
            titles: vec![], pictures: Pictures::new(&cc.egui_ctx), shade: shade(&cc.egui_ctx), mpv, system: System::new(&cc.egui_ctx), place: Place::Start, sort: Sort::Added, reverse: false, genre: None, unseen: false,
            chosen: vec![], anchor: None, panel: false, season: None, now: None, view: View::Big, full: false, palette: None, help: false, toast: None, undo: vec![], shown: vec![], columns: 1, follow: false, picked_at: (0.0, false), edge: 0.0,
            moved: 0.0, scanning: 0, scans, send, picked, pick, saved: 0.0, demo: None, old_size: None, store,
        };
        app.examples();
        for f in app.store.folders.clone() { app.read(&f, &cc.egui_ctx) }
        app.open(&files, &cc.egui_ctx);
        app
    }

    fn examples(&mut self) {
        self.titles.retain(|t| t.folder.is_some());
        if self.store.examples { self.titles.splice(0..0, library::examples().into_iter().map(Arc::new)); }
    }

    /// Liest einen Ordner neben der Oberflaeche ein.
    fn read(&mut self, folder: &Path, ctx: &egui::Context) {
        let (send, folder, ctx) = (self.send.clone(), folder.to_owned(), ctx.clone());
        self.scanning += 1;
        std::thread::spawn(move || {
            let all = scan(&folder);
            let _ = send.send((folder, all));
            ctx.request_repaint();
        });
    }

    pub fn add_folder(&mut self, folder: PathBuf, ctx: &egui::Context) {
        if !self.store.folders.contains(&folder) {
            // Mit der eigenen Sammlung haben die Beispiele ausgedient.
            self.store.examples = false;
            self.examples();
            self.store.folders.push(folder.clone());
        }
        self.place = Place::Folder(self.store.folders.iter().position(|f| *f == folder).unwrap_or(0));
        self.chosen.clear();
        self.panel = false;
        self.read(&folder, ctx);
        self.store.save();
    }

    pub fn remove_folder(&mut self, i: usize) {
        let folder = self.store.folders.remove(i);
        self.titles.retain(|t| t.folder.as_ref() != Some(&folder));
        self.store.examples = self.store.folders.is_empty();
        self.examples();
        self.go(Place::Start);
        self.store.save();
        self.toast_plain("Ordner entfernt. Deine Dateien sind unberührt.");
    }

    pub fn ask_folder(&self, ctx: &egui::Context) {
        self.ask(ctx, || rfd::FileDialog::new().set_title("Ordner mit Videos wählen").pick_folder().map(Picked::Folder))
    }

    pub fn ask_video(&self, ctx: &egui::Context) {
        self.ask(ctx, || rfd::FileDialog::new().set_title("Video öffnen").add_filter("Videos", &["mkv", "mp4", "m4v", "mov", "avi", "webm", "ts", "m2ts", "mpg", "mpeg"]).pick_file().map(Picked::Video))
    }

    /// Der Dialog gehoert dem System und darf warten, ohne dass hier etwas stehen bleibt.
    fn ask(&self, ctx: &egui::Context, run: impl FnOnce() -> Option<Picked> + Send + 'static) {
        let (pick, ctx) = (self.pick.clone(), ctx.clone());
        std::thread::spawn(move || {
            if let Some(p) = run() {
                let _ = pick.send(p);
                ctx.request_repaint();
            }
        });
    }

    pub fn open(&mut self, files: &[PathBuf], ctx: &egui::Context) {
        for f in files {
            if f.is_dir() { self.add_folder(f.clone(), ctx) }
            else if is_subtitle(f) && self.now.is_some() {
                if let Some(m) = &mut self.mpv { m.subtitle(f) }
                self.toast_plain("Untertitel geladen");
            } else if is_video(f) { return self.play_file(f.clone(), ctx) }
        }
    }

    pub fn title(&self, key: &str) -> Option<&Arc<Title>> {
        self.titles.iter().find(|t| t.key == key)
    }

    pub fn go(&mut self, to: Place) {
        if self.place != to {
            self.place = to;
            self.genre = None;
            self.chosen.clear();
            self.panel = false;
        }
    }

    /// Titel der jetzigen Ansicht, gefiltert und sortiert.
    pub fn visible(&self) -> Vec<Arc<Title>> {
        let folder = if let Place::Folder(i) = self.place { self.store.folders.get(i) } else { None };
        let mut all: Vec<Arc<Title>> = self.titles.iter().filter(|t| match self.place {
            Place::Start => true,
            Place::Movies => !t.series(),
            Place::Series => t.series(),
            Place::Favorites => self.store.favorites.contains(&t.key),
            Place::Folder(_) => t.folder.as_ref() == folder,
        }).filter(|t| self.genre.as_ref().is_none_or(|g| *g == t.genre) && (!self.unseen || !self.store.done(t))).cloned().collect();
        match self.sort {
            Sort::Added => all.sort_by_key(|t| std::cmp::Reverse(t.added)),
            Sort::Name => all.sort_by_cached_key(|t| plain(&t.name)),
            Sort::Year => all.sort_by_key(|t| std::cmp::Reverse(t.year)),
            Sort::Genre => all.sort_by_cached_key(|t| (t.genre.clone(), plain(&t.name))),
            Sort::Length => all.sort_by_key(|t| std::cmp::Reverse(t.minutes)),
        }
        if self.reverse { all.reverse() }
        all
    }

    pub fn going(&self) -> Vec<Arc<Title>> {
        let mut all: Vec<(u64, &Arc<Title>)> = self.titles.iter().filter_map(|t| self.store.going(t).map(|p| (p.at, t))).collect();
        all.sort_by_key(|(at, _)| std::cmp::Reverse(*at));
        all.into_iter().map(|(_, t)| t.clone()).collect()
    }

    /// Klick auf einen Titel. Strg nimmt dazu oder weg, Umschalt waehlt alles bis hier.
    pub fn choose(&mut self, key: &str, m: Modifiers) {
        if m.shift && let Some(a) = self.anchor.as_ref().and_then(|a| self.shown.iter().position(|k| k == a)) && let Some(b) = self.shown.iter().position(|k| k == key) {
            self.chosen = self.shown[a.min(b)..=a.max(b)].to_vec();
        } else if m.command {
            if let Some(i) = self.chosen.iter().position(|k| k == key) { self.chosen.remove(i); } else { self.chosen.push(key.to_owned()) }
            self.anchor = Some(key.to_owned());
        } else {
            self.chosen = vec![key.to_owned()];
            self.anchor = Some(key.to_owned());
            self.season = None;
        }
        self.panel = !self.chosen.is_empty();
    }

    // ---- Merken und zuruecknehmen

    fn change(&mut self, message: String, ctx: &egui::Context, run: impl FnOnce(&mut Self)) {
        self.undo.push(self.store.clone());
        if self.undo.len() > 30 { self.undo.remove(0); }
        run(self);
        self.toast = Some((message, ctx.input(|i| i.time), true));
        self.store.save();
    }

    pub fn undo(&mut self, ctx: &egui::Context) {
        let Some(old) = self.undo.pop() else { return };
        // Nur die Markierungen, nicht Lautstaerke oder Ordner.
        self.store.seen = old.seen;
        self.store.favorites = old.favorites;
        self.store.progress = old.progress;
        self.toast = Some(("Rückgängig gemacht".into(), ctx.input(|i| i.time), false));
        self.store.save();
    }

    fn toast_plain(&mut self, s: &str) {
        self.toast = Some((s.into(), -1.0, false));
    }

    fn named(&self, keys: &[String]) -> String {
        if keys.len() == 1 { self.title(&keys[0]).map_or("Titel".into(), |t| format!("„{}“", t.name)) } else { format!("{} Titel", keys.len()) }
    }

    pub fn mark(&mut self, keys: Vec<String>, on: bool, ctx: &egui::Context) {
        let m = format!("{} als {}gesehen markiert", self.named(&keys), if on { "" } else { "nicht " });
        self.change(m, ctx, |a| keys.iter().for_each(|k| if let Some(t) = a.titles.iter().find(|t| t.key == *k) { a.store.mark_title(t, on) }));
    }

    pub fn like(&mut self, keys: Vec<String>, on: bool, ctx: &egui::Context) {
        let m = format!("{} {}", self.named(&keys), if on { "zu den Favoriten" } else { "nicht mehr in den Favoriten" });
        self.change(m, ctx, |a| keys.iter().for_each(|k| if on { a.store.favorites.insert(k.clone()); } else { a.store.favorites.remove(k); }));
    }

    pub fn mark_episodes(&mut self, keys: Vec<String>, on: bool, ctx: &egui::Context) {
        let m = format!("{} als {}gesehen markiert", if keys.len() == 1 { "Folge".into() } else { format!("{} Folgen", keys.len()) }, if on { "" } else { "nicht " });
        self.change(m, ctx, |a| keys.iter().for_each(|k| a.store.mark(k, on)));
    }

    // ---- Abspielen

    fn demo(&mut self) -> PathBuf {
        self.demo.get_or_insert_with(|| {
            let p = library::cache().join("beispiel.mp4");
            let film = include_bytes!("../assets/demo.mp4");
            if p.metadata().map_or(0, |m| m.len()) != film.len() as u64 {
                let _ = std::fs::create_dir_all(library::cache());
                let _ = std::fs::write(&p, film);
            }
            p
        }).clone()
    }

    pub fn play(&mut self, key: &str, restart: bool, ctx: &egui::Context) {
        let Some(t) = self.title(key).cloned() else { return };
        if t.series() {
            if let Some(e) = self.store.current(&t).cloned() { self.play_episode(&t, &e, restart, ctx) }
            return;
        }
        let sub = t.year.map_or(String::new(), |y| y.to_string());
        self.start(Now { name: t.name.clone(), sub, key: t.key.clone(), title: Some(t.key.clone()) }, t.path.clone(), restart, ctx);
    }

    pub fn play_episode(&mut self, t: &Title, e: &Episode, restart: bool, ctx: &egui::Context) {
        let sub = format!("Staffel {}, Folge {}{}", e.season, e.number, if e.name.is_empty() { String::new() } else { format!(": {}", e.name) });
        self.start(Now { name: t.name.clone(), sub, key: e.key.clone(), title: Some(t.key.clone()) }, e.path.clone(), restart, ctx);
    }

    pub fn play_file(&mut self, file: PathBuf, ctx: &egui::Context) {
        let key = file.to_string_lossy().into_owned();
        // Gehoert die Datei schon zur Sammlung, soll sie auch so heissen.
        if self.title(&key).is_some() { return self.play(&key, false, ctx) }
        let name = library::parse(Path::new(file.file_name().unwrap_or_default())).name;
        self.start(Now { name, sub: String::new(), key, title: None }, Some(file), false, ctx);
    }

    fn start(&mut self, now: Now, path: Option<PathBuf>, restart: bool, ctx: &egui::Context) {
        self.remember();
        let example = path.is_none();
        let path = path.unwrap_or_else(|| self.demo());
        let known = (!restart).then(|| self.store.open(&now.key).copied()).flatten();
        // Der Beispielfilm ist kuerzer als das, was dransteht, deshalb zaehlt dort der Anteil.
        let from = known.map_or(0.0, |p| if example { p.fraction() as f64 * 80.0 } else { (p.position - 3.0).max(0.0) });
        if let Some(m) = &mut self.mpv { m.play(&path, from) }
        if self.view == View::Corner || self.now.is_none() { self.view = View::Big }
        self.now = Some(now);
        self.palette = None;
        self.moved = ctx.input(|i| i.time);
        ctx.request_repaint();
    }

    pub fn remember(&mut self) {
        let (Some(n), Some(m)) = (&self.now, &self.mpv) else { return };
        let (mut at, mut long) = (m.status.position, m.status.duration);
        if long <= 0.0 {
            return;
        }
        let example = n.title.as_ref().and_then(|k| self.titles.iter().find(|t| t.key == *k)).filter(|t| t.folder.is_none());
        if let Some(t) = example {
            let real = if t.series() { 2400.0 } else { t.minutes as f64 * 60.0 };
            (at, long) = (at / long * real, real);
        }
        let key = n.key.clone();
        self.store.remember(&key, at, long);
    }

    pub fn next(&mut self, by: i32, ctx: &egui::Context) -> bool {
        let Some(n) = self.now.clone() else { return false };
        let Some(t) = n.title.as_ref().and_then(|k| self.title(k)).cloned() else { return false };
        let Some(i) = t.episodes.iter().position(|e| e.key == n.key) else { return false };
        let Some(e) = i.checked_add_signed(by as isize).and_then(|i| t.episodes.get(i)).cloned() else { return false };
        self.play_episode(&t, &e, by > 0, ctx);
        true
    }

    pub fn stop(&mut self, ctx: &egui::Context) {
        self.remember();
        if let Some(m) = &mut self.mpv { m.stop() }
        self.now = None;
        self.show(View::Big, ctx);
        self.fullscreen(false, ctx);
        self.store.save();
    }

    pub fn show(&mut self, view: View, ctx: &egui::Context) {
        if view == self.view {
            return;
        }
        if view == View::Pinned {
            self.fullscreen(false, ctx);
            self.old_size = Some(ctx.input(|i| i.content_rect().size()));
            ctx.send_viewport_cmd(ViewportCommand::MinInnerSize(vec2(240.0, 135.0)));
            ctx.send_viewport_cmd(ViewportCommand::InnerSize(vec2(480.0, 270.0)));
            ctx.send_viewport_cmd(ViewportCommand::WindowLevel(WindowLevel::AlwaysOnTop));
        } else if self.view == View::Pinned {
            ctx.send_viewport_cmd(ViewportCommand::WindowLevel(WindowLevel::Normal));
            ctx.send_viewport_cmd(ViewportCommand::InnerSize(self.old_size.take().unwrap_or(vec2(1320.0, 860.0))));
            ctx.send_viewport_cmd(ViewportCommand::MinInnerSize(vec2(640.0, 460.0)));
        }
        if view != View::Big { self.fullscreen(false, ctx) }
        self.view = view;
    }

    pub fn fullscreen(&mut self, on: bool, ctx: &egui::Context) {
        if self.full != on {
            self.full = on;
            ctx.send_viewport_cmd(ViewportCommand::Fullscreen(on));
        }
    }

    pub fn watching(&self) -> bool {
        self.now.is_some() && self.view != View::Corner
    }

    // ---- Was in jedem Bild zu tun ist

    pub fn tick(&mut self, ctx: &egui::Context) {
        let time = ctx.input(|i| i.time);
        self.pictures.take(ctx);
        while let Ok((folder, all)) = self.scans.try_recv() {
            self.scanning -= 1;
            self.titles.retain(|t| t.folder.as_ref() != Some(&folder));
            self.titles.extend(all.into_iter().map(Arc::new));
        }
        while let Ok(p) = self.picked.try_recv() {
            match p { Picked::Folder(f) => self.add_folder(f, ctx), Picked::Video(f) => self.play_file(f, ctx) }
        }
        let dropped: Vec<PathBuf> = ctx.input(|i| i.raw.dropped_files.iter().map(|f| f.path().to_path_buf()).filter(|p| !p.as_os_str().is_empty()).collect());
        if !dropped.is_empty() { self.open(&dropped, ctx) }
        if let Some((_, since, _)) = &mut self.toast && *since < 0.0 { *since = time }
        if self.toast.as_ref().is_some_and(|t| time - t.1 > if t.2 { 6.0 } else { 3.0 }) { self.toast = None }
        if self.toast.is_some() { ctx.request_repaint_after_secs(0.5) }

        if self.now.is_some() && let Some(m) = &mut self.mpv {
            m.read();
            if (m.status.volume - self.store.volume).abs() > 0.5 && m.status.duration > 0.0 { self.store.volume = m.status.volume }
            // Alle paar Sekunden sichern: Ein Stromausfall soll hoechstens so viel kosten.
            if time - self.saved > 5.0 && !m.status.paused {
                self.saved = time;
                self.remember();
                self.store.save();
            }
            let over = self.mpv.as_ref().is_some_and(|m| m.status.ended);
            if over && !self.next(1, ctx) && !self.store.seen.contains(&self.now.as_ref().unwrap().key) { self.remember() }
            ctx.request_repaint_after_secs(0.25);
        }
        let state = self.now.as_ref().zip(self.mpv.as_ref()).map(|(n, m)| (n.name.as_str(), if n.title.as_ref() == Some(&n.key) { "" } else { n.sub.as_str() }, m.status.position, m.status.duration, m.status.paused || m.status.ended));
        self.system.tell(state);
        while let Ok(e) = self.system.events.try_recv() { self.remote(e, ctx) }
    }

    /// Medientasten und die Steuerung im Panel.
    fn remote(&mut self, e: MediaControlEvent, ctx: &egui::Context) {
        match e {
            MediaControlEvent::Next => { self.next(1, ctx); }
            MediaControlEvent::Previous => { self.next(-1, ctx); }
            MediaControlEvent::Stop => self.stop(ctx),
            MediaControlEvent::Raise => ctx.send_viewport_cmd(ViewportCommand::Focus),
            MediaControlEvent::Quit => ctx.send_viewport_cmd(ViewportCommand::Close),
            MediaControlEvent::OpenUri(u) => if let Some(p) = u.strip_prefix("file://") { self.open(&[p.replace("%20", " ").into()], ctx) },
            e => if let (Some(_), Some(m)) = (&self.now, &mut self.mpv) {
                match e {
                    MediaControlEvent::Play => m.pause(false),
                    MediaControlEvent::Pause => m.pause(true),
                    MediaControlEvent::Toggle => m.toggle(),
                    MediaControlEvent::Seek(d) => m.skip(if d == SeekDirection::Forward { 10.0 } else { -10.0 }),
                    MediaControlEvent::SeekBy(d, by) => m.skip(by.as_secs_f64() * if d == SeekDirection::Forward { 1.0 } else { -1.0 }),
                    MediaControlEvent::SetPosition(p) => m.seek(p.0.as_secs_f64()),
                    MediaControlEvent::SetVolume(v) => m.volume(v * 100.0),
                    _ => {}
                }
            },
        }
    }

    pub fn keys(&mut self, ctx: &egui::Context) {
        let hit = |m: Modifiers, k: Key| ctx.input_mut(|i| i.consume_key(m, k));
        let none = Modifiers::NONE;
        let ctrl = Modifiers::COMMAND;
        if self.palette.is_some() || egui::Popup::is_any_open(ctx) {
            return; // Schnellsuche und Menues nehmen ihre Tasten selbst.
        }
        if hit(ctrl, Key::K) || hit(ctrl, Key::F) { return self.search("", ctx) }
        if hit(ctrl | Modifiers::SHIFT, Key::O) { self.ask_folder(ctx) }
        if hit(ctrl, Key::O) { self.ask_video(ctx) }
        if hit(ctrl, Key::Z) { self.undo(ctx) }
        if hit(ctrl, Key::Q) { ctx.send_viewport_cmd(ViewportCommand::Close) }
        if hit(none, Key::F1) || ctx.input(|i| i.events.iter().any(|e| matches!(e, egui::Event::Text(t) if t == "?"))) { self.help = !self.help; return }
        if hit(ctrl, Key::P) && self.now.is_some() { self.show(if self.view == View::Pinned { View::Big } else { View::Pinned }, ctx) }
        let back = hit(none, Key::Escape) || hit(Modifiers::ALT, Key::ArrowLeft) || ctx.input(|i| i.pointer.button_clicked(egui::PointerButton::Extra1));
        if back {
            if self.help { self.help = false } else if self.full { self.fullscreen(false, ctx) } else if self.watching() { self.show(View::Corner, ctx) }
            else if self.panel { self.panel = false; self.chosen.clear() } else { self.go(Place::Start) }
            return;
        }
        if self.help {
            return;
        }
        if self.watching() { return self.player_keys(ctx) }
        // Wer mit Tab auf einem Knopf steht, meint mit Enter und den Pfeilen den Knopf.
        let free = ctx.memory(|m| m.focused().is_none());
        for (k, p) in [(Key::Num1, Place::Start), (Key::Num2, Place::Movies), (Key::Num3, Place::Series), (Key::Num4, Place::Favorites)] { if hit(ctrl, k) { self.go(p) } }
        if hit(ctrl, Key::A) && !self.shown.is_empty() { self.chosen = self.shown.clone(); self.panel = true }
        if !self.chosen.is_empty() {
            let keys = self.chosen.clone();
            if hit(ctrl, Key::G) { let on = !keys.iter().all(|k| self.title(k).is_some_and(|t| self.store.done(t))); self.mark(keys.clone(), on, ctx) }
            if hit(ctrl, Key::D) { let on = !keys.iter().all(|k| self.store.favorites.contains(k)); self.like(keys.clone(), on, ctx) }
            if free && hit(none, Key::Enter) { self.play(&keys[keys.len() - 1], false, ctx) }
        }
        if free && hit(none, Key::Space) {
            if let (Some(_), Some(m)) = (&self.now, &mut self.mpv) { m.toggle() } else if let Some(k) = self.chosen.last().cloned() { self.play(&k, false, ctx) }
        }
        let zoom = ctx.input(|i| i.zoom_delta());
        if zoom != 1.0 { self.store.size = (self.store.size * zoom).clamp(110.0, 300.0) }
        if free { self.arrows(ctx) }
        // Wer einfach lostippt, sucht.
        let typed: String = ctx.input(|i| i.events.iter().filter_map(|e| if let egui::Event::Text(t) = e { Some(t.as_str()) } else { None }).collect());
        if typed.chars().any(char::is_alphanumeric) { self.search(&typed, ctx) }
    }

    fn arrows(&mut self, ctx: &egui::Context) {
        let step = [(Key::ArrowRight, 1i64), (Key::ArrowLeft, -1), (Key::ArrowDown, self.columns as i64), (Key::ArrowUp, -(self.columns as i64))].into_iter().filter(|(k, _)| ctx.input_mut(|i| i.consume_key(Modifiers::NONE, *k))).map(|(_, s)| s).sum::<i64>();
        if step == 0 || self.shown.is_empty() {
            return;
        }
        let at = self.chosen.last().and_then(|c| self.shown.iter().position(|k| k == c));
        let to = at.map_or(0, |a| (a as i64 + step).clamp(0, self.shown.len() as i64 - 1)) as usize;
        let key = self.shown[to].clone();
        self.choose(&key, Modifiers::NONE);
        self.follow = true;
    }

    fn player_keys(&mut self, ctx: &egui::Context) {
        let hit = |k: Key| ctx.input_mut(|i| i.consume_key(Modifiers::NONE, k));
        let far = |k: Key| ctx.input_mut(|i| i.consume_key(Modifiers::SHIFT, k));
        let mut used = true;
        if hit(Key::F) || hit(Key::F11) { if self.view == View::Pinned { self.show(View::Big, ctx) } self.fullscreen(!self.full, ctx) }
        else if hit(Key::N) { self.next(1, ctx); }
        else if let Some(m) = &mut self.mpv {
            if hit(Key::Space) || hit(Key::K) { m.toggle() }
            else if far(Key::ArrowLeft) { m.skip(-60.0) } else if far(Key::ArrowRight) { m.skip(60.0) }
            else if hit(Key::ArrowLeft) { m.skip(-10.0) } else if hit(Key::ArrowRight) { m.skip(10.0) }
            else if hit(Key::ArrowUp) { m.volume(m.status.volume + 5.0) } else if hit(Key::ArrowDown) { m.volume(m.status.volume - 5.0) }
            else if hit(Key::M) { m.mute() }
            else if hit(Key::Period) { m.step(false) } else if hit(Key::Comma) { m.step(true) }
            else if hit(Key::Plus) { m.speed(m.status.speed + 0.1) } else if hit(Key::Minus) { m.speed(m.status.speed - 0.1) }
            else if hit(Key::Home) { m.seek(0.0) }
            else { used = false }
        }
        if used { self.moved = ctx.input(|i| i.time) }
    }

    pub fn search(&mut self, with: &str, ctx: &egui::Context) {
        if self.view == View::Big && self.now.is_some() { self.show(View::Corner, ctx) }
        self.palette = Some(Palette { query: with.to_owned(), at: 0, fresh: true });
    }

    /// Findet Titel, die am besten passenden zuerst.
    pub fn find(&self, query: &str) -> Vec<Arc<Title>> {
        let q = plain(query);
        let mut all: Vec<(u32, &Arc<Title>)> = self.titles.iter().filter_map(|t| {
            let n = plain(&t.name);
            let rank = if n.starts_with(&q) { 0 } else if n.split(' ').any(|w| w.starts_with(&q)) { 1 } else if n.contains(&q) { 2 } else if plain(&t.genre).starts_with(&q) || t.year.is_some_and(|y| y.to_string() == q) { 3 } else { return None };
            Some((rank, t))
        }).collect();
        all.sort_by_key(|(r, t)| (*r, t.name.chars().count()));
        all.into_iter().map(|(_, t)| t.clone()).collect()
    }

    pub fn icon(place: Place) -> Icon {
        match place { Place::Start => Icon::Home, Place::Movies => Icon::Movies, Place::Series => Icon::Series, Place::Favorites => Icon::Heart, Place::Folder(_) => Icon::Folder }
    }
}

/// Zum Vergleichen: klein und ohne Punkte auf Buchstaben, damit "Fantomas" auch "Fantômas" findet.
pub fn plain(s: &str) -> String {
    s.trim().to_lowercase().chars().flat_map(|c| match c { 'ä' | 'à' | 'á' | 'â' => "a".chars(), 'ö' | 'ô' | 'ó' | 'ò' => "o".chars(), 'ü' | 'û' | 'ú' | 'ù' => "u".chars(), 'é' | 'è' | 'ê' | 'ë' => "e".chars(), 'ß' => "ss".chars(), 'ç' => "c".chars(), _ => "".chars() }.chain(Some(c).filter(|c| !"äàáâöôóòüûúùéèêëßç".contains(*c)))).collect()
}

pub fn clock(s: f64) -> String {
    let s = s.max(0.0) as u64;
    if s >= 3600 { format!("{}:{:02}:{:02}", s / 3600, s / 60 % 60, s % 60) } else { format!("{}:{:02}", s / 60, s % 60) }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn suche_uebersieht_akzente_und_grosse_buchstaben() {
        assert_eq!(plain(" Fantômas "), "fantomas");
        assert_eq!(plain("Größe Übung"), "grosse ubung");
        assert_eq!(clock(3725.9), "1:02:05");
        assert_eq!(clock(59.0), "0:59");
    }
}
