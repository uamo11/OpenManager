#!/usr/bin/env python3
"""A domain that only redirects, for the WebDAV tests: every request is answered with a 302.

Usage: dav-redirect.py <port> <file with the address to redirect to, as http://host:port>"""
import sys
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer


class Redirect(BaseHTTPRequestHandler):
    def answer(self):
        self.rfile.read(int(self.headers.get("Content-Length") or 0))
        with open(sys.argv[2]) as target:
            address = target.read().strip()
        self.send_response(302)
        self.send_header("Location", address + self.path)
        self.send_header("Content-Length", "0")
        self.end_headers()

    def __getattr__(self, name):
        if name.startswith("do_"):
            return self.answer
        raise AttributeError(name)


ThreadingHTTPServer(("0.0.0.0", int(sys.argv[1])), Redirect).serve_forever()
