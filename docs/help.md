# Help

## Install

Get the free app **Downloader** from the Amazon Appstore, enter the code **9527707** and allow the installation. The code always gets the
latest version. More about Scart: [headswitch.github.io/scart](https://headswitch.github.io/scart/)

## First start

Scart asks a few short questions, one at a time:

1. **VPN:** set one up right away or continue without.
2. **Source:** the login from your provider (Xtream), an M3U link, or only your own files.
3. **Pictures:** a free key from [themoviedb.org](https://www.themoviedb.org) adds title logos, backdrops, cast and the top 10. You can skip it.
4. **Your own files:** a media server (Jellyfin, Emby, Plex), a debrid service, TorBox or any storage with WebDAV, if you like.

The easiest way to enter things is **Type on your phone**: scan the QR code, fill in the fields and send. On the TV, choose a line and
press OK to type. Everything can be changed later in the settings.

## M3U and EPG

Both are optional and live under **Settings > M3U and EPG**. The easiest way is **Enter on your phone**: scan the QR code and paste the links.

- **M3U:** channels appear under Live TV, movies and series next to your others. Groups become categories.
- **EPG:** a program guide in XMLTV format, also as .gz. Scart matches it by channel ID or name and uses it where your source has no
  program info.

Both refresh every twelve hours, or when you choose **Refresh now** in the settings.

## TV guide

In **Live TV**, press Up from the first row and choose **TV guide**. Use Up and Down to browse channels and Left and Right to move through the schedule. Press OK to watch the selected channel live, even when looking at a later show.

**Watch again:** channels with a small arrow next to their name can play past programs, if your source keeps them. Press Left to go back in
time, choose a program and press OK. How far back you can go depends on your source. This needs an Xtream login.

Move above the first channel to select the category. On channels without past programs, Left at the current time works too. Use Left and Right to switch categories. Press OK there to return to the current time. Rewind also takes you back to now. Back returns to the previous screen.

The guide shows up to 36 hours, depending on your source. An XMLTV guide can fill gaps. Channels without listings still play.

## Remote

| Button | What it does |
|---|---|
| Hold select | Add or remove a favorite. On an episode or under Continue watching: mark as watched and more |
| Left / right while watching | Skip 10 seconds, hold to go faster |
| Up / down on live TV | Change channel |

## Search by voice

- **Speak:** opens the keyboard of your device. Hold the microphone button on the remote and say the title. Not every Fire TV supports
  this. If Alexa answers instead, use your phone.
- **Phone:** scan the QR code, tap the field, then the microphone on your phone's keyboard. You can keep searching from there as long as
  Search is open on the TV.

Scart never listens itself. Your device or your phone turns speech into text, Scart only gets the words.

## Profiles

Go to **Settings > Profiles** to add one. Each profile has its own favorites and history. With more than one, Scart asks who is
watching when it starts, and you can switch from the menu.

**Kids profiles** start out empty. Choose the categories you want to allow. Everything else stays hidden, including anything your
source adds later. Scart goes by category, it does not check age ratings of single titles.

A **PIN** is optional. On a normal profile you need it to open the profile. On a kids profile you need it to leave. Forgot it? Choose
**Forgot PIN** and enter the password of your source.

## Look

**Settings > Look** offers Standard and one look per season. **Automatic** follows the calendar. Move over a look to try it, press OK to
keep it. The motif can be set to stand still.

## Language

Scart follows your device: German on German devices, English everywhere else. Change it under **Settings > Language**.

## VPN

Works with any provider that offers WireGuard files.

1. Open **VPN > Set up VPN**. A QR code appears.
2. Scan it with your phone, pick the WireGuard file from your provider and send it.
3. Delete the file from your phone. Anyone who has it can use your VPN access.

The VPN only covers Scart, not the rest of your Fire TV. If you already use a VPN app on the device, Scart can use that instead.

With the **kill switch** on, Scart only connects through the VPN and stops if it drops. It can't tell who runs the active VPN,
and your VPN provider can still see your connections.

**Check connection** asks Proton which address others can see. Scart only does this when you press it. Until then, a VPN app on your device
shows up as a question mark on the globe.

## Updates

Scart checks GitHub for a new version when it starts, at most every six hours. If there is one, a dot appears on the settings icon. Open
**Settings > Update** and choose **Download now**. Fire OS asks before anything is installed.

GitHub sees your IP address when Scart checks. If you do not want that, set **Check automatically** to off. Then Scart only checks when you
press the button.

## Your own files

Turn it on under **Settings > My media** and connect WebDAV or TorBox. Scart recognizes files by name, for example
`Dune (2021).mkv` or `Dark S01E03.mkv`.

### Jellyfin, Emby and Plex

Your own media server gets its own menu section. Choose **Settings > My media > Media server** and turn it on.

- **Jellyfin and Emby:** enter the address you use in the browser, your username and your password. At home, `192.168.0.10` is enough, Scart
  adds the usual port 8096. From outside, Scart uses HTTPS unless you type `http://` yourself.
- **Plex:** choose **Connect Plex**, open [plex.tv/link](https://plex.tv/link) on your phone and enter the code. Scart finds your server.

Scart plays the original file and never asks the server to convert it. If your Fire TV cannot play a format, it says so. Subtitles in
separate files are not shown.

Your place stays in sync: stop on the TV and continue on your phone, or the other way round. This works for the profile that connected the
server. The others keep their own history in Scart. Scart asks the server for news at most every 30 minutes, or when you choose **Refresh now**.

With the kill switch on, a server in your home network cannot be reached.

### Real-Debrid, AllDebrid and Premiumize

Your debrid service has its own menu section, so it works next to TorBox or WebDAV. Choose **Settings > My media > Debrid**, turn it on,
pick your service and enter:

| Service | What you need | Where to find it |
|---|---|---|
| Real-Debrid | Username and WebDAV password, not the one you sign in with | [real-debrid.com](https://real-debrid.com/account) |
| AllDebrid | An API key | [alldebrid.com](https://alldebrid.com/apikeys) |
| Premiumize | Customer number and PIN, also called API key | [premiumize.me](https://www.premiumize.me/account) |

You can connect one of them at a time. Scart shows the videos that are already in your account. It does not search for or add anything
there. If the service denies access while a VPN is on, its server may be blocked there. Try another one.

## Torrents

Scart can play movies from torrents right on your device, for example old movies whose copyright has expired. Turn it on under
**Settings > Torrents**. Scart then downloads an extra part of about 6 MB.

- **Needed:** a connected VPN, and Fire OS 7 or Android 9 and later.
- **Add:** open **Torrents** in the menu and scan the QR code. Paste a magnet link on your phone, and Scart starts looking right away. TV and phone
  show the same thing: how many connections there are, what was found, and a button to play it. You can also choose a .torrent file, or type the
  link on your TV. On Fire TV, the Fire TV app on your phone works as a keyboard for that.
- **Feeds:** paste the address of an RSS feed into the same field. Scart remembers it and shows what is in it, and you choose what to add. Nothing
  loads by itself, and Scart comes without any feeds.
- **Leak test:** under **Settings > Torrents**. Scart asks from inside the torrent part which address it appears under and compares it with your VPN.
- **Watch:** your torrents get their own menu section. Scart loads the parts you are about to see first, so skipping ahead works too.
- **Space:** Scart deletes a movie when you stop watching. If it is too big for your device, Scart only keeps the part around where you are and
  deletes what you have seen. That needs 1 GB of free space. If you skip far back, that part has to load again.
- **See how it is doing:** press Up or Down while the movie plays. You see the speed of the last minute, how many seeders and connections there
  are, which parts are on your device, how far it has loaded ahead, and how much is already in Google Drive.
- **It takes long to start:** few people may be offering the movie, or your VPN blocks torrents. Try another server.

Only load what you are allowed to. Scart does not pass on any part of a movie, but you are responsible for what you download.

### Save torrents to Google Drive

Scart can put a movie into your Google Drive while you watch it. After that it has its own menu section and plays from there.

Google wants every app to have its own access. You create yours once, it is free and takes about five minutes. Open **Settings > Torrents >
Google Drive > Set up from your phone** and scan the QR code. Your phone then shows one step at a time, with a button straight to the right page at
Google. It is easier on a computer: open the address on your TV there and enter the code next to it.

At the end you paste the client ID and the client secret into one field, or choose the JSON file from Google. Your phone then shows a code for
google.com/device. If Google says the app is not verified, you can continue: it is your own.

To save a movie, press OK on a torrent in the list and choose **Save to Google Drive**. It starts when you play it.

- What you watch always comes first. Uploading only uses parts that are already loaded.
- When you stop watching, saving goes on as long as Scart is running.
- Movies that do not fit on your device work too. Scart passes them on to Google Drive piece by piece.
- If the connection drops, saving continues at the same place the next time you play the movie. Google keeps an unfinished upload for a week.
- Of a torrent with several videos, Scart saves the ones you play.
