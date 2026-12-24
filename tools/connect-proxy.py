#!/usr/bin/env python3
"""A small CONNECT proxy for the E2E, on the CI runner: connect-proxy.py PORT SECONDS [LOG]

It only opens tunnels to port 443, and writes each destination it is asked for in LOG.
"""
import select
import socket
import sys
import threading

port, seconds = int(sys.argv[1]), float(sys.argv[2])
log = open(sys.argv[3], "a", buffering=1) if len(sys.argv) > 3 else sys.stderr


def tunnel(client):
    server = None
    try:
        client.settimeout(15)
        head = b""
        while b"\r\n\r\n" not in head and len(head) < 65536:
            piece = client.recv(4096)
            if not piece:
                return
            head += piece
        method, target = head.split(b"\r\n")[0].decode("latin-1").split()[:2]
        log.write(f"{method} {target}\n")
        host, _, wanted = target.rpartition(":")
        if method != "CONNECT" or wanted != "443":
            client.sendall(b"HTTP/1.1 403 Forbidden\r\nContent-Length: 0\r\n\r\n")
            return
        server = socket.create_connection((host.strip("[]"), 443), 10)
        client.sendall(b"HTTP/1.1 200 OK\r\n\r\n")
        while True:
            ready, _, _ = select.select([client, server], [], [], 15)
            if not ready:
                return
            for side in ready:
                data = side.recv(65536)
                if not data:
                    return
                (server if side is client else client).sendall(data)
    except (OSError, ValueError):
        pass
    finally:
        client.close()
        if server:
            server.close()


listener = socket.socket()
listener.setsockopt(socket.SOL_SOCKET, socket.SO_REUSEADDR, 1)
listener.bind(("0.0.0.0", port))
listener.listen(64)
listener.settimeout(seconds)
try:
    while True:
        threading.Thread(target=tunnel, args=(listener.accept()[0],), daemon=True).start()
except OSError:
    pass
