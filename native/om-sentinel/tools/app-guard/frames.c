// Per-frame syscalls of a graphics overlay, timed: clock_gettime, ioctl, pipe write/read, futex-like.
#include <stdio.h>
#include <sys/ioctl.h>
#include <time.h>
#include <unistd.h>
#include <sched.h>
static double now(void) { struct timespec t; clock_gettime(CLOCK_MONOTONIC, &t); return t.tv_sec + t.tv_nsec / 1e9; }
int main(void) {
    int p[2]; pipe(p); char b = 0; int n;
    double t0 = now();
    for (int i = 0; i < 200000; i++) {
        struct timespec ts; clock_gettime(CLOCK_MONOTONIC, &ts);
        ioctl(p[0], FIONREAD, &n);
        write(p[1], &b, 1); read(p[0], &b, 1);
        if (i % 1000 == 0) sched_yield();
    }
    printf("%.0f\n", (now() - t0) * 1e6);
    return 0;
}
