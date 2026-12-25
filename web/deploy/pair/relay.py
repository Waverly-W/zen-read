#!/usr/bin/env python3
"""Hands one encrypted message from a phone to the web page whose QR code it scanned.

The page opens a session, the phone puts a message in it, the page takes it out. A message is
sealed for a key that exists only in that page, so this server cannot read it. Sessions live in
memory for two minutes; nothing is written to disk or logged.

  POST   /pair/v1/<session>   the page opens a session: 201, 409 in use, 503 full
  GET    /pair/v1/<session>   the page asks: 200 with the message (and forgets it), 204 not yet, 404 gone
  PUT    /pair/v1/<session>   the phone sends: 204, 404 gone, 409 already sent, 413 too large
  DELETE /pair/v1/<session>   the page was closed: 204

Python 3.11, standard library only.
"""
import argparse
import re
import threading
import time
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer

LIFETIME, MAX_SESSIONS, MAX_MESSAGE = 120, 2000, 16 * 1024
PATH = re.compile(r"/pair/v1/([A-Za-z0-9_-]{22})")


class Sessions:
    def __init__(self, clock=time.monotonic):
        self._clock, self._lock, self._items = clock, threading.Lock(), {}

    def _sweep(self):
        # Sessions are kept in the order they were opened, and all live equally long.
        now = self._clock()
        while self._items:
            first = next(iter(self._items))
            if self._items[first][0] > now:
                break
            del self._items[first]

    def open(self, name):
        with self._lock:
            self._sweep()
            if name in self._items:
                return 409
            if len(self._items) >= MAX_SESSIONS:
                return 503
            self._items[name] = (self._clock() + LIFETIME, None)
            return 201

    def put(self, name, message):
        with self._lock:
            self._sweep()
            item = self._items.get(name)
            if item is None:
                return 404
            if item[1] is not None:
                return 409
            self._items[name] = (item[0], message)
            return 204

    def take(self, name):
        with self._lock:
            self._sweep()
            item = self._items.get(name)
            if item is None:
                return 404, None
            if item[1] is None:
                return 204, None
            del self._items[name]
            return 200, item[1]

    def close(self, name):
        with self._lock:
            self._items.pop(name, None)
            return 204


def handler(sessions, origin):
    class Handler(BaseHTTPRequestHandler):
        timeout = 10
        server_version, sys_version = "pair", ""

        def _answer(self, status, body=b""):
            self.send_response(status)
            self.send_header("Cache-Control", "no-store")
            self.send_header("X-Content-Type-Options", "nosniff")
            if status != 204:
                self.send_header("Content-Type", "application/json")
                self.send_header("Content-Length", str(len(body)))
            self.end_headers()
            self.wfile.write(body)

        def _session(self):
            # Other sites may not use it; the phone sends no Origin.
            if self.headers.get("Origin", origin) != origin:
                self._answer(403)
                return None
            match = PATH.fullmatch(self.path)
            if match is None:
                self._answer(404)
                return None
            return match[1]

        def do_POST(self):
            if name := self._session():
                self._answer(sessions.open(name))

        def do_GET(self):
            if name := self._session():
                status, message = sessions.take(name)
                self._answer(status, message or b"")

        def do_PUT(self):
            if name := self._session():
                length = self.headers.get("Content-Length", "")
                if not re.fullmatch(r"[0-9]{1,9}", length) or int(length) == 0:
                    return self._answer(411)
                if int(length) > MAX_MESSAGE:
                    return self._answer(413)
                message = self.rfile.read(int(length))
                self._answer(sessions.put(name, message) if len(message) == int(length) else 400)

        def do_DELETE(self):
            if name := self._session():
                self._answer(sessions.close(name))

        def log_message(self, *_):
            pass

    return Handler


def main():
    parser = argparse.ArgumentParser(description=__doc__.splitlines()[0])
    parser.add_argument("--port", type=int, required=True)
    parser.add_argument("--origin", required=True, help="the web client, e.g. https://zenread.magcraft.cn")
    args = parser.parse_args()
    ThreadingHTTPServer(("127.0.0.1", args.port), handler(Sessions(), args.origin)).serve_forever()


if __name__ == "__main__":
    main()
