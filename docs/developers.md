# For developers

Kotlin, Jetpack Compose, Media3, Room. Built on Windows, all tools go into `.tools`.

```powershell
powershell -ExecutionPolicy Bypass -File tools\setup.ps1
powershell -ExecutionPolicy Bypass -File gradle.ps1 :app:assembleRelease
powershell -ExecutionPolicy Bypass -File gradle.ps1 :app:testDebugUnitTest
```

`vorschau.ps1` runs the app in the browser at http://127.0.0.1:8098, without video or VPN.

## Translating

All texts are in `app/src/main/res/values/strings.xml` (English) and `values-de/strings.xml` (German). For another language, add
`values-xx/strings.xml` and one line in `Language.kt`.

## Website

`node tools/web/server.js` shows it at http://127.0.0.1:8097. Texts and layout are in `tools/web/build.js`, run it with node after a change.
The TV on the page is a small replica of the app: `web/tv.js` and `web/tv.css`, the globe is in `web/globe.js`. Change it along with the app.
The movie pictures are painted by `tools/web/art.js` and resized by `/tools/web/bilder.html`. The page loads nothing from other servers.

The tile and icon of the app are drawn by `/tools/web/logo.html`. The pictures in the README come from `/tools/web/repo.html`. It frames real screenshots of the app.
Take new ones first by running the test `SiteShots` with `-Pscart.preview=seite`.

Every push to `main` that changes `web` puts it on https://headswitch.github.io/scart/ through GitHub Pages.

## Releasing an update

Describe what changed in `docs/releases/1.x.md`, commit, then run `update.ps1 -GitHub`. It builds the app, puts it on the `app`
branch, where Scart looks for updates, and tags the code. The tag creates the GitHub release.
`update.ps1 -Stick <IP>` sends it straight to a Fire TV on the same network while **Settings > Update** is open. Add `-OhneBauen` to reuse the last build.

The Downloader code 9527707 points to `scart.apk` on the `app` branch, so the repository, branch and file name must stay the same.

Scart reads `latest.json` and `scart.apk` from the `app` branch through raw.githubusercontent.com, without an account or key. This only
works while the repo is public.

Scart only accepts newer versions with the same signature. The signing key is `.tools\android-home\debug.keystore`.
Back it up and never commit it.

## License

Scart is free software under the [GNU General Public License 3.0](../LICENSE). You may use, change and share it. If you publish a
changed version, publish its source code under the same license.

What Scart is built on and under which licenses: [licenses.md](licenses.md).
