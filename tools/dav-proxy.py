#!/usr/bin/env python3
"""A slow road to the test WebDAV server, that counts what goes through it.

Usage: dav-proxy.py <port> <server port> <MiB/s, 0 for no limit> <count file> [no-ranges]
The count file holds the bytes sent to the app since it was last emptied. With no-ranges, requests
arrive without their Range header, so that every answer is the whole file, as some servers do."""
import os, re, socket, sys, threading, time

port, server_port, limit, count_file = int(sys.argv[1]), int(sys.argv[2]), float(sys.argv[3]) * (1 << 20), sys.argv[4]
no_ranges = "no-ranges" in sys.argv[5:]
lock, ready_at = threading.Lock(), 0.0


def account(size):
    """Counts [size] bytes and waits for their turn, shared by all the connections."""
    global ready_at
    with lock:
        sent = int(open(count_file).read() or 0) if os.path.exists(count_file) else 0
        with open(count_file, "w") as out:
            out.write(str(sent + size))
        if not limit:
            return
        ready_at = max(ready_at, time.monotonic()) + size / limit
        wait = ready_at - time.monotonic()
    time.sleep(max(0.0, wait))


def pump(source, target, is_answer):
    try:
        while data := source.recv(1 << 16):
            if is_answer:
                account(len(data))
            elif no_ranges:
                data = re.sub(rb"(?i)\r\nrange:", b"\r\nx-was:", data)
            target.sendall(data)
    except OSError:
        pass
    for end in (source, target):
        try:
            end.shutdown(socket.SHUT_RDWR)
        except OSError:
            pass


listener = socket.create_server(("0.0.0.0", port), backlog=32)
while True:
    client, _ = listener.accept()
    # Little is kept on the way: what the app does not read is not counted.
    client.setsockopt(socket.SOL_SOCKET, socket.SO_SNDBUF, 1 << 16)
    try:
        server = socket.create_connection(("127.0.0.1", server_port))
    except OSError:
        client.close()
        continue
    threading.Thread(target=pump, args=(client, server, False), daemon=True).start()
    threading.Thread(target=pump, args=(server, client, True), daemon=True).start()
