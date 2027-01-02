// Test only (CI emulator): gives the app a root shell the way a rooted phone does. The client hands
// its stdin, stdout and stderr to a daemon started by "adb root" and returns the shell's exit code.
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <unistd.h>
#include <signal.h>
#include <stddef.h>
#include <sys/socket.h>
#include <sys/un.h>
#include <sys/wait.h>
#define NAME "om_test_su"
static socklen_t address(struct sockaddr_un *a) {
    memset(a, 0, sizeof *a);
    a->sun_family = AF_UNIX;
    memcpy(a->sun_path + 1, NAME, sizeof NAME - 1);
    return offsetof(struct sockaddr_un, sun_path) + sizeof NAME;
}
static void serve(int c) {
    static char cmd[65536];
    int fds[3];
    char ctl[CMSG_SPACE(sizeof fds)];
    struct iovec v = {cmd, sizeof cmd - 1};
    struct msghdr m = {.msg_iov = &v, .msg_iovlen = 1, .msg_control = ctl, .msg_controllen = sizeof ctl};
    ssize_t n = recvmsg(c, &m, 0);
    struct cmsghdr *h = CMSG_FIRSTHDR(&m);
    if (n < 1 || !h || h->cmsg_type != SCM_RIGHTS) _exit(1);
    memcpy(fds, CMSG_DATA(h), sizeof fds);
    pid_t p = fork();
    if (!p) {
        setsid();
        for (int i = 0; i < 3; i++) dup2(fds[i], i);
        for (int i = 3; i < 64; i++) close(i);
        chdir("/");
        if (cmd[0] == 'c') execl("/system/bin/sh", "sh", "-c", cmd + 1, (char *) 0);
        else execl("/system/bin/sh", "sh", (char *) 0);
        _exit(127);
    }
    for (int i = 0; i < 3; i++) close(fds[i]);
    int st = 0;
    waitpid(p, &st, 0);
    unsigned char code = WIFEXITED(st) ? WEXITSTATUS(st) : 128;
    printf("shell %s ended with %d\n", cmd[0] == 'c' ? cmd + 1 : "(open)", code);
    fflush(stdout);
    write(c, &code, 1);
    _exit(0);
}
int main(int argc, char **argv) {
    struct sockaddr_un a;
    socklen_t len = address(&a);
    int s = socket(AF_UNIX, SOCK_STREAM, 0);
    if (argc > 1 && !strcmp(argv[1], "--daemon")) {
        if (bind(s, (void *) &a, len) || listen(s, 16)) return perror("bind"), 1;
        signal(SIGHUP, SIG_IGN);
        signal(SIGCHLD, SIG_IGN);
        puts("ready"); fflush(stdout);
        for (;;) {
            int c = accept(s, 0, 0);
            if (c < 0) continue;
            if (!fork()) { signal(SIGCHLD, SIG_DFL); close(s); serve(c); }
            close(c);
        }
    }
    static char cmd[65536] = "i";
    for (int i = 1; i + 1 < argc; i++)
        if (!strcmp(argv[i], "-c")) snprintf(cmd, sizeof cmd, "c%s", argv[i + 1]);
    if (connect(s, (void *) &a, len)) return perror("su"), 1;
    int fds[3] = {0, 1, 2};
    char ctl[CMSG_SPACE(sizeof fds)] = {0};
    struct iovec v = {cmd, strlen(cmd) + 1};
    struct msghdr m = {.msg_iov = &v, .msg_iovlen = 1, .msg_control = ctl, .msg_controllen = sizeof ctl};
    struct cmsghdr *h = CMSG_FIRSTHDR(&m);
    h->cmsg_level = SOL_SOCKET; h->cmsg_type = SCM_RIGHTS; h->cmsg_len = CMSG_LEN(sizeof fds);
    memcpy(CMSG_DATA(h), fds, sizeof fds);
    if (sendmsg(s, &m, 0) < 0) return 1;
    unsigned char code = 1;
    if (read(s, &code, 1) != 1) return 1;
    return code;
}
