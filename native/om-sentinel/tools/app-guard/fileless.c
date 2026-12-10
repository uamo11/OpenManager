// memfd_create + execveat(fd, "", AT_EMPTY_PATH), then fexecve-style /proc/self/fd/N.
#define _GNU_SOURCE
#include <fcntl.h>
#include <stdio.h>
#include <string.h>
#include <sys/mman.h>
#include <sys/syscall.h>
#include <unistd.h>
int main(void) {
    int src = open("/bin/true", O_RDONLY);
    int mfd = memfd_create("payload", MFD_CLOEXEC);
    char buf[65536];
    ssize_t n;
    while ((n = read(src, buf, sizeof buf)) > 0) write(mfd, buf, n);
    char *args[] = {"payload", NULL};
    char *env[] = {NULL};
    syscall(SYS_execveat, mfd, "", args, env, AT_EMPTY_PATH);
    perror("execveat");
    char path[64];
    int mfd2 = memfd_create("payload2", 0);
    lseek(src, 0, SEEK_SET);
    while ((n = read(src, buf, sizeof buf)) > 0) write(mfd2, buf, n);
    snprintf(path, sizeof path, "/proc/self/fd/%d", mfd2);
    execve(path, args, env);
    perror("execve");
    printf("fileless stopped\n");
    return 3;
}
