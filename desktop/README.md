# Scart für den PC, ein Prototyp

Zeigt, wie sich Scart mit Maus, Tastatur und Fenster anfühlt. Die Titel sind Beispiele, es läuft immer derselbe kleine Film. Eigene Videos
gehen über **Video öffnen** oder indem man sie ins Fenster zieht. Zum Abspielen braucht es `libmpv` (Paket `libmpv2` oder `mpv`).

| Taste | Wirkung |
|---|---|
| einfach lostippen, Strg+K | Suchen |
| Esc, Alt+Links, Zurück-Taste der Maus | Zurück, im Player läuft der Film klein weiter |
| Leertaste, F, M, N | Pause, Vollbild, Ton aus, nächste Folge |
| Pfeile, Mausrad | Spulen und Lautstärke |

Bauen: `gradle createDistributable` in diesem Ordner, danach `appimage.sh` für eine einzelne Datei. Das Projekt ist von der App für Fire TV
getrennt und teilt sich mit ihr bisher nur Farben, Symbole und die gemalten Beispielbilder.
