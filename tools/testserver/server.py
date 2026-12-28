"""Xtream-Testserver mit erfundenen Zugangsdaten und erzeugten Bildern, ohne fremde Dateien.

Start:  python server.py [--host 0.0.0.0] [--port 8099]
Login:  test / test

Als "Film" liefert er eine selbst erzeugte Tondatei mit schwarzem Bild. Das reicht, um Fortsetzen,
Spulen und die naechste Folge zu pruefen. Bereichsanfragen (Range) werden beantwortet.
"""

import argparse
import base64
import colorsys
import hashlib
import json
import math
import re
import struct
import time
import zlib
from functools import lru_cache
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from urllib.parse import parse_qs, urlsplit

MOVIES = [
    ("DE - Metropolis (1927)", 1, 8.1), ("DE - Nosferatu (1922)", 2, 7.7), ("|DE| Der General (1926) [HD]", 3, 8.0),
    ("DE - Das Cabinet des Dr. Caligari (1920)", 2, 7.9), ("Die Reise zum Mond (1902)", 1, 8.0),
    ("DE - Sherlock Jr. (1924)", 3, 8.1), ("DE - Faust (1926)", 2, 7.9), ("DE - Frau im Mond (1929)", 1, 7.2),
    ("DE - Der Golem (1920)", 2, 7.2), ("DE - Safety Last! (1923)", 3, 8.0), ("DE - Der müde Tod (1921)", 2, 7.6),
    ("DE - Die Nibelungen (1924)", 1, 8.0),
]
CATEGORIES = {1: "DE | Science-Fiction", 2: "DE | Horror", 3: "DE | Komödie"}
SERIES = [("DE - Les Vampires (1915)", 10, 7.2), ("DE - Fantômas (1913)", 10, 6.9), ("DE - Judex (1916)", 10, 6.8)]
LENGTH = 180  # Sekunden
RATE = 8000


@lru_cache(maxsize=256)
def png(name: str, w: int, h: int) -> bytes:
    hue = hashlib.sha1(name.encode()).digest()[0] / 255
    rows = bytearray()
    for y in range(h):
        rows.append(0)
        for x in range(w):
            d = math.hypot(x / w - 0.7, y / h - 0.35)
            r, g, b = colorsys.hsv_to_rgb((hue + d * 0.15) % 1, 0.55, max(0.08, 0.85 - d))
            rows += bytes((int(r * 255), int(g * 255), int(b * 255)))

    def chunk(kind: bytes, data: bytes) -> bytes:
        return struct.pack(">I", len(data)) + kind + data + struct.pack(">I", zlib.crc32(kind + data))

    head = struct.pack(">IIBBBBB", w, h, 8, 2, 0, 0, 0)
    return b"\x89PNG\r\n\x1a\n" + chunk(b"IHDR", head) + chunk(b"IDAT", zlib.compress(bytes(rows), 6)) + chunk(b"IEND", b"")


@lru_cache(maxsize=1)
def wav() -> bytes:
    n = LENGTH * RATE
    data = bytes(128 + int(20 * math.sin(i * 2 * math.pi * 220 / RATE)) if (i // RATE) % 2 == 0 else 128 for i in range(n))
    head = b"RIFF" + struct.pack("<I", 36 + n) + b"WAVEfmt " + struct.pack("<IHHIIHH", 16, 1, 1, RATE, RATE, 1, 8)
    return head + b"data" + struct.pack("<I", n) + data


class Handler(BaseHTTPRequestHandler):
    protocol_version = "HTTP/1.1"

    def send(self, body: bytes, kind: str, status: int = 200, extra: dict | None = None) -> None:
        self.send_response(status)
        self.send_header("Content-Type", kind)
        self.send_header("Content-Length", str(len(body)))
        for k, v in (extra or {}).items():
            self.send_header(k, v)
        self.end_headers()
        if self.command != "HEAD":
            self.wfile.write(body)

    def json(self, value: object) -> None:
        self.send(json.dumps(value).encode(), "application/json")

    def do_HEAD(self) -> None:
        self.do_GET()

    def do_GET(self) -> None:
        url = urlsplit(self.path)
        if m := re.fullmatch(r"/img/(\w+)-(\d{2,4})x(\d{2,4})\.png", url.path):
            return self.send(png(m[1], min(int(m[2]), 640), min(int(m[3]), 640)), "image/png")
        if m := re.fullmatch(r"/(movie|series|live)/([^/]+)/([^/]+)/\d+\.(?:wav|ts)", url.path):
            return self.media() if (m[2], m[3]) == ("test", "test") else self.send(b"", "text/plain", 403)
        if url.path == "/player_api.php":
            q = {k: v[0] for k, v in parse_qs(url.query).items()}
            if (q.get("username"), q.get("password")) != ("test", "test"):
                return self.json({"user_info": {"auth": 0}})
            return self.api(q)
        self.send(b"", "text/plain", 404)

    def media(self) -> None:
        body = wav()
        m = re.fullmatch(r"bytes=(\d+)-(\d*)", self.headers.get("Range", ""))
        if not m:
            return self.send(body, "audio/wav", extra={"Accept-Ranges": "bytes"})
        a, b = int(m[1]), min(int(m[2] or len(body) - 1), len(body) - 1)
        if a > b:
            return self.send(b"", "audio/wav", 416, {"Content-Range": f"bytes */{len(body)}"})
        self.send(body[a : b + 1], "audio/wav", 206, {"Content-Range": f"bytes {a}-{b}/{len(body)}"})

    def api(self, q: dict[str, str]) -> None:
        base = f"http://{self.headers['Host']}/img"
        action = q.get("action")
        if action is None:
            return self.json({"user_info": {"auth": 1, "status": "Active", "exp_date": "1893456000"}, "server_info": {}})
        if action == "get_vod_categories":
            return self.json([{"category_id": str(k), "category_name": v} for k, v in CATEGORIES.items()])
        if action == "get_series_categories":
            return self.json([{"category_id": "10", "category_name": "DE | Klassiker"}])
        if action == "get_vod_streams":
            return self.json([
                {"stream_id": i, "name": n, "stream_icon": f"{base}/m{i}-216x324.png", "rating": r, "added": str(1700000000 - i),
                 "category_id": str(c), "container_extension": "wav"}
                for i, (n, c, r) in enumerate(MOVIES, 1)
            ])
        if action == "get_series":
            return self.json([
                {"series_id": i, "name": n, "cover": f"{base}/s{i}-216x324.png", "rating": str(r), "last_modified": "1700000000",
                 "category_id": str(c), "genre": "Krimi / Drama", "plot": "Eine Stummfilmserie in mehreren Folgen.",
                 "backdrop_path": [f"{base}/sb{i}-640x360.png"]}
                for i, (n, c, r) in enumerate(SERIES, 1)
            ])
        if action == "get_live_categories":
            return self.json([{"category_id": "20", "category_name": "DE | Vollprogramm"}])
        if action == "get_live_streams":
            return self.json([
                {"num": i, "stream_id": 300 + i, "name": n, "category_id": "20", "stream_icon": f"{base}/l{i}-300x120.png"}
                for i, n in enumerate(["##### DEUTSCHLAND #####", "DE: Testsender Eins", "DE: Testsender Zwei", "DE: Testsender Drei"])
            ])
        if action == "get_short_epg":
            now = int(time.time())
            return self.json({"epg_listings": [
                {"title": base64.b64encode(t.encode()).decode(), "start_timestamp": str(now + a * 60), "stop_timestamp": str(now + b * 60)}
                for t, a, b in (("Laufende Sendung", -20, 40), ("Nächste Sendung", 40, 100))
            ]})
        if action == "get_vod_info":
            i = q.get("vod_id", "0")
            return self.json({"info": {
                "plot": "Ein Stummfilmklassiker, hier nur als Testeintrag.", "genre": "Drama", "duration_secs": LENGTH,
                "backdrop_path": [f"{base}/mb{i}-640x360.png"], "cast": "Brigitte Helm, Gustav Fröhlich",
            }, "movie_data": {}})
        if action == "get_series_info":
            s = int(q.get("series_id", "0"))
            return self.json({"info": {}, "episodes": {
                str(season): [
                    {"id": str(s * 1000 + season * 100 + n), "episode_num": n, "title": f"Serie - S{season:02}E{n:02} - Kapitel {n}",
                     "container_extension": "wav", "season": season,
                     "info": {"duration_secs": LENGTH, "movie_image": f"{base}/e{s}{season}{n}-432x243.png"}}
                    for n in range(1, 7)
                ] for season in (1, 2)
            }})
        self.json([])

    def log_message(self, fmt: str, *args: object) -> None:
        print(re.sub(r"(username|password)=[^& ]*", r"\1=*", fmt % args), flush=True)


if __name__ == "__main__":
    p = argparse.ArgumentParser()
    p.add_argument("--host", default="127.0.0.1")
    p.add_argument("--port", type=int, default=8099)
    a = p.parse_args()
    print(f"http://{a.host}:{a.port}  Login: test / test", flush=True)
    ThreadingHTTPServer((a.host, a.port), Handler).serve_forever()
