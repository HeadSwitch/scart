package de.scart.tv.torrent;

/** Was die App vom Torrent-Teil will. Er laeuft in einem eigenen Prozess, siehe TorrentService. */
interface ITorrent {
    /** Bindet sich ans VPN und laedt den Baustein. Leer, wenn es geklappt hat, sonst "vpn" oder "part". */
    String start(String library);
    boolean metadata(String magnet, int seconds, String into);
    String open(String torrent, String path, long size, String folder, long budget);
    long ready(long at, int wait);
    long have(long at);
    void leave();
    long[] status();
    /** Beendet den Prozess. Danach laeuft nichts mehr weiter. */
    void quit();
}
