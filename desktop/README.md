# Scart für den PC

Geschrieben in Rust, gedacht für Maus und Tastatur. Spielt eigene Videoordner ab, erkennt Filme und Serien am Dateinamen und merkt sich, wo man
war. Ohne eigenen Ordner zeigt die App Beispiele. Getestet unter Linux mit X11 und Wayland.

Zum Abspielen braucht es `libmpv` (Paket `mpv`, unter Debian und Ubuntu `libmpv2`). Es gibt keine Verbindung ins Netz.

| Was | Wie |
|---|---|
| Suchen | einfach lostippen oder Strg+K |
| Details | Klick, abspielen mit Doppelklick oder Enter |
| Mehrere wählen | Strg oder Umschalt und Klick, Strg+A |
| Gesehen, Favorit, rückgängig | Strg+G, Strg+D, Strg+Z |
| Bilder größer oder kleiner | Strg und Mausrad |
| Weiterstöbern, der Film läuft klein weiter | Esc |
| Kleines Fenster vor allen anderen | Strg+P (unter Wayland entscheidet der Desktop, ob es vorn bleibt) |

Alle Tasten zeigt F1. `scart --eintragen` legt einen Eintrag im Startmenü an.

## Bauen

- `cargo run --release` für den eigenen Rechner, `cargo test` für die Tests
- `./bauen.sh` baut in einem alten Debian, damit die Datei auf vielen Distributionen läuft (braucht Docker)

| Datei | Inhalt |
|---|---|
| `library.rs` | Ordner lesen, Dateinamen verstehen (Regeln wie in `OwnNames.kt`), Verlauf merken |
| `mpv.rs` | Anbindung an libmpv, Bild über OpenGL |
| `app.rs` | Zustand, Tasten, Abspielen |
| `browse.rs`, `panel.rs`, `palette.rs`, `player.rs` | Oberfläche |
| `system.rs` | Medientasten, Bildschirmschoner, Startmenü |

Einstellungen und Verlauf liegen in `~/.config/scart/stand.json`, Standbilder in `~/.cache/scart`.
