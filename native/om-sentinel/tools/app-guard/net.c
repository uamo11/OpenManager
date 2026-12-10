// Opens an internet connection (TEST-NET address, non-blocking: never really reaches anything).
#include <arpa/inet.h>
#include <fcntl.h>
#include <stdio.h>
#include <sys/socket.h>
#include <unistd.h>
int main(void) {
    int s = socket(AF_INET, SOCK_STREAM, 0);
    if (s < 0) { perror("socket"); printf("net blocked\n"); return 7; }
    struct sockaddr_in a = {0};
    a.sin_family = AF_INET;
    a.sin_port = htons(8443);
    inet_pton(AF_INET, "192.0.2.20", &a.sin_addr);
    fcntl(s, F_SETFL, O_NONBLOCK);
    int c = connect(s, (struct sockaddr *)&a, sizeof a);
    printf("net socket=%d connect=%d\n", s, c);
    return 0;
}
