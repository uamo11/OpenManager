# The console LocalSend only receives with its screen: here it has one, and says yes to what it asks.
import os, pty, sys, time, select, re
log = open("tui.txt", "wb"); pid, fd = pty.fork()
if pid == 0:
    os.environ["TERM"] = "xterm-256color"; os.execv(sys.argv[1], [sys.argv[1]] + sys.argv[3:])
import fcntl, termios, struct
fcntl.ioctl(fd, termios.TIOCSWINSZ, struct.pack("HHHH", 40, 120, 0, 0))
end = time.time() + int(sys.argv[2]); last = b""; pressed = 0
while time.time() < end:
    r, _, _ = select.select([fd], [], [], 0.3)
    if r:
        try: data = os.read(fd, 65536)
        except OSError: break
        log.write(data); last = (last + data)[-20000:]
    text = re.sub(rb"\x1b\[[0-9;?]*[A-Za-z]", b" ", last)
    if re.search(rb"(?i)accept|wants to send|incoming", text) and time.time() - pressed > 2:
        print("asked:", re.sub(rb"\s+", b" ", text)[-300:].decode("utf8", "replace")); os.write(fd, os.environ.get("KEY", "y").encode()); pressed = time.time(); last = b""
