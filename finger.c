// finger x1 y1 x2 y2 ms width height: a swipe written to the touch screen itself, a point each 8 ms
#include <fcntl.h>
#include <linux/input.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/ioctl.h>
#include <time.h>
#include <unistd.h>
static int fd;
static void put(int type, int code, int value) { struct input_event e; memset(&e, 0, sizeof e); e.type = type; e.code = code; e.value = value; if (write(fd, &e, sizeof e) != sizeof e) perror("write"); }
int main(int c, char **v) {
    if (c < 8) return 2;
    char path[64], name[128] = ""; struct input_absinfo x, y; int found = 0;
    for (int want = 1; want >= 0 && !found; want--)
        for (int i = 0; i < 32 && !found; i++) {
            snprintf(path, sizeof path, "/dev/input/event%d", i); fd = open(path, O_RDWR); if (fd < 0) continue;
            ioctl(fd, EVIOCGNAME(sizeof name), name);
            if (!ioctl(fd, EVIOCGABS(ABS_MT_POSITION_X), &x) && !ioctl(fd, EVIOCGABS(ABS_MT_POSITION_Y), &y) && x.maximum > 0 && (!want || strstr(name, "multi_touch_1") == name + strlen(name) - 13)) found = 1; else close(fd);
        }
    if (!found) { puts("no touch screen"); return 1; }
    double a = atof(v[1]), b = atof(v[2]), d = atof(v[3]), e = atof(v[4]), w = atof(v[6]), h = atof(v[7]); int n = atoi(v[5]) / 8; if (n < 2) n = 2;
    printf("%s \"%s\" %d points\n", path, name, n);
    struct timespec t; clock_gettime(CLOCK_MONOTONIC, &t);
    for (int i = 0; i <= n; i++) {
        put(EV_ABS, ABS_MT_SLOT, 0); if (!i) { put(EV_ABS, ABS_MT_TRACKING_ID, 7); put(EV_KEY, BTN_TOUCH, 1); }
        put(EV_ABS, ABS_MT_POSITION_X, (a + (d - a) * i / n) / w * x.maximum); put(EV_ABS, ABS_MT_POSITION_Y, (b + (e - b) * i / n) / h * y.maximum);
        put(EV_ABS, ABS_MT_PRESSURE, 400); put(EV_SYN, SYN_REPORT, 0);
        t.tv_nsec += 8000000; if (t.tv_nsec >= 1000000000) { t.tv_nsec -= 1000000000; t.tv_sec++; } clock_nanosleep(CLOCK_MONOTONIC, TIMER_ABSTIME, &t, 0);
    }
    put(EV_ABS, ABS_MT_PRESSURE, 0); put(EV_ABS, ABS_MT_TRACKING_ID, -1); put(EV_KEY, BTN_TOUCH, 0); put(EV_SYN, SYN_REPORT, 0);
    return 0;
}
