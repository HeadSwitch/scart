//! Laedt Bilder neben der Oberflaeche, damit beim Rollen nichts stockt.

use crate::library::{Pic, cache};
use eframe::egui::{self, Color32, ColorImage, TextureHandle, TextureOptions};
use image::imageops::FilterType;
use std::collections::HashMap;
use std::collections::hash_map::DefaultHasher;
use std::hash::{Hash, Hasher};
use std::path::{Path, PathBuf};
use std::sync::mpsc::{Receiver, Sender, channel};
use std::sync::{Arc, Mutex};

macro_rules! art { ($($n:literal),*) => { [$(($n, include_bytes!(concat!("../../app/src/test/art/", $n)) as &[u8])),*] }; }

static ART: [(&str, &[u8]); 30] = art![
    "b-1.jpg", "b-2.jpg", "b-3.jpg", "b-4.jpg", "b-5.jpg", "b-6.jpg", "b-7.jpg", "b-8.jpg", "b-9.jpg", "b-10.jpg", "b-11.jpg", "b-12.jpg", "b-20.jpg", "b-21.jpg", "b-22.jpg", "p-1.jpg", "p-2.jpg",
    "p-3-de.jpg", "p-4-de.jpg", "p-5-de.jpg", "p-6.jpg", "p-7.jpg", "p-8-de.jpg", "p-9-de.jpg", "p-10.jpg", "p-11-de.jpg", "p-12.jpg", "p-20.jpg", "p-21.jpg", "p-22.jpg"
];

pub struct Picture {
    pub main: TextureHandle,
    /// Winzig gerechnet. Gross gezogen wird daraus ein weicher Schein.
    pub glow: TextureHandle,
    pub born: f64,
    used: f64,
}

enum Slot {
    Wanted,
    Ready(Picture),
    Missing,
}

type Loaded = (Pic, Option<(ColorImage, ColorImage)>);

pub struct Pictures {
    slots: HashMap<Pic, Slot>,
    ask: Sender<Pic>,
    done: Receiver<Loaded>,
}

fn convert(img: &image::RgbImage) -> ColorImage {
    ColorImage::from_rgb([img.width() as usize, img.height() as usize], img)
}

/// Wo das Standbild eines Videos liegt. Aendert sich die Datei, gibt es ein neues.
fn still(video: &Path) -> PathBuf {
    let mut h = DefaultHasher::new();
    video.hash(&mut h);
    video.metadata().and_then(|m| m.modified()).ok().hash(&mut h);
    cache().join("bilder").join(format!("{:016x}.jpg", h.finish()))
}

fn load(pic: &Pic) -> Option<(ColorImage, ColorImage)> {
    let img = match pic {
        Pic::Demo(n) => image::load_from_memory(ART.iter().find(|(name, _)| name == n)?.1).ok()?,
        Pic::File(p) => image::load_from_memory(&std::fs::read(p).ok()?).ok()?,
        Pic::Still(video) => {
            let file = still(video);
            if !file.is_file() {
                std::fs::create_dir_all(file.parent()?).ok()?;
                if !crate::mpv::still(video, &file) {
                    return None;
                }
            }
            image::load_from_memory(&std::fs::read(file).ok()?).ok()?
        }
    };
    let img = if img.width() > 1280 { img.resize(1280, 1280, FilterType::Triangle) } else { img }.to_rgb8();
    let glow = image::imageops::resize(&image::imageops::thumbnail(&img, 64, 36), 16, 9, FilterType::Gaussian);
    Some((convert(&img), convert(&glow)))
}

impl Pictures {
    pub fn new(ctx: &egui::Context) -> Self {
        let (ask, asked) = channel::<Pic>();
        let (send, done) = channel();
        let asked = Arc::new(Mutex::new(asked));
        for _ in 0..3 {
            let (asked, send, ctx) = (asked.clone(), send.clone(), ctx.clone());
            std::thread::spawn(move || {
                loop {
                    let next = asked.lock().unwrap().recv();
                    let Ok(pic) = next else { return };
                    // Ein kaputtes Bild darf hoechstens fehlen.
                    let made = std::panic::catch_unwind(|| load(&pic)).ok().flatten();
                    if send.send((pic, made)).is_err() {
                        return;
                    }
                    ctx.request_repaint();
                }
            });
        }
        Pictures { slots: HashMap::new(), ask, done }
    }

    /// Uebernimmt, was fertig ist.
    pub fn take(&mut self, ctx: &egui::Context) {
        let now = ctx.input(|i| i.time);
        while let Ok((pic, made)) = self.done.try_recv() {
            let soft = TextureOptions { mipmap_mode: Some(egui::TextureFilter::Linear), ..TextureOptions::LINEAR };
            let slot = made.map_or(Slot::Missing, |(main, glow)| Slot::Ready(Picture { main: ctx.load_texture("bild", main, soft), glow: ctx.load_texture("schein", glow, TextureOptions::LINEAR), born: now, used: now }));
            self.slots.insert(pic, slot);
        }
        // Grosse Sammlungen sollen den Speicher nicht fuellen: Was laenger nicht zu sehen war, geht.
        if self.slots.len() > 250 { self.slots.retain(|_, s| !matches!(s, Slot::Ready(p) if now - p.used > 15.0)) }
    }

    pub fn get(&mut self, pic: &Pic, now: f64) -> Option<&Picture> {
        if !self.slots.contains_key(pic) {
            self.slots.insert(pic.clone(), Slot::Wanted);
            let _ = self.ask.send(pic.clone());
        }
        match self.slots.get_mut(pic) {
            Some(Slot::Ready(p)) => {
                p.used = now;
                Some(p)
            }
            _ => None,
        }
    }

    pub fn missing(&self, pic: &Pic) -> bool {
        matches!(self.slots.get(pic), Some(Slot::Missing))
    }
}

/// Senkrechter Verlauf von durchsichtig nach Schwarz, als Textur, damit er sich an runde Ecken haelt.
pub fn shade(ctx: &egui::Context) -> TextureHandle {
    let rows = (0..64).map(|i| (i as f32 / 63.0).powf(1.4)).map(|a| Color32::from_black_alpha((a * 225.0) as u8)).collect();
    ctx.load_texture("verlauf", ColorImage::new([1, 64], rows), TextureOptions::LINEAR)
}
