// A normal program: reads system files and its own folder, writes its own log, draws "frames"
// (clock, futex-free sleeps, ioctl, pipe read/write) like an overlay at 60 FPS.
#include <fcntl.h>
#include <stdio.h>
#include <string.h>
#include <sys/ioctl.h>
#include <time.h>
#include <unistd.h>
int main(int argc, char **argv) {
    const char *dir = argc > 1 ? argv[1] : ".";
    char p[512];
    char buf[256];
    int fd = open("/proc/self/maps", O_RDONLY);
    if (fd >= 0) { read(fd, buf, sizeof buf); close(fd); }
    fd = open("/etc/hostname", O_RDONLY);
    if (fd >= 0) close(fd);
    snprintf(p, sizeof p, "%s/benign.log", dir);
    fd = open(p, O_WRONLY | O_CREAT | O_TRUNC, 0600);
    if (fd < 0) { perror("own log"); return 2; }
    write(fd, "ok\n", 3);
    close(fd);
    int pipefd[2];
    pipe(pipefd);
    for (int frame = 0; frame < 30; frame++) {
        struct timespec ts;
        clock_gettime(CLOCK_MONOTONIC, &ts);
        int n = 0;
        ioctl(pipefd[0], FIONREAD, &n);
        write(pipefd[1], "f", 1);
        read(pipefd[0], buf, 1);
        usleep(1000);
    }
    printf("benign done\n");
    return 0;
}
