"""A pretend Google Drive for trying the account sync without Google (test builds only).

    python scripts/pretend_drive.py [port] [folder]

Keeps the hidden app folder in memory, or in [folder] when one is given. It knows the few
requests Melodix makes: who is signed in, list, read, write and delete. Windows test build:
MELODIX_PRETEND_DRIVE=http://127.0.0.1:8765/ ; Android test build: a file "pretend-drive" in
the app's files with http://10.0.2.2:8765/ in it.
"""
import gzip
import hashlib
import json
import re
import sys
import time
from datetime import datetime, timezone
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path
from urllib.parse import parse_qs, urlparse

port = int(sys.argv[1]) if len(sys.argv) > 1 else 8765
folder = Path(sys.argv[2]) if len(sys.argv) > 2 else None
files = {}


def keep(fid, name, data):
    files[fid] = {"name": name, "data": data, "at": time.time()}
    if folder:
        folder.mkdir(parents=True, exist_ok=True)
        (folder / name.replace(".gz", "")).write_bytes(gzip.decompress(data))


class Drive(BaseHTTPRequestHandler):
    protocol_version = "HTTP/1.1"

    def answer(self, body=b"", code=200, kind="application/json"):
        body = body if isinstance(body, bytes) else json.dumps(body).encode()
        self.send_response(code)
        self.send_header("Content-Type", kind)
        self.send_header("Content-Length", str(len(body)))
        self.end_headers()
        self.wfile.write(body)

    def body(self):
        return self.rfile.read(int(self.headers.get("Content-Length") or 0))

    def missing(self):
        self.answer({"error": {"code": 404}}, 404)

    def do_GET(self):
        url = urlparse(self.path)
        if url.path == "/drive/v3/about":
            return self.answer({"user": {"displayName": "Test Listener", "emailAddress": "listener@example.com"}})
        if url.path == "/drive/v3/files":
            assert parse_qs(url.query)["spaces"] == ["appDataFolder"]
            return self.answer({"files": [
                {"id": fid, "name": f["name"], "md5Checksum": hashlib.md5(f["data"]).hexdigest(),
                 "modifiedTime": datetime.fromtimestamp(f["at"], timezone.utc).strftime("%Y-%m-%dT%H:%M:%S.000Z")}
                for fid, f in list(files.items())]})
        f = files.get(url.path.rsplit("/", 1)[-1])
        self.answer(f["data"], kind="application/gzip") if f else self.missing()

    def do_PATCH(self):
        fid, data = urlparse(self.path).path.rsplit("/", 1)[-1], self.body()
        if fid not in files:
            return self.missing()
        keep(fid, files[fid]["name"], data)
        self.answer({"id": fid})

    def do_POST(self):
        data = self.body()
        mark = re.search(r'boundary="?([^";]+)', self.headers["Content-Type"]).group(1).encode()
        about, zipped = [p.split(b"\r\n\r\n", 1)[1] for p in data.split(b"--" + mark)[1:3]]
        fid = hashlib.md5(str(time.time_ns()).encode()).hexdigest()
        keep(fid, json.loads(about)["name"], zipped[:-2])
        self.answer({"id": fid})

    def do_DELETE(self):
        if files.pop(urlparse(self.path).path.rsplit("/", 1)[-1], None) is None:
            return self.missing()
        self.answer(b"", 204)

    def log_message(self, *args):
        print(time.strftime("%H:%M:%S"), self.command, self.path.split("?")[0], args[1] if len(args) > 1 else "", flush=True)


print(f"Pretend Drive on http://127.0.0.1:{port}/", flush=True)
ThreadingHTTPServer(("127.0.0.1", port), Drive).serve_forever()
