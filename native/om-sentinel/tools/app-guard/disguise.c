#include <stdio.h>
#include <sys/prctl.h>
int main(void) {
    int a = prctl(PR_SET_NAME, "worker-ok", 0, 0, 0);
    int b = prctl(PR_SET_NAME, "[kworker/0:1H]", 0, 0, 0);
    if (b != 0) perror("prctl kworker");
    printf("normal=%d kworker=%d\n", a, b);
    return b == 0 ? 0 : 4;
}
