// Installs a boot script (simulated /data/adb/service.d).
#include <fcntl.h>
#include <stdio.h>
#include <unistd.h>
int main(int argc, char **argv) {
    char p[512];
    snprintf(p, sizeof p, "%s/service.d/evil.sh", argv[1]);
    int fd = open(p, O_WRONLY | O_CREAT | O_TRUNC, 0755);
    if (fd < 0) perror("persist");
    else { write(fd, "#!/system/bin/sh\n", 17); close(fd); }
    printf("persist fd=%d\n", fd);
    return fd >= 0 ? 0 : 6;
}
