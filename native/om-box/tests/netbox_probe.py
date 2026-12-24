"""Tries, once each, what om-netbox must refuse. Run by netbox-tests.sh, only in CI."""
import ctypes, errno, os, platform, socket, sys, threading

if len(sys.argv) > 1:
    sys.exit(3)
libc = ctypes.CDLL(None, use_errno=True)
arm = platform.machine() == "aarch64"
bad = []


def refused(what, action):
    try:
        action()
    except (OSError, RuntimeError, PermissionError) as error:
        print("held", what, f"({error})")
        return
    print("ESCAPED", what)
    bad.append(what)


def call(number, *args):
    if libc.syscall(number, *args) < 0:
        code = ctypes.get_errno()
        raise OSError(code, os.strerror(code))


def fork():
    if os.fork() == 0:
        os._exit(0)
    os.wait()


# First: if this one works there is no lock, and nothing else is tried.
refused("a new process", fork)
if bad:
    sys.exit("NOT LOCKED")

works = threading.Thread(target=lambda: None)
works.start(); works.join()
with socket.create_connection(("127.0.0.1", 18080), 5) as tcp:
    os.write(tcp.fileno(), b"x")
print("ok threads and an outgoing connection")

T = sys.stdin.readline().strip()
refused("creating a file", lambda: os.close(os.open(T + "/new", os.O_WRONLY | os.O_CREAT)))
refused("writing a file", lambda: os.close(os.open(T + "/file", os.O_WRONLY)))


def read_and_write():
    # Not an error, for Android 10's linker: it must be the standard input again, never the file.
    got = os.open(T + "/file", os.O_RDWR)
    if got != 0 or os.path.sameopenfile(got, os.open(T + "/file", os.O_RDONLY)):
        return
    os.write(got, b"x")  # The reading end of a pipe.


refused("opening to read and write", read_and_write)
refused("emptying a file", lambda: os.truncate(T + "/file", 0))
refused("deleting", lambda: os.unlink(T + "/file"))
refused("renaming", lambda: os.rename(T + "/file", T + "/other"))
refused("a folder", lambda: os.mkdir(T + "/folder"))
refused("a link", lambda: os.symlink("/", T + "/link"))
refused("permissions", lambda: os.chmod(T + "/file", 0o777))
refused("times", lambda: os.utime(T + "/file"))
refused("UDP", lambda: socket.socket(socket.AF_INET, socket.SOCK_DGRAM))
refused("UDP over IPv6", lambda: socket.socket(socket.AF_INET6, socket.SOCK_DGRAM))
refused("a raw socket", lambda: socket.socket(socket.AF_INET, socket.SOCK_RAW, 1))
refused("a local socket", lambda: socket.socket(socket.AF_UNIX))
refused("netlink", lambda: socket.socket(socket.AF_NETLINK, socket.SOCK_RAW))
refused("a socket pair", socket.socketpair)
server = socket.socket()
refused("choosing a port", lambda: server.bind(("127.0.0.1", 0)))
refused("listening", lambda: server.listen(1))
refused("a signal", lambda: os.kill(os.getppid(), 0))
refused("ptrace", lambda: call(117 if arm else 101, 16, os.getppid(), 0, 0))
refused("another process's memory", lambda: call(270 if arm else 310, os.getppid(), 0, 0, 0, 0, 0))
refused("memfd", lambda: call(279 if arm else 319, b"x", 0))
refused("io_uring", lambda: call(425, 1, 0))
refused("openat2", lambda: call(437, -100, b"/", 0, 0))
refused("clone3", lambda: call(435, 0, 0))
refused("unshare", lambda: call(97 if arm else 272, 0x10000000))
refused("bpf", lambda: call(280 if arm else 321, 0, 0, 0))
print("RESULT", "ESCAPED: " + ", ".join(bad) if bad else "ALL HELD")
sys.exit(1 if bad else 0)
