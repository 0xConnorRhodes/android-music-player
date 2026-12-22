#!/usr/bin/env python3
"""Fixture music server for the music_player e2e scenarios.

Implements the token-authenticated app API the player talks to:
ping, manifest, audio (with Range), and art. The catalog comes from
manifest.json in the fixture directory; audio files sit under the
same directory at their relPath; art sits under art/ named by the
album folder path with '/' folded to '__'.

Stdlib only; runs on the build host and is reached from the device
through `adb reverse tcp:PORT tcp:PORT`, so the app's server address
is http://127.0.0.1:PORT (cleartext is permitted for loopback by the
app's network security config).
"""

import json
import os
import re
import sys
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from urllib.parse import urlparse, parse_qs, unquote

DIR = ""
TOKEN = ""
RUN_ID = ""


def safe_rel(path: str) -> str:
    """RelPath guard: no escapes, no leading dots, non-empty."""
    if not path or path.startswith("/") or ".." in path.split("/"):
        return None
    if any(part.startswith(".") for part in path.split("/")):
        return None
    return os.path.normpath(path)


class Handler(BaseHTTPRequestHandler):
    protocol_version = "HTTP/1.1"

    def log_message(self, fmt, *args):
        sys.stderr.write("fixture-server: " + (fmt % args) + "\n")

    def _authorized(self):
        header = self.headers.get("Authorization", "")
        return TOKEN and header == "Bearer " + TOKEN

    def _send(self, code, body=b"", ctype="application/json", extra=None):
        self.send_response(code)
        self.send_header("Content-Type", ctype)
        self.send_header("Content-Length", str(len(body)))
        for k, v in (extra or {}).items():
            self.send_header(k, v)
        self.end_headers()
        if body:
            self.wfile.write(body)

    def do_GET(self):
        url = urlparse(self.path)
        if not self._authorized():
            self._send(401, b'{"error": "unauthorized"}')
            return
        qs = parse_qs(url.query)
        if url.path == "/api/app/ping":
            # The run id lets the scenario prove the pong came from
            # THIS run's server, not a stale listener on the same port.
            self._send(200, json.dumps({"ok": True, "run": RUN_ID}).encode())
            return
        if url.path == "/api/app/manifest":
            with open(os.path.join(DIR, "manifest.json"), "rb") as f:
                self._send(200, f.read())
            return
        if url.path == "/api/app/audio":
            self._serve_audio(qs.get("path", [""])[0], qs.get("variant", [""])[0] == "1")
            return
        if url.path == "/api/app/art":
            self._serve_art(qs.get("path", [""])[0])
            return
        self._send(404, b'{"error": "not found"}')

    def _serve_audio(self, rel, want_variant):
        rel = safe_rel(unquote(rel))
        if rel is None:
            self._send(404, b'{"error": "track not found"}')
            return
        target = os.path.join(DIR, rel)
        if want_variant:
            target = os.path.join(DIR, "variants", rel)
        if not os.path.isfile(target):
            self._send(404, b'{"error": "track not found"}')
            return
        size = os.path.getsize(target)
        range_header = self.headers.get("Range")
        start, end = 0, size - 1
        partial = False
        if range_header:
            m = re.match(r"bytes=(\d*)-(\d*)$", range_header.strip())
            if m:
                if m.group(1):
                    start = int(m.group(1))
                if m.group(2):
                    end = min(int(m.group(2)), size - 1)
                elif not m.group(1):
                    start, end = size - int(m.group(2)), size - 1
                partial = True
        if start >= size:
            self.send_response(416)
            self.send_header("Content-Range", "bytes */%d" % size)
            self.end_headers()
            return
        length = end - start + 1
        self.send_response(206 if partial else 200)
        self.send_header("Content-Type", "audio/mpeg")
        self.send_header("Accept-Ranges", "bytes")
        self.send_header("Content-Length", str(length))
        if partial:
            self.send_header("Content-Range", "bytes %d-%d/%d" % (start, end, size))
        self.end_headers()
        with open(target, "rb") as f:
            f.seek(start)
            remaining = length
            while remaining > 0:
                chunk = f.read(min(65536, remaining))
                if not chunk:
                    break
                self.wfile.write(chunk)
                remaining -= len(chunk)

    def _serve_art(self, rel):
        rel = safe_rel(unquote(rel))
        if rel is None:
            self._send(404, b'{"error": "track not found"}')
            return
        folder = os.path.dirname(rel).replace("/", "_")
        target = os.path.join(DIR, "art", folder + ".jpg")
        if not os.path.isfile(target):
            self._send(404, b'{"error": "no art"}')
            return
        with open(target, "rb") as f:
            self._send(200, f.read(), ctype="image/jpeg",
                       extra={"Cache-Control": "max-age=86400"})


def main():
    global DIR, TOKEN, RUN_ID
    DIR = os.environ["FIXTURE_DIR"]
    TOKEN = os.environ["FIXTURE_TOKEN"]
    RUN_ID = os.environ.get("FIXTURE_RUN_ID", "")
    port = int(sys.argv[1])
    server = ThreadingHTTPServer(("127.0.0.1", port), Handler)
    server.serve_forever()


if __name__ == "__main__":
    main()
