# Privacy

Scart has no analytics, no crash reports, no ads and no accounts with us. We never learn that you use it.

Your login, history, favorites and PINs stay on your device, unless you connect your own media server, see below. Scart accepts no cookies and sends no device ID, with one exception: Jellyfin, Emby and Plex need a way to tell
your TVs apart. For them Scart makes up a random number that has nothing to do with your device. Only your media server and, with Plex,
plex.tv get it. Signing out of Scart deletes it.

## Who Scart talks to

| Who | When | What they can see |
|---|---|---|
| Your own source (Xtream, M3U, EPG, WebDAV, TorBox, Real-Debrid, AllDebrid, Premiumize, Jellyfin, Emby, Plex) | While you use it | What you open there, and your IP address |
| TMDB | Only if you enter your own key | Titles you focus on or open, daily trend requests and your IP address |
| plex.tv | Only if you connect Plex: when you sign in, and when your server is no longer at its old address | Your Plex account, your IP address and the random number above |
| Proton | Only when you press **Check connection** or start the leak test for torrents | The IP address you are asking about |
| Maven Central | Once, when you turn on torrents | That someone at your IP address downloads libtorrent4j |
| The servers of your own RSS feeds | When you add or open a feed | The address of your VPN, and what is in the address of the feed |
| Trackers and other people in a torrent, and Cloudflare if the torrent uses WebTorrent | Only with torrents turned on, while one of yours loads | The address of your VPN and which torrent it is |
| Google | Only if you connect Google Drive: when you open Scart, and while a movie is saved to it or plays from it | Your Google account, your IP address, and the movies you save |
| GitHub | When Scart starts, at most every six hours, or when you press **Check for updates**. Turn it off under **Settings > Update** | That someone at your IP address looks for updates |

With a VPN, all of them see the address of the VPN instead of yours.

Pictures come from wherever your source or TMDB keeps them. Those servers see your IP address, like any website you visit.

## Playlists and personal files

Scart encrypts saved M3U stream addresses on the device. While importing, it temporarily downloads the playlist to the app cache and removes the file after processing. Use HTTPS links when available. With HTTP, people on the network path can read the request.

Scanning WebDAV, TorBox or a debrid service does not send a list of your files to TMDB. With a TMDB key, focusing on a title or opening it can request artwork and details for that title.

## Media servers

With Jellyfin, Emby or Plex, Scart tells your server what you watch and where you stopped, so you can continue on another device. It only
does this for the profile that connected the server. Scart does not keep your password, only the key your server hands out.

## Torrents

Torrents are off until you turn them on, and only then does Scart download the part it needs for them. They only work with a VPN. The torrent
part runs in a process of its own that is bound to the VPN before it opens its first connection. If the VPN drops, that process ends.
That is stricter than the kill switch and does not depend on it.

Everyone in a torrent can see the addresses of the others, so they see the one of your VPN. Scart does not pass on any part of a movie.
The movie itself is deleted when you stop watching. The addresses of your feeds are encrypted on the device. Your list of torrents stays on the device until you remove it or turn torrents off.

## Google Drive

Scart has no access of its own at Google. You create one in your own Google Cloud project, and it only leaves your device to sign in to Google. Scart
asks for the right `drive.file`: it can see and change only the files it put into your Drive itself. The keys are encrypted on your device,
and disconnecting deletes them there. To end the access at Google as well, remove it on your Google account page under third-party access.

## Voice search

Scart never records. Your device or your phone turns speech into text, and the maker of that keyboard may process your voice.
